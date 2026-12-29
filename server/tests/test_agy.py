"""相談の相手に Gemini（agy）を選んだとき（requirements 4.60）の試験。agy は偽物（fake_agy.py）にする。"""
from __future__ import annotations

import dataclasses
import json
import sqlite3
import sys
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from vault_api.chat_runner import MODELS
from vault_api.db import Db
from vault_api.main import create_app

from .test_chats import FAKE, events, wait_until

FAKE_AGY = Path(__file__).with_name("fake_agy.py")


@pytest.fixture
def gc(settings):
    s = dataclasses.replace(settings, claude_cmd=(sys.executable, str(FAKE)), agy_cmd=(sys.executable, str(FAKE_AGY)))
    with TestClient(create_app(s)) as c:
        yield c


def ask(gc, text, **kw) -> dict:
    r = gc.post("/v1/chats", json={"text": text, "agent": "gemini", **kw})
    assert r.status_code == 201
    return r.json()["chat"]


def blocks(evs) -> list[dict]:
    return [b for e in evs if e["event"] == "claude" for b in e["data"]["data"]["message"]["content"]]


def test_gemini_output_is_kept_in_the_claude_shape(gc, vault_dir):
    chat = ask(gc, "- 箇条書き\n2行目")
    assert chat["agent"] == "gemini"
    evs = events(gc, chat["id"])
    assert evs[0]["data"]["data"] == {"text": "- 箇条書き\n2行目"}      # 画面に出すのは本人の文だけ
    assert evs[-1]["data"]["data"] == {"status": "done", "detail": None}
    b = blocks(evs)
    assert [x["type"] for x in b] == ["tool_use", "tool_result"] * 3 + ["text"]
    assert (b[0]["name"], b[0]["input"]) == ("Bash", {"command": "ls"})
    assert b[1]["tool_use_id"] == b[0]["id"] and not b[1]["is_error"] and len(b[1]["content"]) < 21_000
    assert (b[2]["name"], b[2]["input"]) == ("Read", {"file_path": "a.md"})
    assert b[3]["is_error"] and b[3]["content"] == "ない"
    assert (b[4]["name"], b[4]["input"], b[5]["content"]) == ("new_tool", {"Query": "q"}, '{"n": 1}')
    got = json.loads(b[-1]["text"])
    assert got["argv"] == ["--model", "gemini-4-neon-high", "--input-format", "stream-json", "--output-format", "stream-json"]
    assert Path(got["cwd"]) == vault_dir and got["lines"] == 1
    assert got["content"].endswith("本人の発言:\n- 箇条書き\n2行目")
    assert f"いまの活動日は {gc.app.state.ctx.settings.current_day().isoformat()}" in got["content"]
    row = gc.get("/v1/chats").json()["chats"][0]
    assert (row["agent"], row["session_id"], row["last_role"]) == ("gemini", "conv-1", "assistant")


def test_gemini_resumes_and_ids_do_not_repeat(gc):
    chat = ask(gc, "どう進める？", task_id="near01")
    first = blocks(events(gc, chat["id"]))
    assert "🆔 near01" in json.loads(first[-1]["text"])["content"]
    assert gc.post(f"/v1/chats/{chat['id']}/messages", json={"text": "続き"}).status_code == 202
    both = blocks(events(gc, chat["id"]))
    got = json.loads(both[-1]["text"])
    assert got["argv"][-2:] == ["--conversation", "conv-1"] and "いまの活動日は" in got["content"]
    ids = [b["id"] for b in both if b["type"] == "tool_use"]
    assert len(ids) == 6 == len(set(ids))


@pytest.mark.parametrize("text, words", [
    ("fail", ["Gemini が回答を完了せず", "exit 1", "boom"]),
    ("bad", ["model is not recognized"]),
    ("refused", ["許可のない操作（Bash）で止まりました"]),
    ("denied", ["Gemini の回答が空でした", "permission denied"]),
])
def test_gemini_failures(gc, text, words):
    chat = ask(gc, text)
    end = events(gc, chat["id"])[-1]["data"]["data"]
    assert end["status"] == "error" and all(w in end["detail"] for w in words)


def test_gemini_stop_keeps_the_text_and_can_go_on(gc):
    chat = ask(gc, "sleep")
    wait_until(lambda: gc.app.state.ctx.db.chat(chat["id"])["session_id"])
    assert gc.post(f"/v1/chats/{chat['id']}/stop").json()["stopped"] is True
    evs = events(gc, chat["id"])
    assert evs[-1]["data"]["data"]["status"] == "stopped"
    assert all(b["text"] == "ここまで" for b in blocks(evs))
    gc.post(f"/v1/chats/{chat['id']}/messages", json={"text": "続き"})
    evs = events(gc, chat["id"])
    assert evs[-1]["data"]["data"]["status"] == "done"
    assert json.loads(blocks(evs)[-1]["text"])["argv"][-1] == "conv-1"


def test_agent_choice(gc):
    chat = ask(gc, "外では続けない")
    events(gc, chat["id"])
    r = gc.post(f"/v1/chats/{chat['id']}/remote")
    assert r.status_code == 409 and "Gemini" in r.json()["detail"]
    old = gc.post("/v1/chats", json={"text": "前の版のアプリ"}).json()["chat"]
    assert old["agent"] == "claude"
    assert any(e["data"]["data"].get("type") == "result" for e in events(gc, old["id"]))     # 偽の claude が動いた
    assert gc.post("/v1/chats", json={"text": "x", "agent": "gpt"}).status_code == 422


@pytest.mark.parametrize("agent, model", [(a, m) for a, ms in MODELS.items() for m in ms])
def test_chosen_model_is_used_for_every_turn(gc, agent, model):
    chat = gc.post("/v1/chats", json={"text": "a", "agent": agent, "model": model}).json()["chat"]
    assert chat["model"] == model
    events(gc, chat["id"])
    gc.post(f"/v1/chats/{chat['id']}/messages", json={"text": "続き"})
    evs = events(gc, chat["id"])
    said = [b["text"] for e in evs if e["event"] == "claude" and e["data"]["data"].get("type") == "assistant"
            for b in e["data"]["data"]["message"]["content"] if b["type"] == "text"]
    argvs = [json.loads(t)["argv"] for t in said]
    assert len(argvs) == 2 and all(a[a.index("--model") + 1] == model for a in argvs)


def test_unknown_or_mismatched_model_is_refused(gc):
    for body in ({"model": "gpt"}, {"model": "gemini-helium-high"}, {"agent": "gemini", "model": "claude-opus-5-6"}):
        assert gc.post("/v1/chats", json={"text": "x", **body}).status_code == 422
    assert gc.get("/v1/chats").json()["chats"] == []


def test_runs_through_the_fence_script(settings):
    cmd = settings.agy_command
    assert cmd[0] == "bash" and Path(cmd[1]) == settings.vault_dir / "90_システム" / "scripts" / "agy_vault.sh"


def test_old_table_gets_the_agent_column(tmp_path):
    path = tmp_path / "old.db"
    conn = sqlite3.connect(path)
    conn.execute("CREATE TABLE chats (id TEXT PRIMARY KEY, title TEXT NOT NULL, task_id TEXT, project TEXT, session_id TEXT, "
                 "status TEXT NOT NULL, created_at TEXT NOT NULL, updated_at TEXT NOT NULL)")
    conn.execute("INSERT INTO chats VALUES ('a', '前の会話', NULL, NULL, 's1', 'done', '2026-12-01', '2026-12-01')")
    conn.commit()
    conn.close()
    db = Db(path)
    db.add_chat("b", "新しい会話", None, None, "gemini")
    assert (db.chat("a")["agent"], db.chat("a")["session_id"], db.chat("b")["agent"]) == ("claude", "s1", "gemini")
    assert db.chat("a")["model"] is None


def test_unfinished_text_is_flushed():
    from vault_api.agy import AgyConverter
    conv = AgyConverter("agy-1")
    step = {"step_index": 1, "state": "ACTIVE", "step_type": "agent_response"}
    assert conv.feed({"event": "step_update", "step_update": {**step, "text_delta": "ここ"}}) == []
    assert conv.feed({"event": "step_update", "step_update": {**step, "text_delta": "まで"}}) == []
    assert conv.flush()[0]["message"]["content"] == [{"type": "text", "text": "ここまで"}] and conv.flush() == []


def test_refused_tool_is_an_error(gc):
    b = blocks(events(gc, ask(gc, "refused")["id"]))
    assert [x["type"] for x in b] == ["text", "tool_use", "tool_result"]
    assert b[2]["is_error"] and b[2]["content"] == "denied" and b[2]["tool_use_id"] == b[1]["id"]


def test_edit_search_and_subagent():
    """常時稼働機で採った実物（agy 1.6.4）と同じ形"""
    from vault_api.agy import AgyConverter
    conv = AgyConverter("agy-1")

    def step(i, state, kind, **kw):
        return [l["message"]["content"][0] for l in conv.feed({"event": "step_update", "step_update": {
            "conversation_id": "c", "step_index": i, "state": state, "step_type": kind, **kw}})]

    edit = {"tool_name": "edit_file", "tool_info": {"name": "edit_file", "parameters": {"Path": "/v/a.md"}}}
    assert (use := step(1, "ACTIVE", "tool", **edit)[0])["name"] == "Edit" and use["input"] == {"file_path": "/v/a.md"}
    assert step(1, "DONE", "tool", **edit) == [{"type": "tool_result", "tool_use_id": "agy-1-1", "content": "", "is_error": False}]
    web = {"tool_name": "search_web", "tool_info": {"name": "search_web", "parameters": {"query": "q"}}}
    assert (use := step(2, "ACTIVE", "tool", **web)[0])["name"] == "WebSearch" and use["input"] == {"query": "q"}
    mcp = {"tool_name": "call_mcp_tool", "tool_info": {"name": "call_mcp_tool", "parameters": {
        "ServerName": "calendar", "ToolName": "list_events", "Arguments": {"pageSize": 5}}}}
    use = step(6, "ACTIVE", "tool", **mcp)[0]
    assert (use["name"], use["input"]) == ("mcp__calendar__list_events", {"pageSize": 5})
    assert step(6, "DONE", "tool", **mcp) == [{"type": "tool_result", "tool_use_id": "agy-1-6", "content": "", "is_error": False}]
    sub = {"tool_name": "invoke_subagent", "subagent_info": {"subagents": [
        {"type_name": "research", "role": "File Reader", "initial_prompt": "読んで"}]}}
    use = step(3, "ACTIVE", "subagent", **sub)[0]
    assert use["name"] == "Agent" and use["input"] == {"description": "File Reader", "prompt": "読んで"}
    assert step(3, "DONE", "subagent", **sub)[0]["type"] == "tool_result"
    assert step(4, "DONE", "system_message") == [] == step(5, "DONE", "agent_response")
