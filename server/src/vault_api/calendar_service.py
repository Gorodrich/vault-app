"""予定と作業ブロック（requirements 4.26・4.48）。

書くのは専用カレンダー「Vault」だけ。ほかのカレンダーは読むだけにする。
タスクが済み・取りやめになったら、台帳を見てブロックを灰色にする（どこで済ませても効くように、台帳の側を見張る）。
"""
from __future__ import annotations

import asyncio
import datetime as dt
import hashlib
import json
import logging
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from typing import Callable

from .config import JST, Settings
from .db import Db
from .google_calendar import GoogleCalendar, GoogleError
from .vault import Vault

log = logging.getLogger(__name__)

OWN_NAME = "Vault"
TASK_KEY = "vaultTask"     # ブロックの印（extendedProperties.private。値は 🆔）。アプリが前から付けているもの
STATE_KEY = "vaultState"   # 済み・取りやめの印。API が付ける
MARKS = {"done": "✓ ", "cancelled": "× "}
GRAY = "8"                 # colors.get で確かめた（#e1e1e1）
UNTITLED = "（タイトルなし）"
OWN_ID, SELECTION = "calendar_own_id", "calendar_ids"   # DB の settings のキー
LIST_TTL = 10 * 60         # カレンダーの一覧を覚えておく秒数
SYNC_SECONDS = 60


class OwnMissing(Exception):
    """専用カレンダーがまだない。"""


class OwnAmbiguous(Exception):
    """「Vault」が2つ以上あり、どれを使うか決められない。"""


# ---------- 予定の形 ----------
def window(day: dt.date, start_hour: int) -> tuple[dt.datetime, dt.datetime]:
    """活動日の範囲: 朝4時から次の朝4時まで。"""
    start = dt.datetime.combine(day, dt.time(start_hour), JST)
    return start, start + dt.timedelta(days=1)


def iso(t: dt.datetime) -> str:
    return t.astimezone(JST).isoformat(timespec="seconds")


def _time(e: dict, key: str) -> dt.datetime | None:
    v = (e.get(key) or {}).get("dateTime")
    try:
        return dt.datetime.fromisoformat(v).astimezone(JST) if v else None
    except ValueError:
        return None


def day_events(day: dt.date, start_hour: int, calendar_id: str, items: list[dict]) -> list[dict]:
    """活動日の予定。取り消し・自分が断ったもの・勤務場所は出さない（アプリの toDayEvents と同じ決まり）。"""
    lo, hi = window(day, start_hour)
    out = []
    for e in items:
        if e.get("status") == "cancelled" or e.get("eventType") == "workingLocation":
            continue
        if any(a.get("self") and a.get("responseStatus") == "declined" for a in e.get("attendees", [])):
            continue
        row = {"calendar_id": calendar_id, "title": (e.get("summary") or "").strip() or UNTITLED,
               "location": (e.get("location") or "").strip() or None,
               "all_day": False, "start": None, "end": None, "from_before": False}
        if first := (e.get("start") or {}).get("date"):
            s = dt.date.fromisoformat(first)
            last = (e.get("end") or {}).get("date")
            if s <= day < (dt.date.fromisoformat(last) if last else s + dt.timedelta(days=1)):
                out.append(row | {"all_day": True})
            continue
        s = _time(e, "start")
        if s is None:
            continue
        end = _time(e, "end") or s
        if s >= hi or end <= lo:
            continue
        out.append(row | {"start": iso(s), "end": iso(end), "from_before": s < lo})
    return out


def _private(e: dict) -> dict:
    return (e.get("extendedProperties") or {}).get("private") or {}


def _plain_title(e: dict) -> str:
    """API が付けた頭の印を外した題。"""
    return (e.get("summary") or "").removeprefix(MARKS.get(_private(e).get(STATE_KEY), ""))


def block_json(e: dict) -> dict | None:
    s, end = _time(e, "start"), _time(e, "end")
    if e.get("status") == "cancelled" or s is None or end is None:
        return None
    return {"event_id": e["id"], "task_id": _private(e).get(TASK_KEY), "title": _plain_title(e) or UNTITLED,
            "start": iso(s), "end": iso(end), "done": _private(e).get(STATE_KEY) in MARKS}


def decoration(title: str, state: str | None) -> dict:
    """タスクの状態に合わせた題・色・印。state が None なら元に戻す（null を送ると消える。4.48 で試した）。"""
    return {"summary": MARKS.get(state, "") + title, "colorId": GRAY if state else None,
            "extendedProperties": {"private": {STATE_KEY: state}}}


def _g_time(t: dt.datetime) -> dict:
    return {"dateTime": iso(t), "timeZone": "Asia/Tokyo"}


class CalendarService:
    def __init__(self, settings: Settings, vault: Vault, db: Db, google: GoogleCalendar):
        self.settings, self.vault, self.db, self.google = settings, vault, db, google
        self.lock = threading.RLock()   # ブロックの書き込みと、専用カレンダーを決めるところを1本にする
        self._list: tuple[float, list[dict]] | None = None
        self._synced: tuple | None = None    # 前に反映し終えた台帳の更新時刻
        self._last_error: dict[str, str] = {}
        self.watch: asyncio.Task | None = None
        self.auto: Callable[[], object] | None = None   # 朝の提案の時間割りを置く（autoplace.AutoPlacer.run）
        self.notify: Callable[[], object] | None = None   # ブロックが変わったことを端末に知らせる（block_push.BlockPush.run）

    # ---------- カレンダー ----------
    def calendars(self, refresh: bool = False) -> list[dict]:
        """読めるカレンダー（メインを先に。専用カレンダーも含む）。"""
        if self._list and not refresh and time.monotonic() - self._list[0] < LIST_TTL:
            return self._list[1]
        items = self.google.pages("users", "me", "calendarList", params={"minAccessRole": "reader", "maxResults": 250})
        rows = [{"id": c["id"], "name": c.get("summaryOverride") or c.get("summary") or c["id"],
                 "own_name": c.get("summary"), "color": c.get("backgroundColor"), "primary": bool(c.get("primary")),
                 "shown": bool(c.get("selected")), "owner": c.get("accessRole") == "owner"} for c in items]
        rows.sort(key=lambda c: (not c["primary"], c["name"]))
        self._list = (time.monotonic(), rows)
        return rows

    def own_id(self, refresh: bool = False) -> str:
        """専用カレンダーの ID。覚えていなければ、自分が持ち主の「Vault」を探して覚える。"""
        with self.lock:
            if saved := self.db.setting(OWN_ID):
                return saved
            found = [c["id"] for c in self.calendars(refresh) if c["owner"] and c["own_name"] == OWN_NAME]
            if not found:
                raise OwnMissing(f"専用カレンダー「{OWN_NAME}」がありません")
            if len(found) > 1:
                raise OwnAmbiguous(f"「{OWN_NAME}」という名前のカレンダーが {len(found)} 件あります。"
                                   "Google カレンダーで不要な方を削除するか名前を変更してください")
            self.db.set_setting(OWN_ID, found[0])
            return found[0]

    def _forget_own(self) -> None:
        self.db.set_setting(OWN_ID, None)
        self._list = None

    def ensure_own(self) -> tuple[str, bool]:
        """(専用カレンダーの ID, 新しく作ったか)。あれば使い、なければ作る（端末ごとに二重に作らないため）。"""
        with self.lock:
            if saved := self.db.setting(OWN_ID):
                try:
                    self.google.call("GET", "calendars", saved)
                    return saved, False
                except GoogleError as e:
                    if e.status != 404:
                        raise
                    self._forget_own()   # Google カレンダーで消されていた
            try:
                return self.own_id(refresh=True), False
            except OwnMissing:
                made = self.google.call("POST", "calendars", body={"summary": OWN_NAME, "timeZone": "Asia/Tokyo"})["id"]
                self.db.set_setting(OWN_ID, made)
                self._list = None
                return made, True

    def selected_ids(self) -> set[str]:
        """予定を出すカレンダー。選んでいなければ、メインと、Google カレンダーで表示しているもの。"""
        saved = self.db.setting(SELECTION)
        ids = set(json.loads(saved)) if saved else {c["id"] for c in self.calendars() if c["primary"] or c["shown"]}
        return ids - {self.db.setting(OWN_ID)}

    def select(self, ids: list[str]) -> None:
        self.db.set_setting(SELECTION, json.dumps(ids))

    # ---------- 読む ----------
    def _items(self, calendar_id: str, lo: dt.datetime, hi: dt.datetime | None = None) -> list[dict]:
        params = {"timeMin": iso(lo), "singleEvents": "true", "orderBy": "startTime", "maxResults": 250}
        if hi:
            params["timeMax"] = iso(hi)
        return self.google.pages("calendars", calendar_id, "events", params=params)

    def _own_items(self, lo: dt.datetime, hi: dt.datetime | None = None) -> list[dict]:
        own = self.own_id()
        try:
            return self._items(own, lo, hi)
        except GoogleError as e:
            if e.status != 404:
                raise
            self._forget_own()
            raise OwnMissing(f"専用カレンダー「{OWN_NAME}」がありません") from None

    def events(self, day: dt.date) -> list[dict]:
        lo, hi = window(day, self.settings.day_start_hour)

        def read(calendar_id: str) -> list[dict]:
            try:
                return day_events(day, self.settings.day_start_hour, calendar_id, self._items(calendar_id, lo, hi))
            except GoogleError as e:
                if e.status == 404:   # 購読を外したカレンダーは飛ばす
                    return []
                raise
        try:
            self.own_id()   # 専用カレンダーを予定のほうに混ぜないため、先に決めておく
        except (OwnMissing, OwnAmbiguous):
            pass
        ids = sorted(self.selected_ids())
        if not ids:
            return []
        with ThreadPoolExecutor(max_workers=min(8, len(ids))) as pool:
            rows = [r for rs in pool.map(read, ids) for r in rs]
        return sorted(rows, key=lambda r: (not r["all_day"], r["start"] or ""))

    def blocks(self, day: dt.date) -> list[dict]:
        lo, hi = window(day, self.settings.day_start_hour)
        rows = [b for e in self._own_items(lo, hi) if (b := block_json(e))]
        # timeMin は「終わりがこれより後」、timeMax は「始まりがこれより前」なので、範囲の外は Google が落としている
        return sorted(rows, key=lambda b: b["start"])

    # ---------- 書く（専用カレンダーだけ） ----------
    @staticmethod
    def event_id(key: str) -> str:
        return hashlib.sha256(key.encode()).hexdigest()   # 使える文字は 0-9 と a-v

    def place(self, task, start: dt.datetime, end: dt.datetime, key: str | None) -> dict:
        """ブロックを置く。key（Idempotency-Key）から予定の ID を作るので、応答を受け損ねて送り直しても2つにならない。"""
        state = task.status if task.status in MARKS else None
        body = decoration(self.vault.tc.title_of(task.body), state)
        private = {TASK_KEY: task.id} | ({STATE_KEY: state} if state else {})
        body |= {"start": _g_time(start), "end": _g_time(end), "extendedProperties": {"private": private},
                 "reminders": {"useDefault": False, "overrides": []}}
        if not state:
            del body["colorId"]
        if key:
            body["id"] = self.event_id(key)
        own = self.own_id()
        try:
            e = self.google.call("POST", "calendars", own, "events", body=body)
        except GoogleError as err:
            if err.status != 409 or not key:
                raise
            e = self.google.call("GET", "calendars", own, "events", body["id"])
        block = block_json(e)
        if block is None:
            raise GoogleError(409, "このブロックは配置後に削除されています")
        return block

    def move(self, event_id: str, start: dt.datetime, end: dt.datetime) -> dict:
        e = self.google.call("PATCH", "calendars", self.own_id(), "events", event_id,
                             body={"start": _g_time(start), "end": _g_time(end)})
        block = block_json(e)
        if block is None:
            raise GoogleError(404, "このブロックは削除されています")
        return block

    def remove(self, event_id: str) -> None:
        try:
            self.google.call("DELETE", "calendars", self.own_id(), "events", event_id)
        except GoogleError as e:
            if e.status not in (404, 410):   # もう消えている
                raise

    # ---------- 済みの反映 ----------
    def _stamp(self) -> tuple:
        """台帳とアーカイブの更新時刻。変わったときだけ Google を読む。"""
        paths = [self.vault.tc.TASKS, *sorted(self.vault.tc.ARCHIVE_DIR.glob("*.md"))]
        return tuple((p.name, s.st_mtime_ns, s.st_size) for p in paths for s in (p.stat(),))

    def sync(self) -> int:
        """台帳が変わっていれば、昨日から先のブロックを台帳の状態に合わせる。直した数を返す。
        途中で失敗したら例外になり、次の回にはじめからやり直す。"""
        if self.settings.read_only or self.google.auth_file is None or not self.google.auth_file.exists():
            return 0
        with self.lock:   # ブロックを置いている途中（台帳を読んだ後、予定を作る前）に見て、見落とすのを防ぐ
            return self._sync()

    def _sync(self) -> int:
        stamp = self._stamp()   # 読む前に取る: 読んだ後に変わった分は、次の回で拾う
        if stamp == self._synced:
            return 0
        ledger, archived = self.vault.tasks()
        states = {t.id: t.status for t in [*archived, *ledger] if t.id}   # 両方にあれば台帳が勝つ
        since, _ = window(self.settings.current_day() - dt.timedelta(days=1), self.settings.day_start_hour)
        try:
            items = self._own_items(since)
        except OwnMissing:
            items = []
        changed = 0
        for e in items:
            private = _private(e)
            status = states.get(private.get(TASK_KEY))
            if status is None or e.get("status") == "cancelled":   # タスクのブロックでない・台帳にない
                continue
            want = status if status in MARKS else None
            if private.get(STATE_KEY) == want:
                continue
            try:
                self.google.call("PATCH", "calendars", self.own_id(), "events", e["id"], body=decoration(_plain_title(e), want))
                changed += 1
            except GoogleError as err:
                if err.status not in (404, 410):   # 読んだ後に外された
                    raise
        self._synced = stamp
        return changed

    async def _loop(self) -> None:
        while True:
            await self._turn("auto", "朝の提案の時間割りを配置できませんでした", self.auto)
            n = await self._turn("sync", "完了をカレンダーに反映できませんでした", self.sync)
            if n:
                log.info("ブロック %d 件を台帳の状態に合わせた", n)
            await self._turn("notify", "作業ブロックの変更を端末に知らせられませんでした", self.notify)
            await asyncio.sleep(SYNC_SECONDS)

    async def _turn(self, name: str, what: str, fn: Callable[[], object] | None):
        """見回りの1つ。片方が失敗しても、もう片方は続ける。"""
        if fn is None:
            return None
        try:
            out = await asyncio.to_thread(fn)
            self._last_error.pop(name, None)
            return out
        except Exception as e:
            # 1分ごとに同じことを書かない。Google の応答の中身は GoogleError の文だけ
            if (text := f"{type(e).__name__}: {e}") != self._last_error.get(name):
                log.warning("%s（次の回でやり直す）: %s", what, text)
                self._last_error[name] = text
            return None

    def startup(self) -> None:
        self.watch = asyncio.get_running_loop().create_task(self._loop())

    def shutdown(self) -> None:
        if self.watch:
            self.watch.cancel()
