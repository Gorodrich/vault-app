"""日記の材料（requirements 4.52）。場所と予定は架空。"""
from __future__ import annotations

import datetime as dt

from .test_calendar import DAY, OWN, api, app, google, own  # noqa: F401  （fixture）


def add(app, sid, start, end, name, named=False, candidates=()):
    app.state.ctx.db.put_stay(sid, start, end, name, named, list(candidates))


def ask(api, at, day=DAY, key="req-abc"):
    r = api.post(f"/v1/days/{day}/diary-draft", json={"at": at}, headers={"Idempotency-Key": key})
    assert r.status_code == 202
    return api.app.state.ctx.settings.diary_material_dir / f"{day}.md"


def test_stays_and_events_are_written_before_the_request(api, app, google, own):  # noqa: F811
    me = "me@example.com"
    google.add_event(me, "a", "休業", DAY, "2026-12-24")
    google.add_event(me, "b", "バイト\n（催事）", f"{DAY}T13:30:00+09:00", f"{DAY}T21:30:00+09:00", location="試験ビル")
    google.add_event(OWN, "c", "ブロック", f"{DAY}T10:00:00+09:00", f"{DAY}T11:00:00+09:00", {"vaultTask": "near01"})
    add(app, "stay-0001", "2026-12-22T22:00:00+09:00", f"{DAY}T11:00:00+09:00", "自宅", True)
    add(app, "stay-0002", f"{DAY}T11:00:00+09:00", f"{DAY}T11:37:00+09:00", "自宅", True)       # 続きは1行に
    add(app, "stay-0003", f"{DAY}T17:43:00+09:00", f"{DAY}T21:42:00+09:00", "試験駅", False, ["喫茶いち", "食堂"])
    add(app, "stay-0004", "2026-12-24T00:18:00+09:00", None, "自宅", True)
    add(app, "stay-0005", "2026-12-24T05:00:00+09:00", None, "後の場所")                          # 頼んだ後
    f = ask(api, "2026-12-24T01:00:00+09:00")
    assert f.read_text(encoding="utf-8") == """### 2026-12-23 の記録（翌01:00 時点）
とどまった場所（端末の自動の記録）:
- 前から–11:37 自宅
- 17:43–21:42 試験駅（名前は推定。近くの候補: 喫茶いち、食堂）
- 翌00:18–（まだいる） 自宅
予定（Google カレンダー）:
- 終日 休業
- 13:30–21:30 バイト （催事）（場所: 試験ビル）
"""


def test_up_all_night_goes_past_four(api, app, google, own):  # noqa: F811
    add(app, "stay-0001", "2026-12-24T04:30:00+09:00", None, "試験店")
    assert "翌04:30–（まだいる） 試験店" in ask(api, "2026-12-24T05:44:00+09:00").read_text(encoding="utf-8")
    # 済んだ日を後から頼んだときは、次の朝4時まで
    add(app, "stay-0002", f"{DAY}T04:30:00+09:00", f"{DAY}T05:00:00+09:00", "朝の店")
    old = ask(api, f"{DAY}T12:00:00+09:00", "2026-12-22", "req-old").read_text(encoding="utf-8")
    assert "朝の店" not in old and "- 記録なし" in old and "- なし" in old


def test_diary_is_asked_even_if_material_fails(api, app, google, own, monkeypatch):  # noqa: F811
    google.down = True
    f = ask(api, f"{DAY}T23:00:00+09:00")
    assert "- 読めなかった" in f.read_text(encoding="utf-8")
    monkeypatch.setattr(app.state.ctx.db, "stays_between", lambda *a: 1 / 0)
    ask(api, f"{DAY}T23:10:00+09:00", key="req-def")
    assert (app.state.ctx.settings.routine_dir / "requests.jsonl").read_text(encoding="utf-8").count("\n") == 2


def test_old_files_are_removed(api, app, google, own):  # noqa: F811
    d = app.state.ctx.settings.diary_material_dir
    d.mkdir(parents=True)
    for x in (31, 30):
        (d / f"{dt.date.fromisoformat(DAY) - dt.timedelta(days=x)}.md").write_text("x", encoding="utf-8")
    ask(api, f"{DAY}T23:00:00+09:00")
    assert sorted(f.name for f in d.iterdir()) == ["2026-11-23.md", f"{DAY}.md"]
