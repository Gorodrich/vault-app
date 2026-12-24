"""routine_bot への頼みごとの列（構築方針 決定事項43。requirements 7節の7・8）。

- 頼みは `<routine_dir>/requests.jsonl` に1行ずつ足す。`requests.jsonl.lock` を fcntl.flock の排他で取ってから追記する
  （routine_bot は同じロックを取って、30秒ごとに列を読んで空にする）。
- 種類:
  - diary: 夜の締めの日記の下書き。`{"kind":"diary","at","from":"app","day","req"}`。Bot が claude -p /diary を動かし、
    `<routine_dir>/results/<req>.json`（status: queued・running・done・error、day・started・finished・report・summary）に結果を書く。
    アプリからの diary の頼みは、その日の「締め済み」の印にもなる（Bot はその日の振り返りの DM と翌朝の催促を出さない）。
  - wake: アプリの起床。Bot は wake_btn と morning_done（活動日の切り替え）だけを進め、/today はまだ動かさない。
  - today: 朝の提案（/today）。朝の振り分けを終えたときと、本人が作り直すとき（redo）に頼む。結果は diary と同じ形。
    triaged は、その日の朝の振り分けが済んでいるか（済んでいれば plan を主にして提案を作る）。
  - sleep: アプリの就寝（sleep_btn。仮の睡眠時間に使う）。
  - organize: タスクの操作の理由。`{"kind":"organize","at","from":"app","action","id","reason","due"}`。
    Bot が受けた3分後に claude -p で関連の記録を整える。空の理由は足さない。
- Windows（メインPCでの試験）には fcntl がないので、ロックなしで書く。
"""
from __future__ import annotations

import contextlib
import json
import re
import time
from pathlib import Path

try:
    import fcntl
except ImportError:      # Windows
    fcntl = None

LOCK_TIMEOUT = 10        # 秒。取れなければ TimeoutError（write_op が 503 にする）
REQ_RE = re.compile(r"^[A-Za-z0-9_-]{1,64}$")

# API の操作 → Bot の語（routine_bot の organize の word。unset はアプリだけの語で、Bot が「期限を外した（期限なし）」と書く）
ACTIONS = {"done", "approve", "drop", "reopen", "reject", "later", "unset"}


class BotQueue:
    def __init__(self, routine_dir: Path | None):
        self.dir = routine_dir

    @property
    def available(self) -> bool:
        return self.dir is not None

    @contextlib.contextmanager
    def _lock(self):
        assert self.dir is not None
        if fcntl is None:
            yield
            return
        with open(self.dir / "requests.jsonl.lock", "a") as f:
            end = time.monotonic() + LOCK_TIMEOUT
            while True:
                try:
                    fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    break
                except BlockingIOError:
                    if time.monotonic() > end:
                        raise TimeoutError("requests.jsonl.lock が取れない") from None
                    time.sleep(0.05)
            try:
                yield
            finally:
                fcntl.flock(f, fcntl.LOCK_UN)

    def push(self, item: dict) -> None:
        if self.dir is None:
            raise RuntimeError("routine_bot の状態のフォルダが決まっていない")
        self.dir.mkdir(parents=True, exist_ok=True)
        line = json.dumps({**item, "from": "app"}, ensure_ascii=False)
        with self._lock():
            with open(self.dir / "requests.jsonl", "a", encoding="utf-8") as f:
                f.write(line + "\n")

    def diary(self, day: str, req: str, at: str) -> None:
        self.push({"kind": "diary", "at": at, "day": day, "req": req})

    def wake(self, day: str, req: str, at: str) -> None:
        self.push({"kind": "wake", "at": at, "day": day, "req": req})

    def today(self, day: str, req: str, at: str, triaged: bool, redo: bool) -> None:
        self.push({"kind": "today", "at": at, "day": day, "req": req, "triaged": triaged, "redo": redo})

    def sleep(self, req: str, at: str) -> None:
        self.push({"kind": "sleep", "at": at, "req": req})

    def organize(self, action: str, task_id: str, reason: str | None, at: str, due: str | None = None) -> None:
        """理由が空なら何もしない（routine_bot の ORGANIZE_EMPTY=False に合わせる）。"""
        if not (reason or "").strip() or self.dir is None:
            return
        assert action in ACTIONS, action
        self.push({"kind": "organize", "at": at, "action": action, "id": task_id, "reason": reason.strip(), "due": due})

    def result(self, req: str) -> dict | None:
        """Bot の結果。まだ受けていなければ None。req の形が違えば ValueError。"""
        if not REQ_RE.match(req):
            raise ValueError(req)
        if self.dir is None:
            return None
        try:
            return json.loads((self.dir / "results" / f"{req}.json").read_text(encoding="utf-8"))
        except FileNotFoundError:
            return None
