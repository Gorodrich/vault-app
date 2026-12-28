"""作業ブロックが変わったことを端末に知らせる（requirements 4.56）。Google と FCM は偽物。"""
from __future__ import annotations

import dataclasses
import datetime as dt
import json
import sqlite3

import pytest
from fastapi.testclient import TestClient

from vault_api.db import Db
from vault_api.main import create_app
from vault_api.push import PushError

from .fake_google import FakeGoogle
from .test_push import FID, KEY, FakeFcm, key_file  # noqa: F401

DAY = "2026-12-23"
OWN = "vault@group"


def t(hm: str) -> str:
    return f"{DAY}T{hm}:00+09:00"


class Env:
    def __init__(self, app, google, fcm):
        self.ctx, self.google, self.fcm, self.http = app.state.ctx, google, fcm, TestClient(app)

    def register(self, **kw):
        assert self.http.put(f"/v1/devices/{FID}", json={"name": "13T", "key": KEY, "blocks": True} | kw).status_code == 200

    def read(self, day=DAY, device=FID):
        r = self.http.get(f"/v1/days/{day}/calendar", headers={"X-Vault-Device": device} if device else {})
        return r.json()["blocks"]["items"]

    def run(self, now="09:00"):
        """見回り1回。送ったものの優先度を返す"""
        n = len(self.fcm.sent)
        self.ctx.block_push.run(dt.datetime.fromisoformat(t(now)))
        return [m["android"]["priority"] for m in self.fcm.sent[n:]]

    def block(self, eid, start, end, **private):
        return self.google.add_event(OWN, eid, "題" + eid, t(start), t(end), {"vaultTask": "near01"} | private)


@pytest.fixture
def env(settings, tmp_path, monkeypatch, key_file):  # noqa: F811
    f = tmp_path / "google.json"
    f.write_text(json.dumps({"client_id": "c", "client_secret": "s", "refresh_token": "r"}), encoding="utf-8")
    app, google, fcm = create_app(dataclasses.replace(settings, google_file=f, fcm_file=key_file)), FakeGoogle(), FakeFcm()
    app.state.ctx.calendar.google.send, app.state.ctx.push.send = google, fcm
    google.add_calendar(OWN, "Vault")
    monkeypatch.setattr(type(settings), "current_day", lambda self, now=None: dt.date.fromisoformat(DAY))
    return Env(app, google, fcm)


def test_change_is_pushed_once_until_read(env):
    env.register()
    assert env.run() == []                       # ブロックがない
    e = env.block("a", "14:00", "15:00")
    assert env.run() == ["normal"]
    m = env.fcm.sent[-1]
    assert m["data"] == {"kind": "blocks"} and m["android"]["collapse_key"] == "blocks"
    assert env.run() == []                       # 同じ中身では送り直さない
    env.read()
    assert env.run() == []
    e["start"], e["end"] = {"dateTime": t("16:00")}, {"dateTime": t("17:00")}   # Google の側で動かした
    assert env.run() == ["normal"]
    env.read()
    e["status"] = "cancelled"
    assert env.run() == ["normal"]


def test_urgent_only_when_unread_and_near(env):
    env.register()
    env.block("a", "14:00", "15:00")
    assert env.run("09:00") == ["normal"]
    assert env.run("12:59") == []
    assert env.run("13:00") == ["high"]          # 1時間前になっても読まれていない
    assert env.fcm.sent[-1]["data"]["urgent"] == "1"
    assert env.run("13:01") == []
    assert env.run("14:00") == []                # 始まった分は、もう関係ない
    env.block("b", "20:00", "21:00")
    env.read()
    assert env.run("19:30") == []                # 読んであれば、近くても送らない
    env.block("c", "19:45", "19:55")
    assert env.run("19:30") == ["high"]


def test_done_block_is_a_change_and_is_marked(env):
    env.register()
    e = env.block("a", "14:00", "15:00")
    assert [b["done"] for b in env.read()] == [False]
    e["extendedProperties"]["private"]["vaultState"] = "done"
    assert env.run() == ["normal"]
    assert [b["done"] for b in env.read()] == [True]
    assert env.run() == []


def test_reads_that_do_not_count(env):
    env.register()
    env.block("a", "14:00", "15:00")
    env.read(device=None)
    env.read(day="2026-12-24")
    assert env.run() == ["normal"]


def test_only_devices_that_want_it(env):
    env.block("a", "14:00", "15:00")
    env.register(blocks=False)
    n = len(env.google.log)
    assert env.run() == [] and len(env.google.log) == n   # 受け取る端末がなければ Google も読まない
    env.register(chat=False)
    env.ctx.push.send_all({"kind": "chat"})
    assert env.fcm.sent == []
    assert env.run() == ["normal"]
    env.read()
    env.register(blocks=False)                   # オフにすると端末の予約は消える
    env.register()
    assert env.run() == ["normal"]


def test_failures(env):
    env.register()
    env.block("a", "14:00", "15:00")
    env.fcm.replies = [(503, {})]
    with pytest.raises(PushError):
        env.run()
    assert env.run() == ["normal"]               # 次の回にやり直す
    env.block("b", "16:00", "17:00")
    env.fcm.replies = [(400, {"error": {"message": "bad"}})]
    assert env.run() == ["normal"] and env.run() == []
    env.block("c", "18:00", "19:00")
    env.fcm.replies = [(404, {"error": {"details": [{"errorCode": "UNREGISTERED"}]}})]
    env.run()
    assert env.ctx.db.devices() == []


def test_old_devices_table_is_extended(tmp_path):
    p = tmp_path / "old.db"
    c = sqlite3.connect(p)
    c.execute("CREATE TABLE devices (fid TEXT PRIMARY KEY, name TEXT NOT NULL, key TEXT NOT NULL, updated_at TEXT NOT NULL)")
    c.execute("INSERT INTO devices VALUES ('f', '13T', 'k', 'x')")
    c.commit()
    c.close()
    db = Db(p)
    assert db.devices() == [{"fid": "f", "name": "13T", "key": "k", "chat": True, "blocks": False}]
    db.put_device("f", "13T", "k", chat=False, blocks=True)
    assert db.devices()[0]["blocks"] and not db.devices()[0]["chat"]
