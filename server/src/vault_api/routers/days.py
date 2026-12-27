"""今日・朝の振り分け・夜の締め・一言（requirements 3.2）。"""
from __future__ import annotations

import datetime as dt
from typing import Literal

from fastapi import APIRouter, Depends, HTTPException, Request
from pydantic import BaseModel, Field, field_validator

from .. import triage
from ..config import JST
from ..context import Ctx, get_ctx, write_op
from ..vault import TASK_ID_RE

router = APIRouter(prefix="/days/{day}", tags=["days"])


@router.get("/summary")
def summary(day: dt.date, ctx: Ctx = Depends(get_ctx)):
    """今日の要約。AI は呼ばない。"""
    ledger, _ = ctx.vault.tasks()
    open_tasks = [t for t in ledger if t.status == "open"]
    near = day + dt.timedelta(days=triage.NEAR_DAYS)
    active = [t for t in open_tasks if not t.wait]
    overdue = [t for t in active if t.dates.get("due") and t.dates["due"] < day]
    due_soon = [t for t in active if t.dates.get("due") and day <= t.dates["due"] <= near]
    waiting = [t for t in open_tasks if t.wait]
    plan, hold = ctx.vault.plan_hold(day)
    view = ctx.task_view()
    by_id = {t.id: t for t in open_tasks if t.id}
    return {
        "date": day.isoformat(),
        "overdue": len(overdue),
        "due_soon": len(due_soon),
        "waiting": len(waiting),
        "yesterday_notes": len(ctx.vault.manual_items(day - dt.timedelta(days=1))),
        "auto": ctx.vault.auto_section(day),          # /today が書いた日次ノートの「## 自動」欄
        "plan": plan,
        "hold": hold,
        "plan_tasks": [view(by_id[i]) for i in plan if i in by_id],   # 「今日やる」の帯（未完了だけ）
        "morning_done": ctx.db.triage_done(day.isoformat(), "morning"),
        "night_done": ctx.db.triage_done(day.isoformat(), "night"),
        "can_wake": day == ctx.settings.current_day() and ctx.settings.can_wake(),   # 起床のボタンを出すか（4.53）
        "wake_unread": ctx.settings.wake_unread(),    # 起床が routine_bot に届いていないか
    }


@router.get("/cards")
def cards(day: dt.date, kind: Literal["morning", "night"] = "morning", ctx: Ctx = Depends(get_ctx)):
    ledger, _ = ctx.vault.tasks()
    open_tasks = [t for t in ledger if t.status == "open"]
    view = ctx.task_view()
    if kind == "night":
        return {"date": day.isoformat(), "kind": kind,
                "cards": [{"reason": "plan", "task": view(t)} for t in triage.night_cards(ctx.vault, day, open_tasks)],
                "waiting": []}
    cs, waiting = triage.morning_cards(ctx.vault, day, open_tasks)
    return {
        "date": day.isoformat(),
        "kind": kind,
        "cards": [{"reason": r, "task": view(t)} for t, r in cs],
        "waiting": [dict(view(t), wait_days=(day - dt.date.fromisoformat(t.wait[0])).days) for t in waiting],
    }


def _check_ids(v: list[str]) -> list[str]:
    for i in v:
        if not TASK_ID_RE.match(i):
            raise ValueError(f"🆔 の形式が正しくありません: {i!r}")
    return list(dict.fromkeys(v))   # 重なりを除き、順は保つ


class PlanBody(BaseModel):
    plan: list[str] = Field(default_factory=list)
    hold: list[str] = Field(default_factory=list)

    @field_validator("plan", "hold")
    @classmethod
    def check_ids(cls, v: list[str]) -> list[str]:
        return _check_ids(v)


@router.put("/plan")
def put_plan(day: dt.date, body: PlanBody, request: Request, ctx: Ctx = Depends(get_ctx)):
    """日次ノートの frontmatter の plan・hold を、送られた一覧で置き換える。"""
    if set(body.plan) & set(body.hold):
        raise HTTPException(422, "同じ 🆔 が plan と hold の両方に含まれています")

    def run():
        ctx.vault.write_plan_hold(day, body.plan, body.hold)
        return 200, {"date": day.isoformat(), "plan": body.plan, "hold": body.hold}
    return write_op(ctx, request, run)


@router.put("/triage/{kind}")
def put_triage_done(day: dt.date, kind: Literal["morning", "night"], request: Request, ctx: Ctx = Depends(get_ctx)):
    """朝の振り分け・夜の締めを終えた印（API の SQLite に持つ。md には書かない）。"""
    def run():
        ctx.db.set_triage_done(day.isoformat(), kind)
        return 200, {"date": day.isoformat(), "kind": kind, "done": True}
    return write_op(ctx, request, run)


class NoteBody(BaseModel):
    text: str = Field(min_length=1, max_length=4000)
    at: dt.datetime | None = None   # 書いた時刻（オフラインで書いたとき）。なければ受けた時刻


@router.post("/notes")
def post_note(day: dt.date, body: NoteBody, request: Request, ctx: Ctx = Depends(get_ctx)):
    """一言を「## 手動」欄に `HH:MM 本文` で足す。2行目以降は字下げ（＝続き。Discord の日記チャンネルと同じ）。"""
    lines = [l.rstrip() for l in body.text.splitlines() if l.strip()]
    if not lines:
        raise HTTPException(422, "本文が空です")
    at = (body.at or dt.datetime.now(JST)).astimezone(JST)
    entry = [f"{at:%H:%M} {lines[0]}"] + [f"  {l}" for l in lines[1:]]

    def run():
        ctx.vault.append_manual(day, entry)
        return 201, {"date": day.isoformat(), "lines": entry}
    return write_op(ctx, request, run)
