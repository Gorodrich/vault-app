"""相談（requirements 2節の相談タブ・3.2・3.3）。claude -p・agy の起動と出力の保存は chat_runner.py。

- 発言を送ると、返事は API が作り続け、出力は SQLite にたまる。アプリは `GET /chats/{id}/events`（SSE）で受ける。
- SSE は、Last-Event-ID（または ?after=）の次から、たまっている分を送り、返事を作っている間は続きを待って送る。
  返事が終わって送り切ったら閉じる。Claude アプリで続けている間も開けておき、向こうで話した分を送る（4.55）。空のコメント（`: ping`）は FastAPI が15秒ごとに送る（Cloudflare の125秒に当たらない）。
"""
from __future__ import annotations

from typing import Annotated, Literal

from fastapi import APIRouter, Depends, Header, HTTPException, Request
from fastapi.sse import EventSourceResponse, ServerSentEvent
from pydantic import BaseModel, Field, model_validator

from ..chat_runner import MODELS
from ..context import Ctx, get_ctx, write_op
from ..remote import RemoteError

router = APIRouter(prefix="/chats", tags=["chats"])

TEXT_MAX = 20_000
TITLE_MAX = 40


class NewChat(BaseModel):
    text: str = Field(min_length=1, max_length=TEXT_MAX)
    task_id: str | None = None   # タスクの詳細の「相談する」から始めたとき
    agent: Literal["claude", "gemini"] = "claude"   # 誰に相談するか。作った後は変えない（4.60）
    model: str | None = None     # chat_runner.MODELS のどれか（4.62）。省くと設定の既定

    @model_validator(mode="after")
    def _known_model(self):
        if self.model is not None and self.model not in MODELS[self.agent]:
            raise ValueError(f"選べないモデルです: {self.model}")
        return self


class Message(BaseModel):
    text: str = Field(min_length=1, max_length=TEXT_MAX)


def _json(ctx: Ctx, c: dict) -> dict:
    """remote_url は Claude アプリで続けている間の claude.ai/code の URL（続けていなければ null）。"""
    return dict(c, running=ctx.chats.running(c["id"]), remote_url=ctx.remote.url(c["id"]) if ctx.remote else None)


def _chat(chat_id: str, ctx: Ctx = Depends(get_ctx)) -> dict:
    c = ctx.db.chat(chat_id)
    if c is None:
        raise HTTPException(404, "会話が見つかりません")
    return c


def _first_line(text: str) -> str:
    line = next((l.strip() for l in text.splitlines() if l.strip()), "")
    return line if len(line) <= TITLE_MAX else line[:TITLE_MAX] + "…"


def task_prompt(ctx: Ctx, text: str, t) -> str:
    """タスクから始めた相談に、タスクの本文と関連の記録を添える（2節「タスクの詳細の『相談する』」）。"""
    lines = [text, "", f"（アプリのタスクの詳細から始めた相談。タスク 🆔 {t.id}）", f"台帳の行: {t.body}"]
    if t.project:
        lines.append(f"プロジェクト: [[{t.project}]]")
    links = [l for l in t.links if l != t.project]
    if links:
        lines.append("関連: " + "、".join(f"[[{l}]]" for l in links))
    return "\n".join(lines)


@router.get("")
def list_chats(ctx: Ctx = Depends(get_ctx)):
    """会話の一覧（新しく話した順）。古い会話も消さない。
    last_role（user・assistant）と last_preview（最後の発言の抜粋。Markdown の記号なし）は一覧にだけ付ける。"""
    last = ctx.db.last_previews()
    none = {"last_role": None, "last_preview": None}
    return {"chats": [{**_json(ctx, c), **last.get(c["id"], none)} for c in ctx.db.chats()]}


@router.post("")
async def new_chat(body: NewChat, request: Request, ctx: Ctx = Depends(get_ctx)):
    def run():
        title, prompt, project = _first_line(body.text), None, None
        if body.task_id:
            t, _ = ctx.vault.find_task(body.task_id)
            if t is None:
                return 404, {"detail": f"🆔 {body.task_id} が見つかりません"}
            title, prompt, project = ctx.vault.tc.title_of(t.body), task_prompt(ctx, body.text, t), t.project
        chat_id = ctx.chats.create(title, body.task_id, project, body.agent, body.model)
        ctx.chats.start_turn(chat_id, body.text, prompt)
        return 201, {"chat": _json(ctx, ctx.db.chat(chat_id))}
    return write_op(ctx, request, run, vault_lock=False)


@router.get("/{chat_id}")
def get_chat(c: dict = Depends(_chat), ctx: Ctx = Depends(get_ctx)):
    return {"chat": _json(ctx, c)}


@router.post("/{chat_id}/messages", status_code=202)
async def send_message(body: Message, request: Request, c: dict = Depends(_chat), ctx: Ctx = Depends(get_ctx)):
    def run():
        if ctx.chats.running(c["id"]):
            return 409, {"detail": "回答を生成中です（完了を待つか停止してください）", "chat": _json(ctx, c)}
        if ctx.remote and ctx.remote.busy(c["id"]):
            return 409, {"detail": "Claude アプリで継続中です（アプリに戻してから送信してください）", "chat": _json(ctx, c)}
        ctx.chats.start_turn(c["id"], body.text)
        return 202, {"chat": _json(ctx, ctx.db.chat(c["id"]))}
    return write_op(ctx, request, run, vault_lock=False)


@router.post("/{chat_id}/stop")
async def stop(c: dict = Depends(_chat), ctx: Ctx = Depends(get_ctx)):
    """返事を作るのを止める（動いていなければ何もしない）。"""
    stopped = await ctx.chats.stop(c["id"])
    return {"stopped": stopped, "chat": _json(ctx, ctx.db.chat(c["id"]))}


@router.post("/{chat_id}/remote")
async def start_remote(c: dict = Depends(_chat), ctx: Ctx = Depends(get_ctx)):
    """Claude アプリで続ける: 同じ会話をリモートコントロール付きの対話の claude で起動し、URL を返す（remote.py）。
    もう続けていれば、その URL を返す。"""
    if ctx.settings.read_only:
        raise HTTPException(503, "現在読み取り専用です（VAULT_API_READ_ONLY）")
    if c["agent"] != "claude":
        raise HTTPException(409, "Gemini との相談は Claude アプリで続けられません")
    if ctx.chats.running(c["id"]):
        raise HTTPException(409, "回答を生成中です（完了してからご利用ください）")
    if not c.get("session_id"):
        raise HTTPException(409, "まだ会話が開始されていません（一度回答を受け取ってからご利用ください）")
    try:
        url = await ctx.remote.start(c["id"], c["session_id"], c["title"], c["model"])
    except RemoteError as e:
        raise HTTPException(502, f"Claude アプリでの継続準備に失敗しました: {e}") from None
    except OSError as e:
        raise HTTPException(502, f"tmux を起動できませんでした: {e}") from None
    return {"url": url, "chat": _json(ctx, ctx.db.chat(c["id"]))}


@router.delete("/{chat_id}/remote")
async def end_remote(c: dict = Depends(_chat), ctx: Ctx = Depends(get_ctx)):
    """アプリに戻す: 対話の claude を終える。次の送信からは今までどおり -p --resume で続く。"""
    ended = await ctx.remote.end(c["id"], "アプリに戻した")
    return {"ended": ended, "chat": _json(ctx, ctx.db.chat(c["id"]))}


@router.get("/{chat_id}/events", response_class=EventSourceResponse)
async def events(c: dict = Depends(_chat), ctx: Ctx = Depends(get_ctx),
                 last_event_id: Annotated[str | None, Header()] = None, after: int = 0):
    """出力の列。event は user（本人の発言。Claude アプリからの分は via が claude_app、images が画像の数）・claude（stream-json の1行。gemini の会話もこの形）・end（返事の終わり。status と detail）・
    remote（Claude アプリで続けた印。state が start なら url、end なら reason）。
    data は {"seq", "at", "data"}。id は会話ごとの連番。"""
    seq = int(last_event_id) if last_event_id and last_event_id.isdigit() else after
    runner = ctx.chats
    while True:
        # 終わりの印は、動いている・続けている印を消す前に足される
        was_open = runner.running(c["id"]) or (ctx.remote.url(c["id"]) is not None and not runner.closing)
        wake = runner.signal(c["id"])
        items = ctx.db.chat_events(c["id"], seq)
        for e in items:
            seq = e["seq"]
            yield ServerSentEvent(id=str(seq), event=e["kind"], data={"seq": seq, "at": e["at"], "data": e["data"]})
        if items:
            continue
        if not was_open:
            return
        await wake.wait()
