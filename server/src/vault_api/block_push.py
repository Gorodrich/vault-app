"""作業ブロックが変わったことを端末に知らせる（requirements 4.56）。

開始の通知は端末の予約（アラーム）で出すので、アプリを閉じている間に変わった分は、端末に読み直してもらう。
- 端末ごとに、最後に読んだ今日のブロックを覚え（X-Vault-Device つきの GET /days/{day}/calendar）、今と違うときだけ送る。
- 送るのは「変わった」だけで、画面には何も出ない。high を使い過ぎると相談の通知まで優先度を下げられる（公式）ので、
  ふだんは normal。違いが URGENT 以内に始まる分にかかるときだけ high にする。同じ中身では normal・high を1回ずつまで。
- 覚えるのはメモリの中だけ。API を起動し直した後は、1回余分に送ることがある。
"""
from __future__ import annotations

import datetime as dt
import logging
import threading

from .calendar_service import CalendarService, OwnAmbiguous, OwnMissing
from .config import JST, Settings
from .db import Db
from .google_calendar import NeedsAuth, NotConnected
from .push import Push, PushError

log = logging.getLogger(__name__)

URGENT = dt.timedelta(hours=1)

Rows = frozenset[tuple[str, str, str, str]]   # (event_id, 題, 始まり, 終わり)。端末の予約に出るものだけ


def _rows(blocks: list[dict]) -> Rows:
    return frozenset((b["event_id"], b["title"], b["start"], b["end"]) for b in blocks if not b["done"])


def _start(row: tuple[str, str, str, str]) -> dt.datetime:
    return dt.datetime.fromisoformat(row[2])


class BlockPush:
    def __init__(self, settings: Settings, db: Db, calendar: CalendarService, push: Push):
        self.settings, self.db, self.calendar, self.push = settings, db, calendar, push
        self._lock = threading.Lock()
        self._seen: dict[str, Rows] = {}
        self._sent: dict[str, tuple[Rows, bool]] = {}   # 最後に知らせた違いと、high で送ったか

    def seen(self, fid: str, blocks: list[dict]) -> None:
        """端末が今日のブロックを読んだ。"""
        with self._lock:
            self._seen[fid] = _rows(blocks)
            self._sent.pop(fid, None)

    def forget(self, fid: str) -> None:
        """端末が受け取るのをやめた。予約は消えるので、次に受け取り始めたら読み直してもらう。"""
        with self._lock:
            self._seen.pop(fid, None)
            self._sent.pop(fid, None)

    def run(self, now: dt.datetime | None = None) -> int:
        """知らせた端末の数。つながらないなどは、残りの端末にも送ってから例外にし、次の回にやり直す。"""
        devices = [d for d in self.db.devices() if d["blocks"]]
        if not devices or not self.push.ready:
            return 0
        now = (now or dt.datetime.now(JST)).astimezone(JST)
        try:
            rows = _rows(self.calendar.blocks(self.settings.current_day(now)))
        except (NotConnected, NeedsAuth, OwnMissing, OwnAmbiguous):   # 本人が直すまで続くもの。画面に出ている
            return 0
        count, failed = 0, None
        for d in devices:
            fid = d["fid"]
            with self._lock:
                # 始まった分は、もう予約に関係しない
                diff = frozenset(r for r in rows ^ self._seen.get(fid, frozenset()) if _start(r) > now)
                sent, high = self._sent.get(fid, (frozenset(), False))
            urgent = any(_start(r) <= now + URGENT for r in diff)
            if diff <= sent and (high or not urgent):   # 時間がたって減っただけなら、送り直さない
                continue
            try:
                self.push.send_blocks(d, urgent)
                log.info("ブロックが変わったことを知らせた（%s%s）", d["name"], "・急ぎ" if urgent else "")
                count += 1
            except PushError as e:
                if e.gone:
                    self.db.delete_device(fid)
                    log.info("端末の登録が切れているので消す（%s）", d["name"])
                    continue
                if e.retry:
                    failed = e
                    continue
                log.warning("ブロックの変更を知らせられない（%s）: %s", d["name"], e)
            with self._lock:
                self._sent[fid] = (diff, urgent)
        if failed:
            raise failed
        return count
