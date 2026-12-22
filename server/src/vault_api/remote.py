"""相談を Claude アプリで続ける（requirements 1節「課題: 相談タブの見た目とリモートコントロール」）。

- 普段の相談は chat_runner の `claude -p --resume`。ボタンで、同じ会話を tmux の窓の中の対話の claude
  （`--resume <session_id> --remote-control`）で起動し、画面に出る claude.ai/code の URL をアプリに返す。
  本人は Claude アプリでその会話を続ける。会話の id は変わらないので、終えた後の `-p --resume` も続きを覚えている
  （2026-12-22 常駐機で確かめた）。
- 続けている間は、アプリからの送信を断る（同じ会話を2つの claude が書かないように）。
- 終えるのは、アプリの「アプリに戻す」か、最後の動きから1時間（ログインのトークンがほぼ1時間で切れるため）。
  最後の動きは会話の記録のファイル（~/.claude/projects/*/<session_id>.jsonl）の更新の時刻で見る。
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

log = logging.getLogger("vault_api.remote")

SOCKET = "vault-app"
URL_RE = re.compile(r"https://claude\.ai/code/session_[A-Za-z0-9]+")
URL_WAIT = 40          # URL が出るのを待つ秒数（常駐機では約8秒で出た）
IDLE_LIMIT = 60 * 60   # 最後の動きからこれだけたったら終える
CHECK_EVERY = 60

REMOTE_PROMPT = (
    "このセッションは、本人のスマホの Vault連携アプリの相談を、リモートコントロールで Claude アプリから続けているもの（本人のみ）。"
    "最後の動きから1時間たつか、本人がアプリに戻すと、このプロセスは終わる（会話は同じ id で続く）。")


class RemoteError(Exception):
    pass


class RemoteSessions:
    def __init__(self, settings: Settings, db: Db, append: Callable[[str, str, dict], int]):
        self.settings = settings
        self.db = db
        self.append = append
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

    def _command(self, session_id: str, title: str) -> str:
        env = ["env", f"PATH={os.environ.get('PATH', '')}", "CLAUDE_CODE_SUBAGENT_MODEL=sonnet"]
        claude = [*self.settings.claude_cmd, "--resume", session_id, "--remote-control", "--name", f"vault-app: {title}",
                  "--permission-mode", "auto", "--model", self.settings.chat_model,
                  "--append-system-prompt", REMOTE_PROMPT + day_prompt(self.settings)]
        return shlex.join(env + claude)

    # ---------- 状態 ----------
    def url(self, chat_id: str) -> str | None:
        a = self.active.get(chat_id)
        return a["url"] if a else None

    def busy(self, chat_id: str) -> bool:
        return chat_id in self.active or chat_id in self.starting

    # ---------- 始める・終える ----------
    async def start(self, chat_id: str, session_id: str, title: str) -> str:
        if chat_id in self.active:
            return self.active[chat_id]["url"]
        if chat_id in self.starting:
            raise RemoteError("いま起動している")
        self.starting.add(chat_id)
        try:
            await self._kill(chat_id)   # 前の残り（ないはず）
            code, out = await self._tmux("new-session", "-d", "-s", self._name(chat_id), "-x", "250", "-y", "50",
                                         "-c", str(self.settings.vault_dir), self._command(session_id, title))
            if code != 0:
                raise RemoteError(f"tmux を起動できない: {out.strip()[-300:]}")
            screen = ""
            end = time.monotonic() + URL_WAIT
            while time.monotonic() < end:
                await asyncio.sleep(0.5)
                if not await self._alive(chat_id):
                    raise RemoteError(f"claude がすぐ終わった: {screen.strip()[-500:]}")
                _, screen = await self._tmux("capture-pane", "-p", "-J", "-t", self._name(chat_id), "-S", "-200")
                m = URL_RE.search(screen)
                if m:
                    self.active[chat_id] = {"url": m.group(0), "since": time.time(), "session_id": session_id}
                    self.append(chat_id, "remote", {"state": "start", "url": m.group(0)})
                    log.info("相談 %s を Claude アプリで続ける: %s", chat_id, m.group(0))
                    return m.group(0)
            await self._kill(chat_id)
            lines = [l for l in screen.splitlines() if l.strip()]
            raise RemoteError(f"{URL_WAIT}秒待っても URL が出ない。画面: " + " / ".join(lines[-8:])[-500:])
        finally:
            self.starting.discard(chat_id)

    async def end(self, chat_id: str, reason: str) -> bool:
        if chat_id not in self.active:
            return False
        self.active.pop(chat_id, None)
        await self._kill(chat_id)
        self.append(chat_id, "remote", {"state": "end", "reason": reason})
        log.info("相談 %s の Claude アプリの続きを終えた（%s）", chat_id, reason)
        return True

    # ---------- 見張り ----------
    def _last_activity(self, a: dict) -> float:
        last = a["since"]
        for p in (Path.home() / ".claude" / "projects").glob(f"*/{a['session_id']}.jsonl"):
            try:
                last = max(last, p.stat().st_mtime)
            except OSError:
                pass
        return last

    async def check(self, now: float | None = None) -> None:
        """終わった窓を片付け、1時間動きのないものを終える。"""
        now = now or time.time()
        for chat_id, a in list(self.active.items()):
            if not await self._alive(chat_id):
                self.active.pop(chat_id, None)
                self.append(chat_id, "remote", {"state": "end", "reason": "Claude が終わっていた"})
            elif now - self._last_activity(a) >= IDLE_LIMIT:
                await self.end(chat_id, "1時間動きがなかった")

    async def _loop(self) -> None:
        while True:
            await asyncio.sleep(CHECK_EVERY)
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
        self.watch = asyncio.get_running_loop().create_task(self._loop())

    async def shutdown(self) -> None:
        if self.watch:
            self.watch.cancel()
        for chat_id in list(self.active):
            self.active.pop(chat_id, None)
            self.append(chat_id, "remote", {"state": "end", "reason": "API が止まった"})
        try:
            await self._tmux("kill-server")
        except OSError:
            pass
