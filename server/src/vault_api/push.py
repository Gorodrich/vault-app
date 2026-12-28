"""端末へのプッシュ通知（FCM の HTTP v1。requirements 4.51）。

- 宛先は Firebase のインストール ID（FID）。登録トークンは非推奨になった（公式 2026-12）。
- 中身（会話の題・返事の抜粋）は、端末ごとの鍵の AES-256-GCM で包んで送る。FCM を通るのは暗号文だけ。
- 送れなくても相談には影響させない（ログに残すだけ）。端末が消えていたら（UNREGISTERED）登録を消す。
- サービスアカウントの鍵のファイルがなければ何もしない。
"""
from __future__ import annotations

import asyncio
import base64
import json
import logging
import os
import threading
import time
import urllib.parse
from pathlib import Path

import jwt
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from .db import Db
from .google_calendar import Send, send_http
from .preview import plain

log = logging.getLogger("vault_api.push")

TOKEN_URL = "https://oauth2.googleapis.com/token"
SCOPE = "https://www.googleapis.com/auth/firebase.messaging"
RETRY_AFTER = (5, 30)   # つながらない・5xx・429 のとき、送り直すまでの秒数


class PushError(Exception):
    def __init__(self, message: str, retry: bool = False, gone: bool = False):
        super().__init__(message)
        self.retry = retry
        self.gone = gone


def seal(key: str, payload: dict) -> str:
    """base64(12バイトの nonce ＋ 暗号文と認証の印)。アプリの AndroidPushPlatform.open と対"""
    nonce = os.urandom(12)
    raw = json.dumps(payload, ensure_ascii=False).encode()
    return base64.b64encode(nonce + AESGCM(base64.b64decode(key)).encrypt(nonce, raw, None)).decode()


def _json(raw: bytes) -> dict:
    try:
        d = json.loads(raw)
    except ValueError:
        return {}
    return d if isinstance(d, dict) else {}


class Push:
    def __init__(self, key_file: Path | None, db: Db, send: Send = send_http):
        self.key_file = key_file
        self.db = db
        self.send = send
        self._lock = threading.Lock()
        self._token: tuple[str, str, float] | None = None   # (鍵の ID, アクセストークン, 使える終わり)
        self._tasks: set[asyncio.Task] = set()

    @property
    def ready(self) -> bool:
        return self.key_file is not None and self.key_file.is_file()

    # ---------- 相談 ----------
    def chat_ended(self, chat_id: str, status: str, detail: str | None) -> None:
        """返事が終わった（ChatRunner から事象ループの中で呼ぶ）。送るのは裏で行い、待たせない。
        本人が止めたとき・API が止まったときは送らない。"""
        if status not in ("done", "error") or not self.ready:
            return
        t = asyncio.get_running_loop().create_task(asyncio.to_thread(self._send_chat, chat_id, status, detail))
        self._tasks.add(t)
        t.add_done_callback(self._tasks.discard)

    def _send_chat(self, chat_id: str, status: str, detail: str | None) -> None:
        try:
            chat = self.db.chat(chat_id)
            if chat is None:
                return
            last = self.db.last_previews().get(chat_id) or {}
            text = plain(detail or "") if status == "error" else (last.get("last_preview") if last.get("last_role") == "assistant" else None)
            self.send_all({"kind": "chat", "chat_id": chat_id, "status": status, "title": chat["title"], "text": text or ""})
        except Exception:  # noqa: BLE001
            log.exception("相談の通知を送れない")

    # ---------- 作業ブロック（4.56） ----------
    def send_blocks(self, device: dict, urgent: bool) -> None:
        """「ブロックが変わった」とだけ知らせる（中身は端末が API から読む）。失敗は PushError。
        届くまでに次が来たら1つにまとまればよいので collapse_key を付け、1日で捨てる。"""
        self._send_one(device["fid"], {"kind": "blocks"} | ({"urgent": "1"} if urgent else {}),
                       {"priority": "high" if urgent else "normal", "collapse_key": "blocks", "ttl": "86400s"})

    # ---------- 送る ----------
    def send_all(self, payload: dict) -> None:
        """相談の返事を、受け取る端末の全部に送る。"""
        for d in self.db.devices():
            if not d["chat"]:
                continue
            for wait in (*RETRY_AFTER, None):
                try:
                    self._send_one(d["fid"], {"box": seal(d["key"], payload)}, {"priority": "high"})
                    log.info("通知を送った（%s）", d["name"])
                except PushError as e:
                    if e.gone:
                        log.info("端末の登録が切れているので消す（%s）", d["name"])
                        self.db.delete_device(d["fid"])
                    elif e.retry and wait is not None:
                        time.sleep(wait)
                        continue
                    else:
                        log.warning("通知を送れない（%s）: %s", d["name"], e)
                break

    def _send_one(self, fid: str, data: dict[str, str], android: dict[str, str]) -> None:
        # 相談は通知として必ず出すので high。TTL は既定（4週間）のまま: つながらない間は捨てずに、後で届くようにする（6.7）
        body = json.dumps({"message": {"fid": fid, "data": data, "android": android}}).encode()
        for attempt in range(2):
            project, token = self._access_token(renew=attempt > 0)
            status, raw = self._call(f"https://fcm.googleapis.com/v1/projects/{project}/messages:send",
                                     {"Authorization": f"Bearer {token}", "Content-Type": "application/json"}, body)
            if status != 401:
                break
        if status == 200:
            return
        err = _json(raw).get("error")
        err = err if isinstance(err, dict) else {}
        codes = {d.get("errorCode") for d in err.get("details", []) if isinstance(d, dict)}
        raise PushError(f"{status} {err.get('message', '')}"[:300], retry=status == 429 or status >= 500,
                        gone="UNREGISTERED" in codes)

    def _access_token(self, renew: bool = False) -> tuple[str, str]:
        """(プロジェクトの ID, アクセストークン)。鍵で署名した JWT と引き換えに取り、1時間使い回す"""
        with self._lock:
            try:
                k = json.loads(self.key_file.read_text(encoding="utf-8"))
                project, email, private, kid = (k[n] for n in ("project_id", "client_email", "private_key", "private_key_id"))
            except (OSError, ValueError, KeyError, TypeError):
                raise PushError("FCM の鍵ファイルを読み込めませんでした") from None
            t = self._token
            if t and not renew and t[0] == kid and time.monotonic() < t[2]:
                return project, t[1]
            now = int(time.time())
            try:
                signed = jwt.encode({"iss": email, "scope": SCOPE, "aud": TOKEN_URL, "iat": now, "exp": now + 3600},
                                    private, algorithm="RS256", headers={"kid": kid})
            except (ValueError, TypeError, jwt.PyJWTError):
                raise PushError("FCM の鍵が無効です") from None
            form = urllib.parse.urlencode({"grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer", "assertion": signed}).encode()
            status, raw = self._call(TOKEN_URL, {"Content-Type": "application/x-www-form-urlencoded"}, form)
            d = _json(raw)
            if status != 200 or "access_token" not in d:
                raise PushError(f"FCM トークンを取得できませんでした（{status} {d.get('error', '')}）", retry=status == 429 or status >= 500)
            self._token = (kid, d["access_token"], time.monotonic() + int(d.get("expires_in", 3600)) - 60)
            return project, d["access_token"]

    def _call(self, url: str, headers: dict[str, str], data: bytes) -> tuple[int, bytes]:
        try:
            return self.send("POST", url, headers, data)
        except OSError as e:
            raise PushError(f"Google に接続できませんでした（{type(e).__name__}）", retry=True) from None
