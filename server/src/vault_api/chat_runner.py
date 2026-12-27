"""相談の claude -p を動かし、出力を SQLite にためる（requirements 2節の相談タブ・3.3）。

- 1回の発言ごとに `claude -p … --output-format stream-json --verbose` を1つ動かし、続きは `--resume <session_id>`。
  routine_bot のチャット（常時稼働機で動いている形）と同じ。`--input-format stream-json` で標準入力に送る1行の形は
  公式のページに見当たらなかったので使わない（requirements 4.17）。
- 発言は `--` の後ろに置く（「- 」で始まる箇条書きをオプションと取り違えないように。2.1.347 で確かめた）。
- 出力は1行ずつ chat_events に入れ、待っている SSE を起こす。アプリが閉じていても最後まで続ける。
- 止めるのは SIGINT（公式: ターンを終える）。10秒で終わらなければ SIGKILL。
- API を止めると動いている claude も止まる（systemd がまとめて止める。requirements 5節）。起動のときに、
  動いていたことになっている会話を interrupted にする。
"""
from __future__ import annotations

import asyncio
import json
import logging
import os
import signal
import uuid
from typing import Callable

from .config import Settings, day_prompt
from .db import Db

log = logging.getLogger("vault_api.chat")

# 常時稼働機の Vault の中で動くので、相談記録は ask スキルの決まりで Claude が作る（アプリ側では作らない）
SYSTEM_PROMPT = (
    "このセッションは本人のスマホの Vault連携アプリの相談タブから使われている（本人のみ）。"
    "返答はアプリの画面に Markdown で表示される。"
    "選択肢で聞く画面（AskUserQuestion）や権限の確認は出せないので、確認が要るときは文章で聞いて止まる。")
STREAM_LIMIT = 64 * 1024 * 1024    # stream-json の1行の上限（routine_bot と同じ）
TOOL_RESULT_MAX = 20_000           # ためるツールの結果の文字数の上限（大きなファイルを読んだ結果で SQLite と画面が重くならないように）
STOP_GRACE = 10                    # SIGINT のあと、終わるのを待つ秒数


def _trim(line: dict) -> dict:
    """ツールの結果の本文が長すぎれば切る（画面では畳んで出すので、全文は要らない）。"""
    msg = line.get("message")
    if line.get("type") != "user" or not isinstance(msg, dict) or not isinstance(msg.get("content"), list):
        return line
    for c in msg["content"]:
        if not isinstance(c, dict) or c.get("type") != "tool_result":
            continue
        body = c.get("content")
        if isinstance(body, str) and len(body) > TOOL_RESULT_MAX:
            c["content"] = body[:TOOL_RESULT_MAX] + f"\n…（ほか {len(body) - TOOL_RESULT_MAX} 文字を省略）"
        elif isinstance(body, list):
            for b in body:
                if isinstance(b, dict) and isinstance(b.get("text"), str) and len(b["text"]) > TOOL_RESULT_MAX:
                    b["text"] = b["text"][:TOOL_RESULT_MAX] + f"\n…（ほか {len(b['text']) - TOOL_RESULT_MAX} 文字を省略）"
    line.pop("tool_use_result", None)   # 同じ中身の写し（大きいことがある）
    return line


class ChatRunner:
    def __init__(self, settings: Settings, db: Db):
        self.settings = settings
        self.db = db
        self.procs: dict[str, asyncio.subprocess.Process] = {}
        self.turns: dict[str, asyncio.Task] = {}
        self.stopping: set[str] = set()
        self.signals: dict[str, asyncio.Event] = {}
        self.closing = False    # API を止める合図が来た（Claude アプリで続けている間の配信を閉じる）
        # 返事が終わったら呼ぶ（会話の id, status, detail）。プッシュ通知を送る（push.py）
        self.on_end: Callable[[str, str, str | None], None] | None = None
        for c in db.chats():
            if c["status"] == "running":
                self._append(c["id"], "end", {"status": "interrupted", "detail": "API が停止したため回答が中断されました"})
                db.update_chat(c["id"], status="interrupted")

    # ---------- 状態 ----------
    def running(self, chat_id: str) -> bool:
        return chat_id in self.turns

    def running_count(self) -> int:
        return len(self.turns)

    def signal(self, chat_id: str) -> asyncio.Event:
        """次に出力がたまったら set される Event。取ってから読むと、読んだ後に足された分を取りこぼさない。"""
        return self.signals.setdefault(chat_id, asyncio.Event())

    def _append(self, chat_id: str, kind: str, data: dict) -> int:
        seq = self.db.add_chat_event(chat_id, kind, data)
        self.wake(chat_id)
        return seq

    def wake(self, chat_id: str) -> None:
        """待っている配信を起こす（出力を足した後に呼ぶ）。"""
        ev = self.signals.pop(chat_id, None)
        if ev:
            ev.set()

    def close_streams(self) -> None:
        self.closing = True
        for chat_id in list(self.signals):
            self.wake(chat_id)

    # ---------- 会話 ----------
    def create(self, title: str, task_id: str | None, project: str | None) -> str:
        chat_id = str(uuid.uuid4())
        self.db.add_chat(chat_id, title, task_id, project)
        return chat_id

    def start_turn(self, chat_id: str, text: str, prompt: str | None = None) -> None:
        """発言 text を記録し、claude に prompt（なければ text）を渡して返事を作り始める。動いていれば呼ばない。"""
        assert chat_id not in self.turns
        self._append(chat_id, "user", {"text": text})
        self.db.update_chat(chat_id, status="running")
        session_id = (self.db.chat(chat_id) or {}).get("session_id")
        self.turns[chat_id] = asyncio.get_running_loop().create_task(self._turn(chat_id, prompt or text, session_id))

    async def stop(self, chat_id: str) -> bool:
        proc = self.procs.get(chat_id)
        if proc is None:
            return False
        self.stopping.add(chat_id)
        try:
            proc.send_signal(signal.SIGINT)
        except ValueError:          # Windows（メインPCでの試験）は SIGINT を送れない
            proc.terminate()
        except ProcessLookupError:
            return True
        try:
            await asyncio.wait_for(asyncio.shield(self.turns[chat_id]), STOP_GRACE)
        except (asyncio.TimeoutError, KeyError):
            if proc.returncode is None:
                log.warning("相談 %s の claude が SIGINT から%d秒で止まらないので SIGKILL を送る", chat_id, STOP_GRACE)
                proc.kill()
        return True

    async def shutdown(self) -> None:
        for proc in list(self.procs.values()):
            if proc.returncode is None:
                proc.kill()
        for t in list(self.turns.values()):
            t.cancel()

    # ---------- claude -p ----------
    def _cmd(self, prompt: str, session_id: str | None) -> list[str]:
        cmd = [*self.settings.claude_cmd, "-p", "--permission-mode", "auto", "--model", self.settings.chat_model,
               "--append-system-prompt", SYSTEM_PROMPT + day_prompt(self.settings), "--output-format", "stream-json", "--verbose",
               # 添付（POST /uploads）は Vault の外に置くので、読めるように渡す
               "--add-dir", str(self.settings.uploads_dir)]
        if session_id:
            cmd += ["--resume", session_id]
        return cmd + ["--", prompt]

    async def _turn(self, chat_id: str, prompt: str, session_id: str | None) -> None:
        status, detail = "error", None
        try:
            status, detail = await asyncio.wait_for(self._run(chat_id, prompt, session_id), self.settings.chat_timeout)
        except asyncio.TimeoutError:
            proc = self.procs.get(chat_id)
            if proc and proc.returncode is None:
                log.warning("相談 %s の claude が %d秒で終わらないので SIGKILL を送る", chat_id, self.settings.chat_timeout)
                proc.kill()
            detail = f"{self.settings.chat_timeout // 60}分以内に完了しなかったため停止しました"
        except asyncio.CancelledError:
            status, detail = "interrupted", "API が停止しました"
            raise
        except Exception as e:  # noqa: BLE001
            log.exception("相談の claude -p に失敗")
            detail = f"{type(e).__name__}: {e}"
        finally:
            if chat_id in self.stopping:
                status, detail = "stopped", None
            self.procs.pop(chat_id, None)
            self.stopping.discard(chat_id)
            self.db.update_chat(chat_id, status=status)
            self._append(chat_id, "end", {"status": status, "detail": detail})
            self.turns.pop(chat_id, None)
            if self.on_end:
                self.on_end(chat_id, status, detail)

    async def _run(self, chat_id: str, prompt: str, session_id: str | None) -> tuple[str, str | None]:
        env = {**os.environ, "CLAUDE_CODE_SUBAGENT_MODEL": "sonnet"}   # routine_bot のチャットと同じ
        proc = await asyncio.create_subprocess_exec(
            *self._cmd(prompt, session_id), cwd=self.settings.vault_dir, env=env, stdin=asyncio.subprocess.DEVNULL,
            stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE, limit=STREAM_LIMIT)
        self.procs[chat_id] = proc
        err_task = asyncio.create_task(proc.stderr.read())   # 読まずにおくとパイプが詰まって claude が止まる
        result = None
        async for raw in proc.stdout:
            if not raw.strip():
                continue
            try:
                line = json.loads(raw)
            except json.JSONDecodeError:
                continue
            if not isinstance(line, dict):
                continue
            sid = line.get("session_id")
            if sid and sid != session_id:
                session_id = sid
                self.db.update_chat(chat_id, session_id=sid)
            if line.get("type") == "result":
                result = line
            self._append(chat_id, "claude", _trim(line))
        await proc.wait()
        err = (await err_task).decode(errors="replace").strip()
        if result is None:
            return "error", f"Claude が回答を完了せず終了しました（exit {proc.returncode}）{(': ' + err[-500:]) if err else ''}"
        if result.get("is_error"):
            return "error", str(result.get("result") or result.get("subtype"))[:500]
        return "done", None
