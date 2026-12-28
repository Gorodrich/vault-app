"""Google カレンダーの予定と作業ブロック（requirements 4.48）。どの端末もここを通す。

つながらない理由は `state`（not_connected・needs_auth・no_calendar・ambiguous・error）で返す。書き込みでは、
本人が直すもの（つないでいない・認可・専用カレンダー）は 424、待てば直るかもしれないものは 503。
"""
from __future__ import annotations

import datetime as dt
from typing import Annotated, Callable

from fastapi import APIRouter, Depends, Header, HTTPException, Request
from pydantic import BaseModel, Field, model_validator

from ..calendar_service import OWN_NAME, OwnAmbiguous, OwnMissing, window
from ..config import JST
from ..context import Ctx, get_ctx, write_op
from ..google_calendar import GoogleError, NeedsAuth, NotConnected

router = APIRouter(tags=["calendar"])

ERRORS = (GoogleError, OwnMissing, OwnAmbiguous)
MAX_BLOCK = dt.timedelta(hours=24)


def _state(e: Exception) -> str:
    for kind, name in ((NotConnected, "not_connected"), (NeedsAuth, "needs_auth"),
                       (OwnMissing, "no_calendar"), (OwnAmbiguous, "ambiguous")):
        if isinstance(e, kind):
            return name
    return "error"


def _read(fn: Callable[[], list[dict]]) -> dict:
    """予定とブロックは別々に読めるようにする（片方がだめでも、もう片方は出す）。"""
    try:
        return {"state": "ok", "message": None, "items": fn()}
    except ERRORS as e:
        return {"state": _state(e), "message": str(e), "items": []}


def _write(ctx: Ctx, request: Request, fn: Callable[[], tuple[int, object]]):
    def run():
        try:
            return fn()
        except ERRORS as e:
            state = _state(e)
            if isinstance(e, GoogleError) and e.status in (404, 409, 410):
                raise HTTPException(e.status, str(e)) from None
            # 失敗は Idempotency-Key に覚えさせない（送り直せるように、例外で抜ける）
            raise HTTPException(503 if state == "error" else 424, str(e)) from None
    with ctx.calendar.lock:   # Google を待つ間、Vault のロックは持たない
        return write_op(ctx, request, run, vault_lock=False)


@router.get("/calendar")
def get_calendar(ctx: Ctx = Depends(get_ctx)):
    """設定の画面: つながっているか、出すカレンダーの一覧と選択、専用カレンダー。"""
    cal = ctx.calendar
    try:
        rows = cal.calendars(refresh=True)
    except GoogleError as e:
        return {"state": _state(e), "message": str(e), "calendars": [], "own": None}
    try:
        own_id = cal.own_id()
        # 覚えた ID が一覧になければ、Google カレンダーで消されている
        exists = any(c["id"] == own_id for c in rows)
        own = {"state": "ok" if exists else "no_calendar", "message": None}
    except (OwnMissing, OwnAmbiguous) as e:
        own_id, own = None, {"state": _state(e), "message": str(e)}
    chosen = cal.selected_ids()
    return {"state": "ok", "message": None, "own": own | {"name": OWN_NAME},
            "calendars": [{"id": c["id"], "name": c["name"], "color": c["color"], "primary": c["primary"],
                           "selected": c["id"] in chosen} for c in rows if c["id"] != own_id]}


class SelectionBody(BaseModel):
    ids: list[str] = Field(max_length=250)


@router.put("/calendar/selection")
def put_selection(body: SelectionBody, request: Request, ctx: Ctx = Depends(get_ctx)):
    """予定を出すカレンダーを選ぶ（全部の端末で共通）。"""
    ids = list(dict.fromkeys(body.ids))

    def run():
        ctx.calendar.select(ids)
        return 200, {"ids": ids}
    return _write(ctx, request, run)


@router.post("/calendar/own")
def post_own(request: Request, ctx: Ctx = Depends(get_ctx)):
    """専用カレンダーを用意する。既にあればそれを使い、なければ作る。"""
    def run():
        _, created = ctx.calendar.ensure_own()
        return 201 if created else 200, {"name": OWN_NAME, "created": created}
    return _write(ctx, request, run)


@router.get("/days/{day}/calendar")
def get_day(day: dt.date, ctx: Ctx = Depends(get_ctx), x_vault_device: Annotated[str | None, Header()] = None):
    """活動日の予定（選んだカレンダー）と、作業ブロック（専用カレンダー）。
    X-Vault-Device（FID）は、読んだブロックで開始の通知を予約し直す端末が付ける（4.56）。"""
    out = {"date": day.isoformat(), "events": _read(lambda: ctx.calendar.events(day)),
            "blocks": _read(lambda: ctx.calendar.blocks(day))}
    if x_vault_device and out["blocks"]["state"] == "ok" and day == ctx.settings.current_day():
        ctx.block_push.seen(x_vault_device, out["blocks"]["items"])
    return out


class SpanBody(BaseModel):
    start: dt.datetime   # 時差がなければ日本時間とみなす
    end: dt.datetime

    @model_validator(mode="after")
    def check(self):
        self.start, self.end = (t.replace(tzinfo=JST) if t.tzinfo is None else t.astimezone(JST)
                                for t in (self.start, self.end))
        if not dt.timedelta(0) < self.end - self.start <= MAX_BLOCK:
            raise ValueError("終了は開始より後、24時間以内にしてください")
        return self


class BlockBody(SpanBody):
    task_id: str


@router.post("/days/{day}/blocks")
def post_block(day: dt.date, body: BlockBody, request: Request, ctx: Ctx = Depends(get_ctx)):
    """タスクを時間に置く。題は台帳のタスク名。"""
    lo, hi = window(day, ctx.settings.day_start_hour)
    if not lo <= body.start < hi:
        raise HTTPException(422, "開始時刻がその活動日（朝4時〜翌朝4時）の範囲外です")

    def run():
        task, _ = ctx.vault.find_task(body.task_id)
        if task is None:
            return 404, {"detail": f"🆔 {body.task_id} が見つかりません"}
        return 201, {"block": ctx.calendar.place(task, body.start, body.end, request.headers.get("Idempotency-Key"))}
    return _write(ctx, request, run)


@router.patch("/blocks/{event_id}")
def patch_block(event_id: str, body: SpanBody, request: Request, ctx: Ctx = Depends(get_ctx)):
    """ブロックを動かす・長さを変える。"""
    return _write(ctx, request, lambda: (200, {"block": ctx.calendar.move(event_id, body.start, body.end)}))


@router.delete("/blocks/{event_id}")
def delete_block(event_id: str, request: Request, ctx: Ctx = Depends(get_ctx)):
    """ブロックを外す（もうなければ、外れたものとして 200）。"""
    def run():
        ctx.calendar.remove(event_id)
        return 200, {"event_id": event_id, "removed": True}
    return _write(ctx, request, run)
