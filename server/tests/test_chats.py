"""相談（requirements 2節の相談タブ・3.2・3.3）の試験。claude は偽物（fake_claude.py）にする。"""
from __future__ import annotations

import dataclasses
import json
import sys
import time
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from vault_api.main import create_app
from vault_api.routers.status import parse_sign_in

FAKE = Path(__file__).with_name("fake_claude.py")


@pytest.fixture
def chat_settings(settings):
    return dataclasses.replace(settings, claude_cmd=(sys.executable, str(FAKE)))


@pytest.fixture
def cc(chat_settings):
    with TestClient(create_app(chat_settings)) as c:   # with の間だけ、裏で動く返事のための事象ループが生きている
        yield c


def sse(text: str) -> list[dict]:
    """SSE の本文を [{"event", "id", "data"}] にする（: で始まるコメントは捨てる）。"""
    out = []
    for block in text.replace("\r\n", "\n").split("\n\n"):
        ev = {}
        for line in block.split("\n"):
            if not line or line.startswith(":"):
                continue
            k, _, v = line.partition(":")
            ev[k] = v[1:] if v.startswith(" ") else v
        if ev:
            ev["data"] = json.loads(ev["data"])
            out.append(ev)
    return out


def events(cc, chat_id, **headers) -> list[dict]:
    r = cc.get(f"/v1/chats/{chat_id}/events", headers=headers)
    assert r.status_code == 200
    assert r.headers["content-type"].startswith("text/event-stream")
    return sse(r.text)


def argv_of(evs) -> list[str]:
    texts = [c["text"] for e in evs if e["event"] == "claude" and e["data"]["data"]["type"] == "assistant"
             for c in e["data"]["data"]["message"]["content"] if c["type"] == "text"]
    return json.loads(texts[-1])["argv"]


def wait_until(fn, timeout=10.0):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if fn():
            return
        time.sleep(0.05)
    raise AssertionError("時間内にそうならなかった")


def test_new_chat_runs_claude_and_streams_events(cc, vault_dir):
    r = cc.post("/v1/chats", json={"text": "- 箇条書きで始まる相談\n2行目"})
    assert r.status_code == 201
    chat = r.json()["chat"]
    assert chat["title"] == "- 箇条書きで始まる相談"
    assert chat["running"] is True
    evs = events(cc, chat["id"])
    assert [e["event"] for e in evs] == ["user", "claude", "claude", "claude", "claude", "claude", "end"]
    assert [int(e["id"]) for e in evs] == list(range(1, 8))
    assert evs[0]["data"]["data"] == {"text": "- 箇条書きで始まる相談\n2行目"}
    assert evs[-1]["data"]["data"] == {"status": "done", "detail": None}
    argv = argv_of(evs)
    assert argv[argv.index("--") + 1] == "- 箇条書きで始まる相談\n2行目"   # 「-」で始まっても発言として渡る
    assert argv[argv.index("--permission-mode") + 1] == "auto"
    assert argv[argv.index("--model") + 1] == "opus"
    assert argv[argv.index("--output-format") + 1] == "stream-json" and "--verbose" in argv
    assert "--resume" not in argv
    assert Path(argv[argv.index("--add-dir") + 1]) == cc.app.state.ctx.settings.uploads_dir   # 添付を読めるように
    assert Path(json.loads(evs[4]["data"]["data"]["message"]["content"][0]["text"])["cwd"]) == vault_dir
    tool_result = evs[3]["data"]["data"]
    assert "tool_use_result" not in tool_result                   # 大きな写しは捨てる
    assert len(tool_result["message"]["content"][0]["content"]) < 21_000   # 長い結果は切る
    after = cc.get(f"/v1/chats/{chat['id']}").json()["chat"]
    assert after["status"] == "done" and after["running"] is False and after["session_id"]
    assert [c["id"] for c in cc.get("/v1/chats").json()["chats"]] == [chat["id"]]


def test_next_message_resumes_session_and_sse_continues_after_last_id(cc):
    chat = cc.post("/v1/chats", json={"text": "最初"}).json()["chat"]
    first = events(cc, chat["id"])
    sid = cc.get(f"/v1/chats/{chat['id']}").json()["chat"]["session_id"]
    r = cc.post(f"/v1/chats/{chat['id']}/messages", json={"text": "続き"})
    assert r.status_code == 202
    rest = events(cc, chat["id"], **{"Last-Event-ID": first[-1]["id"]})
    assert rest[0]["event"] == "user" and rest[0]["data"]["data"]["text"] == "続き"
    assert int(rest[0]["id"]) == int(first[-1]["id"]) + 1
    argv = argv_of(rest)
    assert argv[argv.index("--resume") + 1] == sid
    assert len(events(cc, chat["id"])) == len(first) + len(rest)   # 最初から読み直すこともできる
    assert events(cc, chat["id"], **{"Last-Event-ID": rest[-1]["id"]}) == []   # 終わっていて新しいものがなければすぐ閉じる


def test_chat_from_task_adds_task_context(cc):
    r = cc.post("/v1/chats", json={"text": "どう進める？", "task_id": "near01"})
    assert r.status_code == 201
    chat = r.json()["chat"]
    assert chat["title"] == "近い期限" and chat["task_id"] == "near01" and chat["project"] == "テスト計画"
    evs = events(cc, chat["id"])
    assert evs[0]["data"]["data"]["text"] == "どう進める？"   # 画面に出すのは本人の発言だけ
    prompt = (argv := argv_of(evs))[argv.index("--") + 1]
    assert prompt.startswith("どう進める？\n") and "🆔 near01" in prompt and "台帳の行: 近い期限" in prompt
    assert "プロジェクト: [[テスト計画]]" in prompt
    assert cc.post("/v1/chats", json={"text": "x", "task_id": "nope00"}).status_code == 404


def test_stop_and_busy(cc):
    chat = cc.post("/v1/chats", json={"text": "sleep して"}).json()["chat"]
    ctx = cc.app.state.ctx
    wait_until(lambda: len(ctx.db.chat_events(chat["id"])) >= 2)   # init が届いた
    busy = cc.post(f"/v1/chats/{chat['id']}/messages", json={"text": "割り込み"})
    assert busy.status_code == 409
    r = cc.post(f"/v1/chats/{chat['id']}/stop")
    assert r.json()["stopped"] is True
    evs = events(cc, chat["id"])
    assert evs[-1]["event"] == "end" and evs[-1]["data"]["data"]["status"] == "stopped"
    assert cc.get(f"/v1/chats/{chat['id']}").json()["chat"]["status"] == "stopped"
    assert cc.post(f"/v1/chats/{chat['id']}/stop").json()["stopped"] is False


def test_claude_failure_is_recorded(cc):
    chat = cc.post("/v1/chats", json={"text": "fail して"}).json()["chat"]
    end = events(cc, chat["id"])[-1]["data"]["data"]
    assert end["status"] == "error" and "exit 1" in end["detail"] and "boom" in end["detail"]
    assert cc.get(f"/v1/chats/{chat['id']}").json()["chat"]["status"] == "error"


def test_restart_marks_running_chat_interrupted(chat_settings):
    with TestClient(create_app(chat_settings)) as c:
        db = c.app.state.ctx.db
        db.add_chat("old-chat", "前の会話", None, None)   # 動いている途中で API が落ちたことにする
    with TestClient(create_app(chat_settings)) as c:
        assert c.get("/v1/chats/old-chat").json()["chat"]["status"] == "interrupted"
        assert events(c, "old-chat")[-1]["data"]["data"]["status"] == "interrupted"
        assert c.get("/v1/chats/nope").status_code == 404
        assert c.get("/v1/chats/nope/events").status_code == 404


def test_idempotency_and_read_only(cc, chat_settings):
    key = {"Idempotency-Key": "chat-1"}
    a = cc.post("/v1/chats", json={"text": "一度だけ"}, headers=key).json()["chat"]
    b = cc.post("/v1/chats", json={"text": "一度だけ"}, headers=key).json()["chat"]
    assert a["id"] == b["id"] and len(cc.get("/v1/chats").json()["chats"]) == 1
    events(cc, a["id"])
    with TestClient(create_app(dataclasses.replace(chat_settings, read_only=True))) as ro:
        assert ro.post("/v1/chats", json={"text": "x"}).status_code == 503


def test_status_reports_chats_and_sign_in(cc):
    from vault_api.routers import status
    status._sign_in.update(at=0.0, value=None)
    s = cc.get("/v1/status").json()
    assert s["chats_running"] == 0
    assert s["claude_sign_in"] == {"text": "between 2026-12-21 and 2026-12-24 (2026-12-24T05:03:17.632Z)",
                                   "until": "2026-12-24T05:03:17.632Z"}
    assert parse_sign_in("Login method: x\n") is None
