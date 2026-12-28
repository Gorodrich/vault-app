"""試験用の偽の agy（agy_cmd にする）。標準入力の1行を読み、本人の発言の書き出しで振る舞いを変える。
- fail…: 何も出さずに exit 1 / bad…: status が ERROR / denied…: SUCCESS だが本文なし（理由は標準エラー）
- refused…: 本文の後に断られる（標準エラーは空、denied_actions つき）
- sleep…: 本文を途中まで出して60秒待つ
- それ以外: 作業と、受け取ったものを JSON にした本文（断片に分ける）
会話の番号は --conversation があればそれ、なければ conv-1。
"""
import json
import os
import sys
import time

args = sys.argv[1:]
lines = sys.stdin.buffer.read().decode("utf-8").splitlines()   # 閉じられるまで待つ
content = json.loads(lines[0])["message"]["content"]
said = content.split("本人の発言:\n", 1)[1]
cid = args[args.index("--conversation") + 1] if "--conversation" in args else "conv-1"


def out(event, body, **top):
    print(json.dumps({"event": event, **top, event: body}, ensure_ascii=False), flush=True)


def step(i, state, kind, owner=cid, **kw):
    out("step_update", {"conversation_id": owner, "step_index": i, "state": state, "step_type": kind, **kw})


def result(status, response, **kw):
    out("result", {"conversation_id": cid, "status": status, "response": response, **kw})
    sys.exit(0 if status == "SUCCESS" else 1)


if said.startswith("fail"):
    print("boom", file=sys.stderr)
    sys.exit(1)
out("init", {"cwd": os.getcwd()}, conversation_id=cid)
step(0, "DONE", "user_input")
if said.startswith("bad"):
    result("ERROR", "", error="model is not recognized")
if said.startswith("denied"):
    print("permission denied: run_command(rm)", file=sys.stderr)
    result("SUCCESS", "")
if said.startswith("refused"):
    rm = {"name": "run_command", "parameters": {"CommandLine": "rm a.md"}}
    step(1, "DONE", "agent_response", text_delta="これから消します。\n")
    step(2, "ACTIVE", "tool", tool_name="run_command", tool_info=rm)
    step(2, "ERROR", "tool", tool_name="run_command", tool_info={**rm, "error": {"type": "TOOL_ERROR", "message": "denied"}})
    result("SUCCESS", "これから消します。\n", denied_actions=[{"action": "command", "display_name": "Bash"}])
if said.startswith("sleep"):
    step(1, "ACTIVE", "agent_response", text_delta="ここまで")
    time.sleep(60)
step(1, "DONE", "agent_response")   # 本文のない返事
run = {"name": "run_command", "parameters": {"CommandLine": "ls"}}
step(2, "ACTIVE", "tool", tool_name="run_command")               # 引数がまだない
step(2, "ACTIVE", "tool", tool_name="run_command", tool_info=run)
step(9, "DONE", "agent_response", owner="sub-1", text_delta="サブエージェントの文")
step(2, "DONE", "tool", tool_name="run_command", tool_info={**run, "output": "x" * 30000})
step(3, "ERROR", "tool", tool_name="read_file", tool_info={
    "name": "read_file", "parameters": {"Path": "a.md"}, "error": {"type": "NOT_FOUND", "message": "ない"}})
step(4, "DONE", "tool", tool_name="new_tool", tool_info={"name": "new_tool", "parameters": {"Query": "q"}, "output": {"n": 1}})
text = json.dumps({"argv": args, "cwd": os.getcwd(), "content": content, "lines": len(lines)}, ensure_ascii=False)
step(5, "ACTIVE", "agent_response", text_delta=text[:7])
step(5, "ACTIVE", "agent_response", text_delta=text[7:20])
step(5, "DONE", "agent_response", text_delta=text[20:])
result("SUCCESS", text)
