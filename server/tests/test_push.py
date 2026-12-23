"""プッシュ通知（requirements 4.51）の試験。Google は偽物にし、鍵はその場で作る。"""
from __future__ import annotations

import base64
import dataclasses
import json
import sys
import urllib.parse
from pathlib import Path

import jwt
import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from fastapi.testclient import TestClient

from tests.test_chats import events, wait_until
from vault_api import push as push_mod
from vault_api.main import create_app

FAKE = Path(__file__).with_name("fake_claude.py")
FID = "cAbCdEfGhIjKlMnOpQrStU"
KEY = base64.b64encode(bytes(range(32))).decode()
PRIVATE = rsa.generate_private_key(public_exponent=65537, key_size=2048)


class FakeFcm:
    def __init__(self):
        self.sent: list[dict] = []
        self.tokens = 0
        self.replies: list[tuple[int, dict] | OSError] = []   # 先に返すもの（なければ 200）

    def __call__(self, method, url, headers, data):
        if url == push_mod.TOKEN_URL:
            form = urllib.parse.parse_qs(data.decode())
            claims = jwt.decode(form["assertion"][0], PRIVATE.public_key(), algorithms=["RS256"], audience=push_mod.TOKEN_URL)
            assert claims["iss"] == "sa@example.com" and claims["scope"] == push_mod.SCOPE
            self.tokens += 1
            return 200, json.dumps({"access_token": f"t{self.tokens}", "expires_in": 3600}).encode()
        assert url == "https://fcm.googleapis.com/v1/projects/proj/messages:send"
        assert headers["Authorization"] == f"Bearer t{self.tokens}"
        self.sent.append(json.loads(data)["message"])
        r = self.replies.pop(0) if self.replies else (200, {"name": "x"})
        if isinstance(r, OSError):
            raise r
        return r[0], json.dumps(r[1]).encode()

    def opened(self, i=-1) -> dict:
        raw = base64.b64decode(self.sent[i]["data"]["box"])
        return json.loads(AESGCM(base64.b64decode(KEY)).decrypt(raw[:12], raw[12:], None))


@pytest.fixture
def key_file(tmp_path):
    f = tmp_path / "fcm.json"
    pem = PRIVATE.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
    f.write_text(json.dumps({"project_id": "proj", "client_email": "sa@example.com", "private_key": pem.decode(),
                             "private_key_id": "k1"}))
    return f


@pytest.fixture
def pc(settings, key_file, monkeypatch):
    monkeypatch.setattr(push_mod, "RETRY_AFTER", (0, 0))
    app = create_app(dataclasses.replace(settings, claude_cmd=(sys.executable, str(FAKE)), fcm_file=key_file))
    app.state.ctx.push.send = fcm = FakeFcm()
    with TestClient(app) as c:
        c.fcm = fcm
        yield c


def register(c, fid=FID):
    r = c.put(f"/v1/devices/{fid}", json={"name": "13T", "key": KEY})
    assert r.status_code == 200
    return r.json()


def test_reply_is_pushed_encrypted(pc):
    assert register(pc) == {"push": True}
    chat = pc.post("/v1/chats", json={"text": "ひみつの相談"}).json()["chat"]
    wait_until(lambda: pc.fcm.sent)
    m = pc.fcm.sent[0]
    assert m["fid"] == FID and m["android"] == {"priority": "high"} and set(m["data"]) == {"box"}
    assert "ひみつ" not in json.dumps(m, ensure_ascii=False)
    p = pc.fcm.opened()
    assert (p["kind"], p["chat_id"], p["status"], p["title"]) == ("chat", chat["id"], "done", "ひみつの相談")
    assert p["text"].startswith('{"argv"') and len(p["text"]) <= 81


def test_error_is_pushed_but_stop_is_not(pc):
    register(pc)
    stopped = pc.post("/v1/chats", json={"text": "sleep"}).json()["chat"]["id"]
    wait_until(lambda: pc.app.state.ctx.chats.procs.get(stopped))
    pc.post(f"/v1/chats/{stopped}/stop")
    assert events(pc, stopped)[-1]["data"]["data"]["status"] == "stopped"
    failed = pc.post("/v1/chats", json={"text": "fail"}).json()["chat"]["id"]
    wait_until(lambda: pc.fcm.sent)
    assert len(pc.fcm.sent) == 1
    p = pc.fcm.opened()
    assert (p["chat_id"], p["status"]) == (failed, "error") and "boom" in p["text"]


def test_gone_device_is_removed_and_others_get_it(pc):
    register(pc)
    register(pc, "d" * 22)
    pc.fcm.replies = [(404, {"error": {"message": "x", "details": [{"errorCode": "UNREGISTERED"}]}})]
    pc.app.state.ctx.push.send_all({"kind": "chat"})
    assert [m["fid"] for m in pc.fcm.sent] == [FID, "d" * 22]
    assert [d["fid"] for d in pc.app.state.ctx.db.devices()] == ["d" * 22]


def test_retry_and_token_renewal(pc):
    register(pc)
    push = pc.app.state.ctx.push
    pc.fcm.replies = [(503, {}), ConnectionError(), (200, {})]
    push.send_all({})
    assert len(pc.fcm.sent) == 3 and pc.fcm.tokens == 1
    pc.fcm.replies = [(401, {})]
    push.send_all({})
    assert len(pc.fcm.sent) == 5 and pc.fcm.tokens == 2
    pc.fcm.replies = [(400, {"error": {"message": "bad"}})]   # 送り直さない。登録も消さない
    push.send_all({})
    assert len(pc.fcm.sent) == 6 and len(pc.app.state.ctx.db.devices()) == 1


def test_register_again_and_delete(pc):
    register(pc)
    register(pc)
    assert len(pc.app.state.ctx.db.devices()) == 1
    assert pc.put(f"/v1/devices/{FID}", json={"name": "x", "key": "短い"}).status_code == 422
    assert pc.delete(f"/v1/devices/{FID}").status_code == 200
    assert pc.app.state.ctx.db.devices() == []


def test_without_key_file_nothing_happens(settings):
    app = create_app(dataclasses.replace(settings, claude_cmd=(sys.executable, str(FAKE))))
    with TestClient(app) as c:
        assert register(c) == {"push": False}
        chat = c.post("/v1/chats", json={"text": "相談"}).json()["chat"]
        assert events(c, chat["id"])[-1]["data"]["data"]["status"] == "done"
