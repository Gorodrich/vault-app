"""日記タブ（requirements 2節の日記タブ・3.2 の日記）。

- 一言は日次ノートの「## 手動」欄の項目（diary スキルの「項目の単位」と同じ切り方）。行は手動欄の中の順番で指し、
  読んだときの形（raw）を一緒に送らせて、ほかで書き換えられていたら 409 にする。
- 習慣の値は frontmatter（構築方針 4.3 の形）。直したときは手動欄にも「HH:MM 訂正: 起床 07:30」「訂正: 気分 4」
  「訂正: 運動 あり／なし」「訂正: 勉強 3h」を足す（構築方針 決定事項42）。消したときは、手動欄の末尾に反映前の同じ値の
  訂正の行があればそれを消すだけにし（diary が計算する値に戻る）、なければ「訂正: 〜 空」を足す（2026-12-20 案A・論点6）。
  diary スキルは反映のたびに値を手動欄と Health Sync の CSV から計算し直し、「訂正」をそれより優先するため。
  睡眠時間は直させない（diary が就寝と起床から計算する）。
"""
from __future__ import annotations

import datetime as dt
import logging
import re
import uuid

from fastapi import APIRouter, Depends, HTTPException, Request
from pydantic import BaseModel, Field, field_validator

from .. import diary_material
from ..config import JST
from ..bot_queue import REQ_RE
from ..context import Ctx, get_ctx, write_op
from ..vault import FALSE_WORDS, HABIT_FIX_LABELS, HABIT_KEYS, entry_lines

router = APIRouter(prefix="/days/{day}", tags=["diary"])
log = logging.getLogger(__name__)

TRUE_WORDS = ("true", "yes", "1", "はい", "○")   # status.TRUE_WORDS と同じ
HHMM_RE = re.compile(r"^([01]?\d|2[0-3]):([0-5]\d)$")


def _num(v: str) -> float | None:
    try:
        return float(v)
    except ValueError:
        return None


def habits_json(raw: dict[str, str]) -> dict:
    """frontmatter の文字列を画面の形にする。読めない値は null（元の文字列は raw に残す）。"""
    def hhmm(v: str) -> str | None:
        m = HHMM_RE.match(v)
        return f"{int(m.group(1)):02d}:{m.group(2)}" if m else None

    ex = raw.get("exercise", "").lower()
    return {
        "wake": hhmm(raw.get("wake", "")),
        "bedtime": hhmm(raw.get("bedtime", "")),
        "sleep": _num(raw.get("sleep", "")),
        "exercise": True if ex in TRUE_WORDS else False if ex in FALSE_WORDS else None,
        "study_h": _num(raw.get("study_h", "")),
        "mood": int(raw["mood"]) if raw.get("mood", "") in ("1", "2", "3", "4", "5") else None,
        "raw": raw,
    }


# 台帳の行の、済ませたときの注記。時刻は 〜 02:52 の形で付くことがある（2026-12-23 に Vault 側と決めた形）
CLOSED_NOTE_RE = re.compile(r"（本人・(?:済|承認) (\d{4}-\d{2}-\d{2})(?: ([01]\d|2[0-3]):([0-5]\d))?(?=[:）])")


def _activity_range(ctx: Ctx, day: dt.date) -> tuple[dt.datetime, dt.datetime]:
    """活動日 day に入りうる時刻。寝ずに4時を過ぎても、朝の処理（遅くとも翌日の正午の自動実行）までは day のまま。"""
    start = dt.datetime.combine(day, dt.time(ctx.settings.day_start_hour), JST)
    return start, dt.datetime.combine(day + dt.timedelta(days=1), dt.time(12), JST)


def _note_time(raw: str, day: dt.date, start_hour: int) -> dt.datetime | None:
    """台帳の注記の時刻（チャット・Discord などで済ませた分）。最後の済・承認が ✅ の日のものであるときだけ使う
    （済ませて戻して済ませ直した行には、前の注記も残る）。日付は活動日、時刻は時計のままなので、4時前は翌日にする。"""
    m = None
    for m in CLOSED_NOTE_RE.finditer(raw):
        pass
    if m is None or m.group(1) != day.isoformat() or m.group(2) is None:
        return None
    t = dt.time(int(m.group(2)), int(m.group(3)))
    return dt.datetime.combine(day + dt.timedelta(days=t.hour < start_hour), t, JST)


def _stays(ctx: Ctx, day: dt.date) -> list[dict]:
    """とどまった場所（4.52）。朝4時から翌朝4時までに少しでもいたもの。まだいるもの（end が null）は、今の時刻より先の日には出さない。"""
    start = dt.datetime.combine(day, dt.time(ctx.settings.day_start_hour), JST)
    if start > dt.datetime.now(JST):
        return []
    return ctx.db.stays_between(start, start + dt.timedelta(days=1))


@router.get("/diary")
def get_diary(day: dt.date, ctx: Ctx = Depends(get_ctx)):
    """日記タブの中身。予定はアプリがカレンダーから足す。歩数はまだない（健康データの版で足す）。"""
    parts = ctx.vault.diary_parts(day)
    # 済ませたタスク: 台帳の ✅ がこの日のもの。時刻は台帳の注記、なければ API の記録（アプリから済ませたもの）
    start, end = _activity_range(ctx, day)
    times: dict[str, dt.datetime] = {}
    for ev in ctx.db.task_events_between(start, end):
        if ev["kind"] == "done":
            times[ev["task_id"]] = dt.datetime.fromisoformat(ev["at"]).astimezone(JST)
        elif ev["kind"] == "reopen":
            times.pop(ev["task_id"], None)
    ledger, archived = ctx.vault.tasks()
    rows = [(_note_time(t.raw, day, ctx.settings.day_start_hour) or times.get(t.id or ""), t) for t in list(ledger) + list(archived)
            if t.status == "done" and t.dates.get("done") == day]
    rows.sort(key=lambda r: (r[0] is None, r[0] or start))   # 時刻のあるものを日時の順に（4時前は後ろ）、ないものは最後
    done = [{"id": t.id, "title": ctx.vault.tc.title_of(t.body), "time": at.strftime("%H:%M") if at else None}
            for at, t in rows]
    return {
        "date": day.isoformat(),
        "exists": parts is not None,
        "summary": parts["summary"] if parts else "",
        "habits": habits_json(parts["habits"] if parts else {k: "" for k in HABIT_KEYS}),
        "diary": parts["diary"] if parts else "",       # 「## 日記」欄（diary スキルが書く）。空なら未作成
        "notes": parts["notes"] if parts else [],
        "done_tasks": done,
        "stays": _stays(ctx, day),
    }


class NoteEditBody(BaseModel):
    raw: str                                    # GET /diary の notes[].raw（読んだときの形）
    text: str = Field(min_length=1, max_length=4000)


class NoteDeleteBody(BaseModel):
    raw: str


def _note_result(day: dt.date, status: str, entry: dict | None, ok_status: int):
    if status == "ok":
        return ok_status, {"date": day.isoformat(), "note": entry}
    if status == "missing":
        return 409, {"detail": "対象の一言が見つかりません（他で更新された可能性があります）", "note": None}
    if status == "processed":
        return 409, {"detail": "日記に反映済みのため削除できません（「訂正: 〜」を追加してください）", "note": entry}
    return 409, {"detail": "対象の一言は他で更新されています", "note": entry}


@router.patch("/notes/{index}")
def patch_note(day: dt.date, index: int, body: NoteEditBody, request: Request, ctx: Ctx = Depends(get_ctx)):
    """一言を直す。時刻（行頭の HH:MM）は元のまま。#処理済み は外す（直した行は diary が反映し直す）。"""
    if index < 0:
        raise HTTPException(422, "index は 0 以上で指定してください")

    def run():
        first = body.raw.split("\n")[0]
        m = re.match(r"^(\d{1,2}:\d{2})[ \t]", first)
        try:
            lines = entry_lines(m.group(1) if m else None, body.text)
        except ValueError:
            return 422, {"detail": "本文が空です"}
        status, entry = ctx.vault.change_note(day, index, body.raw, lines)
        return _note_result(day, status, entry, 200)
    return write_op(ctx, request, run)


@router.delete("/notes/{index}")
def delete_note(day: dt.date, index: int, body: NoteDeleteBody, request: Request, ctx: Ctx = Depends(get_ctx)):
    """一言を消す。日記に反映する前（#処理済み のない）項目だけ。"""
    if index < 0:
        raise HTTPException(422, "index は 0 以上で指定してください")

    def run():
        status, entry = ctx.vault.change_note(day, index, body.raw, None)
        return _note_result(day, status, entry, 200)
    return write_op(ctx, request, run)


class HabitsBody(BaseModel):
    """送った項目だけを書く。null は空にする。"""
    wake: str | None = None
    bedtime: str | None = None
    sleep: float | None = Field(default=None, ge=0, le=24)
    exercise: bool | None = None
    study_h: float | None = Field(default=None, ge=0, le=24)
    mood: int | None = Field(default=None, ge=1, le=5)
    at: dt.datetime | None = None   # 操作した時刻（「訂正」の行の時刻）

    @field_validator("wake", "bedtime")
    @classmethod
    def check_hhmm(cls, v: str | None) -> str | None:
        if v is None:
            return v
        m = HHMM_RE.match(v.strip())
        if not m:
            raise ValueError("HH:MM の形式で指定してください")
        return f"{int(m.group(1)):02d}:{m.group(2)}"


def _fmt_num(v: float) -> str:
    return f"{round(v, 1):g}"


def _fix_value(key: str, v) -> str:
    """「訂正: 〜」の値の書き方（diary スキルの frontmatter の節。構築方針 決定事項42）。None（消した）は「空」、運動の false は「なし」（2026-12-20 論点6）。"""
    if v is None:
        return "空"
    if key == "exercise":
        return "あり" if v else "なし"
    if key == "study_h":
        return f"{_fmt_num(v)}h"
    return str(v)


@router.patch("/habits")
def patch_habits(day: dt.date, body: HabitsBody, request: Request, ctx: Ctx = Depends(get_ctx)):
    sent = body.model_fields_set - {"at"}
    if not sent:
        raise HTTPException(422, "書き込む値がありません")
    values: dict[str, str] = {}
    for k in sent:
        v = getattr(body, k)
        if v is None:
            values[k] = ""
        elif k in ("wake", "bedtime"):
            values[k] = f'"{v}"'
        elif k == "exercise":
            values[k] = "true" if v else "false"
        elif k in ("sleep", "study_h"):
            values[k] = _fmt_num(v)
        else:
            values[k] = str(v)
    at = (body.at or dt.datetime.now(JST)).astimezone(JST)
    fixes = [(label, f"{at:%H:%M} 訂正: {label} {_fix_value(k, getattr(body, k))}", getattr(body, k) is None)
             for k, label in HABIT_FIX_LABELS.items() if k in sent]

    def run():
        raw, added = ctx.vault.write_habits(day, values, fixes)
        return 200, {"date": day.isoformat(), "habits": habits_json(raw), "notes_added": added}
    return write_op(ctx, request, run)


# ---------- 夜の締めの日記の下書き（構築方針 決定事項43。requirements 7節の7） ----------
# API は claude を動かさず、routine_bot への頼みごとの列に diary の頼みを足すだけ。Bot が /diary を動かし、
# 結果（results/<req>.json）を書く。日記欄・習慣値は日次ノートから読む（GET /diary）。作り直しも同じ頼みを足す。
# アプリからの頼みは、その日の「締め済み」の印にもなる（Bot はその日の振り返りの DM と翌朝の催促を出さない）。

class DraftBody(BaseModel):
    at: dt.datetime | None = None   # 頼んだ時刻（オフラインで操作したとき）。なければ受けた時刻


def _bot_req(ctx: Ctx, request: Request) -> str:
    """頼みの req。Idempotency-Key をそのまま使う（送り直しで2行にしない）。"""
    if not ctx.bot.available:
        raise HTTPException(503, "routine_bot の列の場所が設定されていません（VAULT_API_ROUTINE_DIR）")
    req = request.headers.get("Idempotency-Key") or uuid.uuid4().hex
    if not REQ_RE.match(req):
        raise HTTPException(422, "Idempotency-Key の形式が正しくありません")
    return req


def _draft_json(ctx: Ctx, row: dict | None) -> dict:
    """頼みと Bot の結果。Bot がまだ列を読んでいなければ status は sent（Bot は30秒ごとに読む）。"""
    if row is None:
        return {"req": None, "status": None}
    res = ctx.bot.result(row["req"]) or {}
    return {
        "req": row["req"],
        "requested_at": row["at"],
        "status": res.get("status") or "sent",
        "started": res.get("started"),
        "finished": res.get("finished"),
        "summary": res.get("summary") or "",
        "report": res.get("report") or "",
    }


@router.post("/diary-draft")
def post_diary_draft(day: dt.date, request: Request, body: DraftBody | None = None, ctx: Ctx = Depends(get_ctx)):
    """日記の下書きを頼む。Idempotency-Key を頼みの req にする（送り直しで2行にしない）。"""
    req = _bot_req(ctx, request)
    at = ((body.at if body else None) or dt.datetime.now(JST)).astimezone(JST)
    if day > ctx.settings.current_day():
        raise HTTPException(422, "未来の日付の日記は作成できません")

    def run():
        iso = at.isoformat(timespec="seconds")
        diary_material.write(ctx, day, at)   # Bot が動かす前に置く
        ctx.bot.diary(day.isoformat(), req, iso)
        ctx.db.add_diary_draft(req, day.isoformat(), iso)
        return 202, _draft_json(ctx, {"req": req, "at": iso})
    return write_op(ctx, request, run, vault_lock=False)


@router.get("/diary-draft")
def get_diary_draft(day: dt.date, ctx: Ctx = Depends(get_ctx)):
    """その日の最後の頼みと、その結果。頼みがなければ req も status も null。"""
    return _draft_json(ctx, ctx.db.last_diary_draft(day.isoformat()))


# ---------- 起床・就寝と、朝の提案（4.53） ----------
# 起床は活動日を切り替えるだけ。朝の提案（/today）は、朝の振り分けを終えてから、その結果を踏まえて Bot が作る。

@router.post("/wake")
def post_wake(day: dt.date, request: Request, body: DraftBody | None = None, ctx: Ctx = Depends(get_ctx)):
    """起床。day は at の日付。すぐに活動日を day に切り替え、Bot にも伝える。"""
    req = _bot_req(ctx, request)
    now = dt.datetime.now(JST)
    at = ((body.at if body else None) or now).astimezone(JST)
    if at.date() != day or at.hour < ctx.settings.day_start_hour:
        raise HTTPException(422, "起床時刻はその日の朝4時以降のみ記録できます")
    if day > ctx.settings.activity_day(now):
        raise HTTPException(422, "未来の日付の起床は記録できません")

    def run():
        ctx.bot.wake(day.isoformat(), req, at.isoformat(timespec="seconds"))
        ctx.settings.set_wake(day, at)
        return 202, {"today": ctx.settings.current_day().isoformat()}
    return write_op(ctx, request, run, vault_lock=False)


@router.post("/sleep")
def post_sleep(day: dt.date, request: Request, body: DraftBody | None = None, ctx: Ctx = Depends(get_ctx)):
    """就寝の時刻を Bot に伝える（仮の睡眠時間に使う）。手動欄の「就寝」の一言はアプリが別に足す。"""
    req = _bot_req(ctx, request)
    at = ((body.at if body else None) or dt.datetime.now(JST)).astimezone(JST)

    def run():
        ctx.bot.sleep(req, at.isoformat(timespec="seconds"))
        return 202, {"date": day.isoformat()}
    return write_op(ctx, request, run, vault_lock=False)


class TodayDraftBody(DraftBody):
    redo: bool = False   # 本人が「作り直す」を押した


@router.post("/today-draft")
def post_today_draft(day: dt.date, request: Request, body: TodayDraftBody | None = None, ctx: Ctx = Depends(get_ctx)):
    """朝の提案（/today）を頼む。/today は暦の今日の分しか作れないので、その日の朝4時から24時までだけ受ける。"""
    req = _bot_req(ctx, request)
    now = dt.datetime.now(JST)
    if day != now.date() or now.hour < ctx.settings.day_start_hour:
        raise HTTPException(422, "朝の提案はその日の朝4時〜24時の間のみ作成できます")
    at = ((body.at if body else None) or now).astimezone(JST)

    def run():
        iso = at.isoformat(timespec="seconds")
        ctx.bot.today(day.isoformat(), req, iso, triaged=ctx.db.triage_done(day.isoformat(), "morning"),
                      redo=bool(body and body.redo))
        ctx.db.add_today_draft(req, day.isoformat(), iso)
        return 202, _draft_json(ctx, {"req": req, "at": iso})
    return write_op(ctx, request, run, vault_lock=False)


@router.get("/today-draft")
def get_today_draft(day: dt.date, ctx: Ctx = Depends(get_ctx)):
    """その日の最後の頼みと、その結果。提案の全文は日次ノートの「## 自動」欄（GET /summary の auto）。
    placement は、時間割りをタイムラインに置いた結果（4.54）。まだなら null、置けていなければ placement_error に理由。"""
    row = ctx.db.last_today_draft(day.isoformat())
    out = _draft_json(ctx, row)
    error = None
    if out["status"] == "done":
        try:
            ctx.auto.run()       # 見回り（1分ごと）を待たずに置く
        except Exception as e:   # noqa: BLE001  提案は読めるようにする。見回りがやり直す
            log.warning("朝の提案の時間割りを置けない: %s: %s", type(e).__name__, e)
            error = str(e)
    return out | {"placement": ctx.db.placement(row["req"]) if row else None, "placement_error": error}
