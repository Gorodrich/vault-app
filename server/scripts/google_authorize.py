"""Google カレンダーの認可を取り、API が読む1ファイルを作る（requirements 4.48）。標準ライブラリだけ。

常時稼働機で1回だけ動かす。許可はメインPCのブラウザで行うので、先にメインPCから
    ssh -L 8765:127.0.0.1:8765 <常時稼働機>
でつなぎ、その中で
    python3 scripts/google_authorize.py <クライアントの JSON>
を動かして、出てきた URL をメインPCのブラウザで開く。秘密の値は表示しない。
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import secrets
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
TOKEN_URL = "https://oauth2.googleapis.com/token"
# 既存のカレンダーは読むだけ。書けるのはアプリが作ったカレンダーだけ
SCOPES = ["https://www.googleapis.com/auth/calendar." + s
          for s in ("calendarlist.readonly", "events.readonly", "app.created")]
WAIT_SECONDS = 600


def wait_for_code(client_id: str, port: int) -> tuple[str, str, str]:
    """(認可コード, PKCE の verifier, 受け取った URL)。"""
    got: dict = {}
    state, verifier = secrets.token_urlsafe(24), secrets.token_urlsafe(64)
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()

    class Handler(BaseHTTPRequestHandler):
        timeout = 5   # 何も送ってこない接続で止まらない

        def do_GET(self):
            q = {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).items()}
            ok = secrets.compare_digest(q.get("state", "").encode(), state.encode()) and ("code" in q or "error" in q)
            if ok:
                got.update(q)
            self.send_response(200 if ok else 404)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.end_headers()
            self.wfile.write("受け取りました。この画面は閉じてかまいません。".encode() if ok else b"")

        def log_message(self, *a):   # 認可コードを出さない
            pass

    server = HTTPServer(("127.0.0.1", port), Handler)
    server.timeout = 5
    redirect = f"http://127.0.0.1:{port}"
    print("このURLをメインPCのブラウザで開き、カレンダーの許可を3つともオンにして進む:\n")
    print(AUTH_URL + "?" + urllib.parse.urlencode({
        "client_id": client_id, "redirect_uri": redirect, "response_type": "code", "scope": " ".join(SCOPES),
        "state": state, "code_challenge": challenge, "code_challenge_method": "S256"}), "\n", flush=True)
    end = time.monotonic() + WAIT_SECONDS
    while not got and time.monotonic() < end:
        server.handle_request()
    server.server_close()
    if "code" not in got:
        sys.exit(f"許可が取れなかった: {got.get('error', '時間切れ')}")
    return got["code"], verifier, redirect


def exchange(client: dict, code: str, verifier: str, redirect: str) -> dict:
    form = {"client_id": client["client_id"], "client_secret": client["client_secret"], "code": code,
            "code_verifier": verifier, "grant_type": "authorization_code", "redirect_uri": redirect}
    try:
        with urllib.request.urlopen(TOKEN_URL, urllib.parse.urlencode(form).encode(), timeout=30) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        sys.exit(f"トークンに替えられない（{e.code}）。もう一度やり直す")


def save(path: Path, data: dict) -> None:
    """本人だけが読める形で置く。書きかけのファイルを残さないよう、別名で書いてから入れ替える。"""
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.unlink(missing_ok=True)
    with os.fdopen(os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w", encoding="utf-8") as f:
        json.dump(data, f)
    os.replace(tmp, path)


def main() -> None:
    ap = argparse.ArgumentParser(description="Google カレンダーの認可を取る")
    ap.add_argument("client", type=Path, help="Google Cloud で作った「デスクトップ アプリ」のクライアントの JSON")
    ap.add_argument("--out", type=Path, default=Path.home() / ".config" / "vault-api" / "google.json")
    ap.add_argument("--port", type=int, default=8765)
    a = ap.parse_args()
    client = json.loads(a.client.read_text(encoding="utf-8")).get("installed")
    if not client:
        sys.exit("「デスクトップ アプリ」のクライアントの JSON ではない")
    token = exchange(client, *wait_for_code(client["client_id"], a.port))
    if missing := set(SCOPES) - set(token.get("scope", "").split()):
        sys.exit("許可されなかったものがある。もう一度動かして、3つともオンにする: " + "、".join(sorted(missing)))
    if not token.get("refresh_token"):
        sys.exit("refresh token が返らなかった。もう一度やり直す")
    save(a.out, {k: client[k] for k in ("client_id", "client_secret")} | {"refresh_token": token["refresh_token"]})
    print(f"置いた: {a.out}（API はそのまま使い始める。再起動は要らない）")


if __name__ == "__main__":
    main()
