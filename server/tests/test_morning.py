"""アプリからの起床・就寝と、振り分けの後の朝の提案（requirements 4.53）。"""
from __future__ import annotations

import dataclasses
import datetime as dt
import json

import pytest
from fastapi.testclient import TestClient

from vault_api import config
from vault_api.config import JST
from vault_api.main import create_app
from vault_api.routers import diary

from .test_bot_queue import queue


@pytest.fixture
def clock(monkeypatch):
    """今の時刻を 2026-12-20 07:30 にする（clock.at で変える）"""
    class Clock(dt.datetime):
        at = dt.datetime(2026, 12, 20, 7, 30, tzinfo=JST)

        @classmethod
        def now(cls, tz=None):
            return cls.at.astimezone(tz)
    fake = type("dtmod", (), {n: getattr(dt, n) for n in ("date", "time", "timedelta", "timezone")})
    fake.datetime = Clock
    monkeypatch.setattr(config, "dt", fake)
    monkeypatch.setattr(diary, "dt", fake)
    return Clock


@pytest.fixture
def s(settings, tmp_path):
    state = tmp_path / "routine.json"
    state.write_text(json.dumps({"morning_done": "2026-12-19"}), encoding="utf-8")
    return dataclasses.replace(settings, routine_state=state)


@pytest.fixture
def client(s, clock):
    return TestClient(create_app(s))


def test_wake_switches_the_day_at_once(client, s, clock):
    old = client.get("/v1/days/2026-12-19/summary").json()
    assert (old["can_wake"], old["wake_unread"]) == (True, False)
    assert client.get("/v1/status").json()["today"] == "2026-12-19"
    r = client.post("/v1/days/2026-12-20/wake", json={"at": "2026-12-20T07:29:00+09:00"}, headers={"Idempotency-Key": "w1"})
    assert r.status_code == 202 and r.json() == {"today": "2026-12-20"}
    assert queue(s) == [{"kind": "wake", "at": "2026-12-20T07:29:00+09:00", "day": "2026-12-20", "req": "w1", "from": "app"}]
    assert client.get("/v1/status").json()["today"] == "2026-12-20"          # Bot が列を読む前でも切り替わる
    d = client.get("/v1/days/2026-12-20/summary").json()
    assert (d["can_wake"], d["wake_unread"]) == (False, False)
    # 5分たっても Bot が追いつかなければ知らせる
    clock.at += dt.timedelta(minutes=6)
    assert client.get("/v1/days/2026-12-20/summary").json()["wake_unread"] is True
    s.routine_state.write_text(json.dumps({"morning_done": "2026-12-20"}), encoding="utf-8")
    assert client.get("/v1/days/2026-12-20/summary").json()["wake_unread"] is False
    # 次の日も、0時を過ぎただけでは切り替わらず、4時からまた起床を押せる
    clock.at = dt.datetime(2026, 12, 21, 3, 0, tzinfo=JST)
    assert client.get("/v1/days/2026-12-20/summary").json()["can_wake"] is False
    clock.at = dt.datetime(2026, 12, 21, 6, 0, tzinfo=JST)
    assert client.get("/v1/status").json()["today"] == "2026-12-20"
    assert client.get("/v1/days/2026-12-20/summary").json()["can_wake"] is True


def test_second_wake_keeps_the_first(client, s):
    client.post("/v1/days/2026-12-20/wake", json={"at": "2026-12-20T07:00:00+09:00"})
    client.post("/v1/days/2026-12-20/wake", json={"at": "2026-12-20T07:20:00+09:00"})
    assert s.wake()["at"] == "2026-12-20T07:00:00+09:00"


@pytest.mark.parametrize("day,at", [
    ("2026-12-20", "2026-12-20T03:59:00+09:00"),   # 4時前
    ("2026-12-20", "2026-12-19T08:00:00+09:00"),   # 日が違う
    ("2026-12-21", "2026-12-21T08:00:00+09:00"),   # 先の日
])
def test_wake_refuses_bad_times(client, s, day, at):
    assert client.post(f"/v1/days/{day}/wake", json={"at": at}).status_code == 422
    assert queue(s) == [] and s.wake() is None


def test_sleep(client, s):
    h = {"Idempotency-Key": "s1"}
    for _ in range(2):
        assert client.post("/v1/days/2026-12-19/sleep", json={"at": "2026-12-20T01:10:00+09:00"}, headers=h).status_code == 202
    assert queue(s) == [{"kind": "sleep", "at": "2026-12-20T01:10:00+09:00", "req": "s1", "from": "app"}]


def test_today_draft_after_triage(client, s, clock):
    url = "/v1/days/2026-12-20/today-draft"
    assert client.get(url).json() == {"req": None, "status": None, "placement": None, "placement_error": None}
    client.post(url, json={"at": "2026-12-20T07:30:00+09:00"}, headers={"Idempotency-Key": "t0"})
    client.put("/v1/days/2026-12-20/triage/morning")
    r = client.post(url, json={"at": "2026-12-20T07:40:00+09:00", "redo": True}, headers={"Idempotency-Key": "t1"})
    assert r.status_code == 202 and r.json()["status"] == "sent"
    assert [(i["kind"], i["req"], i["triaged"], i["redo"]) for i in queue(s)] == [("today", "t0", False, False), ("today", "t1", True, True)]
    res = s.routine_dir / "results"
    res.mkdir(parents=True)
    (res / "t1.json").write_text(json.dumps({"status": "done", "summary": "要点"}), encoding="utf-8")
    assert (client.get(url).json()["status"], client.get(url).json()["summary"]) == ("done", "要点")
    # 暦の今日でない日と、4時前は受けない
    assert client.post("/v1/days/2026-12-19/today-draft", json={}).status_code == 422
    clock.at = dt.datetime(2026, 12, 21, 1, 0, tzinfo=JST)
    assert client.post(url, json={}).status_code == 422
    assert client.post("/v1/days/2026-12-21/today-draft", json={}).status_code == 422
