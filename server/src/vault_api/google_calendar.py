"""Google Calendar API v3 の呼び出し（requirements 4.48）。標準ライブラリだけを使う。

認可の情報（クライアントと refresh token）は scripts/google_authorize.py が作る1ファイルから読む。
値はログにも API の応答にも出さない。
"""
from __future__ import annotations

import http.client
import json
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Callable

BASE = "https://www.googleapis.com/calendar/v3"
TOKEN_URL = "https://oauth2.googleapis.com/token"
TIMEOUT = 20

# (method, url, headers, 本文) → (状態, 本文)。つながらなければ OSError。試験では偽物にする
Send = Callable[[str, str, dict[str, str], bytes | None], tuple[int, bytes]]


class GoogleError(Exception):
    """Google が断った・つながらない。status は HTTP の状態（つながらないときは 0）。"""

    def __init__(self, status: int, message: str):
        super().__init__(f"{status} {message}" if status else message)
        self.status = status


class NotConnected(GoogleError):
    """認可のファイルがない（まだつないでいない）。"""

    def __init__(self):
        super().__init__(0, "Google と未連携です（常時稼働機で google_authorize.py を動かす）")


class NeedsAuth(GoogleError):
    """認可が取り消された・足りない（つなぎ直す）。"""


def send_http(method: str, url: str, headers: dict[str, str], data: bytes | None) -> tuple[int, bytes]:
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data, headers, method=method), timeout=TIMEOUT) as r:
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        with e:
            return e.code, e.read()
    except http.client.HTTPException as e:   # 応答が途中で切れた
        raise ConnectionError(type(e).__name__) from None


def _json(raw: bytes) -> dict:
    try:
        d = json.loads(raw) if raw else {}
    except ValueError:
        return {}
    return d if isinstance(d, dict) else {}


class GoogleCalendar:
    def __init__(self, auth_file: Path | None, send: Send = send_http):
        self.auth_file = auth_file
        self.send = send
        self._lock = threading.Lock()
        self._token: tuple[str, str, float] | None = None   # (refresh token, アクセストークン, 使える終わり)

    # ---------- 認可 ----------
    def _credentials(self) -> dict:
        if self.auth_file is None:
            raise NotConnected
        try:
            d = json.loads(self.auth_file.read_text(encoding="utf-8"))
            return {k: d[k] for k in ("client_id", "client_secret", "refresh_token")}
        except FileNotFoundError:
            raise NotConnected from None
        except (OSError, ValueError, KeyError, TypeError):
            raise NeedsAuth(0, "Google 認証ファイルを読み込めませんでした") from None

    def _access_token(self, renew: bool = False) -> str:
        with self._lock:
            cred = self._credentials()   # 毎回読む: 認可し直したら、API を再起動しなくても効く
            t = self._token
            if t and not renew and t[0] == cred["refresh_token"] and time.monotonic() < t[2]:
                return t[1]
            self._token = None
            form = urllib.parse.urlencode({**cred, "grant_type": "refresh_token"}).encode()
            status, raw = self._send("POST", TOKEN_URL, {"Content-Type": "application/x-www-form-urlencoded"}, form)
            d = _json(raw)
            if status != 200 or "access_token" not in d:
                code = str(d.get("error", ""))
                if code in ("invalid_grant", "invalid_client", "unauthorized_client"):
                    raise NeedsAuth(status, f"Google の認証が無効です（{code}）")
                raise GoogleError(status, f"Google トークンを取得できませんでした（{code}）")
            self._token = (cred["refresh_token"], d["access_token"], time.monotonic() + int(d.get("expires_in", 3600)) - 60)
            return d["access_token"]

    # ---------- 呼び出し ----------
    def _send(self, method: str, url: str, headers: dict[str, str], data: bytes | None) -> tuple[int, bytes]:
        try:
            return self.send(method, url, headers, data)
        except OSError as e:
            raise GoogleError(0, f"Google に接続できませんでした（{type(e).__name__}）") from None

    def call(self, method: str, *path: str, params: dict | None = None, body: dict | None = None) -> dict:
        url = "/".join([BASE, *(urllib.parse.quote(p, safe="") for p in path)])
        if params:
            url += "?" + urllib.parse.urlencode(params)
        data = None if body is None else json.dumps(body, ensure_ascii=False).encode()
        for attempt in range(2):
            headers = {"Authorization": f"Bearer {self._access_token(renew=attempt > 0)}"}
            if data is not None:
                headers["Content-Type"] = "application/json; charset=utf-8"
            status, raw = self._send(method, url, headers, data)
            if status != 401:
                break
        d = _json(raw)
        if 200 <= status < 300:
            return d
        err = d.get("error")
        message = str(err.get("message", "")) if isinstance(err, dict) else ""
        if status == 401 or (status == 403 and "insufficient" in message.lower()):
            raise NeedsAuth(status, message)
        raise GoogleError(status, message or "Google のエラー")

    def pages(self, *path: str, params: dict) -> list[dict]:
        items: list[dict] = []
        params = dict(params)
        while True:
            d = self.call("GET", *path, params=params)
            items += d.get("items", [])
            if not d.get("nextPageToken"):
                return items
            params["pageToken"] = d["nextPageToken"]
