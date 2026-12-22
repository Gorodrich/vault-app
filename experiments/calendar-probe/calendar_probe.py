"""カレンダーを API に移せるかの試験（docs/requirements.md 4.48 の「先に試すこと」）。標準ライブラリだけ。

デスクトップのクライアントで認可し、Android のクライアントが作った「Vault」を読み書きできるかを見る。
書くのは「Vault」に試験の予定1件だけで、最後に必ず消す。今ある予定は変えない。
使い方: python calendar_probe.py <client.json のあるフォルダ>
refresh token は同じフォルダの token.json に置く（リポジトリに入れない）。値は表示しない。
"""
from __future__ import annotations

import base64
import datetime as dt
import hashlib
import json
import secrets
import sys
import urllib.error
import urllib.parse
import urllib.request
import webbrowser
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

API = "https://www.googleapis.com/calendar/v3"
AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
TOKEN_URL = "https://oauth2.googleapis.com/token"
SCOPES = ["https://www.googleapis.com/auth/calendar." + s
          for s in ("calendarlist.readonly", "events.readonly", "app.created")]
JST = dt.timezone(dt.timedelta(hours=9))
WAIT_SECONDS = 540


def say(*a):
    print(*a, flush=True)


def http(method: str, url: str, token: str | None = None, body=None, form=None):
    """(状態, JSON) を返す。4xx・5xx も投げずに返す。"""
    headers, data = {}, None
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if body is not None:
        headers["Content-Type"], data = "application/json", json.dumps(body).encode()
    if form is not None:
        data = urllib.parse.urlencode(form).encode()
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data, headers, method=method), timeout=30) as r:
            raw = r.read()
            return r.status, json.loads(raw) if raw else {}
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, {}


def reason(d: dict):
    e = d.get("error")
    return e.get("message") if isinstance(e, dict) else (e, d.get("error_description"))


def authorize(client: dict) -> dict:
    got: dict = {}
    state = secrets.token_urlsafe(24)
    verifier = secrets.token_urlsafe(64)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            q = {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).items()}
            ok = q.get("state") == state and ("code" in q or "error" in q)
            if ok:
                got.update(q)
            self.send_response(200 if ok else 404)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.end_headers()
            self.wfile.write("受け取りました。この画面は閉じてかまいません。".encode() if ok else b"")

        def log_message(self, *a):   # 認可コードを出さない
            pass

    server = HTTPServer(("127.0.0.1", 0), Handler)
    server.timeout = 5
    redirect = f"http://127.0.0.1:{server.server_port}"
    webbrowser.open(AUTH_URL + "?" + urllib.parse.urlencode({
        "client_id": client["client_id"], "redirect_uri": redirect, "response_type": "code",
        "scope": " ".join(SCOPES), "state": state, "code_challenge": challenge, "code_challenge_method": "S256"}))
    say("ブラウザで許可を待っている…")
    end = dt.datetime.now() + dt.timedelta(seconds=WAIT_SECONDS)
    while not got and dt.datetime.now() < end:
        server.handle_request()
    server.server_close()
    if "code" not in got:
        sys.exit(f"許可が取れなかった: {got.get('error', '時間切れ')}")
    s, d = http("POST", TOKEN_URL, form={
        "client_id": client["client_id"], "client_secret": client["client_secret"], "code": got["code"],
        "code_verifier": verifier, "grant_type": "authorization_code", "redirect_uri": redirect})
    if s != 200:
        sys.exit(f"トークンに替えられない: {s} {reason(d)}")
    say("認可: OK / refresh token:", "あり" if d.get("refresh_token") else "なし",
        "/ 期限の項目:", d.get("refresh_token_expires_in", "なし"))
    missing = set(SCOPES) - set(d.get("scope", "").split())
    if missing:
        sys.exit(f"許可されなかったスコープがある: {missing}")
    return d


def main() -> None:
    folder = Path(sys.argv[1])
    files = list(folder.glob("client*.json"))
    if len(files) != 1:
        sys.exit(f"client*.json が1つではない（{len(files)}）")
    client = json.loads(files[0].read_text(encoding="utf-8"))["installed"]
    store = folder / "token.json"
    if not store.exists():
        store.write_text(json.dumps({"refresh_token": authorize(client)["refresh_token"]}), encoding="utf-8")
    # 常駐機と同じく、refresh token からアクセストークンを取る
    s, d = http("POST", TOKEN_URL, form={
        "client_id": client["client_id"], "client_secret": client["client_secret"], "grant_type": "refresh_token",
        "refresh_token": json.loads(store.read_text(encoding="utf-8"))["refresh_token"]})
    if s != 200:
        sys.exit(f"refresh token が使えない: {s} {reason(d)}")
    token = d["access_token"]
    say("refresh token からアクセストークン: OK")

    s, d = http("GET", f"{API}/users/me/calendarList?maxResults=250", token)
    own = [c for c in d.get("items", []) if c.get("summary") == "Vault" and c.get("accessRole") == "owner"]
    say(f"(a) calendarList.list: {s} / 自分が持ち主の「Vault」: {len(own)}", "" if s == 200 else reason(d))
    if len(own) != 1:
        sys.exit("「Vault」が1つに決まらないので、ここで止める")
    base = f"{API}/calendars/{urllib.parse.quote(own[0]['id'], safe='')}"

    s, d = http("GET", base, token)
    say(f"(b) calendars.get: {s}", "" if s == 200 else reason(d))
    since = (dt.datetime.now(JST) - dt.timedelta(days=7)).isoformat()
    s, d = http("GET", f"{base}/events?" + urllib.parse.urlencode({"timeMin": since, "singleEvents": "true", "maxResults": 250}), token)
    items = d.get("items", [])
    marked = sum("vaultTask" in e.get("extendedProperties", {}).get("private", {}) for e in items)
    say(f"(b) events.list: {s} / 予定 {len(items)} 件、うち vaultTask が読めた {marked} 件", "" if s == 200 else reason(d))

    s, d = http("GET", f"{API}/colors", token)
    say(f"    colors.get: {s} / 予定の色:", {k: v["background"] for k, v in d.get("event", {}).items()})

    day = (dt.datetime.now(JST) - dt.timedelta(days=2)).date()   # 過ぎた日に置く（開始の通知を鳴らさない）
    s, d = http("POST", f"{base}/events", token, body={
        "summary": "vault-api の試験（すぐ消える）",
        "start": {"dateTime": f"{day}T05:00:00+09:00", "timeZone": "Asia/Tokyo"},
        "end": {"dateTime": f"{day}T05:15:00+09:00", "timeZone": "Asia/Tokyo"},
        "extendedProperties": {"private": {"probe": "1"}},
        "reminders": {"useDefault": False, "overrides": []}})
    say(f"(c) events.insert: {s}", "" if s == 200 else reason(d))
    if s != 200:
        return
    ev = f"{base}/events/{d['id']}"

    def show(label: str, body: dict):
        s, d = http("PATCH", ev, token, body=body)
        g, now = http("GET", ev, token)
        say(f"(c) {label}: {s}", "" if s == 200 else reason(d), "/ 読み直し:", now.get("summary"),
            "colorId =", now.get("colorId"), "private =", now.get("extendedProperties", {}).get("private"))

    try:
        show("灰色 colorId=8・題・印を足す", {"summary": "✓ vault-api の試験", "colorId": "8",
                                    "extendedProperties": {"private": {"vaultState": "done"}}})
        show("色と印を null で戻す", {"summary": "vault-api の試験", "colorId": None,
                              "extendedProperties": {"private": {"vaultState": None}}})
    finally:
        s, d = http("DELETE", ev, token)
        g, now = http("GET", ev, token)
        say(f"(c) events.delete: {s} / 読み直し: {g} {now.get('status', '')}")


if __name__ == "__main__":
    main()
