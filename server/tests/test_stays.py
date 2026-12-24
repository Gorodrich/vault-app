"""とどまった場所（requirements 4.52）の試験。場所の名前の一覧は小さなものをその場で作る（場所は架空）。"""
from __future__ import annotations

import array
import dataclasses
import sqlite3

import pytest
from fastapi.testclient import TestClient

from vault_api.main import create_app
from vault_api.places import NO_NAME, Places

LAT, LON = 35.0, 135.0
M_LAT, M_LON = 1 / 111320.0, 1 / 91190.0   # およそ1m


def at(east: float, north: float) -> tuple[float, float]:
    return LAT + north * M_LAT, LON + east * M_LON


def make_places(path, points=(), squares=()):
    """points: (cls, kind, name, 東m, 北m)、squares: (cls, kind, name, 東m, 北m, 一辺m)"""
    con = sqlite3.connect(path)
    con.executescript("CREATE TABLE p(id INTEGER PRIMARY KEY, cls, kind, name, lat, lon, area, rings BLOB);"
                      "CREATE VIRTUAL TABLE r USING rtree(id, x0, x1, y0, y1);")
    n = 0
    for cls, kind, name, e, no in points:
        n += 1
        la, lo = at(e, no)
        con.execute("INSERT INTO p VALUES (?,?,?,?,?,?,NULL,NULL)", (n, cls, kind, name, la, lo))
        con.execute("INSERT INTO r VALUES (?,?,?,?,?)", (n, lo, lo, la, la))
    for cls, kind, name, e, no, side in squares:
        n += 1
        la, lo = at(e, no)
        h = side / 2
        ring = array.array("f")
        for x, y in ((-h, -h), (h, -h), (h, h), (-h, h), (-h, -h)):
            ring.extend((x * M_LON * 1e3, y * M_LAT * 1e3))
        con.execute("INSERT INTO p VALUES (?,?,?,?,?,?,?,?)",
                    (n, cls, kind, name, la, lo, side * side, array.array("i", [1, 5]).tobytes() + ring.tobytes()))
        con.execute("INSERT INTO r VALUES (?,?,?,?,?)", (n, lo - h * M_LON, lo + h * M_LON, la - h * M_LAT, la + h * M_LAT))
    con.commit()
    con.close()


@pytest.fixture
def places_file(tmp_path):
    f = tmp_path / "places.db"
    make_places(f, points=[("station", "station", "試験", 0, 0), ("spot", "cafe", "喫茶いち", 1000, 0), ("spot", "cafe", "喫茶に", 1010, 0),
                           ("spot", "books", "本屋", 2000, 0), ("place", "neighbourhood", "二丁目", 3000, 100),
                           ("station", "station", "北", 7000, 0), ("spot", "cafe", "喫茶さん", 7300, 0), ("spot", "cafe", "喫茶よん", 7310, 0),
                           ("spot", "office", "ビルの中の事務所", 8000, 0), ("spot", "office", "小さなビルの店", 8500, 0)],
                squares=[("big", "university", "試験大学", 5000, 0, 400), ("big", "library", "大学図書館", 5000, 0, 40),
                         ("admin", "7", "試験市", 3000, 0, 1500),
                         ("admin", "9", "北町", 7300, 0, 300), ("admin", "10", "北町一丁目", 7300, 0, 200),
                         ("building", "commercial", "大きなビル", 8000, 0, 80), ("building", "commercial", "小さなビル", 8500, 0, 30)])
    return f


@pytest.fixture
def sc(settings, places_file):
    # 書き込みを止めていても受ける（Vault には書かない）
    with TestClient(create_app(dataclasses.replace(settings, places_file=places_file, read_only=True))) as c:
        yield c


def test_names(places_file):
    p = Places(places_file)

    def name(lat, lon, acc):
        return p.lookup(lat, lon, acc)[0]

    assert name(*at(30, 0), 15) == "試験駅"
    assert name(*at(300, 0), 15) == "試験駅 付近"
    assert name(*at(2005, 0), 15) == "本屋"
    assert name(*at(2005, 0), 80) == NO_NAME   # 誤差が大きければ店の名前は付けない
    assert name(*at(1005, 0), 15) not in ("喫茶いち", "喫茶に")   # どちらか分からなければ付けない
    assert name(*at(3000, 0), 15) == "試験市二丁目 付近"
    assert name(*at(5000, 0), 15) == "試験大学"   # 中の図書館ではなく全体の名前
    assert name(*at(9000, 9000), 15) == NO_NAME
    assert name(*at(7305, 0), 15) == "北町一丁目（北駅 付近）"   # 町名と駅を並べる
    assert name(*at(8003, 0), 15) == "大きなビル"   # 中の店の点が近くても、大きな建物は建物の名前
    assert name(*at(8503, 0), 15) == "小さなビルの店"


def test_candidates(places_file):
    p = Places(places_file)
    assert p.lookup(*at(7303, 0), 15)[1] == ["喫茶さん", "喫茶よん"]   # 近い順
    assert p.lookup(*at(2005, 0), 15) == ("本屋", [])                # 付けた名前は候補に入れない
    assert p.lookup(*at(5000, 0), 15) == ("試験大学", ["大学図書館"])   # 決まった名前でも、ほかの候補を返す
    assert p.lookup(*at(9000, 9000), 15) == (NO_NAME, [])


def put(c, sid, start, end=None, **kw):
    return c.put(f"/v1/stays/{sid}", json={"start": start, "end": end, **kw})


def stays(c, day):
    return [(s["start"][11:16], s["end"] and s["end"][11:16], s["name"]) for s in c.get(f"/v1/days/{day}/diary").json()["stays"]]


def test_record_lookup_and_no_coordinates(sc):
    lat, lon = at(30, 0)
    r = put(sc, "stay-0001", "2026-12-18T17:07:00+09:00", lat=lat, lon=lon, acc=15)
    assert r.status_code == 200 and r.json()["name"] == "試験駅" and r.json()["named"] is False
    assert stays(sc, "2026-12-18") == [("17:07", None, "試験駅")]
    # 離れたら時刻だけ直る（UTC で来ても日本時間にそろえる）
    assert put(sc, "stay-0001", "2026-12-18T08:07:00Z", "2026-12-18T13:00:00Z", lat=lat, lon=lon, acc=15).status_code == 200
    assert stays(sc, "2026-12-18") == [("17:07", "22:00", "試験駅")]
    assert stays(sc, "2026-12-19") == []
    # 座標はどこにも残さない
    dump = "\n".join(sc.app.state.ctx.db.conn.iterdump())
    assert "stay-0001" in dump and f"{lat:.4f}" not in dump and f"{lon:.4f}" not in dump


def test_stay_over_night_is_on_both_days(sc):
    put(sc, "stay-0002", "2026-12-18T23:00:00+09:00", "2026-12-19T09:00:00+09:00", name="自宅")
    assert stays(sc, "2026-12-18") == stays(sc, "2026-12-19") == [("23:00", "09:00", "自宅")]
    # 4時までに離れたら前の日だけ
    put(sc, "stay-0002", "2026-12-18T23:00:00+09:00", "2026-12-19T03:30:00+09:00", name="自宅")
    assert stays(sc, "2026-12-19") == []


def test_open_stay_is_not_shown_in_the_future(sc):
    put(sc, "stay-0003", "2026-12-18T23:00:00+09:00", name="自宅")
    assert stays(sc, "2026-12-20") == [("23:00", None, "自宅")]
    assert stays(sc, "2999-01-01") == []


def test_names_given_by_the_person_win(sc):
    lat, lon = at(30, 0)
    pos = {"lat": lat, "lon": lon, "acc": 15}
    put(sc, "stay-0004", "2026-12-18T10:00:00+09:00", **pos)
    assert sc.patch("/v1/stays/stay-0004", json={"name": " 友人の\n家 "}).json()["name"] == "友人の 家"
    # あとから離れた時刻が届いても、名前はそのまま。端末の名前でも変わらない
    assert put(sc, "stay-0004", "2026-12-18T10:00:00+09:00", "2026-12-18T11:00:00+09:00", **pos).json()["name"] == "友人の 家"
    assert put(sc, "stay-0004", "2026-12-18T10:00:00+09:00", "2026-12-18T11:00:00+09:00", name="自宅").json()["name"] == "友人の 家"
    # 引いた名前は、端末が場所を登録して名前を送り直せば変わる
    put(sc, "stay-0005", "2026-12-18T12:00:00+09:00", **pos)
    assert put(sc, "stay-0005", "2026-12-18T12:00:00+09:00", name="自宅").json() | {"end": None} == {
        "id": "stay-0005", "start": "2026-12-18T12:00:00+09:00", "end": None, "name": "自宅", "named": True, "candidates": []}


def test_errors(sc, settings):
    start = "2026-12-18T10:00:00+09:00"
    assert put(sc, "stay-0006", start).status_code == 422                                      # 名前も座標もない
    assert put(sc, "stay-0006", start, "2026-12-18T09:00:00+09:00", name="x").status_code == 422
    assert put(sc, "stay-0006", "2026-12-18T10:00:00", name="x").status_code == 422            # 時差がない
    assert put(sc, "stay-0006", start, name="  ").status_code == 422
    assert sc.patch("/v1/stays/stay-9999", json={"name": "x"}).status_code == 404
    # 一覧がない間は、座標つきは端末に残させる。名前つきは受ける
    with TestClient(create_app(dataclasses.replace(settings, state_dir=settings.state_dir / "b"))) as c:
        assert put(c, "stay-0007", start, lat=LAT, lon=LON).status_code == 503
        assert put(c, "stay-0007", start, name="自宅").status_code == 200


def test_candidates_are_kept_without_coordinates(sc):
    lat, lon = at(7303, 0)
    pos = {"lat": lat, "lon": lon, "acc": 15}
    start = "2026-12-18T10:00:00+09:00"
    assert put(sc, "stay-0010", start, **pos).json()["candidates"] == ["喫茶さん", "喫茶よん"]
    # 本人が直した後も残す（選び直せるように）。送り直しでも名前は変わらない
    assert sc.patch("/v1/stays/stay-0010", json={"name": "喫茶よん"}).json()["candidates"] == ["喫茶さん", "喫茶よん"]
    r = put(sc, "stay-0010", start, **pos).json()
    assert (r["name"], r["candidates"]) == ("喫茶よん", ["喫茶さん", "喫茶よん"])
    dump = "\n".join(sc.app.state.ctx.db.conn.iterdump())
    assert f"{lat:.4f}" not in dump and f"{lon:.4f}" not in dump
    # 端末が自宅だと分かった場所は、周りの店の名前も消す
    put(sc, "stay-0011", start, **pos)
    assert put(sc, "stay-0011", start, name="自宅").json()["candidates"] == []


def test_old_table_is_upgraded_and_names_are_looked_up_again(tmp_path, settings, places_file):
    """候補の列がない前の表のまま動かし始め、端末が座標を送り直すと、名前と候補が新しくなる。"""
    s = dataclasses.replace(settings, places_file=places_file)
    start = "2026-12-18T10:00:00+09:00"
    with TestClient(create_app(s)) as c:
        file = c.app.state.ctx.db.conn.execute("PRAGMA database_list").fetchone()[2]
    con = sqlite3.connect(file)
    con.executescript("DROP TABLE stays; CREATE TABLE stays (id TEXT PRIMARY KEY, start_at TEXT NOT NULL, end_at TEXT, "
                      "name TEXT NOT NULL, named INTEGER NOT NULL);")
    con.execute("INSERT INTO stays VALUES ('stay-0012', ?, NULL, '北駅 付近', 0)", (start,))
    con.commit()
    con.close()
    lat, lon = at(7303, 0)
    with TestClient(create_app(dataclasses.replace(s, places_file=None))) as c:
        # 一覧がない間は、前の名前のまま時刻だけ直す
        r = put(c, "stay-0012", start, "2026-12-18T11:00:00+09:00", lat=lat, lon=lon, acc=15).json()
        assert (r["name"], r["end"][11:16], r["candidates"]) == ("北駅 付近", "11:00", [])
    with TestClient(create_app(s)) as c:
        r = put(c, "stay-0012", start, "2026-12-18T11:00:00+09:00", lat=lat, lon=lon, acc=15).json()
        assert (r["name"], r["candidates"]) == ("北町一丁目（北駅 付近）", ["喫茶さん", "喫茶よん"])
