"""リクエストから使う部品（設定・Vault・SQLite）と、書き込みの共通の手順。"""
from __future__ import annotations

import contextlib
from dataclasses import dataclass
from typing import Callable

from fastapi import HTTPException, Request
from fastapi.responses import JSONResponse

from . import triage
from .autoplace import AutoPlacer
from .block_push import BlockPush
from .bot_queue import BotQueue
from .calendar_service import CalendarService
from .chat_runner import ChatRunner
from .config import Settings
from .db import Db
from .places import Places
from .push import Push
from .remote import RemoteSessions
from .vault import Vault


@dataclass
class Ctx:
    settings: Settings
    vault: Vault
    db: Db
    chats: ChatRunner | None = None
    bot: BotQueue = BotQueue(None)
    remote: RemoteSessions | None = None
    calendar: CalendarService | None = None
    push: Push | None = None
    block_push: BlockPush | None = None
    auto: AutoPlacer | None = None
    places: Places = Places(None)

    def task_view(self):
        """タスクを画面の形にする関数。group の材料（プロジェクトの group・タグ辞書）を1回だけ読む。"""
        groups = self.vault.project_groups()
        rules = self.vault.group_rules()

        def view(t, archived=False):
            return triage.task_json(self.vault, t, archived, self.vault.group_of(t, groups, rules))
        return view


def get_ctx(request: Request) -> Ctx:
    return request.app.state.ctx


def write_op(ctx: Ctx, request: Request, fn: Callable[[], tuple[int, object]], vault_lock: bool = True) -> JSONResponse:
    """書き込みの共通の手順。

    - Idempotency-Key が前と同じなら、前と同じ結果を返す（オフラインでためた操作の送り直し。requirements 3.1）
    - 書き込みを止めている間は 503（アプリは送信待ちに残し、後で送り直す）
    - Vault の読み書きは1本ずつ。ほかのプロセスが台帳・日次ノートのロックを持ち続けて取れなければ 503
      （アプリは送信待ちに残して送り直す。task_cards.file_lock の TimeoutError）
    - vault_lock=False は Vault を自分では書かない操作（相談を始める。書くのは claude）。ロックを持たない
    """
    key = request.headers.get("Idempotency-Key")
    scope = f"{request.method} {request.url.path}"
    with ctx.vault.lock if vault_lock else contextlib.nullcontext():
        if key:
            hit = ctx.db.idem_get(key)
            if hit:
                if hit[0] != scope:
                    raise HTTPException(422, "同じ Idempotency-Key が別の操作に使われています")
                return JSONResponse(hit[2], status_code=hit[1])
        if ctx.settings.read_only:
            raise HTTPException(503, "現在読み取り専用です（VAULT_API_READ_ONLY）")
        try:
            status, body = fn()
        except TimeoutError:
            raise HTTPException(503, "他の書き込み処理中です。しばらくしてから再送信してください") from None
        if key:
            ctx.db.idem_put(key, scope, status, body)
        return JSONResponse(body, status_code=status)
