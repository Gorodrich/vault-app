"""試験用の tmux の偽物（remote.py が使う分だけ）。

使い方: python fake_tmux.py <状態のフォルダ> -L <ソケット> <サブコマンド> …
窓は「状態のフォルダ/<名前>.json」（起動したコマンドを書く）で表す。コマンドに「URLなし」があれば、画面に URL を出さない。
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

state = Path(sys.argv[1])
state.mkdir(parents=True, exist_ok=True)
args = sys.argv[2:]
assert args[0] == "-L" and args[1] == "vault-app", args
sub, rest = args[2], args[3:]


def opt(name: str) -> str:
    return rest[rest.index(name) + 1]


if sub == "new-session":
    (state / f"{opt('-s')}.json").write_text(json.dumps({"cmd": rest[-1], "cwd": opt("-c")}), encoding="utf-8")
elif sub == "has-session":
    sys.exit(0 if (state / f"{opt('-t')}.json").exists() else 1)
elif sub == "capture-pane":
    w = state / f"{opt('-t')}.json"
    if not w.exists():
        print("can't find pane")
        sys.exit(1)
    print("Claude Code")
    if "URLなし" not in json.loads(w.read_text(encoding="utf-8"))["cmd"]:
        print("/remote-control is active · Continue here, on your phone, or at https://claude.ai/code/session_01TEST")
elif sub == "kill-session":
    (state / f"{opt('-t')}.json").unlink(missing_ok=True)
elif sub == "kill-server":
    for f in state.glob("*.json"):
        f.unlink()
else:
    print(f"unknown {sub}")
    sys.exit(2)
