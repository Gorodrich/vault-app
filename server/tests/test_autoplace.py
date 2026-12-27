"""朝の提案の時間割りを置く（requirements 4.54）。Google は偽物。"""
from __future__ import annotations

import dataclasses
import datetime as dt
import json

import pytest
from fastapi.testclient import TestClient

from vault_api.autoplace import free_start, parse_schedule
from vault_api.config import JST
from vault_api.google_calendar import GoogleError
from vault_api.main import create_app

from .conftest import ledger
from .fake_google import FakeGoogle

DAY = "2026-12-23"
OWN = "vault@group"
PLAN = ["near01", "far001", "strt01", "nodue1"]


def t(hm: str, d: str = DAY) -> str:
    return f"{d}T{hm}:00+09:00"


def at(hm: str) -> dt.datetime:
    return dt.datetime.fromisoformat(t(hm))


class Env:
    def __init__(self, app, google, settings):
        self.app, self.google, self.settings, self.ctx = app, google, settings, app.state.ctx
        self.n = 0

    def result(self, *rows, status="done", **kw):
        """頼みを1つ足し、Bot の結果を書く"""
        self.n += 1
        req = f"r{self.n}"
        self.ctx.db.add_today_draft(req, DAY, t(f"08:{self.n:02}"))
        d = self.settings.routine_dir / "results"
        d.mkdir(parents=True, exist_ok=True)
        body = {"status": status, "schedule": [{"id": i, "start": t(a), "end": t(b)} for i, a, b in rows]} | kw
        (d / f"{req}.json").write_text(json.dumps(body), encoding="utf-8")
        return req

    def run(self, now="08:30"):
        return self.ctx.auto.run(at(now))

    def blocks(self) -> dict[str, tuple[str, str]]:
        return {b["task_id"] or b["title"]: (b["start"][11:16], b["end"][11:16])
                for b in self.ctx.calendar.blocks(dt.date.fromisoformat(DAY))}

    def event(self, task_id):
        return next(e for e in self.google.events[OWN].values() if e["status"] != "cancelled"
                    and e["extendedProperties"]["private"].get("vaultTask") == task_id)


@pytest.fixture
def env(settings, tmp_path, monkeypatch):
    f = tmp_path / "google.json"
    f.write_text(json.dumps({"client_id": "c", "client_secret": "s", "refresh_token": "r"}), encoding="utf-8")
    settings = dataclasses.replace(settings, google_file=f)
    app, google = create_app(settings), FakeGoogle()
    app.state.ctx.calendar.google.send = google
    google.add_calendar(OWN, "Vault")
    monkeypatch.setattr(type(settings), "current_day", lambda self, now=None: dt.date.fromisoformat(DAY))
    app.state.ctx.vault.write_plan_hold(dt.date.fromisoformat(DAY), PLAN, [])
    return Env(app, google, settings)


def test_places_once_around_events(env):
    env.google.add_event("me@example.com", "e1", "授業", t("09:30"), t("10:40"))
    env.google.add_event("me@example.com", "e2", "終日", DAY, "2026-12-24")
    env.result(("near01", "09:00", "09:45"), ("far001", "13:00", "13:25"), ("strt01", "13:10", "14:00"))
    assert env.run() == {"placed": 3, "skipped": []}
    # 授業と重なる → その後の空き、ほかの提案と重なる → その後ろ。長さは変えない
    assert env.blocks() == {"near01": ("10:40", "11:25"), "far001": ("13:00", "13:25"), "strt01": ("13:25", "14:15")}
    writes = len(env.google.writes())
    assert env.run() is None and len(env.google.writes()) == writes


def test_only_open_planned_tasks_and_bad_rows(env):
    env.ctx.vault.tc.close_task("far001", "done", dt.date.fromisoformat(DAY))
    env.ctx.vault.write_plan_hold(dt.date.fromisoformat(DAY), [*PLAN, "wait01"], [])
    env.result(("near01", "09:00", "09:30"), ("near01", "15:00", "15:30"), ("far001", "10:00", "10:30"), ("wait01", "11:00", "11:30"),
               ("ovr001", "12:00", "12:30"), ("strt01", "13:00", "13:07"), ("nodue1", "14:00", "13:00"))
    assert env.run()["placed"] == 1
    assert env.blocks() == {"near01": ("09:00", "09:30")}


def test_past_time_and_midnight(env):
    env.result(("near01", "09:00", "09:30"), ("far001", "23:00", "23:45"), ("strt01", "23:30", "23:50"))
    r = env.run(now="22:58")
    assert env.blocks() == {"near01": ("23:00", "23:30"), "strt01": ("23:30", "23:50")}
    assert [(s["id"], s["reason"]) for s in r["skipped"]] == [("far001", "24時までに空きがありません")]


def test_redo_leaves_what_the_person_touched(env):
    env.result(*((i, f"{h}:00", f"{h}:30") for i, h in zip(PLAN, (10, 11, 12, 13))))
    env.run()
    env.event("near01").update(start={"dateTime": t("16:05")}, end={"dateTime": t("16:35")})   # Google で動かした
    env.event("far001")["status"] = "cancelled"                                                # Google で消した
    keep = env.event("strt01")["id"]
    env.result(("near01", "15:00", "15:30"), ("far001", "15:30", "16:00"), ("strt01", "16:00", "16:20"))
    assert env.run(now="09:00")["placed"] == 1
    # near01 はそのまま、far001 は戻らない、strt01 は near01 を避けて同じ予定のまま動く、nodue1 は時間割りから外れたので消える
    assert env.blocks() == {"near01": ("16:05", "16:35"), "strt01": ("16:35", "16:55")}
    assert env.event("strt01")["id"] == keep


def test_redo_keeps_started_and_same(env):
    env.result(("near01", "09:00", "10:00"), ("far001", "11:00", "11:30"))
    env.run()
    writes = len(env.google.writes())
    env.result(("near01", "14:00", "15:00"), ("far001", "11:00", "11:30"))
    env.run(now="09:20")
    assert env.blocks() == {"near01": ("09:00", "10:00"), "far001": ("11:00", "11:30")}
    assert len(env.google.writes()) == writes


def test_unreadable_or_untriaged_touches_nothing(env):
    env.result(("near01", "10:00", "10:30"))
    env.run()
    env.result()                                      # 1件も読めなかった
    assert env.run() == {"placed": 0, "skipped": []}
    env.n += 1
    env.ctx.db.add_today_draft("x", DAY, t("08:50"))
    (env.settings.routine_dir / "results" / "x.json").write_text('{"status": "done"}', encoding="utf-8")   # 仕分け前の結果
    assert env.run() is None
    assert env.blocks() == {"near01": ("10:00", "10:30")}


def test_retries_after_google_failure(env):
    env.result(("near01", "10:00", "10:30"), ("far001", "11:00", "11:30"))
    env.google.fail[("POST", "/events")] = (500, "だめ")
    with pytest.raises(GoogleError):
        env.run()
    assert env.run()["placed"] == 2
    # 作られたが応答が届かなかったとき
    env.result(("near01", "10:00", "10:30"), ("far001", "11:00", "11:30"), ("strt01", "12:00", "12:30"))
    real, lost = env.google.__call__, []

    def flaky(method, url, headers, data):
        out = real(method, url, headers, data)
        if method == "POST" and url.endswith("/events") and not lost:
            lost.append(1)
            raise TimeoutError
        return out
    env.ctx.calendar.google.send = flaky
    with pytest.raises(GoogleError):
        env.run()
    env.run()
    assert env.blocks() == {"near01": ("10:00", "10:30"), "far001": ("11:00", "11:30"), "strt01": ("12:00", "12:30")}


def test_get_today_draft_places_and_reports(env):
    env.result(("near01", "23:00", "23:30"))
    api = TestClient(env.app)
    r = api.get(f"/v1/days/{DAY}/today-draft").json()
    assert r["placement"] is not None and r["placement_error"] is None
    env.result(("near01", "10:00", "10:30"))
    env.google.down = True
    r = api.get(f"/v1/days/{DAY}/today-draft").json()
    assert r["status"] == "done" and r["placement"] is None and r["placement_error"]


def test_estimate(client, vault_dir):
    r = client.put("/v1/tasks/near01/estimate", json={"minutes": 45})
    assert r.status_code == 200 and r.json()["task"]["estimate"] == {"minutes": 45, "user": True}
    assert "〔所要 45分〕" in ledger(vault_dir) and "所要" not in r.json()["task"]["title"] + r.json()["task"]["body"]
    assert client.put("/v1/tasks/near01/estimate", json={"minutes": None}).json()["task"]["estimate"] is None
    for bad in (0, 7, 2000):
        assert client.put("/v1/tasks/near01/estimate", json={"minutes": bad}).status_code == 422
    assert client.put("/v1/tasks/done01/estimate", json={"minutes": 30}).status_code == 409


def test_helpers():
    busy = [(at("10:00"), at("11:00")), (at("11:10"), at("12:00"))]
    f = lambda hm, m: free_start(at(hm), dt.timedelta(minutes=m), busy, at("23:55"))
    assert f("09:03", 30) == at("09:05")
    assert f("09:45", 15) == at("09:45")
    assert f("09:50", 15) == at("12:00")   # 11:00〜11:10 には入らない
    assert f("10:30", 10) == at("11:00")
    assert parse_schedule(None) == [] and parse_schedule([1, {"id": "a"}]) == []
