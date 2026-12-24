from __future__ import annotations

import contextlib
import dataclasses
import datetime as dt
import re
import shutil
from pathlib import Path

from fastapi.testclient import TestClient

from vault_api.main import create_app
from vault_api.triage import weekly_slot
from vault_api.vault import fm_list, set_fm_list

from .conftest import ledger

DAY = "2026-12-19"   # 土曜
SAT = 5


def ids(cards):
    return [c["task"]["id"] for c in cards]


# ---------- 朝のカード ----------
def test_morning_cards_follow_the_rules(client):
    r = client.get(f"/v1/days/{DAY}/cards", params={"kind": "morning"}).json()
    reasons = {c["task"]["id"]: c["reason"] for c in r["cards"]}
    assert reasons["ovr001"] == "overdue"
    assert reasons["near01"] == "due_soon"
    assert reasons["cand01"] == "due_soon"
    assert reasons["strt01"] == "started"
    assert reasons["nxt001"] == "next"        # プロジェクトの next の 🆔
    assert "futr01" not in reasons            # 🛫 が明日以降は、期限が近くても出さない
    assert "wait01" not in reasons            # 待ちはカードにせず、待ちの一覧へ
    assert "old001" not in reasons            # 済みは「## 未完了」節に残っていても出さない
    for tid in ("far001", "nodue1"):           # 週1回のものは割り当てた曜日だけ
        assert (tid in reasons) == (weekly_slot(tid) == SAT)
    order = ids(r["cards"])
    assert order[0] == "ovr001"                # 期限切れが先頭
    assert order.index("cand01") < order.index("nxt001") < order.index("strt01")   # 次の一手は期限の近いものの後
    assert [w["id"] for w in r["waiting"]] == ["wait01", "wait02"]
    assert r["waiting"][0]["wait_days"] == 4
    assert r["waiting"][0]["unwait_candidate"] is None
    assert r["waiting"][1]["unwait_candidate"] == {"date": "2026-12-18", "reason": "鈴木さんからメール"}


def test_plan_hold_and_held_cards(client, vault_dir):
    # 前の日に保留にしたものは、翌朝カードに出る
    assert client.put("/v1/days/2026-12-18/plan", json={"plan": ["strt01"], "hold": ["far001"]}).status_code == 200
    note = (vault_dir / "10_メモ/日記/2026/12/2026-12-18.md").read_text(encoding="utf-8")
    assert "plan: [strt01]" in note and "hold: [far001]" in note
    r = client.get(f"/v1/days/{DAY}/cards").json()
    reasons = {c["task"]["id"]: c["reason"] for c in r["cards"]}
    assert reasons["far001"] == "held"

    # 今日振り分けたものは、カードから消え、帯に出る
    client.put(f"/v1/days/{DAY}/plan", json={"plan": ["near01", "ovr001"], "hold": ["far001"]})
    r = client.get(f"/v1/days/{DAY}/cards").json()
    assert not {"near01", "ovr001", "far001"} & set(ids(r["cards"]))
    s = client.get(f"/v1/days/{DAY}/summary").json()
    assert [t["id"] for t in s["plan_tasks"]] == ["near01", "ovr001"]
    assert s["morning_done"] is False
    client.put(f"/v1/days/{DAY}/triage/morning")
    assert client.get(f"/v1/days/{DAY}/summary").json()["morning_done"] is True

    # 夜は plan のうち未完了のもの
    client.post("/v1/tasks/near01/done", json={})
    r = client.get(f"/v1/days/{DAY}/cards", params={"kind": "night"}).json()
    assert ids(r["cards"]) == ["ovr001"]

    # 夜の締め: 右（明日やる）は翌日の plan に書き、夜のカードから消え、翌朝はカードでなく帯に出る
    client.put(f"/v1/days/{DAY}/plan", json={"plan": ["near01", "ovr001", "strt01"], "hold": ["far001"]})
    client.put("/v1/days/2026-12-20/plan", json={"plan": ["ovr001"], "hold": []})
    r = client.get(f"/v1/days/{DAY}/cards", params={"kind": "night"}).json()
    assert ids(r["cards"]) == ["strt01"]
    assert "ovr001" not in ids(client.get("/v1/days/2026-12-20/cards").json()["cards"])
    assert [t["id"] for t in client.get("/v1/days/2026-12-20/summary").json()["plan_tasks"]] == ["ovr001"]
    # 左（保留）は今日の plan から hold へ移し、翌朝「前に保留にした」で出る
    client.put(f"/v1/days/{DAY}/plan", json={"plan": ["near01", "ovr001"], "hold": ["far001", "strt01"]})
    assert ids(client.get(f"/v1/days/{DAY}/cards", params={"kind": "night"}).json()["cards"]) == []
    client.put("/v1/days/2026-12-20/plan", json={"plan": [], "hold": []})
    reasons = {c["task"]["id"]: c["reason"] for c in client.get("/v1/days/2026-12-20/cards").json()["cards"]}
    assert reasons["far001"] == "held"


def test_plan_rejects_overlap_and_bad_ids(client):
    assert client.put(f"/v1/days/{DAY}/plan", json={"plan": ["a1"], "hold": ["a1"]}).status_code == 422
    assert client.put(f"/v1/days/{DAY}/plan", json={"plan": ["../x"], "hold": []}).status_code == 422


def test_summary(client):
    s = client.get("/v1/days/2026-12-19/summary").json()
    assert s["overdue"] == 1                   # ovr001（wait01 は待ちなので数えない）
    assert s["due_soon"] == 3                  # near01・futr01・cand01
    assert s["waiting"] == 2                   # wait01・wait02
    assert s["yesterday_notes"] == 2
    s18 = client.get("/v1/days/2026-12-18/summary").json()
    assert "試験の予定" in s18["auto"] and "<!--" not in s18["auto"]
    assert s18["plan"] == [] and s18["hold"] == []   # キーがないノートは空として扱う


# ---------- タスクの書き換え ----------
def test_done_is_idempotent_and_conflicts(client, vault_dir):
    h = {"Idempotency-Key": "op-1"}
    body = {"at": "2026-12-19T01:30:00+09:00", "reason": "アプリから"}   # 朝4時より前は前日の活動日
    r1 = client.post("/v1/tasks/near01/done", json=body, headers=h)
    assert r1.status_code == 200
    assert r1.json()["task"]["status"] == "done" and r1.json()["task"]["done"] == "2026-12-18"
    text = ledger(vault_dir)
    # 📁 と 🆔 の順・注記を同じ行に書くか字下げの行に書くかは、task_cards.py の版で違う（構築方針 決定事項46）
    assert re.search(r"^- \[x\] 近い期限.* 🆔 near01", text, re.M) and "（本人・済 2026-12-18: アプリから）" in text

    r2 = client.post("/v1/tasks/near01/done", json=body, headers=h)   # 送り直し: 同じ結果
    assert r2.status_code == 200 and r2.json() == r1.json()
    assert ledger(vault_dir) == text

    r3 = client.post("/v1/tasks/near01/done", json=body, headers={"Idempotency-Key": "op-2"})
    assert r3.status_code == 409 and r3.json()["task"]["status"] == "done"

    assert client.post("/v1/tasks/nothere/done", json={}).status_code == 404
    detail = client.get("/v1/tasks/near01").json()
    assert detail["events"] == [{"kind": "done", "at": "2026-12-19T01:30:00+09:00"}]


def test_idempotency_key_reused_for_other_operation(client):
    h = {"Idempotency-Key": "same"}
    assert client.post("/v1/tasks/near01/done", json={}, headers=h).status_code == 200
    assert client.post("/v1/tasks/ovr001/done", json={}, headers=h).status_code == 422


def test_cancel_reopen_due_wait_candidate(client, vault_dir):
    assert client.post("/v1/tasks/ovr001/cancel", json={"reason": "不要"}).json()["task"]["status"] == "cancelled"
    assert client.post("/v1/tasks/ovr001/reopen", json={}).json()["task"]["status"] == "open"
    assert client.post("/v1/tasks/ovr001/reopen", json={}).status_code == 409

    r = client.put("/v1/tasks/far001/due", json={"due": "2027-04-01"})
    assert r.status_code == 200 and r.json()["task"]["due"] == "2027-04-01"
    r = client.put("/v1/tasks/far001/due", json={"due": None, "reason": "当面やらない"})
    assert r.status_code == 200 and r.json()["task"]["due"] is None
    assert "（本人・期限なし " in ledger(vault_dir) and "〈期限: 2027-04-01〉" in ledger(vault_dir)
    assert client.put("/v1/tasks/far001/due", json={"due": None}).status_code == 409   # もう期限がない

    r = client.put("/v1/tasks/nodue1/wait", json={"what": "佐藤・返事"})
    assert r.json()["task"]["wait"]["what"] == "佐藤・返事"
    assert client.delete("/v1/tasks/nodue1/wait").json()["task"]["wait"] is None
    assert client.delete("/v1/tasks/nodue1/wait").status_code == 409

    assert client.delete("/v1/tasks/wait02/unwait-candidate").json()["task"]["unwait_candidate"] is None
    assert "（本人・解除候補却下 " in ledger(vault_dir)
    assert client.delete("/v1/tasks/wait02/unwait-candidate").status_code == 409
    assert client.get("/v1/tasks/wait02").json()["wait"] is not None          # 待ちは続く

    assert client.delete("/v1/tasks/cand01/candidate").json()["task"]["candidate"] is None
    assert "（本人・候補却下" in ledger(vault_dir)


def test_done_on_candidate_is_approve(client, vault_dir):
    """完了候補のあるタスクの「済み」は、Discord の「承認」と同じ注記にする。"""
    r = client.post("/v1/tasks/cand01/done", json={"reason": "候補の根拠どおり"})
    assert r.status_code == 200 and r.json()["task"]["status"] == "done"
    text = ledger(vault_dir)
    assert "（本人・承認 " in text and ": 候補の根拠どおり）" in text
    assert "（完了候補 2026-12-18: メールで確認）" in text      # 候補の印は根拠の注記に変わる
    client.post("/v1/tasks/near01/done", json={})
    assert "（本人・済 " in ledger(vault_dir)                    # 候補のないタスクは今までどおり


def test_lock_timeout_is_503(client, monkeypatch):
    """ほかのプロセスがロックを持ち続けているとき（task_cards.file_lock の TimeoutError）は 503。"""
    tc = client.app.state.ctx.vault.tc

    def busy(*a, **kw):
        raise TimeoutError("busy")
    monkeypatch.setattr(tc, "close_task", busy)
    assert client.post("/v1/tasks/near01/done", json={}).status_code == 503


def test_daily_note_writes_take_the_file_lock(client, vault_dir, monkeypatch):
    """日次ノートの書き込みは routine_bot と同じ task_cards.file_lock の中で行う。"""
    import contextlib
    tc = client.app.state.ctx.vault.tc
    taken = []

    @contextlib.contextmanager
    def spy(path, timeout=None):
        taken.append(Path(path).name)
        yield
    monkeypatch.setattr(tc, "file_lock", spy)
    client.put(f"/v1/days/{DAY}/plan", json={"plan": ["near01"], "hold": []})
    client.post(f"/v1/days/{DAY}/notes", json={"text": "一言"})
    assert taken == [f"{DAY}.md", f"{DAY}.md"]


def test_read_only_blocks_writes(settings):
    c = TestClient(create_app(dataclasses.replace(settings, read_only=True)))
    assert c.post("/v1/tasks/near01/done", json={}).status_code == 503
    assert c.post(f"/v1/days/{DAY}/notes", json={"text": "x"}).status_code == 503
    assert c.get(f"/v1/days/{DAY}/cards").status_code == 200
    assert c.get("/v1/status").json()["read_only"] is True


# ---------- 一言 ----------
def test_note_appends_to_manual_section(client, vault_dir):
    r = client.post(f"/v1/days/{DAY}/notes", json={"text": "一行目\n二行目", "at": "2026-12-19T21:05:00+09:00"})
    assert r.status_code == 201
    note = (vault_dir / "10_メモ/日記/2026/12/2026-12-19.md").read_text(encoding="utf-8")   # テンプレートから作られる
    assert note.endswith("## 手動\n<!-- ここに1行1項目で書く -->\n21:05 一行目\n  二行目\n")
    assert "created: 2026-12-19" in note


# ---------- タスクの一覧・group ----------
def test_task_groups(client):
    tasks = {t["id"]: t for t in client.get("/v1/tasks").json()["tasks"]}
    assert tasks["near01"]["group"] == "Vault・AI秘書"     # 📁 のプロジェクトの group
    assert tasks["nodue1"]["group"] == "DS鯖の運営"        # タグ #サーバー/* で補う
    assert tasks["ovr001"]["group"] == "生活"
    assert tasks["far001"]["group"] == "その他"
    assert tasks["ovr001"]["title"] == "期限切れのタスク"
    assert "old001" not in tasks and "done01" not in tasks
    assert "done01" in {t["id"] for t in client.get("/v1/tasks", params={"status": "all"}).json()["tasks"]}


# ---------- プロジェクト ----------
def test_projects(client):
    groups = client.get("/v1/projects").json()["groups"]
    assert [g["group"] for g in groups] == ["DS鯖の運営", "Vault・AI秘書", "生活", "PC・ツール", "その他"]
    p = groups[1]["projects"][0]
    assert p["name"] == "テスト計画" and p["current"] == "試験用の現状の文。"
    assert p["last_moved"] == "2026-12-12"                 # 相談記録の更新日（完了日 12-05 より新しい）
    assert p["open_tasks"] == 2                         # near01・nxt001
    assert all(pp["name"] != "終わった計画" for g in groups for pp in g["projects"])
    d = client.get("/v1/projects/テスト計画").json()
    assert [m["done"] for m in d["milestones"]] == [False, True]
    assert {t["id"] for t in d["tasks"]} == {"near01", "nxt001", "done01"}
    assert client.get("/v1/projects/ない").status_code == 404


# ---------- 認証 ----------
def test_access_jwt_required(settings):
    s = dataclasses.replace(settings, auth_disabled=False, team_domain="https://example.cloudflareaccess.com",
                            aud="dummy")
    c = TestClient(create_app(s))
    assert c.get("/v1/status").status_code == 403
    assert c.get("/v1/status", headers={"Cf-Access-Jwt-Assertion": "not-a-jwt"}).status_code == 403


# ---------- frontmatter ----------
def test_fm_list_styles():
    text = "---\nplan: [a1, 'b2']\nhold:\n  - c3\n  - d4\nmood: 3\n---\n本文\n"
    assert fm_list(text, "plan") == ["a1", "b2"]
    assert fm_list(text, "hold") == ["c3", "d4"]
    assert fm_list(text, "none") == []
    new = set_fm_list(text, "hold", ["e5"])
    assert new == "---\nplan: [a1, 'b2']\nhold: [e5]\nmood: 3\n---\n本文\n"
    assert set_fm_list("---\nmood: 3\n---\n", "plan", []) == "---\nmood: 3\nplan: []\n---\n"


def test_activity_day(settings):
    jst = dt.timezone(dt.timedelta(hours=9))
    assert settings.activity_day(dt.datetime(2026, 12, 20, 3, 59, tzinfo=jst)) == dt.date(2026, 12, 19)
    assert settings.activity_day(dt.datetime(2026, 12, 20, 4, 0, tzinfo=jst)) == dt.date(2026, 12, 20)


def test_current_day_follows_routine_bot(settings, tmp_path):
    """寝るまでは前日。routine_bot の morning_done（朝の処理が済んだ日）で切り替わる"""
    import dataclasses
    import json
    jst = dt.timezone(dt.timedelta(hours=9))
    state = tmp_path / "routine.json"
    s = dataclasses.replace(settings, routine_state=state)
    at = dt.datetime(2026, 12, 20, 5, 40, tzinfo=jst)
    assert s.current_day(at) == dt.date(2026, 12, 20)            # 状態ファイルがない → 4時で決める
    state.write_text("{壊れた", encoding="utf-8")
    assert s.current_day(at) == dt.date(2026, 12, 20)            # 読めない → 4時で決める
    state.write_text(json.dumps({"morning_done": "2026-12-19"}), encoding="utf-8")
    assert s.current_day(at) == dt.date(2026, 12, 19)            # 4時を過ぎても、朝の処理の前は前日
    assert s.current_day(dt.datetime(2026, 12, 20, 2, 0, tzinfo=jst)) == dt.date(2026, 12, 19)
    assert s.current_day(dt.datetime(2026, 12, 21, 8, 0, tzinfo=jst)) == dt.date(2026, 12, 21)  # 30時間より前 → 4時
    state.write_text(json.dumps({"morning_done": "2026-12-20"}), encoding="utf-8")
    assert s.current_day(at) == dt.date(2026, 12, 20)            # 朝の処理が済んだ
    assert s.current_day(dt.datetime(2026, 12, 20, 3, 0, tzinfo=jst)) == dt.date(2026, 12, 19)  # 済む前の時刻


# ---------- 日記 ----------
NOTE_1220 = """---
type: 日記
created: 2026-12-20
updated: 2026-12-20
wake: "09:05"
bedtime:
sleep: 7.1
exercise: true
study_h: 2.5
mood: 3
plan: []
hold: []
---

## 自動
<!-- /today -->

## 日記
<!-- ⚠ Claude がまとめる欄 -->
### 流れ
- 09:05 起床

## 手動
<!-- ここに書く
   （コメントが2行にわたる） -->
09:10 朝ごはん #処理済み
  続きの行
時刻のない一言
12:00 昼
"""


def _write_note(vault_dir: Path, day: str, text: str) -> Path:
    p = vault_dir / "10_メモ" / "日記" / day[:4] / day[5:7] / f"{day}.md"
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(text, encoding="utf-8")
    return p


def test_diary_reads_note(client, vault_dir):
    _write_note(vault_dir, "2026-12-20", NOTE_1220)
    d = client.get("/v1/days/2026-12-20/diary").json()
    assert d["exists"] is True
    h = d["habits"]
    assert (h["wake"], h["bedtime"], h["sleep"], h["exercise"], h["study_h"], h["mood"]) == ("09:05", None, 7.1, True, 2.5, 3)
    assert d["diary"] == "### 流れ\n- 09:05 起床"
    notes = d["notes"]
    assert [(n["index"], n["time"], n["text"], n["processed"]) for n in notes] == [
        (0, "09:10", "朝ごはん\n続きの行", True),
        (1, None, "時刻のない一言", False),
        (2, "12:00", "昼", False),
    ]
    assert notes[0]["raw"] == "09:10 朝ごはん\n  続きの行"


def test_diary_without_note(client):
    d = client.get("/v1/days/2026-12-25/diary").json()
    assert d["exists"] is False and d["notes"] == [] and d["habits"]["mood"] is None


def test_diary_done_tasks_with_time(client):
    client.post("/v1/tasks/near01/done", json={"at": "2026-12-20T13:30:00+09:00"})
    client.post("/v1/tasks/far001/done", json={"at": "2026-12-21T02:10:00+09:00"})   # 4時前なので 12-20 の分
    d = client.get("/v1/days/2026-12-20/diary").json()
    assert [(t["id"], t["time"]) for t in d["done_tasks"]] == [("near01", "13:30"), ("far001", "02:10")]
    # 戻して済ませ直していないものは出ない
    client.post("/v1/tasks/far001/reopen", json={"at": "2026-12-21T02:20:00+09:00"})
    d = client.get("/v1/days/2026-12-20/diary").json()
    assert [t["id"] for t in d["done_tasks"]] == ["near01"]


def test_diary_done_time_after_4am_before_sleep(client, settings):
    """寝ずに4時を過ぎて済ませた分も、✅ の日（前日）の日記に時刻つきで出る。"""
    client.app.state.ctx.settings = dataclasses.replace(settings, routine_state=settings.state_dir / "routine.json")
    (settings.state_dir / "routine.json").write_text('{"morning_done": "2026-12-20"}', encoding="utf-8")
    client.post("/v1/tasks/near01/done", json={"at": "2026-12-21T05:38:00+09:00"})
    d = client.get("/v1/days/2026-12-20/diary").json()
    assert [(t["id"], t["time"]) for t in d["done_tasks"]] == [("near01", "05:38")]


def test_diary_done_time_from_ledger_note(client, vault_dir):
    """アプリの外で済ませたものは、台帳の注記の時刻を使う。最後の済・承認が ✅ の日のものでなければ使わない。"""
    p = vault_dir / "50_運用" / "タスク.md"
    p.write_text(p.read_text(encoding="utf-8") + """- [x] 夜中 🆔 nt0001 ✅ 2026-12-22 （本人・済 2026-12-22 02:52: 理由）
- [x] 理由なし 🆔 nt0002 ✅ 2026-12-22 （本人・承認 2026-12-22 14:05）
- [x] 時刻なし 🆔 nt0003 ✅ 2026-12-22 （本人・済 2026-12-22: 02:10 に気づいた）
- [x] 済ませ直し 🆔 nt0004 ✅ 2026-12-22 （本人・済 2026-12-22 09:00） （本人・戻す 2026-12-22） （本人・済 2026-12-22）
- [x] 日付違い 🆔 nt0005 ✅ 2026-12-22 （本人・済 2026-12-20 10:00）
""", encoding="utf-8")
    d = client.get("/v1/days/2026-12-22/diary").json()
    assert [(t["id"], t["time"]) for t in d["done_tasks"]] == [
        ("nt0002", "14:05"), ("nt0001", "02:52"), ("nt0003", None), ("nt0004", None), ("nt0005", None)]


def test_edit_and_delete_notes(client, vault_dir):
    p = _write_note(vault_dir, "2026-12-20", NOTE_1220)
    notes = client.get("/v1/days/2026-12-20/diary").json()["notes"]
    # 反映済みの項目を直す: 時刻は残し、#処理済み を外す。複数行は字下げ
    r = client.patch("/v1/days/2026-12-20/notes/0", json={"raw": notes[0]["raw"], "text": "朝ごはん（パン）\n二行目"},
                     headers={"Idempotency-Key": "e1"})
    assert r.status_code == 200 and r.json()["note"]["processed"] is False
    text = p.read_text(encoding="utf-8")
    assert "09:10 朝ごはん（パン）\n  二行目\n時刻のない一言\n" in text and "続きの行" not in text
    # 同じ操作の送り直しは前と同じ結果
    assert client.patch("/v1/days/2026-12-20/notes/0", json={"raw": notes[0]["raw"], "text": "x"},
                        headers={"Idempotency-Key": "e1"}).status_code == 200
    # 古い raw のままでは書かない
    r = client.patch("/v1/days/2026-12-20/notes/0", json={"raw": notes[0]["raw"], "text": "y"})
    assert r.status_code == 409 and r.json()["note"]["text"] == "朝ごはん（パン）\n二行目"
    # 未反映の項目は消せる
    r = client.request("DELETE", "/v1/days/2026-12-20/notes/1", json={"raw": "時刻のない一言"})
    assert r.status_code == 200
    assert "時刻のない一言" not in p.read_text(encoding="utf-8")
    after = client.get("/v1/days/2026-12-20/diary").json()["notes"]
    assert [n["text"] for n in after] == ["朝ごはん（パン）\n二行目", "昼"]


def test_cannot_delete_processed_note(client, vault_dir):
    _write_note(vault_dir, "2026-12-20", NOTE_1220)
    r = client.request("DELETE", "/v1/days/2026-12-20/notes/0", json={"raw": "09:10 朝ごはん\n  続きの行"})
    assert r.status_code == 409 and r.json()["note"]["processed"] is True
    assert client.request("DELETE", "/v1/days/2026-12-20/notes/9", json={"raw": "x"}).status_code == 409


def test_patch_habits(client, vault_dir):
    r = client.patch("/v1/days/2026-12-21/habits",
                     json={"mood": 4, "study_h": 1.5, "exercise": False, "wake": "7:30", "at": "2026-12-21T08:00:00+09:00"})
    assert r.status_code == 200
    h = r.json()["habits"]
    assert (h["mood"], h["study_h"], h["exercise"], h["wake"]) == (4, 1.5, False, "07:30")
    text = (vault_dir / "10_メモ" / "日記" / "2026" / "12" / "2026-12-21.md").read_text(encoding="utf-8")
    assert 'wake: "07:30"' in text and "mood: 4" in text and "study_h: 1.5" in text and "exercise: false" in text
    # 直した値は手動欄にも「訂正: 〜」で残す（構築方針 決定事項42）
    assert text.rstrip().endswith(
        "08:00 訂正: 起床 07:30\n08:00 訂正: 気分 4\n08:00 訂正: 運動 なし\n08:00 訂正: 勉強 1.5h")
    # null で空にする。送らなかった項目は変えない。末尾に続く反映前の同じ値の訂正があれば、それを消すだけ
    # （「空」は足さない。diary が計算する値に戻る。2026-12-20 案A）。ほかの値の訂正は残す
    p = vault_dir / "10_メモ" / "日記" / "2026" / "12" / "2026-12-21.md"
    r = client.patch("/v1/days/2026-12-21/habits", json={"mood": None, "at": "2026-12-21T09:00:00+09:00"})
    h = r.json()["habits"]
    assert h["mood"] is None and h["study_h"] == 1.5
    assert r.json()["notes_added"] == []
    text = p.read_text(encoding="utf-8")
    assert "mood:\n" in text
    assert text.rstrip().endswith("08:00 訂正: 起床 07:30\n08:00 訂正: 運動 なし\n08:00 訂正: 勉強 1.5h")
    # 反映済みの訂正や、後ろに一言がある訂正は消さない（diary は下の訂正を使う）
    p.write_text(p.read_text(encoding="utf-8").replace("08:00 訂正: 勉強 1.5h", "08:00 訂正: 勉強 1.5h #処理済み")
                 + "09:30 散歩した\n", encoding="utf-8")
    client.patch("/v1/days/2026-12-21/habits", json={"study_h": 2, "at": "2026-12-21T10:00:00+09:00"})
    text = p.read_text(encoding="utf-8")
    assert "08:00 訂正: 勉強 1.5h #処理済み" in text and text.rstrip().endswith("09:30 散歩した\n10:00 訂正: 勉強 2h")
    # 消せる訂正の行がなければ「訂正: 〜 空」を足す（論点6。運動の false の「なし」とは別の語）
    r = client.patch("/v1/days/2026-12-21/habits", json={"wake": None, "at": "2026-12-21T11:00:00+09:00"})
    assert r.json()["notes_added"] == ["11:00 訂正: 起床 空"]
    # 起床の訂正の後ろにある勉強の訂正も、末尾に続いていれば消せる
    r = client.patch("/v1/days/2026-12-21/habits", json={"study_h": None, "at": "2026-12-21T11:30:00+09:00"})
    assert r.json()["notes_added"] == []
    assert p.read_text(encoding="utf-8").rstrip().endswith("09:30 散歩した\n11:00 訂正: 起床 空")
    assert client.patch("/v1/days/2026-12-21/habits", json={"mood": 6}).status_code == 422
    assert client.patch("/v1/days/2026-12-21/habits", json={"wake": "25:00"}).status_code == 422
    assert client.patch("/v1/days/2026-12-21/habits", json={}).status_code == 422


# ---------- 日次ノートの置き場所（構築方針 決定事項46） ----------
def _old_place(vault_dir: Path, day: str) -> tuple[Path, Path]:
    """(月別に移す前の場所, 新しい場所)"""
    year = vault_dir / "10_メモ" / "日記" / day[:4]
    return year / f"{day}.md", year / day[5:7] / f"{day}.md"


def test_note_only_in_the_old_place_is_used_there(client, vault_dir):
    """移す前のノートは、その場所のまま読み書きする（同じ日のノートをもう1つ作らない）。移した後は新しい場所を使う。"""
    old, new = _old_place(vault_dir, "2026-12-18")
    new.rename(old)
    new.parent.rmdir()
    assert [n["text"] for n in client.get("/v1/days/2026-12-18/diary").json()["notes"]] == ["一言", "二言"]
    note = {"text": "三言", "at": "2026-12-18T11:00:00+09:00"}
    assert client.post("/v1/days/2026-12-18/notes", json=note).status_code == 201
    assert client.patch("/v1/days/2026-12-18/habits", json={"mood": 4}).status_code == 200
    assert client.put("/v1/days/2026-12-18/plan", json={"plan": ["strt01"], "hold": []}).status_code == 200
    text = old.read_text(encoding="utf-8")
    assert "11:00 三言" in text and "mood: 4" in text and "plan: [strt01]" in text
    assert not new.exists()

    new.parent.mkdir()
    old.rename(new)
    assert client.post("/v1/days/2026-12-18/notes", json=note | {"text": "四言"}).status_code == 201
    assert "11:00 四言" in new.read_text(encoding="utf-8") and not old.exists()


def test_new_note_is_made_in_the_month_folder(client, vault_dir):
    """年・月のフォルダがまだなくても作る。日記のフォルダがあれば vault_reachable は true（年が変わった直後も）。"""
    old, new = _old_place(vault_dir, "2027-01-01")
    assert client.post("/v1/days/2027-01-01/notes", json={"text": "元日", "at": "2027-01-01T09:00:00+09:00"}).status_code == 201
    assert "09:00 元日" in new.read_text(encoding="utf-8") and not old.exists()
    shutil.rmtree(vault_dir / "10_メモ" / "日記" / "2027")
    shutil.rmtree(vault_dir / "10_メモ" / "日記" / "2026")
    assert client.get("/v1/status").json()["vault_reachable"] is True
    shutil.rmtree(vault_dir / "10_メモ" / "日記")
    assert client.get("/v1/status").json()["vault_reachable"] is False


def test_note_moved_while_waiting_for_the_lock(client, vault_dir, monkeypatch):
    """ロックを待つ間にノートが移されたら、新しい場所に書く。"""
    old, new = _old_place(vault_dir, "2026-12-18")
    new.rename(old)
    tc = client.app.state.ctx.vault.tc
    real, taken = tc.file_lock, []

    @contextlib.contextmanager
    def lock(path, *a):
        if not taken:
            old.rename(new)
        taken.append(Path(path))
        with real(path, *a):
            yield
    monkeypatch.setattr(tc, "file_lock", lock)
    r = client.post("/v1/days/2026-12-18/notes", json={"text": "三言", "at": "2026-12-18T11:00:00+09:00"})
    assert r.status_code == 201 and taken == [old, new]
    assert "11:00 三言" in new.read_text(encoding="utf-8") and not old.exists()
