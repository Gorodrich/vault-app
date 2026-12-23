# /// script
# requires-python = ">=3.13"
# dependencies = ["osmium>=4.0", "shapely>=2.1", "numpy>=2.2"]
# ///
"""場所の名前の一覧（places.db）を OpenStreetMap のデータから作る（requirements 4.52）。

メインPCで動かし、できたファイルだけを常時稼働機に置く。手順は server/README.md の「とどまった場所の名前」。

    uv run --script scripts/build_places.py <japan-latest.osm.pbf> <places.db>

元データ © OpenStreetMap contributors（ODbL）。入れるのは名前のある駅・施設・店・建物と、町名の境界だけ。
読み方は src/vault_api/places.py。
"""
from __future__ import annotations

import array
import math
import os
import sqlite3
import sys
import time

import numpy as np
import osmium
from shapely.geometry import LineString, MultiPolygon, Polygon
from shapely.ops import polygonize, unary_union

# 中にいればその名前で呼ぶ、大きな施設
BIG = {
    "amenity": set("university college school kindergarten hospital townhall conference_centre exhibition_centre courthouse library prison".split()),
    "shop": {"mall", "department_store"},
    "tourism": {"theme_park", "zoo", "aquarium", "museum"},
    "leisure": set("park stadium sports_centre golf_course water_park garden".split()),
    "aeroway": {"aerodrome", "terminal"},
    "landuse": {"industrial", "retail"},
}
# 名前があっても、とどまった場所の名前にはしないもの
SKIP = set("""parking parking_entrance parking_space bench vending_machine post_box atm shelter toilets bicycle_parking
motorcycle_parking waste_basket recycling drinking_water telephone fountain clock grave_yard waste_disposal information artwork
viewpoint pitch track vacant yes no charging_station bbq picnic_site picnic_table taxi garden playground slipway loading_dock
fire_hydrant hunting_stand letter_box smoking_area bus_station""".split())
# 住まいの建物の名前は入れない
HOME = set("house detached apartments residential terrace dormitory semidetached_house garage garages shed hut".split())
SPOT_KEYS = ("amenity", "shop", "tourism", "leisure", "office", "craft", "healthcare")


def classify(t: dict[str, str]) -> tuple[str, str] | None:
    """タグ → (組, 種類)。名前を付ける場所でなければ None"""
    if t.get("disused") == "yes" or t.get("abandoned") == "yes":
        return None
    if t.get("railway") in ("station", "halt") or (
            t.get("public_transport") == "station" and "yes" in (t.get("train"), t.get("subway"))):
        return "station", "station"
    if t.get("building") == "train_station":
        return "station", "train_station"
    for k, kinds in BIG.items():
        if t.get(k) in kinds:
            return "big", t[k]
    for k in SPOT_KEYS:
        if (v := t.get(k)) and v not in SKIP:
            return "spot", v
    if t.get("boundary") == "administrative" and t.get("admin_level") in ("7", "8", "9", "10"):
        return "admin", t["admin_level"]
    if t.get("place") in ("quarter", "neighbourhood", "suburb"):
        return "place", t["place"]
    b = t.get("building")
    return ("building", b) if b and b not in HOME else None


def label(t: dict[str, str]) -> str | None:
    n = " ".join((t.get("name:ja") or t.get("name") or "").split())
    if not n:
        return None
    branch = " ".join((t.get("branch") or t.get("branch:ja") or "").split())
    return f"{n} {branch}" if branch and branch not in n else n


def named(o) -> tuple[tuple[str, str], str] | None:
    t = dict(o.tags)
    c = classify(t)
    n = label(t) if c else None
    return (c, n) if n else None


class Out:
    def __init__(self, path: str):
        self.con = sqlite3.connect(path)
        self.con.executescript(
            "PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF;"
            "CREATE TABLE p(id INTEGER PRIMARY KEY, cls TEXT, kind TEXT, name TEXT, lat REAL, lon REAL, area REAL, rings BLOB);"
            "CREATE VIRTUAL TABLE r USING rtree(id, x0, x1, y0, y1);")
        self.n = self.bad = 0

    def _add(self, c, name, lat, lon, area, rings, box):
        self.n += 1
        self.con.execute("INSERT INTO p VALUES (?,?,?,?,?,?,?,?)", (self.n, *c, name, round(lat, 6), round(lon, 6), area, rings))
        self.con.execute("INSERT INTO r VALUES (?,?,?,?,?)", (self.n, *box))

    def point(self, c, name, lat, lon):
        self._add(c, name, lat, lon, None, None, (lon, lon, lat, lat))

    def area(self, c, name, polys):
        """面。基準の点からの差（1/1000度）を float32 で持つ。穴は持たない"""
        m = MultiPolygon([p for p in polys if p.area > 0]).buffer(0)
        if m.is_empty:
            self.bad += 1
            return
        m = m.simplify(0.0001 if c[0] == "admin" else 0.00003)
        q = m.representative_point()
        parts = list(m.geoms) if m.geom_type == "MultiPolygon" else [m]
        head, xy = array.array("i", [len(parts)]), array.array("f")
        for p in parts:
            pts = p.exterior.coords
            head.append(len(pts))
            for x, y in pts:
                xy.extend(((x - q.x) * 1e3, (y - q.y) * 1e3))
        x0, y0, x1, y1 = m.bounds
        square = 111320.0 ** 2 * math.cos(math.radians(q.y))
        self._add(c, name, q.y, q.x, round(m.area * square), head.tobytes() + xy.tobytes(), (x0, x1, y0, y1))


def main(src: str, dst: str) -> None:
    t0 = time.time()

    def log(*a):
        print(f"{time.time() - t0:5.0f}s", *a, flush=True)

    def read(kind, flt=None):
        return osmium.FileProcessor(src, kind).with_filter(flt or osmium.filter.KeyFilter("name", "name:ja"))

    tmp = dst + ".tmp"
    if os.path.exists(tmp):
        os.remove(tmp)
    out = Out(tmp)
    for o in read(osmium.osm.NODE):
        if hit := named(o):
            out.point(*hit, o.lat, o.lon)
    log("点", out.n)

    rels, want = [], set()
    for o in read(osmium.osm.RELATION):
        if o.tags.get("type") in ("multipolygon", "boundary") and (hit := named(o)):
            members = [m.ref for m in o.members if m.type == "w" and m.role in ("outer", "")]
            rels.append((*hit, members))
            want.update(members)
    ways, part = [], {}
    for o in read(osmium.osm.WAY):
        if len(o.nodes) > 3 and o.nodes[0].ref == o.nodes[-1].ref and (hit := named(o)):
            ways.append((*hit, array.array("q", [n.ref for n in o.nodes])))
    for o in read(osmium.osm.WAY, osmium.filter.IdFilter(want)):
        part[o.id] = array.array("q", [n.ref for n in o.nodes])
    log("面", len(ways), "＋", len(rels), "（線", len(part), "本）")

    # 面の点の座標。全国では数千万個になるので、番号順の配列で持つ（PBF の点は番号順に並んでいる）
    need = osmium.IdTracker()
    for refs in [w[2] for w in ways] + list(part.values()):
        for i in refs:
            need.add_node(i)
    ids, xs, ys = array.array("q"), array.array("i"), array.array("i")
    for o in read(osmium.osm.NODE, need.id_filter()):
        ids.append(o.id)
        xs.append(o.location.x)
        ys.append(o.location.y)
    ids, xs, ys = np.asarray(ids), np.asarray(xs) / 1e7, np.asarray(ys) / 1e7
    if not (ids[1:] > ids[:-1]).all():
        sys.exit("点が番号順に並んでいない PBF には対応していない")
    log("面の点", len(ids))

    def coords(refs):
        refs = np.asarray(refs)
        k = np.minimum(np.searchsorted(ids, refs), len(ids) - 1)
        k = k[ids[k] == refs]
        return np.column_stack((xs[k], ys[k]))

    for c, name, refs in ways:
        g = coords(refs)
        if len(g) > 3:
            try:
                out.area(c, name, [Polygon(g)])
            except Exception:
                out.bad += 1   # 形の壊れた面は飛ばす
    for c, name, members in rels:
        lines = [g for m in members if m in part and len(g := coords(part[m])) > 1]
        try:
            out.area(c, name, list(polygonize(unary_union([LineString(g) for g in lines]))))
        except Exception:
            out.bad += 1
    out.con.commit()
    out.con.execute("VACUUM")
    out.con.close()
    os.replace(tmp, dst)
    log(f"できた: {out.n} 件、{os.path.getsize(dst) / 1e6:.0f} MB（形が壊れていて飛ばした面 {out.bad}）")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
