"""API 自身の記録（SQLite 1ファイル。Vault の外。requirements 3.1）。"""
from __future__ import annotations

import datetime as dt
import json
import sqlite3
import threading
from pathlib import Path

from .config import JST
from .preview import event_preview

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
-- 夜の締めの日記の下書きの頼み（routine_bot への頼みごとの列に足したもの。結果は Bot の results/<req>.json）
CREATE TABLE IF NOT EXISTS diary_drafts (
    req TEXT PRIMARY KEY,
    day TEXT NOT NULL,
    at TEXT NOT NULL
);
-- 朝の提案（/today）の頼み。形は diary_drafts と同じ（4.53）
CREATE TABLE IF NOT EXISTS today_drafts (
    req TEXT PRIMARY KEY,
    day TEXT NOT NULL,
    at TEXT NOT NULL
);
-- 朝の提案の時間割りを置いた結果（頼みごとに1回だけ置く。4.54）
CREATE TABLE IF NOT EXISTS placements (
    req TEXT PRIMARY KEY,
    result TEXT NOT NULL,
    at TEXT NOT NULL
);
-- 自動で置いたブロックと、置いた時刻（本人が動かした・消したことを見分ける。4.54）
CREATE TABLE IF NOT EXISTS auto_blocks (
    event_id TEXT PRIMARY KEY,
    day TEXT NOT NULL,
    task_id TEXT NOT NULL,
    start_at TEXT NOT NULL,
    end_at TEXT NOT NULL,
    state TEXT NOT NULL            -- placing（置く途中）・placed
);
-- 相談の会話（requirements 2節の相談タブ・3.2）。中身の記録は Vault の決まり（ask スキル）で Claude が作る
CREATE TABLE IF NOT EXISTS chats (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    task_id TEXT,
    project TEXT,
    session_id TEXT,               -- claude の session_id か、agy の conversation_id
    status TEXT NOT NULL,          -- running・done・error・stopped・interrupted（最後の返事がどう終わったか）
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    agent TEXT NOT NULL DEFAULT 'claude',  -- claude・gemini（作るときに決めて変えない。4.60）
    model TEXT                     -- 選んだモデルの ID（作るときに決めて変えない。4.62）。NULL なら設定の既定
);
-- 相談の出力（claude の stream-json の1行ずつ（gemini もこの形に直す）と、API が足す区切り）。アプリが閉じていてもためておく（3.3）
CREATE TABLE IF NOT EXISTS chat_events (
    chat_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    kind TEXT NOT NULL,            -- user（本人の発言）・claude（stream-json の1行）・end（返事の終わり）
    data TEXT NOT NULL,
    at TEXT NOT NULL,
    PRIMARY KEY (chat_id, seq)
);
-- Claude アプリで続けている相談と、会話の記録を読んだ位置（終えたら消す。残っていれば API が急に止まった。4.55）
CREATE TABLE IF NOT EXISTS remote_reads (
    chat_id TEXT PRIMARY KEY,
    session_id TEXT NOT NULL,
    pos INTEGER NOT NULL
);
-- 全部の端末で共通の設定（専用カレンダーの ID、予定を出すカレンダー。4.48）
CREATE TABLE IF NOT EXISTS settings (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
);
-- プッシュ通知の宛先（4.51）。fid は Firebase のインストール ID、key は中身を包む鍵（端末が作る）
CREATE TABLE IF NOT EXISTS devices (
    fid TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    key TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    chat INTEGER NOT NULL DEFAULT 1,     -- 相談の返事を知らせるか
    blocks INTEGER NOT NULL DEFAULT 0    -- 作業ブロックが変わったことを知らせるか（4.56）
);
-- とどまった場所（4.52）。座標は残さない。end_at が NULL ならまだいる。named は名前を本人が付けたか（1）、一覧から引いたか（0）
CREATE TABLE IF NOT EXISTS stays (
    id TEXT PRIMARY KEY,
    start_at TEXT NOT NULL,
    end_at TEXT,
    name TEXT NOT NULL,
    named INTEGER NOT NULL,
    candidates TEXT NOT NULL DEFAULT '[]'   -- ほかの名前の候補（JSON の配列。近い順）
);
CREATE INDEX IF NOT EXISTS stays_start ON stays (start_at);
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
        if "candidates" not in {r[1] for r in self.conn.execute("PRAGMA table_info(stays)")}:   # 2026-12-24 より前の表
            self.conn.execute("ALTER TABLE stays ADD COLUMN candidates TEXT NOT NULL DEFAULT '[]'")
        have = {r[1] for r in self.conn.execute("PRAGMA table_info(devices)")}
        for col, default in (("chat", 1), ("blocks", 0)):   # 2026-12-28 より前の表
            if col not in have:
                self.conn.execute(f"ALTER TABLE devices ADD COLUMN {col} INTEGER NOT NULL DEFAULT {default}")
        have = {r[1] for r in self.conn.execute("PRAGMA table_info(chats)")}
        if "agent" not in have:   # 4.60 より前の表
            self.conn.execute("ALTER TABLE chats ADD COLUMN agent TEXT NOT NULL DEFAULT 'claude'")
        if "model" not in have:   # 4.62 より前の表
            self.conn.execute("ALTER TABLE chats ADD COLUMN model TEXT")
        self.lock = threading.Lock()
        # 会話 → (見たところまでの連番, 最後の発言)。一覧のたびに出力を読み直さないため
        self._last: dict[str, tuple[int, dict]] = {}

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

    # ---------- 共通の設定 ----------
    def setting(self, key: str) -> str | None:
        rows = self._exec("SELECT value FROM settings WHERE key = ?", (key,))
        return rows[0][0] if rows else None

    def set_setting(self, key: str, value: str | None) -> None:
        if value is None:
            self._exec("DELETE FROM settings WHERE key = ?", (key,))
        else:
            self._exec("INSERT OR REPLACE INTO settings VALUES (?, ?)", (key, value))

    # ---------- プッシュ通知の宛先 ----------
    def put_device(self, fid: str, name: str, key: str, chat: bool = True, blocks: bool = False) -> None:
        self._exec("INSERT INTO devices (fid, name, key, updated_at, chat, blocks) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (fid) DO UPDATE SET "
                   "name = excluded.name, key = excluded.key, updated_at = excluded.updated_at, "
                   "chat = excluded.chat, blocks = excluded.blocks", (fid, name, key, now_iso(), int(chat), int(blocks)))

    def delete_device(self, fid: str) -> None:
        self._exec("DELETE FROM devices WHERE fid = ?", (fid,))

    def devices(self) -> list[dict]:
        rows = self._exec("SELECT fid, name, key, chat, blocks FROM devices ORDER BY rowid")
        return [{"fid": f, "name": n, "key": k, "chat": bool(c), "blocks": bool(b)} for f, n, k, c, b in rows]

    # ---------- とどまった場所 ----------
    @staticmethod
    def _stay_row(r) -> dict:
        return {"id": r[0], "start": r[1], "end": r[2], "name": r[3], "named": bool(r[4]), "candidates": json.loads(r[5])}

    def stay(self, stay_id: str) -> dict | None:
        rows = self._exec("SELECT id, start_at, end_at, name, named, candidates FROM stays WHERE id = ?", (stay_id,))
        return self._stay_row(rows[0]) if rows else None

    def put_stay(self, stay_id: str, start: str, end: str | None, name: str, named: bool, candidates: list[str]) -> None:
        self._exec("INSERT INTO stays VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET start_at = excluded.start_at, "
                   "end_at = excluded.end_at, name = excluded.name, named = excluded.named, candidates = excluded.candidates",
                   (stay_id, start, end, name, int(named), json.dumps(candidates, ensure_ascii=False)))

    def rename_stay(self, stay_id: str, name: str) -> bool:
        return bool(self._exec("UPDATE stays SET name = ?, named = 1 WHERE id = ? RETURNING id", (name, stay_id)))

    def stays_between(self, start: dt.datetime, end: dt.datetime) -> list[dict]:
        """start から end までの間に少しでもいた場所（古い順）。at は日本時間の ISO 形式なので、文字列で比べる。"""
        rows = self._exec("SELECT id, start_at, end_at, name, named, candidates FROM stays WHERE start_at < ? AND (end_at IS NULL OR end_at > ?) "
                          "ORDER BY start_at", (end.astimezone(JST).isoformat(timespec="seconds"),
                                                start.astimezone(JST).isoformat(timespec="seconds")))
        return [self._stay_row(r) for r in rows]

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

    # ---------- 日記の下書きの頼み ----------
    def add_diary_draft(self, req: str, day: str, at: str) -> None:
        self._exec("INSERT OR IGNORE INTO diary_drafts VALUES (?, ?, ?)", (req, day, at))

    def last_diary_draft(self, day: str) -> dict | None:
        rows = self._exec("SELECT req, day, at FROM diary_drafts WHERE day = ? ORDER BY at DESC, rowid DESC LIMIT 1", (day,))
        return {"req": rows[0][0], "day": rows[0][1], "at": rows[0][2]} if rows else None

    # ---------- 朝の提案の頼み ----------
    def add_today_draft(self, req: str, day: str, at: str) -> None:
        self._exec("INSERT OR IGNORE INTO today_drafts VALUES (?, ?, ?)", (req, day, at))

    def last_today_draft(self, day: str) -> dict | None:
        rows = self._exec("SELECT req, day, at FROM today_drafts WHERE day = ? ORDER BY at DESC, rowid DESC LIMIT 1", (day,))
        return {"req": rows[0][0], "day": rows[0][1], "at": rows[0][2]} if rows else None

    # ---------- 時間割りの自動の配置 ----------
    def placement(self, req: str) -> dict | None:
        rows = self._exec("SELECT result FROM placements WHERE req = ?", (req,))
        return json.loads(rows[0][0]) if rows else None

    def set_placement(self, req: str, result: dict) -> None:
        self._exec("INSERT OR REPLACE INTO placements VALUES (?, ?, ?)", (req, json.dumps(result, ensure_ascii=False), now_iso()))

    def auto_blocks(self, day: str) -> list[dict]:
        return [dict(zip(("event_id", "task_id", "start", "end", "state"), r)) for r in self._exec(
            "SELECT event_id, task_id, start_at, end_at, state FROM auto_blocks WHERE day = ?", (day,))]

    def put_auto_block(self, event_id: str, day: str, task_id: str, start: str, end: str, state: str) -> None:
        self._exec("INSERT OR REPLACE INTO auto_blocks VALUES (?, ?, ?, ?, ?, ?)", (event_id, day, task_id, start, end, state))

    def delete_auto_block(self, event_id: str) -> None:
        self._exec("DELETE FROM auto_blocks WHERE event_id = ?", (event_id,))

    # ---------- 相談 ----------
    def add_chat(self, chat_id: str, title: str, task_id: str | None, project: str | None, agent: str = "claude",
                 model: str | None = None) -> None:
        now = now_iso()
        self._exec("INSERT INTO chats (id, title, task_id, project, status, created_at, updated_at, agent, model) "
                   "VALUES (?, ?, ?, ?, 'running', ?, ?, ?, ?)", (chat_id, title, task_id, project, now, now, agent, model))

    def update_chat(self, chat_id: str, **fields) -> None:
        fields["updated_at"] = now_iso()
        cols = ", ".join(f"{k} = ?" for k in fields)
        self._exec(f"UPDATE chats SET {cols} WHERE id = ?", (*fields.values(), chat_id))

    _CHAT_COLS = "id, title, task_id, project, session_id, status, created_at, updated_at, agent, model"

    def chat(self, chat_id: str) -> dict | None:
        rows = self._exec(f"SELECT {self._CHAT_COLS} FROM chats WHERE id = ?", (chat_id,))
        return self._chat_row(rows[0]) if rows else None

    def chats(self) -> list[dict]:
        rows = self._exec(f"SELECT {self._CHAT_COLS} FROM chats ORDER BY updated_at DESC, created_at DESC")
        return [self._chat_row(r) for r in rows]

    @staticmethod
    def _chat_row(r) -> dict:
        keys = ("id", "title", "task_id", "project", "session_id", "status", "created_at", "updated_at", "agent", "model")
        return dict(zip(keys, r))

    def add_chat_event(self, chat_id: str, kind: str, data: dict) -> int:
        """1件足して連番を返す。連番は会話ごとに 1 から（SSE の id。切れたら Last-Event-ID の次から送る）。"""
        with self.lock:
            (last,) = self.conn.execute("SELECT COALESCE(MAX(seq), 0) FROM chat_events WHERE chat_id = ?",
                                        (chat_id,)).fetchone()
            self.conn.execute("INSERT INTO chat_events VALUES (?, ?, ?, ?, ?)",
                              (chat_id, last + 1, kind, json.dumps(data, ensure_ascii=False), now_iso()))
            return last + 1

    def add_remote_events(self, chat_id: str, items: list[tuple[str, dict, str | None]], pos: int) -> None:
        """会話の記録から読んだ分（kind, data, 時刻）と、次に読む位置を一緒に書く（途中で止まっても二重・抜けにならない）。"""
        with self.lock:
            self.conn.execute("BEGIN IMMEDIATE")
            try:
                (last,) = self.conn.execute("SELECT COALESCE(MAX(seq), 0) FROM chat_events WHERE chat_id = ?",
                                            (chat_id,)).fetchone()
                self.conn.executemany("INSERT INTO chat_events VALUES (?, ?, ?, ?, ?)", [
                    (chat_id, last + i, kind, json.dumps(data, ensure_ascii=False), at or now_iso())
                    for i, (kind, data, at) in enumerate(items, 1)])
                self.conn.execute("UPDATE remote_reads SET pos = ? WHERE chat_id = ?", (pos, chat_id))
                self.conn.execute("COMMIT")
            except BaseException:
                self.conn.execute("ROLLBACK")
                raise

    def start_remote_read(self, chat_id: str, session_id: str, pos: int) -> None:
        self._exec("INSERT OR REPLACE INTO remote_reads VALUES (?, ?, ?)", (chat_id, session_id, pos))

    def remote_reads(self) -> dict[str, tuple[str, int]]:
        return {c: (s, p) for c, s, p in self._exec("SELECT chat_id, session_id, pos FROM remote_reads")}

    def end_remote_read(self, chat_id: str) -> None:
        self._exec("DELETE FROM remote_reads WHERE chat_id = ?", (chat_id,))

    def last_previews(self) -> dict[str, dict]:
        """会話 → 最後の発言 {"last_role", "last_preview"}（文がまだなければ両方 null）。
        前に見たところから後ろだけを、新しいほうから文のある1件が見つかるまで読む。"""
        out = {}
        for chat_id, last in self._exec("SELECT chat_id, MAX(seq) FROM chat_events GROUP BY chat_id"):
            seen, value = self._last.get(chat_id, (0, {"last_role": None, "last_preview": None}))
            before = last + 1
            while before > seen + 1:
                rows = self._exec("SELECT seq, kind, data FROM chat_events WHERE chat_id = ? AND seq > ? AND seq < ? "
                                  "ORDER BY seq DESC LIMIT 20", (chat_id, seen, before))
                if not rows:
                    break
                hit = next((p for _, k, d in rows if (p := event_preview(k, json.loads(d)))), None)
                if hit:
                    value = {"last_role": hit[0], "last_preview": hit[1]}
                    break
                before = rows[-1][0]
            self._last[chat_id] = (last, value)
            out[chat_id] = value
        return out

    def chat_events(self, chat_id: str, after: int = 0) -> list[dict]:
        rows = self._exec("SELECT seq, kind, data, at FROM chat_events WHERE chat_id = ? AND seq > ? ORDER BY seq",
                          (chat_id, after))
        return [{"seq": s, "kind": k, "data": json.loads(d), "at": a} for s, k, d, a in rows]
