"""API 自身の記録（SQLite 1ファイル。Vault の外。requirements 3.1）。"""
from __future__ import annotations

import datetime as dt
import json
import sqlite3
import threading
from pathlib import Path

from .config import JST

SCHEMA = """
CREATE TABLE IF NOT EXISTS idempotency (
    key TEXT PRIMARY KEY,
    scope TEXT NOT NULL,
    status INTEGER NOT NULL,
    body TEXT NOT NULL,
    created_at TEXT NOT NULL
);
-- タスクを済ませた・取りやめた時刻（台帳の ✅・❌ は日付だけなので、時刻はここに残す）
CREATE TABLE IF NOT EXISTS task_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    task_id TEXT NOT NULL,
    kind TEXT NOT NULL,
    at TEXT NOT NULL
);
-- 朝の振り分け・夜の締めを終えた日（md の形式を変えないため、API の側で持つ）
CREATE TABLE IF NOT EXISTS triage_done (
    day TEXT NOT NULL,
    kind TEXT NOT NULL,
    at TEXT NOT NULL,
    PRIMARY KEY (day, kind)
);
"""

IDEMPOTENCY_DAYS = 30


def now_iso() -> str:
    return dt.datetime.now(JST).isoformat(timespec="seconds")


class Db:
    def __init__(self, path: Path):
        path.parent.mkdir(parents=True, exist_ok=True)
        self.conn = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        self.conn.execute("PRAGMA journal_mode=WAL")
        self.conn.executescript(SCHEMA)
        self.lock = threading.Lock()

    def _exec(self, sql: str, args=()):
        with self.lock:
            return self.conn.execute(sql, args).fetchall()

    # ---------- 二重実行の防止 ----------
    def idem_get(self, key: str) -> tuple[str, int, object] | None:
        rows = self._exec("SELECT scope, status, body FROM idempotency WHERE key = ?", (key,))
        if not rows:
            return None
        scope, status, body = rows[0]
        return scope, status, json.loads(body)

    def idem_put(self, key: str, scope: str, status: int, body) -> None:
        self._exec("INSERT OR REPLACE INTO idempotency VALUES (?, ?, ?, ?, ?)",
                   (key, scope, status, json.dumps(body, ensure_ascii=False), now_iso()))

    def purge(self) -> None:
        limit = (dt.datetime.now(JST) - dt.timedelta(days=IDEMPOTENCY_DAYS)).isoformat(timespec="seconds")
        self._exec("DELETE FROM idempotency WHERE created_at < ?", (limit,))

    # ---------- タスクの時刻 ----------
    def add_task_event(self, task_id: str, kind: str, at: str) -> None:
        self._exec("INSERT INTO task_events (task_id, kind, at) VALUES (?, ?, ?)", (task_id, kind, at))

    def task_events(self, task_id: str) -> list[dict]:
        rows = self._exec("SELECT kind, at FROM task_events WHERE task_id = ? ORDER BY id", (task_id,))
        return [{"kind": k, "at": a} for k, a in rows]

    def task_events_between(self, start: dt.datetime, end: dt.datetime) -> list[dict]:
        """start 以上 end 未満の操作（古い順）。at は日本時間の ISO 形式なので、同じ形の文字列で比べる。"""
        rows = self._exec("SELECT task_id, kind, at FROM task_events WHERE at >= ? AND at < ? ORDER BY at, id",
                          (start.astimezone(JST).isoformat(timespec="seconds"),
                           end.astimezone(JST).isoformat(timespec="seconds")))
        return [{"task_id": t, "kind": k, "at": a} for t, k, a in rows]

    # ---------- 振り分けを終えた日 ----------
    def set_triage_done(self, day: str, kind: str) -> None:
        self._exec("INSERT OR REPLACE INTO triage_done VALUES (?, ?, ?)", (day, kind, now_iso()))

    def triage_done(self, day: str, kind: str) -> bool:
        return bool(self._exec("SELECT 1 FROM triage_done WHERE day = ? AND kind = ?", (day, kind)))
