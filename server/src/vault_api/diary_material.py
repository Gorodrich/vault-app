"""日記の材料（requirements 4.52）: とどまった場所と予定を、活動日ごとに1つの文にして Vault の外に置く。

夜の締めで日記を頼まれたときに書き、Vault の `status.py --diary` がそのまま出す。diary スキルは日記欄を反映のたびに
丸ごと書き直すので、頼みの文に入れずにファイルで残す。使い方の決まり（手動欄 → 予定 → 記録の順）は diary スキルの側。
予定も入れるのは、Bot が動かす diary にカレンダーを読む許可がないため。
"""
from __future__ import annotations

import datetime as dt
import logging
from pathlib import Path
from typing import TYPE_CHECKING

from .calendar_service import window
from .config import JST

if TYPE_CHECKING:
    from .context import Ctx

log = logging.getLogger(__name__)

KEEP_DAYS = 30                       # とどまった場所の記録を端末に置く日数と同じ
SAME_PLACE = dt.timedelta(minutes=10)   # 同じ名前でこれより短い切れ目は、続きとみなす


def _one_line(text: str) -> str:
    return " ".join(text.split())


def _merged(stays: list[dict]) -> list[dict]:
    out: list[dict] = []
    for s in stays:
        s = s | {"start": dt.datetime.fromisoformat(s["start"]), "end": dt.datetime.fromisoformat(s["end"]) if s["end"] else None}
        last = out[-1] if out else None
        if last and last["name"] == s["name"] and last["end"] and s["start"] - last["end"] <= SAME_PLACE:
            last["end"] = s["end"]
            last["candidates"] = list(dict.fromkeys(last["candidates"] + s["candidates"]))
        else:
            out.append(s)
    return out


def text(day: dt.date, start_hour: int, stays: list[dict], events: list[dict] | None, at: dt.datetime) -> str:
    """events が None なら読めなかった。"""
    lo, _ = window(day, start_hour)

    def hm(t: dt.datetime) -> str:
        t = t.astimezone(JST)
        return ("翌" if t.date() > day else "") + f"{t:%H:%M}"

    def span(s: dt.datetime, e: dt.datetime | None) -> str:
        return ("前から" if s < lo else hm(s)) + "–" + (hm(e) if e else "（まだいる）")

    lines = [f"### {day.isoformat()} の記録（{hm(at)} 時点）", "とどまった場所（端末の自動の記録）:"]
    for s in _merged(stays):
        line = f"- {span(s['start'], s['end'])} {_one_line(s['name'])}"
        if not s["named"]:
            line += "（名前は推定" + (f"。近くの候補: {'、'.join(map(_one_line, s['candidates']))}" if s["candidates"] else "") + "）"
        lines.append(line)
    if not stays:
        lines.append("- 記録なし")
    lines.append("予定（Google カレンダー）:")
    for e in events or []:
        when = "終日" if e["all_day"] else span(dt.datetime.fromisoformat(e["start"]), dt.datetime.fromisoformat(e["end"]))
        lines.append(f"- {when} {_one_line(e['title'])}" + (f"（場所: {_one_line(e['location'])}）" if e["location"] else ""))
    if not events:
        lines.append("- 読めなかった" if events is None else "- なし")
    return "\n".join(lines) + "\n"


def write(ctx: Ctx, day: dt.date, at: dt.datetime) -> None:
    """材料を書く。書けなくても日記は頼めるように、失敗は記録だけする。"""
    try:
        lo, hi = window(day, ctx.settings.day_start_hour)
        if day == ctx.settings.current_day():
            hi = max(hi, at)   # 寝ずに朝4時を過ぎた日は、頼んだときまで
        try:
            events = ctx.calendar.events(day) if ctx.calendar else None
        except Exception as e:  # noqa: BLE001  予定がなくても、場所だけは渡す
            log.warning("日記の材料の予定を読めなかった: %s", type(e).__name__)
            events = None
        folder: Path = ctx.settings.diary_material_dir
        folder.mkdir(mode=0o700, parents=True, exist_ok=True)
        tmp = folder / f"{day.isoformat()}.tmp"
        tmp.write_text(text(day, ctx.settings.day_start_hour, ctx.db.stays_between(lo, hi), events, at), encoding="utf-8", newline="\n")
        tmp.replace(folder / f"{day.isoformat()}.md")
        limit = (at.astimezone(JST).date() - dt.timedelta(days=KEEP_DAYS)).isoformat()
        for f in folder.glob("????-??-??.md"):
            if f.stem < limit and f.stem != day.isoformat():
                f.unlink(missing_ok=True)
    except Exception:  # noqa: BLE001
        log.exception("日記の材料を書けなかった")
