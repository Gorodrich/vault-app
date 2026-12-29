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
from vault_api.preview import event_preview, plain, user_preview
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
    day = cc.app.state.ctx.settings.current_day().isoformat()
    assert f"いまの活動日は {day}" in argv[argv.index("--append-system-prompt") + 1]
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


def test_preview_is_plain_text():
    assert plain("## 見出し\n\n- **太字** と `コード`\n1. [[年末の仕事|仕事]] [字](https://x.y)") == "見出し 太字 と コード 仕事 字"
    assert plain("| 分野 | 数 |\n|---|---|\n| 正規化 | 7 |") == "分野 数 正規化 7"
    assert plain("あ" * 100) == "あ" * 80 + "…"
    assert plain("- [ ] やること\n---\n```py\nx_1 = 2\n```") == "やること x_1 = 2"
    files = "\n\n📎 添付（Read で読める）:\n- /s/uploads/2026-12-22/ab12cd34/写真 1.png\n- /s/uploads/2026-12-22/ab12cd35/b.pdf"
    assert user_preview("これ見て" + files) == "これ見て"
    assert user_preview("添付を見てほしい。" + files) == "添付: 写真 1.png、b.pdf"
    say = {"type": "assistant", "message": {"content": [{"type": "text", "text": "答え"}, {"type": "tool_use", "name": "Read"}]}}
    assert event_preview("claude", say) == ("assistant", "答え")
    assert event_preview("claude", {**say, "parent_tool_use_id": "t1"}) is None   # サブエージェント
    assert event_preview("end", {"status": "done"}) is None


def test_list_has_last_preview(cc):
    db = cc.app.state.ctx.db

    def last(chat_id):
        c = next(c for c in cc.get("/v1/chats").json()["chats"] if c["id"] == chat_id)
        return c["last_role"], c["last_preview"]

    def say(text):
        db.add_chat_event("c1", "claude", {"type": "assistant", "message": {"content": [{"type": "text", "text": text}]}})

    db.add_chat("c1", "題", None, None)
    assert last("c1") == (None, None)
    db.add_chat_event("c1", "user", {"text": "質問"})
    assert last("c1") == ("user", "質問")
    say("**答え**")
    for _ in range(45):   # 文のない行が続いても、最後の文まで戻る
        db.add_chat_event("c1", "claude", {"type": "user", "message": {"content": []}})
    db.add_chat_event("c1", "end", {"status": "done"})
    assert last("c1") == ("assistant", "答え")
    db.add_chat_event("c1", "claude", {"type": "system"})   # 増えた分に文がなければ、前のまま
    assert last("c1") == ("assistant", "答え")
    say("次の答え")
    assert last("c1") == ("assistant", "次の答え")
    assert "last_preview" not in cc.get("/v1/chats/c1").json()["chat"]


def test_status_reports_chats_and_sign_in(cc):
    from vault_api.routers import status
    status._sign_in.update(at=0.0, value=None)
    s = cc.get("/v1/status").json()
    assert s["chats_running"] == 0
    assert s["claude_sign_in"] == {"text": "between 2026-12-21 and 2026-12-24 (2026-12-24T05:03:17.632Z)",
                                   "until": "2026-12-24T05:03:17.632Z"}
    assert parse_sign_in("Login method: x\n") is None


# ---------- Claude アプリで続ける（remote.py。tmux は偽物の fake_tmux.py） ----------

def _tmux_window(chat_settings, chat_id) -> dict:
    return json.loads((Path(chat_settings.tmux_cmd[2]) / f"chat-{chat_id}.json").read_text(encoding="utf-8"))


def test_remote_starts_interactive_claude_and_blocks_sending(cc, chat_settings):
    chat = cc.post("/v1/chats", json={"text": "続きは外で", "model": "claude-sonnet-5-6"}).json()["chat"]
    first = events(cc, chat["id"])
    sid = cc.get(f"/v1/chats/{chat['id']}").json()["chat"]["session_id"]

    r = cc.post(f"/v1/chats/{chat['id']}/remote")
    assert r.status_code == 200
    assert r.json()["url"] == "https://claude.ai/code/session_01TEST"
    assert r.json()["chat"]["remote_url"] == r.json()["url"]
    w = _tmux_window(chat_settings, chat["id"])
    cmd = w["cmd"]
    assert f"--resume {sid}" in cmd and "--remote-control" in cmd and "--add-dir" not in cmd   # 対話では add-dir の確認で止まる
    assert "--model claude-sonnet-5-6" in cmd   # 選んだモデルのまま続ける
    assert "--permission-mode auto" in cmd and "PATH=" in cmd and "'vault-app: 続きは外で'" in cmd
    assert Path(w["cwd"]) == chat_settings.vault_dir
    assert cc.post(f"/v1/chats/{chat['id']}/remote").json()["url"] == r.json()["url"]   # 二度押しても同じ
    assert cc.get("/v1/status").json()["chats_remote"] == 1

    busy = cc.post(f"/v1/chats/{chat['id']}/messages", json={"text": "アプリから"})
    assert busy.status_code == 409 and "Claude アプリ" in busy.json()["detail"]

    r = cc.delete(f"/v1/chats/{chat['id']}/remote")
    assert r.json()["ended"] is True and r.json()["chat"]["remote_url"] is None
    assert not (Path(chat_settings.tmux_cmd[2]) / f"chat-{chat['id']}.json").exists()
    assert cc.delete(f"/v1/chats/{chat['id']}/remote").json()["ended"] is False

    rest = events(cc, chat["id"], **{"Last-Event-ID": first[-1]["id"]})
    assert [(e["event"], e["data"]["data"]["state"]) for e in rest] == [("remote", "start"), ("remote", "end")]
    assert rest[1]["data"]["data"]["reason"] == "アプリに戻した"
    assert cc.post(f"/v1/chats/{chat['id']}/messages", json={"text": "戻った"}).status_code == 202   # また -p で続く


def test_remote_refusals(cc, chat_settings, monkeypatch):
    from vault_api import remote
    monkeypatch.setattr(remote, "URL_WAIT", 1)
    chat = cc.post("/v1/chats", json={"text": "sleep して"}).json()["chat"]
    assert cc.post(f"/v1/chats/{chat['id']}/remote").status_code == 409   # 返事を作っている間は続けられない
    cc.post(f"/v1/chats/{chat['id']}/stop")
    events(cc, chat["id"])
    cc.app.state.ctx.db.update_chat(chat["id"], session_id=None)
    assert cc.post(f"/v1/chats/{chat['id']}/remote").status_code == 409   # まだ会話がない

    nourl = cc.post("/v1/chats", json={"text": "URLなし"}).json()["chat"]
    events(cc, nourl["id"])
    r = cc.post(f"/v1/chats/{nourl['id']}/remote")
    assert r.status_code == 502 and "URL が表示されませんでした" in r.json()["detail"] and "Claude Code" in r.json()["detail"]
    assert not (Path(chat_settings.tmux_cmd[2]) / f"chat-{nourl['id']}.json").exists()   # 片付けた
    assert cc.get(f"/v1/chats/{nourl['id']}").json()["chat"]["remote_url"] is None


def test_remote_watch_ends_idle_and_dead_windows(cc, chat_settings):
    import asyncio
    ctx = cc.app.state.ctx
    a = cc.post("/v1/chats", json={"text": "放っておく"}).json()["chat"]
    b = cc.post("/v1/chats", json={"text": "勝手に終わる"}).json()["chat"]
    for c in (a, b):
        events(cc, c["id"])
        assert cc.post(f"/v1/chats/{c['id']}/remote").status_code == 200
    (Path(chat_settings.tmux_cmd[2]) / f"chat-{b['id']}.json").unlink()   # claude が自分で終わった
    cc.portal.call(ctx.remote.check, ctx.remote.active[a["id"]]["since"] + 59 * 60)
    assert ctx.remote.url(a["id"]) and ctx.remote.url(b["id"]) is None
    cc.portal.call(ctx.remote.check, ctx.remote.active[a["id"]]["since"] + 61 * 60)
    assert ctx.remote.url(a["id"]) is None
    assert events(cc, a["id"])[-1]["data"]["data"] == {"state": "end", "reason": "1時間操作がありませんでした", "synced": True}
    assert events(cc, b["id"])[-1]["data"]["data"] == {"state": "end", "reason": "Claude が終了していました", "synced": True}


# ---------- Claude アプリで話した分（transcript.py。requirements 4.55） ----------

def _row(type_, content, **kw) -> dict:
    return {"type": type_, "isSidechain": False, "timestamp": "2026-12-28T00:00:05.123Z",
            "message": {"role": type_, "content": content}} | kw


HUMAN = {"origin": {"kind": "human"}, "promptSource": "queued", "entrypoint": "cli"}
IMAGE = {"type": "image", "source": {"type": "base64", "media_type": "image/png", "data": "AAAA"}}


def _t(text: str) -> list[dict]:
    return [{"type": "text", "text": text}]


def _write(path: Path, *rows, tail: str = "") -> None:
    with path.open("a", encoding="utf-8", newline="") as f:
        f.write("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows) + tail)


@pytest.fixture
def away(cc, chat_settings):
    """Claude アプリで続けている会話と、その記録のファイル（始める前の1行つき）"""
    chat = cc.post("/v1/chats", json={"text": "続きは外で"}).json()["chat"]
    events(cc, chat["id"])
    sid = cc.get(f"/v1/chats/{chat['id']}").json()["chat"]["session_id"]
    path = chat_settings.claude_projects / "-opt-vault" / f"{sid}.jsonl"
    path.parent.mkdir(parents=True)
    _write(path, _row("user", "前の発言", **HUMAN))
    assert cc.post(f"/v1/chats/{chat['id']}/remote").status_code == 200
    return chat["id"], path


def _since_remote(ctx, chat_id) -> list[tuple[str, dict]]:
    evs = [(e["kind"], e["data"]) for e in ctx.db.chat_events(chat_id)]
    return evs[next(i for i, (k, _) in enumerate(evs) if k == "remote") + 1:]


def test_convert_picks_only_the_conversation():
    from vault_api.transcript import convert
    assert convert(_row("user", "文字列", **HUMAN)) == ("user", {"text": "文字列", "via": "claude_app", "images": 0})
    assert convert(_row("user", [IMAGE, IMAGE, *_t("見て")], **HUMAN))[1] == {"text": "見て", "via": "claude_app", "images": 2}
    queued = {"type": "attachment", "attachment": {"type": "queued_command", "commandMode": "prompt",
                                                   "origin": {"kind": "human"}, "prompt": _t("作業中に送った")}}
    assert convert(queued)[1]["text"] == "作業中に送った"
    reply = convert(_row("assistant", [{"type": "thinking", "thinking": "考え"}, *_t("答え")], usage={}))
    assert reply == ("claude", {"type": "assistant", "parent_tool_use_id": None,
                                "message": {"role": "assistant", "content": _t("答え")}})
    result = convert(_row("user", [{"type": "tool_result", "tool_use_id": "t1", "content": [IMAGE, *_t("あ" * 30_000)]}],
                          toolUseResult={"big": 1}))[1]["message"]["content"][0]
    assert result["content"][0] == {"type": "text", "text": "（画像）"} and len(result["content"][1]["text"]) < 20_100
    assert convert(_row("user", "Stop hook feedback:\n[本文チェック] …", isMeta=True))[0] == "claude"
    peer = {"type": "attachment", "attachment": {**queued["attachment"], "origin": {"kind": "peer"}, "isMeta": True}}
    for hidden in (
        _row("user", "スキルの本文", isMeta=True), _row("user", _t("[Image: …]"), **HUMAN, isMeta=True), peer,
        _row("user", "ほかの Claude", origin={"kind": "peer"}, isMeta=True),
        _row("user", "要約", isCompactSummary=True, isVisibleInTranscriptOnly=True),
        _row("user", "<command-name>/compact</command-name>"), _row("user", _t("[Request interrupted by user]")),
        _row("user", "<task-notification>", origin={"kind": "task-notification"}),
        _row("assistant", _t("サブエージェント"), isSidechain=True), _row("assistant", [{"type": "thinking", "thinking": "x"}]),
        {"type": "mode", "mode": "auto"}, {"type": "system", "subtype": "compact_boundary"}, {"type": "user", "message": None},
        _row("user", None, **HUMAN), {},
    ):
        assert convert(hidden) is None, hidden


def test_remote_talk_is_copied_once_and_in_order(cc, away):
    chat_id, path = away
    ctx = cc.app.state.ctx
    _write(path, _row("user", _t("外から"), **HUMAN), tail='{"type": "assistant", "mess')      # 書いている途中の行
    cc.portal.call(ctx.remote.read_all)
    cc.portal.call(ctx.remote.read_all)
    assert _since_remote(ctx, chat_id) == [("user", {"text": "外から", "via": "claude_app", "images": 0})]
    assert ctx.db.chat_events(chat_id)[-1]["at"] == "2026-12-28T09:00:05+09:00"      # 行の時刻（日本時間）
    assert cc.get("/v1/chats").json()["chats"][0]["last_preview"] == "外から"

    _write(path, tail='age": {"content": [{"type": "text", "text": "外への答え"}]}}\nこわれた行\n')
    _write(path, _row("user", [IMAGE], **HUMAN))
    cc.delete(f"/v1/chats/{chat_id}/remote")                                         # 戻すときに残りを拾う
    got = _since_remote(ctx, chat_id)
    assert [k for k, _ in got] == ["user", "claude", "user", "remote"]
    assert got[1][1]["message"]["content"] == _t("外への答え")
    assert got[-1][1] == {"state": "end", "reason": "アプリに戻した", "synced": True}
    assert ctx.db.remote_reads() == {}
    seqs = [e["seq"] for e in ctx.db.chat_events(chat_id)]
    assert seqs == list(range(1, len(seqs) + 1))
    row = cc.get("/v1/chats").json()["chats"][0]
    assert (row["last_role"], row["last_preview"]) == ("user", "画像")


def _stream(cc, chat_id, after):
    """配信を別のスレッドで受ける（TestClient は、配信が閉じるまで応答を返さない）"""
    import threading
    out: list = []
    t = threading.Thread(target=lambda: out.extend(events(cc, chat_id, **{"Last-Event-ID": str(after)})), daemon=True)
    t.start()
    wait_until(lambda: chat_id in cc.app.state.ctx.chats.signals)
    return t, out


def test_stream_stays_open_while_away(cc, away):
    chat_id, path = away
    ctx = cc.app.state.ctx
    t, out = _stream(cc, chat_id, ctx.db.chat_events(chat_id)[-1]["seq"])
    _write(path, _row("assistant", _t("外への答え")))
    t.join(1)
    assert t.is_alive()
    cc.delete(f"/v1/chats/{chat_id}/remote")
    t.join(5)
    assert not t.is_alive() and [e["event"] for e in out] == ["claude", "remote"]


def test_stop_signal_closes_the_stream(cc, away):
    chat_id, _ = away
    ctx = cc.app.state.ctx
    t, out = _stream(cc, chat_id, ctx.db.chat_events(chat_id)[-1]["seq"])
    cc.portal.call(ctx.chats.close_streams)
    t.join(5)
    assert not t.is_alive() and out == []


def test_restart_picks_up_what_was_left(cc, away, chat_settings):
    chat_id, path = away
    _write(path, _row("user", "止まる前", **HUMAN))
    cc.portal.call(cc.app.state.ctx.remote.read_all)
    cc.app.state.ctx.remote.active.clear()               # 後片付けなしで止まった
    _write(path, _row("assistant", _t("止まる間際")))
    with TestClient(create_app(chat_settings)) as again:
        ctx = again.app.state.ctx
        got = _since_remote(ctx, chat_id)
        assert [k for k, _ in got] == ["user", "claude", "remote"] and got[-1][1]["reason"] == "API が止まった"
        assert ctx.db.remote_reads() == {} and again.get(f"/v1/chats/{chat_id}").json()["chat"]["remote_url"] is None
