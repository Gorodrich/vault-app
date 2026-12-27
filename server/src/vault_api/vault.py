"""Vault の md を読み書きする。

台帳（50_運用/タスク.md）は、Vault の 90_システム/scripts/task_cards.py・status.py を import して使い、
読み方・書き方を API で書き直さない（requirements 5節）。日次ノートとプロジェクトのノートは、
routine_bot と同じ形で読み書きする。
"""
from __future__ import annotations

import contextlib
import datetime as dt
import importlib.util
import os
import re
import sys
import threading
from dataclasses import dataclass
from pathlib import Path

FM_RE = re.compile(r"\A---\r?\n(.*?)\r?\n---\r?\n", re.S)
COMMENT_RE = re.compile(r"<!--.*?-->", re.S)
AUTO_RE = re.compile(r"^## 自動[ \t]*\r?\n(.*?)(?=^## |\Z)", re.S | re.M)
DIARY_RE = re.compile(r"^## 日記[ \t]*\r?\n(.*?)(?=^## |\Z)", re.S | re.M)
NOTE_TIME_RE = re.compile(r"^(\d{1,2}:\d{2})[ \t]+(.*)$")
DONE_FLAG = "#処理済み"   # status.DONE_FLAG と同じ。diary スキルが反映した項目の1行目の末尾に付ける
HABIT_KEYS = ("wake", "bedtime", "sleep", "exercise", "study_h", "mood")   # status.HABITS と同じ順
FALSE_WORDS = ("false", "no", "0", "いいえ", "×")   # status.TRUE_WORDS の反対
# API が手動欄に足す習慣の値の訂正の行（diary スキルの形。構築方針 決定事項42）
HABIT_FIX_LABELS = {"wake": "起床", "bedtime": "就寝", "mood": "気分", "exercise": "運動", "study_h": "勉強"}
FIX_RE = re.compile(r"^\d{1,2}:\d{2}[ \t]+訂正:[ \t]*(起床|就寝|気分|運動|勉強)[ \t]+\S+$")
CURRENT_RE = re.compile(r"^# 現状[ \t]*\r?\n(.*?)(?=^# |\Z)", re.S | re.M)
MILESTONE_SECTION_RE = re.compile(r"^# 締切・マイルストーン[ \t]*\r?\n(.*?)(?=^# |\Z)", re.S | re.M)
GROUP_SECTION_RE = re.compile(r"^## group[ \t]*\r?\n(.*?)(?=^## |\Z)", re.S | re.M)
PROJECT_LINK_RE = re.compile(r"\[\[([^\]|#]+)(?:\|[^\]]+)?\]\]")
TASK_ID_RE = re.compile(r"^[A-Za-z0-9_-]+$")
OTHER_GROUP = "その他"


def _load_module(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"{path} を読み込めない")
    mod = importlib.util.module_from_spec(spec)
    sys.modules[name] = mod   # dataclass が自分のモジュールを sys.modules で探すため
    spec.loader.exec_module(mod)
    return mod


def read_text(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def fm_list(text: str, key: str) -> list[str]:
    """frontmatter の key の一覧（`key: [a, b]` か、字下げした `- a` の行）。キーがなければ空。"""
    m = FM_RE.match(text)
    if not m:
        return []
    lines = m.group(1).splitlines()
    for i, line in enumerate(lines):
        km = re.match(rf"^{re.escape(key)}:[ \t]*(.*)$", line)
        if not km:
            continue
        v = km.group(1).strip()
        if v.startswith("["):
            items = v.strip("[]").split(",")
        elif v:
            items = [v]
        else:
            items = []
            for nxt in lines[i + 1:]:
                bm = re.match(r"^[ \t]+-[ \t]*(.*)$", nxt)
                if not bm:
                    break
                items.append(bm.group(1))
        return [x.strip().strip("'\"") for x in items if x.strip().strip("'\"")]
    return []


def set_fm_list(text: str, key: str, values: list[str]) -> str:
    """frontmatter の key を `key: [a, b]` に置き換える（なければ末尾に足す）。"""
    m = FM_RE.match(text)
    if not m:
        raise ValueError("frontmatter がありません")
    new_line = f"{key}: [{', '.join(values)}]"
    lines = m.group(1).split("\n")
    out, i, found = [], 0, False
    while i < len(lines):
        line = lines[i]
        if not found and re.match(rf"^{re.escape(key)}:", line):
            found = True
            out.append(new_line)
            i += 1
            while i < len(lines) and re.match(r"^[ \t]+-", lines[i]):   # 字下げの一覧は捨てる
                i += 1
            continue
        out.append(line)
        i += 1
    if not found:
        out.append(new_line)
    return text[:m.start(1)] + "\n".join(out) + text[m.end(1):]


def fm_scalar(text: str, key: str) -> str:
    """frontmatter の key の値（引用符は外す）。キーがない・空なら ""。"""
    m = FM_RE.match(text)
    if not m:
        return ""
    km = re.search(rf"^{re.escape(key)}:[ \t]*(.*)$", m.group(1), re.M)
    return km.group(1).strip().strip("'\"") if km else ""


def set_fm_scalar(text: str, key: str, value: str) -> str:
    """frontmatter の key を `key: value` に置き換える（なければ末尾に足す）。value は書く形のまま（"" で空にする）。"""
    m = FM_RE.match(text)
    if not m:
        raise ValueError("frontmatter がありません")
    new_line = f"{key}: {value}" if value != "" else f"{key}:"
    lines = m.group(1).split("\n")
    for i, line in enumerate(lines):
        if re.match(rf"^{re.escape(key)}:", line):
            lines[i] = new_line
            break
    else:
        lines.append(new_line)
    return text[:m.start(1)] + "\n".join(lines) + text[m.end(1):]


@dataclass
class ManualEntry:
    """「## 手動」欄の1項目（diary スキルの「項目の単位」: 字下げのない空でない行＋すぐ下の字下げした続きの行）。"""
    index: int        # 手動欄の中での順番（0から）
    start: int        # ノート全体の行番号（0から）
    end: int          # 最後の行の次の行番号
    lines: list[str]

    @property
    def processed(self) -> bool:
        return self.lines[0].rstrip().endswith(DONE_FLAG)

    @property
    def raw(self) -> str:
        """照合に使う形。#処理済み は外す（API が読んでからアプリが直すまでの間に diary が付けても食い違いにしない）。"""
        first = self.lines[0].rstrip()
        if first.endswith(DONE_FLAG):
            first = first[: -len(DONE_FLAG)].rstrip()
        return "\n".join([first] + [l.rstrip() for l in self.lines[1:]])

    def view(self) -> dict:
        first = self.raw.split("\n")[0]
        tm = NOTE_TIME_RE.match(first)
        time, head = (tm.group(1), tm.group(2)) if tm else (None, first)
        rest = [l.strip() for l in self.lines[1:] if l.strip()]
        return {"index": self.index, "time": time, "text": "\n".join([head] + rest),
                "processed": self.processed, "raw": self.raw}


def manual_entries(text: str) -> list[ManualEntry]:
    """「## 手動」欄の項目と、ノートの中の位置。コメント（<!-- -->）と見出しの行は項目にしない。"""
    lines = text.split("\n")
    try:
        head = next(i for i, l in enumerate(lines) if re.match(r"^## 手動[ \t]*\r?$", l))
    except StopIteration:
        return []
    out: list[ManualEntry] = []
    in_comment = False
    i = head + 1
    while i < len(lines):
        line = lines[i].rstrip("\r")
        if line.startswith("## "):
            break
        if in_comment:
            in_comment = "-->" not in line
            i += 1
            continue
        if line.lstrip().startswith("<!--"):
            in_comment = "-->" not in line
            i += 1
            continue
        if not line.strip() or line.startswith("#") and re.match(r"^#{1,6} ", line):
            i += 1
            continue
        if line[0].isspace():   # 続きの行。前の項目がなければ（欄の先頭の字下げ）飛ばす
            if out and out[-1].end == i:
                out[-1].lines.append(line)
                out[-1].end = i + 1
            i += 1
            continue
        out.append(ManualEntry(len(out), i, i + 1, [line]))
        i += 1
    return out


def _drop_trailing_fixes(text: str, labels: set[str]) -> tuple[str, set[str]]:
    """手動欄の末尾に続く、反映前の習慣の値の訂正の行（API が足したもの）のうち、labels のものを消す。

    返り値: (消した後の本文, 行を消した名前)。
    """
    lines = text.split("\n")
    drop: list[ManualEntry] = []
    dropped: set[str] = set()
    for e in reversed(manual_entries(text)):
        m = FIX_RE.match(e.raw)
        if e.processed or len(e.lines) > 1 or not m:
            break
        if m.group(1) in labels:
            drop.append(e)
            dropped.add(m.group(1))
    for e in drop:   # 後ろから消すので、前の項目の行番号はずれない
        del lines[e.start:e.end]
    return "\n".join(lines), dropped


def entry_lines(time: str | None, body: str) -> list[str]:
    """本文（複数行あり）を手動欄の行にする。2行目以降は字下げ（POST notes と同じ）。"""
    parts = [l.rstrip() for l in body.splitlines() if l.strip()]
    if not parts:
        raise ValueError("本文が空です")
    first = f"{time} {parts[0]}" if time else parts[0]
    return [first] + [f"  {l.strip()}" for l in parts[1:]]


def section_body(regex: re.Pattern, text: str) -> str:
    m = regex.search(text)
    return COMMENT_RE.sub("", m.group(1)).strip() if m else ""


@dataclass
class Project:
    name: str
    group: str
    summary: str
    next: str
    deadline: str
    current: str
    current_updated: str
    milestones: list[dict]


class Vault:
    _seq = 0

    def __init__(self, root: Path):
        if os.name == "nt" and not sys.flags.utf8_mode:
            # task_cards.py は read_text() を文字コードの指定なしで呼ぶ。Windows の既定（cp932）では読めない
            raise RuntimeError("Windows では環境変数 PYTHONUTF8=1 を付けて動かす")
        self.root = Path(root)
        scripts = self.root / "90_システム" / "scripts"
        Vault._seq += 1
        self.tc = _load_module(f"_vault_task_cards_{Vault._seq}", scripts / "task_cards.py")
        self.st = _load_module(f"_vault_status_{Vault._seq}", scripts / "status.py")
        # API の中での読み書きを1本にする。Vault のほかのプロセス（routine_bot など）とは、
        # task_cards.file_lock のファイルロックで排他にする（構築方針 決定事項41。台帳は task_cards の関数の中で取る）
        self.lock = threading.RLock()
        self.diary_dir = self.root / "10_メモ" / "日記"
        self.template = self.root / "90_システム" / "テンプレート" / "日次ノート.md"
        self.tag_dict = self.root / "90_システム" / "タグ辞書.md"
        self.project_dir = self.root / "50_運用" / "プロジェクト"
        self.research_dir = self.root / "30_調査"

    # ---------- タスク ----------
    def tasks(self):
        """(台帳のタスク, アーカイブのタスク)。task_cards.Task の一覧。"""
        with self.lock:
            return self.tc.load_tasks()

    def find_task(self, task_id: str):
        ledger, archived = self.tasks()
        for t in ledger:
            if t.id == task_id:
                return t, False
        for t in archived:
            if t.id == task_id:
                return t, True
        return None, False

    # ---------- 日次ノート ----------
    def note_path(self, d: dt.date) -> Path:
        """置き場所は Vault の status.py が決める（日記/YYYY/MM/。前の 日記/YYYY/ にだけあれば、そちら。構築方針 決定事項46）。"""
        return self.st.diary_path(d)

    @contextlib.contextmanager
    def _note_locked(self, d: dt.date):
        """日次ノートを読んで書き戻す間のロック（routine_bot の append_manual と同じ）。ノートのパスを渡す。
        ロックを待つ間にノートが移されていたら、新しい場所で取り直す。"""
        with self.lock:
            while True:
                p = self.note_path(d)
                with self.tc.file_lock(p):
                    if self.note_path(d) == p:
                        yield p
                        return

    def read_note(self, d: dt.date) -> str | None:
        p = self.note_path(d)
        with self.lock:
            return read_text(p) if p.exists() else None

    def ensure_note(self, d: dt.date) -> Path:
        """日次ノートがなければテンプレートから作る（routine_bot の append_manual と同じ作り方）。"""
        p = self.note_path(d)
        if not p.exists():
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(read_text(self.template).replace("{{date:YYYY-MM-DD}}", d.isoformat()), encoding="utf-8")
        return p

    def plan_hold(self, d: dt.date) -> tuple[list[str], list[str]]:
        text = self.read_note(d)
        if text is None:
            return [], []
        return fm_list(text, "plan"), fm_list(text, "hold")

    def write_plan_hold(self, d: dt.date, plan: list[str], hold: list[str]) -> None:
        with self._note_locked(d) as p:
            self.ensure_note(d)
            text = read_text(p)
            text = set_fm_list(text, "plan", plan)
            text = set_fm_list(text, "hold", hold)
            p.write_text(text, encoding="utf-8")

    def append_manual(self, d: dt.date, lines: list[str]) -> None:
        """「## 手動」欄の末尾に足す（routine_bot の append_manual と同じ）。"""
        with self._note_locked(d) as p:
            self.ensure_note(d)
            text = read_text(p)
            if "## 手動" not in text:
                text = text.rstrip("\n") + "\n\n## 手動\n"
            text = text.rstrip("\n") + "\n" + "\n".join(lines) + "\n"
            p.write_text(text, encoding="utf-8")

    def manual_items(self, d: dt.date) -> list[str]:
        text = self.read_note(d)
        return self.st.manual_items(text) if text else []

    def auto_section(self, d: dt.date) -> str:
        text = self.read_note(d)
        return section_body(AUTO_RE, text) if text else ""

    # ---------- 日記（requirements 2節の日記タブ） ----------
    def diary_parts(self, d: dt.date) -> dict | None:
        """日次ノートの日記に使う部分。ノートがなければ None。"""
        text = self.read_note(d)
        if text is None:
            return None
        return {
            "summary": fm_scalar(text, "summary"),
            "habits": {k: fm_scalar(text, k) for k in HABIT_KEYS},
            "diary": section_body(DIARY_RE, text),
            "notes": [e.view() for e in manual_entries(text)],
        }

    def change_note(self, d: dt.date, index: int, raw: str, new_lines: list[str] | None) -> tuple[str, dict | None]:
        """手動欄の index 番目の項目を new_lines に置き換える（None なら消す）。

        返り値: ("ok", 書いた後の項目) / ("missing", None) / ("changed", 今の項目) / ("processed", 今の項目)。
        raw（読んだときの形）と今の形が違えば書かない（ほかで書き換えられた）。消すのは反映前の項目だけ。
        """
        with self._note_locked(d) as p:
            if not p.exists():
                return "missing", None
            text = read_text(p)
            entries = manual_entries(text)
            if index >= len(entries):
                return "missing", None
            e = entries[index]
            if e.raw != raw:
                return "changed", e.view()
            if new_lines is None and e.processed:
                return "processed", e.view()
            lines = text.split("\n")
            lines[e.start:e.end] = new_lines or []
            p.write_text("\n".join(lines), encoding="utf-8")
            if new_lines is None:
                return "ok", None
            return "ok", manual_entries("\n".join(lines))[index].view()

    def write_habits(self, d: dt.date, values: dict[str, str],
                     fixes: list[tuple[str, str, bool]] | None = None) -> tuple[dict[str, str], list[str]]:
        """frontmatter の習慣の値を書く（values は書く形の文字列。"" で空にする）。

        fixes は (名前, 「HH:MM 訂正: 気分 4」の行, 消したか)。同じロックの中で「## 手動」欄を直す（構築方針 決定事項42）:
        - 手動欄の末尾に続いている、反映前の同じ名前の訂正の行は消す（勉強の −／＋ を続けて押しても行が増えないように。
          diary は下の訂正を使うので、消しても結果は同じ）。
        - 直したときは、そのあと行を足す。消したときは、消せる行があればそれだけにして足さない（diary が計算する値に戻る）。
          なければ「訂正: 〜 空」を足す（2026-12-20 本人の案A・論点6）。
        返り値: (書いた後の習慣の値, 足した行)。
        """
        with self._note_locked(d) as p:
            self.ensure_note(d)
            text = read_text(p)
            for k, v in values.items():
                text = set_fm_scalar(text, k, v)
            added: list[str] = []
            if fixes:
                text, dropped = _drop_trailing_fixes(text, {label for label, _, _ in fixes})
                added = [line for label, line, cleared in fixes if not (cleared and label in dropped)]
                if added:
                    if "## 手動" not in text:
                        text = text.rstrip("\n") + "\n\n## 手動\n"
                    text = text.rstrip("\n") + "\n" + "\n".join(added) + "\n"
            p.write_text(text, encoding="utf-8")
            return {k: fm_scalar(text, k) for k in HABIT_KEYS}, added

    # ---------- group ----------
    def group_rules(self) -> list[tuple[str, list[str]]]:
        """タグ辞書の「## group」表の (値, 補うタグの一覧)。表の順に当てる。"""
        if not self.tag_dict.exists():
            return []
        body = section_body(GROUP_SECTION_RE, read_text(self.tag_dict))
        rules = []
        for line in body.splitlines():
            cells = [c.strip() for c in line.strip().strip("|").split("|")]
            if len(cells) < 3 or cells[0] in ("値", "") or set(cells[0]) <= set("-: "):
                continue
            rules.append((cells[0], re.findall(r"`(#[^`]+)`", cells[2])))
        return rules

    @staticmethod
    def tag_matches(tag: str, pattern: str) -> bool:
        if pattern.endswith("/*"):
            base = pattern[:-2]
            return tag == base or tag.startswith(base + "/")
        return tag == pattern

    def group_of(self, task, project_groups: dict[str, str], rules) -> str:
        """📁 のプロジェクトの group → タグ → その他（タグ辞書の「## group」の決まり）。"""
        if task.project and task.project in project_groups:
            return project_groups[task.project]
        for name, patterns in rules:
            if any(self.tag_matches(tag, p) for tag in task.tags for p in patterns):
                return name
        return OTHER_GROUP

    # ---------- プロジェクト ----------
    def projects(self) -> list[Project]:
        out = []
        fm = self.st.fm_value
        for p in sorted(self.project_dir.glob("*.md")):
            text = read_text(p)
            if fm(text, "type") != "プロジェクト" or fm(text, "status") != "進行中":
                continue
            out.append(Project(
                name=p.stem,
                group=fm(text, "group") or OTHER_GROUP,
                summary=fm(text, "summary"),
                next=fm(text, "next"),
                deadline=fm(text, "deadline"),
                current=section_body(CURRENT_RE, text),
                current_updated=fm(text, "current_updated"),
                milestones=self._milestones(text),
            ))
        return out

    def project_groups(self) -> dict[str, str]:
        """プロジェクト名 → group（進行中でないものも含む。タスクの group を補うため）。"""
        out = {}
        for p in sorted(self.project_dir.glob("*.md")):
            g = self.st.fm_value(read_text(p), "group")
            if g:
                out[p.stem] = g
        return out

    def _milestones(self, text: str) -> list[dict]:
        out = []
        for line in section_body(MILESTONE_SECTION_RE, text).splitlines():
            m = self.st.ROW_RE.match(line.strip())
            if not m:
                continue
            cells = [c.strip() for c in m.group(2).split("|")]
            state = cells[1] if len(cells) > 1 else ""
            out.append({"date": m.group(1), "content": cells[0], "state": state,
                        "done": state.startswith(self.st.MILESTONE_DONE)})
        return out

    def research_updates(self) -> dict[str, list[dict]]:
        """プロジェクト名 → 相談記録（frontmatter の project: "[[名前]]"）の一覧。"""
        out: dict[str, list[dict]] = {}
        if not self.research_dir.is_dir():
            return out
        fm = self.st.fm_value
        for p in self.research_dir.rglob("*.md"):
            text = read_text(p)
            m = PROJECT_LINK_RE.fullmatch(fm(text, "project"))
            if m:
                out.setdefault(m.group(1).strip(), []).append(
                    {"name": p.stem, "status": fm(text, "status"), "updated": fm(text, "updated"),
                     "summary": fm(text, "summary")})
        return out
