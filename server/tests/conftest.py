"""試験用の Vault を一時フォルダに作る。

台帳を扱う task_cards.py・status.py は Vault のものを使う（このリポジトリには写さない）。
置き場所は VAULT_API_TEST_SCRIPTS（既定はメインPCの Z: と obsidian の /opt/vault の順に探す）。見つからなければ試験を飛ばす。
タスクやプロジェクトは架空のもの。
"""
from __future__ import annotations

import os
import shutil
import sys
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from vault_api.config import Settings
from vault_api.main import create_app

SCRIPT_CANDIDATES = [os.environ.get("VAULT_API_TEST_SCRIPTS", ""), "Z:/90_システム/scripts", "/opt/vault/90_システム/scripts"]

TASKS = """---
type: 運用
updated: 2026-12-01
---
# タスク

## 未完了
- [ ] 期限切れのタスク。① 店に行く ② 買う 🆔 ovr001 📅 2026-12-10 #生活/買い物
- [ ] 近い期限 🆔 near01 📁 [[テスト計画]] 📅 2026-12-22
- [ ] 遠い期限 🆔 far001 📅 2027-03-01
- [ ] 開始済み 🆔 strt01 🛫 2026-12-18
- [ ] まだ開始前 🆔 futr01 🛫 2026-12-25 📅 2026-12-20
- [ ] 期限なし 🆔 nodue1 #サーバー/proxmox
- [ ] 返事待ち 🆔 wait01 〔待ち 2026-12-15: 田中・見積もり〕 📅 2026-12-17
- [ ] 返事待ちで候補あり 🆔 wait02 〔待ち 2026-12-16: 鈴木・資料〕 〔待ち解除候補 2026-12-18: 鈴木さんからメール〕
- [ ] 次の一手 🆔 nxt001 📁 [[テスト計画]]
- [ ] 完了候補あり 🆔 cand01 〔完了候補 2026-12-18: メールで確認〕 📅 2026-12-23
- [x] 未完了の節に残った済み 🆔 old001 ✅ 2026-12-01

## 完了
- [x] 済んだもの 🆔 done01 📁 [[テスト計画]] ✅ 2026-12-05
"""

PROJECT = """---
type: プロジェクト
group: Vault・AI秘書
summary: 試験用のプロジェクト
status: 進行中
deadline: 2027-01-31
next: 次の一手を進める（🆔 nxt001）
current_updated: 2026-12-18
---

# 目的・完了条件
- 試験

# 現状
<!-- コメントは出さない -->
試験用の現状の文。

# 締切・マイルストーン
| 日付 | 内容 | 状態 |
|---|---|---|
| 2026-12-22 | 近い期限（🆔 near01） | 未 |
| 2026-12-01 | 最初の区切り | 済 |

# 次の一手
- 近い期限のタスクを片付ける
"""

DONE_PROJECT = PROJECT.replace("status: 進行中", "status: 完了").replace("試験用のプロジェクト", "終わったもの")

RESEARCH = """---
type: 相談
project: "[[テスト計画]]"
status: 対応中
updated: 2026-12-12
summary: 試験用の相談記録
---
本文
"""

TAG_DICT = """# タグ辞書

## group

説明。

| 値 | 範囲 | タスクを補うタグ |
|---|---|---|
| DS鯖の運営 | 運営 | `#サーバー/*` `#マイクラ/*` |
| Vault・AI秘書 | Vault | `#システム` |
| 生活 | 生活 | `#生活/*` |
| PC・ツール | PC | `#技術/*`（上で当たらないもの） |

## 本文フラグ
"""

TEMPLATE = """---
type: 日記
created: {{date:YYYY-MM-DD}}
updated: {{date:YYYY-MM-DD}}
mood:
plan: []
hold: []
---

## 自動
<!-- /today でClaudeが書く欄 -->

## 日記
<!-- Claude がまとめる欄 -->

## 手動
<!-- ここに1行1項目で書く -->
"""

# 2026-12-18 は plan・hold のキーがない日次ノート（テンプレートの変更前に作られたもの。requirements 8節）
NOTE_1218 = """---
type: 日記
created: 2026-12-18
updated: 2026-12-18
mood:
---

## 自動
<!-- /today でClaudeが書く欄 -->
### 予定
- 試験の予定

## 手動
<!-- ここに1行1項目で書く -->
09:00 一言 #処理済み
10:00 二言
"""


def _scripts_dir() -> Path | None:
    for c in SCRIPT_CANDIDATES:
        if c and (Path(c) / "task_cards.py").exists() and (Path(c) / "status.py").exists():
            return Path(c)
    return None


@pytest.fixture
def vault_dir(tmp_path: Path) -> Path:
    src = _scripts_dir()
    if src is None:
        pytest.skip("Vault の task_cards.py・status.py が見つからない（VAULT_API_TEST_SCRIPTS で指定する）")
    root = tmp_path / "vault"
    scripts = root / "90_システム" / "scripts"
    scripts.mkdir(parents=True)
    for name in ("task_cards.py", "status.py"):
        shutil.copy(src / name, scripts / name)
    files = {
        "50_運用/タスク.md": TASKS,
        "50_運用/プロジェクト/テスト計画.md": PROJECT,
        "50_運用/プロジェクト/終わった計画.md": DONE_PROJECT,
        "30_調査/2026/2026-12-10_試験の相談.md": RESEARCH,
        "90_システム/タグ辞書.md": TAG_DICT,
        "90_システム/テンプレート/日次ノート.md": TEMPLATE,
        "10_メモ/日記/2026/12/2026-12-18.md": NOTE_1218,
    }
    for rel, text in files.items():
        p = root / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text, encoding="utf-8")
    (root / "50_運用" / "アーカイブ").mkdir()
    return root


@pytest.fixture
def settings(vault_dir: Path, tmp_path: Path) -> Settings:
    # tmux は偽物にする（常駐機で試験を流しても、動いている API の tmux を触らないように）
    return Settings(vault_dir=vault_dir, state_dir=tmp_path / "state", team_domain=None, aud=None,
                    auth_disabled=True, read_only=False, routine_dir=tmp_path / "routine-bot",
                    claude_projects=tmp_path / "claude-projects",
                    tmux_cmd=(sys.executable, str(Path(__file__).with_name("fake_tmux.py")), str(tmp_path / "tmux")))


@pytest.fixture
def client(settings: Settings) -> TestClient:
    return TestClient(create_app(settings))


def ledger(vault_dir: Path) -> str:
    return (vault_dir / "50_運用" / "タスク.md").read_text(encoding="utf-8")
