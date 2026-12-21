"""API の状態（requirements 3.2）。"""
from __future__ import annotations

import re
import subprocess
import threading
import time
from importlib.metadata import version

from fastapi import APIRouter, Depends

from ..context import Ctx, get_ctx

router = APIRouter(tags=["status"])

SIGN_IN_TTL = 6 * 3600   # claude auth status を読み直す間隔（秒）。期限の通知（1日1回のタイマー）は通知を作る版で
SIGN_IN_RETRY = 10 * 60  # 読めなかったときに読み直すまでの秒数
_sign_in: dict = {"at": 0.0, "value": None}
_sign_in_lock = threading.Lock()


def parse_sign_in(text: str) -> dict | None:
    """`Sign-in ends: between 2026-12-21 and 2026-12-24 (2026-12-24T05:03:17.632Z)` の形（2.1.347 で確かめた）。
    text は「:」の後ろそのまま、until は括弧の中の時刻（なければ null）。"""
    m = re.search(r"^Sign-in ends:\s*(.+)$", text, re.M)
    if not m:
        return None
    until = re.search(r"\((\d{4}-\d{2}-\d{2}T[^)]+)\)", m.group(1))
    return {"text": m.group(1).strip(), "until": until.group(1) if until else None}


def claude_sign_in(ctx: Ctx) -> dict | None:
    """常時稼働機の Claude Code のログインの終わり（設定の「期限」に出す。2節）。読めなければ null。"""
    with _sign_in_lock:
        ttl = SIGN_IN_TTL if _sign_in["value"] else SIGN_IN_RETRY
        if _sign_in["at"] and time.monotonic() - _sign_in["at"] < ttl:
            return _sign_in["value"]
        try:
            out = subprocess.run([*ctx.settings.claude_cmd, "auth", "status", "--text"], capture_output=True,
                                 text=True, encoding="utf-8", errors="replace", timeout=30).stdout
            value = parse_sign_in(out)
        except (OSError, subprocess.SubprocessError):
            value = None
        _sign_in.update(at=time.monotonic(), value=value)
        return value


@router.get("/status")
def status(ctx: Ctx = Depends(get_ctx)):
    today = ctx.settings.current_day()
    return {
        "ok": True,
        "version": version("vault-api"),
        "read_only": ctx.settings.read_only,
        "today": today.isoformat(),   # 今の活動日（寝るまでは前日。routine_bot と同じ決め方）
        "vault_reachable": ctx.vault.note_path(today).parent.parent.is_dir(),
        "chats_running": ctx.chats.running_count(),   # API を再起動すると止まる相談の数（requirements 5節）
        "chats_remote": len(ctx.remote.active) if ctx.remote else 0,   # Claude アプリで続けている相談の数（再起動で終わる）
        "claude_sign_in": claude_sign_in(ctx),
    }
