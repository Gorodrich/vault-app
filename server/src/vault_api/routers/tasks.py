"""タスク（requirements 3.2）。台帳の書き換えは task_cards.py の関数だけで行う。"""
from __future__ import annotations

import datetime as dt
import logging
from typing import Literal

from fastapi import APIRouter, Depends, HTTPException, Request
from pydantic import BaseModel, Field

from ..config import JST
from ..context import Ctx, get_ctx, write_op

router = APIRouter(prefix="/tasks", tags=["tasks"])
log = logging.getLogger(__name__)


@router.get("")
def list_tasks(status: Literal["open", "all"] = "open", ctx: Ctx = Depends(get_ctx)):
    """台帳のタスク（status=all でもアーカイブは含めない）。group・プロジェクトつき。"""
    ledger, _ = ctx.vault.tasks()
    view = ctx.task_view()
    return {"tasks": [view(t) for t in ledger if t.id and (status == "all" or t.status == "open")]}


@router.get("/{task_id}")
def get_task(task_id: str, ctx: Ctx = Depends(get_ctx)):
    t, archived = ctx.vault.find_task(task_id)
    if t is None:
        raise HTTPException(404, f"🆔 {task_id} が見つかりません")
    return dict(ctx.task_view()(t, archived), events=ctx.db.task_events(task_id))


def _now() -> dt.datetime:
    return dt.datetime.now(JST)


class ActionBody(BaseModel):
    reason: str | None = Field(default=None, max_length=300)
    at: dt.datetime | None = None   # 操作した時刻（オフラインで操作したとき）。なければ受けた時刻


def _conflict(ctx: Ctx, task_id: str, what: str):
    """書き換える行が見つからないとき: タスクがあれば 409 と今のタスク、なければ 404（requirements 3.1 の食い違い）。"""
    t, archived = ctx.vault.find_task(task_id)
    if t is None:
        return 404, {"detail": f"🆔 {task_id} が見つかりません"}
    return 409, {"detail": what, "task": ctx.task_view()(t, archived)}


def _refused(e: Exception):
    return 422, {"detail": f"処理できませんでした: {e}"}


def _organize(ctx: Ctx, action: str, task_id: str, reason: str | None, at: dt.datetime, due: str | None = None) -> None:
    """理由を routine_bot の「理由の整理」に回す（構築方針 決定事項43。空の理由は回さない）。
    台帳はもう書き換えてあるので、列に足せなくても操作は失敗にしない（理由は台帳の注記に残っている）。"""
    try:
        ctx.bot.organize(action, task_id, reason, at.astimezone(JST).isoformat(timespec="seconds"), due)
    except Exception:
        log.warning("理由を routine_bot の列に足せなかった（🆔 %s %s）", task_id, action, exc_info=True)


def _after(ctx: Ctx, task_id: str):
    t, archived = ctx.vault.find_task(task_id)
    return ctx.task_view()(t, archived) if t else None


def _close(kind: Literal["done", "cancelled"]):
    def handler(task_id: str, body: ActionBody, request: Request, ctx: Ctx = Depends(get_ctx)):
        at = (body.at or _now()).astimezone(JST)
        day = ctx.settings.current_day(at)

        def run():
            # 完了候補の付いたタスクを済みにするのは、Discord の「承認」と同じ（注記は （本人・承認 …））
            t, _ = ctx.vault.find_task(task_id)
            label = "承認" if kind == "done" and t is not None and t.candidate else None
            try:
                line = ctx.vault.tc.close_task(task_id, kind, day, reason=body.reason, label=label)
            except ctx.vault.tc.Refused as e:
                return _refused(e)
            if line is None:
                return _conflict(ctx, task_id, "未完了ではありません（他で完了・取りやめになった可能性があります）")
            ctx.db.add_task_event(task_id, kind, at.isoformat(timespec="seconds"))
            _organize(ctx, ("approve" if label else "done") if kind == "done" else "drop", task_id, body.reason, at)
            return 200, {"task": _after(ctx, task_id)}
        return write_op(ctx, request, run)
    return handler


router.post("/{task_id}/done")(_close("done"))
router.post("/{task_id}/cancel")(_close("cancelled"))


@router.post("/{task_id}/reopen")
def reopen(task_id: str, body: ActionBody, request: Request, ctx: Ctx = Depends(get_ctx)):
    at = (body.at or _now()).astimezone(JST)
    day = ctx.settings.current_day(at)

    def run():
        line = ctx.vault.tc.reopen_task(task_id, day, reason=body.reason)
        if line is None:
            return _conflict(ctx, task_id, "完了・取りやめ状態ではありません")
        ctx.db.add_task_event(task_id, "reopen", at.isoformat(timespec="seconds"))
        _organize(ctx, "reopen", task_id, body.reason, at)
        return 200, {"task": _after(ctx, task_id)}
    return write_op(ctx, request, run)


class DueBody(ActionBody):
    due: dt.date | None


@router.put("/{task_id}/due")
def put_due(task_id: str, body: DueBody, request: Request, ctx: Ctx = Depends(get_ctx)):
    """期限の変更。null は期限を外して寝かせる（task_cards.unset_due。「## 未完了」の末尾へ移り、注記が残る）。"""
    at = (body.at or _now()).astimezone(JST)
    day = ctx.settings.current_day(at)

    def run():
        if body.due is None:
            line = ctx.vault.tc.unset_due(task_id, day, reason=body.reason)
            if line is None:
                return _conflict(ctx, task_id, "未完了ではないか、期限が設定されていません")
            _organize(ctx, "unset", task_id, body.reason, at)
            return 200, {"task": _after(ctx, task_id)}
        line = ctx.vault.tc.postpone_task(task_id, body.due.isoformat(), day, reason=body.reason)
        if line is None:
            return _conflict(ctx, task_id, "未完了ではありません")
        _organize(ctx, "later", task_id, body.reason, at, body.due.isoformat())
        return 200, {"task": _after(ctx, task_id)}
    return write_op(ctx, request, run)


class EstimateBody(BaseModel):
    minutes: int | None = Field(ge=5, le=24 * 60, multiple_of=5)   # null は印を外す


@router.put("/{task_id}/estimate")
def put_estimate(task_id: str, body: EstimateBody, request: Request, ctx: Ctx = Depends(get_ctx)):
    """本人が決めた所要時間（台帳の 〔所要 45分〕。Claude は上書きしない。4.54）。"""
    def run():
        if ctx.vault.tc.set_estimate(task_id, body.minutes, by="user") is None:
            return _conflict(ctx, task_id, "未完了ではありません")
        return 200, {"task": _after(ctx, task_id)}
    return write_op(ctx, request, run)


class WaitBody(BaseModel):
    what: str = Field(min_length=1, max_length=300)
    at: dt.datetime | None = None


@router.put("/{task_id}/wait")
def put_wait(task_id: str, body: WaitBody, request: Request, ctx: Ctx = Depends(get_ctx)):
    day = ctx.settings.current_day((body.at or _now()).astimezone(JST))

    def run():
        try:
            line = ctx.vault.tc.mark_wait(task_id, day, body.what)
        except ctx.vault.tc.Refused as e:
            return _refused(e)
        if line is None:
            return _conflict(ctx, task_id, "未完了ではありません")
        return 200, {"task": _after(ctx, task_id)}
    return write_op(ctx, request, run)


@router.delete("/{task_id}/wait")
def delete_wait(task_id: str, request: Request, reason: str | None = None, ctx: Ctx = Depends(get_ctx)):
    day = ctx.settings.current_day()

    def run():
        line = ctx.vault.tc.unmark_wait(task_id, day, reason=reason)
        if line is None:
            return _conflict(ctx, task_id, "待ち状態ではありません")
        return 200, {"task": _after(ctx, task_id)}
    return write_op(ctx, request, run)


@router.delete("/{task_id}/unwait-candidate")
def delete_unwait_candidate(task_id: str, request: Request, reason: str | None = None, ctx: Ctx = Depends(get_ctx)):
    """待ちを外す候補を退ける（待ちは続く）。同じ根拠は mail が再提案しない。外すときは DELETE /wait（候補も消える）。"""
    day = ctx.settings.current_day()

    def run():
        line = ctx.vault.tc.reject_unwait_candidate(task_id, day, reason=reason)
        if line is None:
            return _conflict(ctx, task_id, "待ち解除候補がありません")
        return 200, {"task": _after(ctx, task_id)}
    return write_op(ctx, request, run)


@router.delete("/{task_id}/candidate")
def delete_candidate(task_id: str, request: Request, reason: str | None = None, ctx: Ctx = Depends(get_ctx)):
    day = ctx.settings.current_day()

    def run():
        line = ctx.vault.tc.reject_candidate(task_id, day, reason=reason)
        if line is None:
            return _conflict(ctx, task_id, "完了候補がありません")
        _organize(ctx, "reject", task_id, reason, _now())
        return 200, {"task": _after(ctx, task_id)}
    return write_op(ctx, request, run)
