"""試験用の偽の Google（Calendar API v3 とトークン）。GoogleCalendar の send の代わりに使う。

本物で確かめた動き（experiments/calendar-probe、requirements 4.48）に合わせる: null を送った項目は消える、
extendedProperties.private は送ったキーだけが変わる、消した予定は cancelled で残る。
"""
from __future__ import annotations

import datetime as dt
import json
import urllib.parse

BASE = "/calendar/v3"


class FakeGoogle:
    def __init__(self):
        self.calendars: dict[str, dict] = {}
        self.events: dict[str, dict[str, dict]] = {}
        self.log: list[tuple[str, str]] = []      # トークン以外の呼び出し（method, パス）
        self.token = "token-1"                    # 今使えるアクセストークン
        self.token_requests = 0
        self.token_error: str | None = None
        self.down = False
        self.fail: dict[tuple[str, str], tuple[int, str]] = {}   # (method, パスの終わり) → 1回だけ返す失敗
        self.lose_response = False                # 処理はするが、応答が届かない（1回だけ）
        self.add_calendar("me@example.com", "自分", primary=True, selected=True)

    def add_calendar(self, cid: str, summary: str, role: str = "owner", **kw) -> str:
        self.calendars[cid] = {"id": cid, "summary": summary, "accessRole": role, **kw}
        self.events[cid] = {}
        return cid

    def add_event(self, cid: str, eid: str, summary: str, start: str, end: str, private: dict | None = None, **kw) -> dict:
        kind = "dateTime" if "T" in start else "date"
        e = {"id": eid, "status": "confirmed", "summary": summary, "start": {kind: start}, "end": {kind: end}, **kw}
        if private:
            e["extendedProperties"] = {"private": dict(private)}
        self.events[cid][eid] = e
        return e

    def writes(self) -> list[tuple[str, str]]:
        return [c for c in self.log if c[0] != "GET"]

    # ---------- send ----------
    def __call__(self, method, url, headers, data):
        if self.down:
            raise ConnectionRefusedError
        u = urllib.parse.urlparse(url)
        if u.path == "/token":
            self.token_requests += 1
            if self.token_error:
                return 400, json.dumps({"error": self.token_error}).encode()
            return 200, json.dumps({"access_token": self.token, "expires_in": 3600}).encode()
        path = u.path.removeprefix(BASE)
        self.log.append((method, urllib.parse.unquote(path)))
        if headers.get("Authorization") != f"Bearer {self.token}":
            return self._error(401, "Invalid Credentials")
        for (m, tail), (status, message) in list(self.fail.items()):
            if m == method and path.endswith(tail):
                del self.fail[(m, tail)]
                return self._error(status, message)
        status, body = self._route(method, [urllib.parse.unquote(p) for p in path.strip("/").split("/")],
                                   dict(urllib.parse.parse_qsl(u.query)), json.loads(data) if data else {})
        if self.lose_response:
            self.lose_response = False
            raise TimeoutError
        return status, json.dumps(body).encode() if body is not None else b""

    @staticmethod
    def _error(status, message):
        return status, json.dumps({"error": {"code": status, "message": message}}).encode()

    def _route(self, method, p, q, body):
        nope = {"error": {"code": 404, "message": "Not Found"}}
        if p == ["users", "me", "calendarList"]:   # 1件ずつのページにして、続きを読むことも試す
            rows, i = list(self.calendars.values()), int(q.get("pageToken", 0))
            return 200, {"items": rows[i:i + 1]} | ({"nextPageToken": str(i + 1)} if i + 1 < len(rows) else {})
        if p == ["calendars"]:
            cid = self.add_calendar(f"made{len(self.calendars)}@group", body["summary"])
            return 200, self.calendars[cid]
        cal = self.events.get(p[1])
        if cal is None:
            return 404, nope
        if len(p) == 2:
            return 200, self.calendars[p[1]]
        if len(p) == 3:
            if method == "GET":
                return 200, {"items": [e for e in cal.values() if e["status"] != "cancelled" and self._inside(e, q)]}
            eid = body.get("id", f"ev{len(cal)}")
            if eid in cal:
                return 409, {"error": {"code": 409, "message": "The requested identifier already exists."}}
            cal[eid] = {"status": "confirmed", **body, "id": eid}
            return 200, cal[eid]
        e = cal.get(p[3])
        if e is None:
            return 404, nope
        if method == "GET":
            return 200, e
        if e["status"] == "cancelled":
            return 410, {"error": {"code": 410, "message": "Resource has been deleted"}}
        if method == "DELETE":
            e["status"] = "cancelled"
            return 204, None
        private = (body.pop("extendedProperties", None) or {}).get("private", {})
        for target, new in ((e, body), (e.setdefault("extendedProperties", {}).setdefault("private", {}), private)):
            for k, v in new.items():
                if v is None:
                    target.pop(k, None)
                else:
                    target[k] = v
        return 200, e

    @staticmethod
    def _inside(e, q):
        def at(t):
            v = dt.datetime.fromisoformat(t.get("dateTime") or t["date"])
            return v if v.tzinfo else v.replace(tzinfo=dt.timezone(dt.timedelta(hours=9)))
        return at(e["end"]) > dt.datetime.fromisoformat(q["timeMin"]) and (
            "timeMax" not in q or at(e["start"]) < dt.datetime.fromisoformat(q["timeMax"]))
