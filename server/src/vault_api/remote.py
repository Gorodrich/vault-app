"""相談を Claude アプリで続ける（requirements 1節「課題: 相談タブの見た目とリモートコントロール」）。

- 普段の相談は chat_runner の `claude -p --resume`。ボタンで、同じ会話を tmux の窓の中の対話の claude
  （`--resume <session_id> --remote-control`）で起動し、画面に出る claude.ai/code の URL をアプリに返す。
  本人は Claude アプリでその会話を続ける。会話の id は変わらないので、終えた後の `-p --resume` も続きを覚えている
  （2026-12-22 常駐機で確かめた）。
- 続けている間は、アプリからの送信を断る（同じ会話を2つの claude が書かないように）。
- 終えるのは、アプリの「アプリに戻す」か、最後の動きから1時間（ログインのトークンがほぼ1時間で切れるため）。
  最後の動きは会話の記録のファイル（~/.claude/projects/*/<session_id>.jsonl）の更新の時刻で見る。
- Claude アプリで話した分は、同じ記録の増えた行を2秒ごとに読んで、相談の出力に足す（transcript.py。requirements 4.55）。
  終えるときにもう一度読む。読んだ位置は SQLite に持ち、API が急に止まったときは次の起動で残りを読む。
- `--add-dir`（添付の置き場所）は渡さない。対話の claude は毎回その確認を出して止まるため（2026-12-22 確かめた）。
  Claude アプリで続ける間の添付は Claude アプリのものを使う。
- tmux は専用のソケット（-L vault-app）で動かす。tmux のサーバーは API のプロセスの子なので、API を止めると
  一緒に終わる。起動のときに残っていれば終わらせる。
"""
from __future__ import annotations

import asyncio
import logging
import os
import re
import shlex
import time
from pathlib import Path
from typing import Callable

from .config import Settings, day_prompt
from .db import Db
from .transcript import convert, line_at, read_new

log = logging.getLogger("vault_api.remote")

SOCKET = "vault-app"
URL_RE = re.compile(r"https://claude\.ai/code/session_[A-Za-z0-9]+")
URL_WAIT = 40          # URL が出るのを待つ秒数（常駐機では約8秒で出た）
IDLE_LIMIT = 60 * 60   # 最後の動きからこれだけたったら終える
CHECK_EVERY = 60
READ_EVERY = 2         # 会話の記録の増えた行を読む間隔
END_WAIT = 0.5         # 窓を終えてから、claude が最後の行を書き終えるのを待つ秒数

REMOTE_PROMPT = (
    "このセッションは、本人のスマホの Vault連携アプリの相談を、リモートコントロールで Claude アプリから続けているもの（本人のみ）。"
    "最後の動きから1時間たつか、本人がアプリに戻すと、このプロセスは終わる（会話は同じ id で続く）。")


class RemoteError(Exception):
    pass


class RemoteSessions:
    def __init__(self, settings: Settings, db: Db, append: Callable[[str, str, dict], int],
                 wake: Callable[[str], None]):
        self.settings = settings
        self.db = db
        self.append = append
        self.wake = wake
        self.ending: set[str] = set()
        self.reading = asyncio.Lock()         # 見回りと、終えるときの読み取りを重ねない
        self._read_error: str | None = None
        self.active: dict[str, dict] = {}     # chat_id → {"url", "since"}
        self.starting: set[str] = set()
        self.watch: asyncio.Task | None = None

    # ---------- tmux ----------
    async def _tmux(self, *args: str) -> tuple[int, str]:
        proc = await asyncio.create_subprocess_exec(
            *self.settings.tmux_cmd, "-L", SOCKET, *args,
            stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
        out, _ = await proc.communicate()
        return proc.returncode or 0, out.decode(errors="replace")

    @staticmethod
    def _name(chat_id: str) -> str:
        return f"chat-{chat_id}"

    async def _alive(self, chat_id: str) -> bool:
        code, _ = await self._tmux("has-session", "-t", self._name(chat_id))
        return code == 0

    async def _kill(self, chat_id: str) -> None:
        await self._tmux("kill-session", "-t", self._name(chat_id))

    def _command(self, session_id: str, title: str, model: str | None) -> str:
        env = ["env", f"PATH={os.environ.get('PATH', '')}", "CLAUDE_CODE_SUBAGENT_MODEL=sonnet"]
        claude = [*self.settings.claude_cmd, "--resume", session_id, "--remote-control", "--name", f"vault-app: {title}",
                  "--permission-mode", "auto", "--model", model or self.settings.chat_model,
                  "--append-system-prompt", REMOTE_PROMPT + day_prompt(self.settings)]
        return shlex.join(env + claude)

    # ---------- 状態 ----------
    def url(self, chat_id: str) -> str | None:
        a = self.active.get(chat_id)
        return a["url"] if a else None

    def busy(self, chat_id: str) -> bool:
        return chat_id in self.active or chat_id in self.starting

    # ---------- 始める・終える ----------
    async def start(self, chat_id: str, session_id: str, title: str, model: str | None = None) -> str:
        if chat_id in self.active:
            return self.active[chat_id]["url"]
        if chat_id in self.starting:
            raise RemoteError("すでに起動しています")
        self.starting.add(chat_id)
        try:
            await self._kill(chat_id)   # 前の残り（ないはず）
            path = self._transcript(session_id)
            pos = path.stat().st_size if path else 0    # ここより前は -p の出力として持っている
            code, out = await self._tmux("new-session", "-d", "-s", self._name(chat_id), "-x", "250", "-y", "50",
                                         "-c", str(self.settings.vault_dir), self._command(session_id, title, model))
            if code != 0:
                raise RemoteError(f"tmux を起動できませんでした: {out.strip()[-300:]}")
            screen = ""
            end = time.monotonic() + URL_WAIT
            while time.monotonic() < end:
                await asyncio.sleep(0.5)
                if not await self._alive(chat_id):
                    raise RemoteError(f"Claude がすぐに終了しました: {screen.strip()[-500:]}")
                _, screen = await self._tmux("capture-pane", "-p", "-J", "-t", self._name(chat_id), "-S", "-200")
                m = URL_RE.search(screen)
                if m:
                    self.active[chat_id] = {"url": m.group(0), "since": time.time(), "session_id": session_id}
                    self.append(chat_id, "remote", {"state": "start", "url": m.group(0)})
                    self.db.start_remote_read(chat_id, session_id, pos)
                    log.info("相談 %s を Claude アプリで続ける: %s", chat_id, m.group(0))
                    return m.group(0)
            await self._kill(chat_id)
            lines = [l for l in screen.splitlines() if l.strip()]
            raise RemoteError(f"{URL_WAIT}秒待っても URL が表示されませんでした。画面: " + " / ".join(lines[-8:])[-500:])
        finally:
            self.starting.discard(chat_id)

    async def end(self, chat_id: str, reason: str) -> bool:
        if chat_id not in self.active or chat_id in self.ending:
            return False
        self.ending.add(chat_id)
        try:
            await self._kill(chat_id)
            await asyncio.sleep(END_WAIT)
            await self._finish(chat_id, reason)
        finally:
            self.ending.discard(chat_id)
        log.info("相談 %s の Claude アプリの続きを終えた（%s）", chat_id, reason)
        return True

    async def _finish(self, chat_id: str, reason: str) -> None:
        """残りの行を読んで、終えた印を足す。続けている印は、終えた印の後に消す（配信が先に閉じないように）。"""
        try:
            await self._read(chat_id)
            synced = True
        except Exception:  # noqa: BLE001  読めなくても、アプリには戻れるようにする
            log.exception("相談 %s の Claude アプリの分を読み切れなかった", chat_id)
            synced = False
        self.append(chat_id, "remote", {"state": "end", "reason": reason, "synced": synced})
        self.db.end_remote_read(chat_id)
        self.active.pop(chat_id, None)

    # ---------- 会話の記録 ----------
    def _transcript(self, session_id: str) -> Path | None:
        return next(self.settings.claude_projects.glob(f"*/{session_id}.jsonl"), None)

    async def _read(self, chat_id: str) -> None:
        """記録の増えた行を、相談の出力に足す。"""
        async with self.reading:
            row = self.db.remote_reads().get(chat_id)
            path = self._transcript(row[0]) if row else None
            if path is None:
                return
            lines, pos = await asyncio.to_thread(read_new, path, row[1])
            if pos == row[1]:
                return
            items = [(*e, line_at(l)) for l in lines if (e := convert(l))]
            self.db.add_remote_events(chat_id, items, pos)
            if items:
                self.db.update_chat(chat_id)    # 一覧で上に出す
                self.wake(chat_id)

    async def read_all(self) -> None:
        for chat_id in list(self.active):
            await self._read(chat_id)

    # ---------- 見張り ----------
    def _last_activity(self, a: dict) -> float:
        last = a["since"]
        p = self._transcript(a["session_id"])
        try:
            return max(last, p.stat().st_mtime) if p else last
        except OSError:
            return last

    async def check(self, now: float | None = None) -> None:
        """終わった窓を片付け、1時間動きのないものを終える。"""
        now = now or time.time()
        for chat_id, a in list(self.active.items()):
            if chat_id in self.ending:
                continue
            if not await self._alive(chat_id):
                await self.end(chat_id, "Claude が終了していました")
            elif now - self._last_activity(a) >= IDLE_LIMIT:
                await self.end(chat_id, "1時間操作がありませんでした")

    async def _loop(self) -> None:
        checked = time.monotonic()
        while True:
            await asyncio.sleep(READ_EVERY)
            try:
                await self.read_all()
                self._read_error = None
            except Exception as e:  # noqa: BLE001
                if (text := f"{type(e).__name__}: {e}") != self._read_error:    # 2秒ごとに同じことを書かない
                    log.warning("Claude アプリの分を読めない（次の回でやり直す）: %s", text)
                    self._read_error = text
            if time.monotonic() - checked < CHECK_EVERY:
                continue
            checked = time.monotonic()
            try:
                await self.check()
            except Exception:  # noqa: BLE001
                log.exception("Claude アプリの続きの見張りに失敗")

    async def startup(self) -> None:
        """前の API の残りを終わらせ、見張りを始める。"""
        try:
            await self._tmux("kill-server")
        except OSError:      # tmux がない（メインPC）
            log.info("tmux がないので Claude アプリで続ける機能は使えない")
        for chat_id in self.db.remote_reads():      # 前の API が後片付けをせずに止まった
            await self._finish(chat_id, "API が止まった")
        self.watch = asyncio.get_running_loop().create_task(self._loop())

    async def shutdown(self) -> None:
        if self.watch:
            self.watch.cancel()
        try:
            await self._tmux("kill-server")
        except OSError:
            pass
        for chat_id in list(self.active):
            await self._finish(chat_id, "API が止まった")
