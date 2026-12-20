"""routine_bot への頼みごとの列（構築方針 決定事項43）: 理由の整理（organize）と日記の下書き（diary）。"""
from __future__ import annotations

import json
from pathlib import Path

from vault_api.config import Settings


def queue(settings: Settings) -> list[dict]:
    p = settings.routine_dir / "requests.jsonl"
    return [json.loads(l) for l in p.read_text(encoding="utf-8").splitlines()] if p.exists() else []


def test_reasons_go_to_the_organize_queue(client, settings):
    at = "2026-12-20T21:00:00+09:00"
    client.post("/v1/tasks/near01/done", json={"reason": "提出した", "at": at})
    client.post("/v1/tasks/cand01/done", json={"reason": "候補の根拠どおり"})
    client.post("/v1/tasks/ovr001/cancel", json={"reason": "  "})            # 空の理由は回さない
    client.post("/v1/tasks/ovr001/reopen", json={"reason": "まだ要る"})
    client.put("/v1/tasks/far001/due", json={"due": "2027-04-01", "reason": "先方の都合"})
    client.put("/v1/tasks/far001/due", json={"due": None, "reason": "当面やらない"})
    client.post("/v1/tasks/strt01/done", json={})                            # 理由なし
    q = queue(settings)
    assert all(i["kind"] == "organize" and i["from"] == "app" for i in q)
    assert [(i["action"], i["id"], i["reason"], i["due"]) for i in q] == [
        ("done", "near01", "提出した", None),
        ("approve", "cand01", "候補の根拠どおり", None),
        ("reopen", "ovr001", "まだ要る", None),
        ("later", "far001", "先方の都合", "2027-04-01"),
        ("unset", "far001", "当面やらない", None),
    ]
    assert q[0]["at"] == at


def test_reject_candidate_reason_and_no_double_on_resend(client, settings):
    h = {"Idempotency-Key": "op-r1"}
    assert client.delete("/v1/tasks/cand01/candidate", params={"reason": "まだ届いていない"}, headers=h).status_code == 200
    assert client.delete("/v1/tasks/cand01/candidate", params={"reason": "まだ届いていない"}, headers=h).status_code == 200
    q = queue(settings)
    assert [(i["action"], i["id"], i["reason"]) for i in q] == [("reject", "cand01", "まだ届いていない")]


def test_diary_draft_request_and_result(client, settings):
    h = {"Idempotency-Key": "req-abc"}
    assert client.get("/v1/days/2026-12-18/diary-draft").json() == {"req": None, "status": None}
    r = client.post("/v1/days/2026-12-18/diary-draft", json={"at": "2026-12-18T23:30:00+09:00"}, headers=h)
    assert r.status_code == 202 and r.json()["req"] == "req-abc" and r.json()["status"] == "sent"
    assert client.post("/v1/days/2026-12-18/diary-draft", json={}, headers=h).status_code == 202   # 送り直し
    q = queue(settings)
    assert q == [{"kind": "diary", "at": "2026-12-18T23:30:00+09:00", "day": "2026-12-18", "req": "req-abc", "from": "app"}]

    res = settings.routine_dir / "results"
    res.mkdir(parents=True)
    (res / "req-abc.json").write_text(json.dumps({
        "status": "done", "day": "2026-12-18", "started": "2026-12-18T23:30:20+09:00", "finished": "2026-12-18T23:31:10+09:00",
        "report": "全文", "summary": "要約"}, ensure_ascii=False), encoding="utf-8")
    d = client.get("/v1/days/2026-12-18/diary-draft").json()
    assert (d["req"], d["status"], d["summary"], d["report"]) == ("req-abc", "done", "要約", "全文")

    # 作り直し: 新しい頼みが最後のものになる（結果はまだない）
    client.post("/v1/days/2026-12-18/diary-draft", json={"at": "2026-12-18T23:40:00+09:00"}, headers={"Idempotency-Key": "req-def"})
    d = client.get("/v1/days/2026-12-18/diary-draft").json()
    assert (d["req"], d["status"]) == ("req-def", "sent")


def test_diary_draft_refuses_future_day_and_bad_key(client):
    assert client.post("/v1/days/2099-01-01/diary-draft", json={}).status_code == 422
    assert client.post("/v1/days/2026-12-18/diary-draft", json={}, headers={"Idempotency-Key": "../x"}).status_code == 422
