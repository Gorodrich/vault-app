"""添付と資料の受け口（routers/files.py）の試験。"""
from __future__ import annotations

import dataclasses
import datetime as dt
import io
from pathlib import Path

from fastapi.testclient import TestClient
from PIL import Image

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


def test_thumb_of_uploaded_image(client, settings):
    def put(name, data):
        path = Path(client.post("/v1/uploads", files={"file": (name, data, "image/png")}).json()["path"])
        return f"/v1/uploads/{path.parent.parent.name}/{path.parent.name}/thumb", path

    def image(fmt, size=(1200, 600), mode="RGB", **kw):
        out = io.BytesIO()
        Image.new(mode, size, 0 if mode == "RGBA" else "red").save(out, fmt, **kw)
        return out.getvalue()

    url, path = put("写真 1.png", image("PNG"))
    r = client.get(url)
    assert r.status_code == 200 and r.headers["content-type"] == "image/jpeg"
    assert Image.open(io.BytesIO(r.content)).size == (480, 240)
    # 写真の向きの記録に合わせて回す
    exif = Image.Exif()
    exif[0x0112] = 6
    turned = client.get(put("a.jpg", image("JPEG", exif=exif))[0])
    assert Image.open(io.BytesIO(turned.content)).size == (240, 480)
    # 透けるところは白、小さい画像は大きくしない
    clear = Image.open(io.BytesIO(client.get(put("b.png", image("PNG", (20, 10), "RGBA"))[0]).content))
    assert clear.size == (20, 10) and clear.getpixel((5, 5)) == (255, 255, 255)
    assert client.get(put("c.png", b"not an image")[0]).status_code == 415
    path.unlink()
    assert client.get(url).status_code == 404
    assert client.get("/v1/uploads/2026-12-22/00000000/thumb").status_code == 404
    assert client.get("/v1/uploads/..%5C..%5Cx/00000000/thumb").status_code == 404
