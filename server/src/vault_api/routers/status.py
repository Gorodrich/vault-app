"""API の状態（requirements 3.2）。Claude Code のログインの期限は、1日1回の仕事を作るときに足す。"""
from __future__ import annotations

from importlib.metadata import version

from fastapi import APIRouter, Depends

from ..context import Ctx, get_ctx

router = APIRouter(tags=["status"])


@router.get("/status")
def status(ctx: Ctx = Depends(get_ctx)):
    today = ctx.settings.current_day()
    return {
        "ok": True,
        "version": version("vault-api"),
        "read_only": ctx.settings.read_only,
        "today": today.isoformat(),   # 今の活動日（寝るまでは前日。routine_bot と同じ決め方）
        "vault_reachable": ctx.vault.note_path(today).parent.parent.is_dir(),
    }
