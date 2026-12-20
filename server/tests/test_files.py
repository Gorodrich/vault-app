"""添付と資料の受け口（routers/files.py）の試験。"""
from __future__ import annotations

import dataclasses
import datetime as dt
from pathlib import Path

from fastapi.testclient import TestClient

from vault_api.main import create_app
from vault_api.routers.files import purge_uploads, safe_name


def test_upload_goes_outside_vault(client, settings, vault_dir):
    r = client.post("/v1/uploads", files={"file": ("../メモ 1.pdf", b"%PDF-1", "application/pdf")})
    assert r.status_code == 201
    body = r.json()
    path = Path(body["path"])
    assert body["name"] == "メモ 1.pdf" and body["size"] == 6
    assert path.read_bytes() == b"%PDF-1"
    assert settings.uploads_dir in path.parents and vault_dir not in path.parents
    # 書き込みを止めていても受ける（Vault は書かない）
    ro = TestClient(create_app(dataclasses.replace(settings, read_only=True)))
    assert ro.post("/v1/uploads", files={"file": ("a.txt", b"x", "text/plain")}).status_code == 201
    assert client.post("/v1/uploads", files={"file": ("e.txt", b"", "text/plain")}).status_code == 422
    named = client.post("/v1/uploads", files={"file": ("x", b"1", "image/png")}, data={"name": "写真 2.png"}).json()
    assert named["name"] == "写真 2.png"


def test_inbox_puts_file_in_vault_without_overwriting(client, settings, vault_dir):
    def put(name, data, key=None):
        return client.post("/v1/inbox", files={"file": (name, data, "application/pdf")},
                           headers={"Idempotency-Key": key} if key else {})
    a = put("資料.pdf", b"1", key="k1")
    assert a.status_code == 201 and a.json()["path"] == "20_資料/新規/資料.pdf"
    assert put("資料.pdf", b"1", key="k1").json() == a.json()     # 送り直しは同じ結果（2つ目を作らない）
    b = put("資料.pdf", b"2")
    assert b.json()["path"] == "20_資料/新規/資料 (2).pdf"
    assert (vault_dir / "20_資料/新規/資料.pdf").read_bytes() == b"1"
    assert (vault_dir / "20_資料/新規/資料 (2).pdf").read_bytes() == b"2"
    assert not list((vault_dir / "20_資料/新規").glob(".*"))   # 一時名のファイルは残らない
    ro = TestClient(create_app(dataclasses.replace(settings, read_only=True)))
    assert ro.post("/v1/inbox", files={"file": ("x.pdf", b"1", "application/pdf")}).status_code == 503


def test_safe_name_and_purge(tmp_path):
    assert safe_name("C:\\a\\b\\.秘密.pdf") == "秘密.pdf"
    assert safe_name("") == "共有"
    old = tmp_path / "2026-10-01"
    new = tmp_path / "2026-12-19"
    for d in (old, new):
        (d / "x").mkdir(parents=True)
    purge_uploads(tmp_path, now=dt.datetime(2026, 12, 20, 12, tzinfo=dt.timezone(dt.timedelta(hours=9))).timestamp())
    assert not old.exists() and new.exists()
