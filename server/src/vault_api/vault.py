"""Vault の md を読み書きする。

台帳（50_運用/タスク.md）は、Vault の 90_システム/scripts/task_cards.py・status.py を import して使い、
読み方・書き方を API で書き直さない（requirements 5節）。日次ノートとプロジェクトのノートは、
routine_bot と同じ形で読み書きする。
"""
from __future__ import annotations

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
        raise ValueError("frontmatter がない")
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
        return self.diary_dir / f"{d:%Y}" / f"{d.isoformat()}.md"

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
        p = self.note_path(d)
        with self.lock, self.tc.file_lock(p):   # routine_bot の append_manual と同じロック
            self.ensure_note(d)
            text = read_text(p)
            text = set_fm_list(text, "plan", plan)
            text = set_fm_list(text, "hold", hold)
            p.write_text(text, encoding="utf-8")

    def append_manual(self, d: dt.date, lines: list[str]) -> None:
        """「## 手動」欄の末尾に足す（routine_bot の append_manual と同じ）。"""
        p = self.note_path(d)
        with self.lock, self.tc.file_lock(p):   # routine_bot の append_manual と同じロック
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
