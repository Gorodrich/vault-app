"""朝の提案の時間割りを、専用カレンダーのブロックとして置く（requirements 4.54）。

routine_bot が results/<req>.json の schedule に [{"id","start","end"}] を書く（朝の振り分けが済んだ日だけ）。
- 置くのは、その日の最後の頼みの結果を1回だけ。plan にあり、未完了で、待ちでないタスクだけ。
- 予定・ほかのブロックと重なれば次の空きへ、過ぎた時刻なら今から先へずらす。24時までに空きがなければ置かない。
- 作り直しで動かす・外すのは、自動で置いたままの（本人が動かしていない・まだ始まっていない・未完了の）ブロックだけ。
  本人が消したものは、その日はもう置かない。見分けるために、置いた時刻を SQLite に持つ。
"""
from __future__ import annotations

import datetime as dt
import logging

from .bot_queue import BotQueue
from .calendar_service import TASK_KEY, CalendarService, _private, _time, iso, window
from .config import JST, Settings
from .db import Db
from .vault import Vault

log = logging.getLogger(__name__)

STEP = dt.timedelta(minutes=5)


def ceil_step(t: dt.datetime) -> dt.datetime:
    base = t.replace(minute=0, second=0, microsecond=0)
    return base + -(-(t - base) // STEP) * STEP


def free_start(start: dt.datetime, length: dt.timedelta, busy: list[tuple[dt.datetime, dt.datetime]],
               limit: dt.datetime) -> dt.datetime | None:
    """start 以後で、busy と重ならない最初の5分刻みの時刻。limit までに収まらなければ None。"""
    start = ceil_step(start)
    for lo, hi in sorted(busy):
        if hi > start and lo < start + length:
            start = ceil_step(hi)
    return start if start + length <= limit else None


def parse_schedule(rows: object) -> list[tuple[str, dt.datetime, dt.timedelta]]:
    """形の合うものだけを、始まりの順に返す（🆔 の重なりは先のものを使う）。"""
    out: dict[str, tuple[str, dt.datetime, dt.timedelta]] = {}
    for r in rows if isinstance(rows, list) else []:
        try:
            start, end = (dt.datetime.fromisoformat(r[k]).astimezone(JST) for k in ("start", "end"))
            task_id = r["id"]
        except (KeyError, TypeError, ValueError):
            continue
        length = end - start
        if isinstance(task_id, str) and dt.timedelta(0) < length < dt.timedelta(days=1) and not length % STEP:
            out.setdefault(task_id, (task_id, start, length))
    return sorted(out.values(), key=lambda r: r[1])


class AutoPlacer:
    def __init__(self, settings: Settings, vault: Vault, db: Db, bot: BotQueue, calendar: CalendarService):
        self.settings, self.vault, self.db, self.bot, self.calendar = settings, vault, db, bot, calendar

    def run(self, now: dt.datetime | None = None) -> dict | None:
        """まだ置いていない結果があれば置く。置いた結果（{"placed": 数, "skipped": [{"id","title","reason"}]}）か None。
        Google につながらないなどは例外のまま返し、次の回にやり直す。"""
        if self.settings.read_only:
            return None
        now = (now or dt.datetime.now(JST)).astimezone(JST)
        day = self.settings.current_day(now)
        if self._ready(day) is None:   # ふだんはここで終わる（ロックを取らない）
            return None
        with self.calendar.lock:
            ready = self._ready(day)   # 待つ間に、ほかの呼び出しが置いたかもしれない
            if ready is None:
                return None
            req, rows = ready
            result = self._place(day, req, rows, now) if rows else {"placed": 0, "skipped": []}
            self.db.set_placement(req, result)
            log.info("朝の提案の時間割りを置いた: %d 件（置けなかった %d 件）", result["placed"], len(result["skipped"]))
            return result

    def _ready(self, day: dt.date) -> tuple[str, list] | None:
        draft = self.db.last_today_draft(day.isoformat())
        if draft is None or self.db.placement(draft["req"]) is not None:
            return None
        res = self.bot.result(draft["req"]) or {}
        if res.get("status") != "done" or "schedule" not in res:
            return None
        # 1件も読めない結果では、前に置いたものに触らない
        return draft["req"], parse_schedule(res["schedule"])

    def _place(self, day: dt.date, req: str, rows: list, now: dt.datetime) -> dict:
        cal, d = self.calendar, day.isoformat()
        lo, hi = window(day, self.settings.day_start_hour)
        limit = dt.datetime.combine(day + dt.timedelta(days=1), dt.time(0), JST)
        ledger, _ = self.vault.tasks()
        tasks = {t.id: t for t in ledger if t.id}
        plan, _ = self.vault.plan_hold(day)
        items = {e["id"]: e for e in cal._own_items(lo, hi) if e.get("status") != "cancelled"}
        busy = [(dt.datetime.fromisoformat(e["start"]), dt.datetime.fromisoformat(e["end"]))
                for e in cal.events(day) if not e["all_day"]]

        # 前に自動で置いたもの: 動かせる（movable）・本人が消した（gone）・本人が動かしたか始まった（そのまま）
        movable: dict[str, dict] = {}
        gone: set[str] = set()
        for a in self.db.auto_blocks(d):
            e = items.get(a["event_id"])
            if e is None:
                if a["state"] == "placing":        # 置く途中で止まり、予定は作られていなかった
                    self.db.delete_auto_block(a["event_id"])
                else:
                    gone.add(a["task_id"])
                continue
            task = tasks.get(a["task_id"])
            same = (_time(e, "start"), _time(e, "end")) == tuple(dt.datetime.fromisoformat(a[k]) for k in ("start", "end"))
            if same and _time(e, "start") > now and task is not None and task.status == "open":
                movable[a["task_id"]] = a
        moving = {a["event_id"] for a in movable.values()}
        kept = {_private(e).get(TASK_KEY) for i, e in items.items() if i not in moving}
        busy += [(s, t) for i, e in items.items() if i not in moving
                 and (s := _time(e, "start")) is not None and (t := _time(e, "end")) is not None]

        targets: list[tuple[object, dt.datetime, dt.datetime]] = []
        skipped = []
        for task_id, start, length in rows:
            task = tasks.get(task_id)
            if task is None or task.status != "open" or task.wait or task_id not in plan or task_id in gone or task_id in kept:
                continue                            # 済んだ・本人が外した・もう置いてある: 知らせるまでもない
            at = free_start(max(start, now, lo), length, busy, limit)
            if at is None:
                skipped.append({"id": task_id, "title": self.vault.tc.title_of(task.body), "reason": "24時までに空きがありません"})
                continue
            targets.append((task, at, at + length))
            busy.append((at, at + length))

        wanted = {t.id for t, _, _ in targets}
        for task_id, a in movable.items():
            if task_id not in wanted:
                cal.remove(a["event_id"])
                self.db.delete_auto_block(a["event_id"])
        for task, start, end in targets:
            old = movable.get(task.id)
            if old is None:
                key = f"auto:{req}:{task.id}"
                event_id = cal.event_id(key)
                self.db.put_auto_block(event_id, d, task.id, iso(start), iso(end), "placing")
                cal.place(task, start, end, key)
                self.db.put_auto_block(event_id, d, task.id, iso(start), iso(end), "placed")
            elif (old["start"], old["end"]) != (iso(start), iso(end)):
                cal.move(old["event_id"], start, end)
                self.db.put_auto_block(old["event_id"], d, task.id, iso(start), iso(end), "placed")
        return {"placed": len(targets), "skipped": skipped}
