"""予定と作業ブロック（requirements 4.48）。Google は偽物（fake_google.py）。"""
from __future__ import annotations

import dataclasses
import datetime as dt
import json
import os
import sys

import pytest
from fastapi.testclient import TestClient

from vault_api.google_calendar import GoogleError
from vault_api.main import create_app

from .fake_google import FakeGoogle

DAY = "2026-12-23"
OWN = "vault@group"


@pytest.fixture
def google():
    return FakeGoogle()


@pytest.fixture
def app(settings, tmp_path, google, monkeypatch):
    f = tmp_path / "google.json"
    f.write_text(json.dumps({"client_id": "c", "client_secret": "himitsu", "refresh_token": "r1"}), encoding="utf-8")
    app = create_app(dataclasses.replace(settings, google_file=f))
    app.state.ctx.calendar.google.send = google
    monkeypatch.setattr(type(settings), "current_day", lambda self, now=None: dt.date.fromisoformat(DAY))
    return app


@pytest.fixture
def api(app):
    return TestClient(app)


@pytest.fixture
def own(google):
    return google.add_calendar(OWN, "Vault")


def day(api, d=DAY):
    return api.get(f"/v1/days/{d}/calendar").json()


def put(api, task_id="near01", start=f"{DAY}T10:00:00", end=f"{DAY}T11:00:00", key=None, d=DAY):
    return api.post(f"/v1/days/{d}/blocks", json={"task_id": task_id, "start": start, "end": end},
                    headers={"Idempotency-Key": key} if key else {})


# ---------- つながり ----------
def test_not_connected_without_auth_file(client):
    assert client.get("/v1/calendar").json()["state"] == "not_connected"
    r = day(client)
    assert (r["events"]["state"], r["blocks"]["state"]) == ("not_connected", "not_connected")
    assert put(client).status_code == 424
    assert client.app.state.ctx.calendar.sync() == 0


def test_auth_revoked_then_replaced_without_restart(api, app, google, own):
    google.token_error = "invalid_grant"
    r = api.get("/v1/calendar")
    assert r.json()["state"] == "needs_auth"
    assert "himitsu" not in r.text and "r1" not in r.json()["message"]
    assert put(api).status_code == 424
    google.token_error = None
    app.state.ctx.settings.google_file.write_text(
        json.dumps({"client_id": "c", "client_secret": "s", "refresh_token": "r2"}), encoding="utf-8")
    assert api.get("/v1/calendar").json()["state"] == "ok"


def test_token_is_reused_and_renewed_once_on_401(api, google, own):
    day(api)
    day(api)
    assert google.token_requests == 1
    google.token = "token-2"      # 前のトークンが使えなくなった
    assert day(api)["blocks"]["state"] == "ok"
    assert google.token_requests == 2


def test_google_down_is_retryable(api, google, own):
    day(api)
    google.down = True
    r = day(api)
    assert r["events"]["state"] == r["blocks"]["state"] == "error"
    assert put(api, key="k1").status_code == 503
    google.down = False
    assert put(api, key="k1").status_code == 201   # 失敗は覚えず、送り直せる


# ---------- 専用カレンダー ----------
def test_existing_own_calendar_is_adopted_not_duplicated(api, google, own):
    r = api.post("/v1/calendar/own")
    assert (r.status_code, r.json()["created"]) == (200, False)
    assert [c["summary"] for c in google.calendars.values()].count("Vault") == 1
    assert ("POST", "/calendars") not in google.log


def test_own_calendar_is_created_once(api, google):
    assert day(api)["blocks"]["state"] == "no_calendar"
    assert put(api).status_code == 424
    assert api.post("/v1/calendar/own").status_code == 201
    assert api.post("/v1/calendar/own").status_code == 200
    assert [c["summary"] for c in google.calendars.values()].count("Vault") == 1
    assert day(api)["blocks"]["state"] == "ok"


def test_calendar_of_someone_else_is_not_adopted(api, google):
    google.add_calendar("other@group", "Vault", role="writer")
    assert day(api)["blocks"]["state"] == "no_calendar"


def test_two_own_calendars_stop_instead_of_guessing(api, google, own):
    google.add_calendar("vault2@group", "Vault")
    assert api.get("/v1/calendar").json()["own"]["state"] == "ambiguous"
    assert api.post("/v1/calendar/own").status_code == 424
    assert put(api).status_code == 424
    assert google.writes() == []


def test_deleted_own_calendar_can_be_made_again(api, google, own):
    assert day(api)["blocks"]["state"] == "ok"
    del google.calendars[OWN], google.events[OWN]
    assert day(api)["blocks"]["state"] == "no_calendar"
    assert api.post("/v1/calendar/own").status_code == 201


# ---------- 予定 ----------
def test_events_of_the_activity_day(api, google, own):
    me = "me@example.com"
    google.add_event(me, "a", "終日", DAY, "2026-12-24")
    google.add_event(me, "b", "翌2時", "2026-12-24T02:00:00+09:00", "2026-12-24T03:00:00+09:00")
    google.add_event(me, "c", "翌5時", "2026-12-24T05:00:00+09:00", "2026-12-24T06:00:00+09:00")
    google.add_event(me, "d", "前から", "2026-12-22T18:00:00Z", "2026-12-22T21:00:00Z", location="試験ホール")   # 日本時間 3:00〜6:00
    google.add_event(me, "e", "断った", f"{DAY}T12:00:00+09:00", f"{DAY}T13:00:00+09:00",
                     attendees=[{"self": True, "responseStatus": "declined"}])
    google.add_event(me, "f", "職場", DAY, "2026-12-24", eventType="workingLocation")
    google.add_event(OWN, "g", "ブロック", f"{DAY}T12:00:00+09:00", f"{DAY}T13:00:00+09:00", {"vaultTask": "near01"})
    google.calendars[OWN]["selected"] = True      # 表示中でも、予定のほうには混ぜない
    r = day(api)
    assert [e["title"] for e in r["events"]["items"]] == ["終日", "前から", "翌2時"]
    assert r["events"]["items"][1] == {"calendar_id": me, "title": "前から", "location": "試験ホール", "all_day": False, "from_before": True,
                                       "start": f"{DAY}T03:00:00+09:00", "end": f"{DAY}T06:00:00+09:00"}
    assert [b["title"] for b in r["blocks"]["items"]] == ["ブロック"]


def test_selection_is_shared_and_own_is_not_listed(api, google, own):
    google.add_calendar("school@group", "学年暦", role="reader")
    google.add_event("school@group", "x", "授業", f"{DAY}T09:00:00+09:00", f"{DAY}T10:00:00+09:00")
    r = api.get("/v1/calendar").json()
    assert {c["name"]: c["selected"] for c in r["calendars"]} == {"自分": True, "学年暦": False}
    assert r["own"]["state"] == "ok"
    assert day(api)["events"]["items"] == []
    assert api.put("/v1/calendar/selection", json={"ids": ["school@group", "gone@group"]}).status_code == 200
    assert [e["title"] for e in day(api)["events"]["items"]] == ["授業"]   # なくなったカレンダーは飛ばす
    api.put("/v1/calendar/selection", json={"ids": []})
    assert day(api)["events"] == {"state": "ok", "message": None, "items": []}


# ---------- ブロック ----------
def test_place_move_remove(api, google, own):
    b = put(api).json()["block"]
    assert (b["task_id"], b["title"]) == ("near01", "近い期限")
    e = google.events[OWN][b["event_id"]]
    assert e["reminders"] == {"useDefault": False, "overrides": []}
    assert e["extendedProperties"]["private"] == {"vaultTask": "near01"}
    r = api.patch(f"/v1/blocks/{b['event_id']}", json={"start": f"{DAY}T23:00:00+09:00", "end": "2026-12-24T00:30:00+09:00"})
    assert r.json()["block"]["end"] == "2026-12-24T00:30:00+09:00"
    assert e["summary"] == "近い期限"
    assert day(api)["blocks"]["items"] == [r.json()["block"]]
    assert api.delete(f"/v1/blocks/{b['event_id']}").status_code == 200
    assert api.delete(f"/v1/blocks/{b['event_id']}").status_code == 200   # もうなくても外れたものとする
    assert day(api)["blocks"]["items"] == []
    assert api.patch(f"/v1/blocks/{b['event_id']}", json={"start": f"{DAY}T10:00", "end": f"{DAY}T11:00"}).status_code == 410
    assert api.patch("/v1/blocks/none", json={"start": f"{DAY}T10:00", "end": f"{DAY}T11:00"}).status_code == 404
    assert {p.split("/")[2] for m, p in google.writes()} == {OWN}   # 書いたのは専用カレンダーだけ


def test_event_id_cannot_leave_the_own_calendar(api, google, own):
    me = "me@example.com"
    google.add_event(me, "a", "大事な予定", f"{DAY}T10:00:00+09:00", f"{DAY}T11:00:00+09:00")
    api.delete(f"/v1/blocks/..%2F..%2F{me}%2Fevents%2Fa")
    api.delete("/v1/blocks/a")
    assert google.events[me]["a"]["status"] == "confirmed"


def test_lost_response_does_not_place_twice(api, google, own):
    day(api)
    google.lose_response = True
    assert put(api, key="k1").status_code == 503
    r = put(api, key="k1")
    assert r.status_code == 201
    assert put(api, key="k1").json() == r.json()
    assert len(google.events[OWN]) == 1


@pytest.mark.parametrize("start,end", [
    (f"{DAY}T10:00:00", f"{DAY}T10:00:00"), (f"{DAY}T10:00:00", f"{DAY}T09:00:00"),
    (f"{DAY}T10:00:00", "2026-12-24T10:15:00"), (f"{DAY}T03:59:00", f"{DAY}T05:00:00"),
    ("2026-12-24T04:00:00", "2026-12-24T05:00:00")])
def test_bad_spans_are_refused(api, google, own, start, end):
    assert put(api, start=start, end=end).status_code == 422
    assert google.writes() == []


def test_unknown_task_and_read_only(api, app, google, own):
    assert put(api, "zzz999").status_code == 404
    ctx = app.state.ctx
    ctx.settings = ctx.calendar.settings = dataclasses.replace(ctx.settings, read_only=True)
    assert put(api).status_code == 503
    api.post("/v1/tasks/near01/done", json={})
    assert ctx.calendar.sync() == 0
    assert google.writes() == []


# ---------- 済みの反映 ----------
def test_done_and_reopen_are_mirrored(api, app, google, own):
    sync = app.state.ctx.calendar.sync
    b = put(api).json()["block"]
    other = google.add_event(OWN, "memo", "手で入れた予定", f"{DAY}T15:00:00+09:00", f"{DAY}T16:00:00+09:00")
    e = google.events[OWN][b["event_id"]]
    assert sync() == 0

    assert api.post("/v1/tasks/near01/done", json={}).status_code == 200
    assert sync() == 1
    assert (e["summary"], e["colorId"]) == ("✓ 近い期限", "8")
    assert e["extendedProperties"]["private"] == {"vaultTask": "near01", "vaultState": "done"}
    assert day(api)["blocks"]["items"][0]["title"] == "近い期限"   # アプリには印を外して返す

    assert api.post("/v1/tasks/near01/reopen", json={}).status_code == 200
    assert sync() == 1
    assert e["summary"] == "近い期限" and "colorId" not in e
    assert e["extendedProperties"]["private"] == {"vaultTask": "near01"}

    api.post("/v1/tasks/near01/cancel", json={"reason": "不要"})
    assert sync() == 1
    assert (e["summary"], e["colorId"]) == ("× 近い期限", "8")
    assert other["summary"] == "手で入れた予定" and "colorId" not in other


def test_direct_ledger_edit_is_noticed_and_google_is_idle_otherwise(api, app, google, own, vault_dir):
    sync = app.state.ctx.calendar.sync
    b = put(api).json()["block"]
    sync()
    n = len(google.log)
    assert sync() == 0 and len(google.log) == n       # 台帳が変わらなければ Google を呼ばない
    p = vault_dir / "50_運用" / "タスク.md"
    p.write_text(p.read_text(encoding="utf-8").replace("- [ ] 近い期限", "- [x] 近い期限"), encoding="utf-8")
    os.utime(p, ns=(p.stat().st_atime_ns, p.stat().st_mtime_ns + 10**9))
    assert sync() == 1
    assert google.events[OWN][b["event_id"]]["summary"] == "✓ 近い期限"


def test_sync_retries_after_failure(api, app, google, own):
    sync = app.state.ctx.calendar.sync
    b = put(api).json()["block"]
    sync()
    api.post("/v1/tasks/near01/done", json={})
    google.fail[("PATCH", b["event_id"])] = (500, "Backend Error")
    with pytest.raises(GoogleError):
        sync()
    assert sync() == 1


def test_old_blocks_are_left_alone(api, app, google, own):
    google.add_event(OWN, "old", "近い期限", "2026-12-21T10:00:00+09:00", "2026-12-21T11:00:00+09:00", {"vaultTask": "near01"})
    google.add_event(OWN, "yes", "近い期限", "2026-12-22T10:00:00+09:00", "2026-12-22T11:00:00+09:00", {"vaultTask": "near01"})
    api.post("/v1/tasks/near01/done", json={})
    assert app.state.ctx.calendar.sync() == 1
    assert "colorId" not in google.events[OWN]["old"] and google.events[OWN]["yes"]["colorId"] == "8"


def test_block_of_a_done_task_is_gray_from_the_start(api, google, own):
    b = put(api, "done01").json()["block"]
    e = google.events[OWN][b["event_id"]]
    assert (e["summary"], e["colorId"], b["title"]) == ("✓ 済んだもの", "8", "済んだもの")


def test_watch_loop_runs_with_the_app(app, google, own, monkeypatch):
    called = []
    monkeypatch.setattr(app.state.ctx.calendar, "sync", lambda: called.append(1) or 0)
    with TestClient(app) as c:
        c.get("/v1/calendar")
    assert called


# ---------- 認可のスクリプト ----------
def test_authorize_script(tmp_path):
    import importlib.util
    import re
    import threading
    import urllib.parse
    import urllib.request
    from pathlib import Path
    spec = importlib.util.spec_from_file_location("google_authorize", Path(__file__).parents[1] / "scripts" / "google_authorize.py")
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    out = tmp_path / "conf" / "google.json"
    m.save(out, {"refresh_token": "a"})
    m.save(out, {"refresh_token": "b"})
    assert json.loads(out.read_text(encoding="utf-8")) == {"refresh_token": "b"}
    assert [p.name for p in out.parent.iterdir()] == ["google.json"]
    if sys.platform != "win32":
        assert out.stat().st_mode & 0o777 == 0o600

    import socket
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    printed, got = [], []
    ready = threading.Event()

    def fake_print(*a, **kw):
        printed.append(" ".join(map(str, a)))
        if "accounts.google.com" in printed[-1]:
            ready.set()
    m.print = fake_print
    t = threading.Thread(target=lambda: got.append(m.wait_for_code("cid", port)), daemon=True)
    t.start()
    assert ready.wait(5)
    q = urllib.parse.parse_qs(urllib.parse.urlparse(re.search(r"https://\S+", printed[-1]).group()).query)

    def visit(state):
        try:
            return urllib.request.urlopen(f"http://127.0.0.1:{port}/?code=abc&state={state}", timeout=5).status
        except urllib.error.HTTPError as e:
            return e.code
    assert visit("nise") == 404          # ほかから送り込まれたコードは受けない
    assert visit(q["state"][0]) == 200
    t.join(10)
    assert got[0][0] == "abc" and got[0][2] == q["redirect_uri"][0]
    assert "refresh" not in " ".join(printed)
