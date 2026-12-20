"""試験用の偽の claude（相談の試験で claude_cmd にする）。発言の書き出しで振る舞いを変える。
- fail…: init の後、result を出さずに止まる
- sleep…: init の後、60秒待つ（止める試験）
- それ以外: ツールの呼び出し（Read）と長い結果、受け取った引数を JSON にした本文、result を出す
"""
import json
import os
import sys
import time
import uuid

args = sys.argv[1:]
if args[:2] == ["auth", "status"]:
    print("Login method: Claude Pro account")
    print("Sign-in ends: between 2026-12-21 and 2026-12-24 (2026-12-24T05:03:17.632Z)")
    sys.exit(0)
prompt = args[args.index("--") + 1]
sid = args[args.index("--resume") + 1] if "--resume" in args else str(uuid.uuid4())


def out(d):
    print(json.dumps(d, ensure_ascii=False), flush=True)


out({"type": "system", "subtype": "init", "session_id": sid, "cwd": os.getcwd()})
if prompt.startswith("fail"):
    print("boom", file=sys.stderr)
    sys.exit(1)
if prompt.startswith("sleep"):
    time.sleep(60)
out({"type": "assistant", "parent_tool_use_id": None, "session_id": sid,
     "message": {"content": [{"type": "tool_use", "id": "t1", "name": "Read", "input": {"file_path": "a.md"}}]}})
out({"type": "user", "session_id": sid, "tool_use_result": {"big": "y" * 100},
     "message": {"content": [{"type": "tool_result", "tool_use_id": "t1", "content": "x" * 30000}]}})
out({"type": "assistant", "parent_tool_use_id": None, "session_id": sid,
     "message": {"content": [{"type": "text", "text": json.dumps({"argv": args, "cwd": os.getcwd()}, ensure_ascii=False)}]}})
out({"type": "result", "subtype": "success", "is_error": False, "result": "ok", "session_id": sid})
