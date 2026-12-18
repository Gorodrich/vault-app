"""開発用: 常時稼働機の Vault（メインPCでは Z:）から、API が読むファイルだけを一時フォルダへ写す。

元は読むだけで、書き込まない（Z: は読むだけの決まり。requirements 5節）。写しには個人の記録が入るので、
リポジトリの中には作らない。

  python scripts/dev_snapshot.py <写し先>  [--from Z:/]
"""
from __future__ import annotations

import argparse
import shutil
from pathlib import Path

ITEMS = [
    "50_運用/タスク.md",
    "50_運用/アーカイブ",
    "50_運用/プロジェクト",
    "10_メモ/日記",
    "30_調査",
    "90_システム/タグ辞書.md",
    "90_システム/テンプレート/日次ノート.md",
    "90_システム/scripts/task_cards.py",
    "90_システム/scripts/status.py",
]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("dest", type=Path)
    ap.add_argument("--from", dest="src", type=Path, default=Path("Z:/"))
    a = ap.parse_args()
    repo = Path(__file__).resolve().parents[2]
    if a.dest.resolve().is_relative_to(repo):
        raise SystemExit("写し先をリポジトリの中にしない（個人の記録が入る）")
    for rel in ITEMS:
        s, d = a.src / rel, a.dest / rel
        if not s.exists():
            print(f"ない: {rel}")
            continue
        d.parent.mkdir(parents=True, exist_ok=True)
        if s.is_dir():
            shutil.copytree(s, d, dirs_exist_ok=True, ignore=shutil.ignore_patterns("__pycache__", ".*"))
        else:
            shutil.copy2(s, d)
    print(f"写した: {a.dest}")


if __name__ == "__main__":
    main()
