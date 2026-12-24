"""座標から場所の名前を引く（requirements 4.52）。外のサービスには位置を送らない。

名前の一覧は OpenStreetMap から作った SQLite（scripts/build_places.py。Vault の外、リポジトリにも入れない）。
検索は標準ライブラリだけでできる。毎回開き直すので、ファイルを置き換えても再起動は要らない。
"""
from __future__ import annotations

import array
import math
import sqlite3
from pathlib import Path
from typing import NamedTuple

NO_NAME = "名前のない場所"
SEARCH_M = 600      # 周りを探す範囲
STATION_NEAR_M = 400   # 「（〇〇駅 付近）」と添える範囲
CANDIDATE_M = 100      # 名前の候補に出す範囲（これに位置の誤差を足す）
MAX_CANDIDATES = 10
LARGE_BUILDING = 3000   # m²。これより大きい建物の中では、点の店より建物の名前で呼ぶ

# 中に店や別の施設があっても、全体の名前で呼ぶもの
WHOLE = ("university", "college", "hospital", "theme_park", "zoo", "mall", "department_store", "aerodrome")
# 広いだけで居場所の名前としては弱いもの（ほかに手がかりがないときに使う）
WEAK = ("park", "industrial", "retail")


def metres(lat: float) -> tuple[float, float]:
    """緯度・経度1度の長さ（m）"""
    return 111320.0, 111320.0 * math.cos(math.radians(lat))


class Hit(NamedTuple):
    dist: float   # m。面の中なら 0
    cls: str      # station・big・spot・building・admin・place
    kind: str
    name: str
    area: float   # m²。点なら 0


def _distance(lat: float, lon: float, la: float, lo: float, rings: bytes | None) -> float:
    """点までの距離（m）。面なら、中にいれば 0。rings は [面の数, 各面の点の数…] の int32 と、基準の点からの差（1/1000度）の float32。"""
    a, b = metres(lat)
    if rings is None:
        return math.hypot((la - lat) * a, (lo - lon) * b)
    n = array.array("i", rings[:4])[0]
    counts = array.array("i", rings[4:4 + 4 * n])
    xy = array.array("f", rings[4 + 4 * n:])
    px, py = (lon - lo) * b, (lat - la) * a
    sx, sy = b / 1e3, a / 1e3
    best, k = math.inf, 0
    for c in counts:
        inside = False
        x1, y1 = xy[k] * sx, xy[k + 1] * sy
        for i in range(k + 2, k + 2 * c, 2):
            x2, y2 = xy[i] * sx, xy[i + 1] * sy
            if (y1 > py) != (y2 > py) and px < (x2 - x1) * (py - y1) / (y2 - y1) + x1:
                inside = not inside
            ux, uy = x2 - x1, y2 - y1
            length = ux * ux + uy * uy
            t = max(0.0, min(1.0, ((px - x1) * ux + (py - y1) * uy) / length)) if length else 0.0
            best = min(best, math.hypot(x1 + t * ux - px, y1 + t * uy - py))
            x1, y1 = x2, y2
        if inside:
            return 0.0
        k += 2 * c
    return best


class Places:
    def __init__(self, path: Path | None):
        self.path = path

    @property
    def ready(self) -> bool:
        return self.path is not None and self.path.is_file()

    def lookup(self, lat: float, lon: float, acc: float) -> tuple[str, list[str]]:
        """名前と、ほかの候補（近い順の店・施設・建物）。acc は位置の誤差（m）。

        店や施設がはっきりしなければ「町名（〇〇駅 付近）」、駅もなければ「市区と町名 付近」に倒す。
        はっきり決まった名前も外れることがあるので、候補はいつも返す。
        """
        con = sqlite3.connect(self.path.resolve().as_uri() + "?mode=ro", uri=True)
        try:
            hits = _near(con, lat, lon)
            name = _choose(lat, lon, acc, hits)
            return name, _candidates(acc, hits, name)
        finally:
            con.close()


def _near(con: sqlite3.Connection, lat: float, lon: float) -> list[Hit]:
    a, b = metres(lat)
    dy, dx = SEARCH_M / a, SEARCH_M / b
    rows = con.execute("SELECT cls, kind, name, lat, lon, area, rings FROM r JOIN p USING (id) "
                       "WHERE x1 >= ? AND x0 <= ? AND y1 >= ? AND y0 <= ?", (lon - dx, lon + dx, lat - dy, lat + dy))
    hits = [Hit(_distance(lat, lon, la, lo, rings), cls, kind, name, area or 0) for cls, kind, name, la, lo, area, rings in rows]
    return sorted(h for h in hits if h.dist <= SEARCH_M)


def _candidates(acc: float, hits: list[Hit], chosen: str) -> list[str]:
    reach = CANDIDATE_M + min(acc, 100)
    names = dict.fromkeys(h.name for h in hits if h.cls in ("spot", "big", "building") and h.dist <= reach)
    return [n for n in names if n != chosen][:MAX_CANDIDATES]


def _station(name: str) -> str:
    return name if name.endswith("駅") else name + "駅"


def _choose(lat: float, lon: float, acc: float, hits: list[Hit]) -> str:
    slack = min(acc, 100) * 0.5

    def within(cls: str, r: float) -> list[Hit]:
        return [h for h in hits if h.cls == cls and h.dist <= r]

    big = [h for h in within("big", slack) if h.dist == 0 or acc <= 50]
    inside = sorted((h for h in big if h.dist == 0), key=lambda h: h.area)   # 小さい順
    whole = [h for h in inside if h.kind in WHOLE]
    if whole:
        return whole[-1].name
    if inside and inside[0].kind not in WEAK:
        return inside[0].name

    # 駅: 駅舎の建物（train_station）の名前は使わず、近くの駅の名前にする。駅の面は縁から、点は中心から測る
    stations = [h for h in within("station", STATION_NEAR_M) if h.kind != "train_station"]
    at = [h for h in stations if h.dist <= (20 if h.area else 120) + slack]
    if not at and any(h.kind == "train_station" for h in within("station", 20 + slack)):
        at = stations[:1]
    if at:
        return _station(at[0].name)

    # 店: 位置がよいときだけ。建物の中にいるか、2番目よりはっきり近いとき
    spots = within("spot", max(25, slack + 15)) if acc <= 30 else []
    own = [h for h in spots if h.dist == 0 and h.area]
    if len(own) == 1:
        return own[0].name
    building = [h for h in within("building", slack) if h.dist == 0]
    large = [h for h in building if h.area >= LARGE_BUILDING]
    if large:   # 大きな建物の中では、いちばん近い店の点でも当てにならない（店は候補に出る）
        return large[0].name
    if spots and (len(spots) == 1 or spots[1].dist >= max(20, spots[0].dist * 3)):
        return spots[0].name

    for found in (building, inside, big):
        if found:
            return found[0].name
    levels: dict[str, str] = {}
    for h in within("admin", 0):
        levels.setdefault(h.kind, h.name)
    town, block = levels.get("9", ""), levels.get("10", "")
    if town in block:   # 丁目（「北町」の中の「北町一丁目」）。小字など、町名を含まないものは使わない
        town = block
    town = town or next((h.name for h in hits if h.cls == "place"), "")
    if stations:
        near = _station(stations[0].name) + " 付近"
        return f"{town}（{near}）" if town else near
    name = levels.get("7", "") + levels.get("8", "") + town
    return name + " 付近" if name else NO_NAME
