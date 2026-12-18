#!/usr/bin/env python3
"""FCM の届き方の試験: 13T の試験用アプリ（experiments/probe）へ、連番と送った時刻の入った data メッセージを送る。

常時稼働機で systemd のタイマーから30分ごとに動かす（fcm-probe.timer）。
送り方は HTTP v1 の messages:send に android.priority=high（2026-12-18 に Firebase 公式で確認。
V2 の android_v2 は Pre-GA で端末側が EAP の SDK になるため、今回は使わない。docs/requirements.md 6節）。

秘密の値はリポジトリにも Vault にも置かない:
  ~/.config/fcm-probe/service-account.json   Firebase のサービスアカウントの鍵
  ~/.config/fcm-probe/token                    試験用アプリの画面に出る FCM のトークン（1行）
記録（Vault の外）:
  ~/.local/state/fcm-probe/seq                 次の連番
  ~/.local/state/fcm-probe/sent.csv            送った記録（seq, sent_at, HTTP の状態, 応答）

使い方:
  python3 fcm_probe_send.py          1通送る（タイマー用）
  python3 fcm_probe_send.py --dry    送らずに中身だけ表示する
"""
import datetime as dt
import json
import sys
import time
from pathlib import Path

import google.auth.transport.requests
import requests
from google.oauth2 import service_account

CONFIG = Path.home() / ".config" / "fcm-probe"
STATE = Path.home() / ".local" / "state" / "fcm-probe"
KEY_FILE = CONFIG / "service-account.json"
TOKEN_FILE = CONFIG / "token"
SEQ_FILE = STATE / "seq"
SENT_CSV = STATE / "sent.csv"
SCOPE = "https://www.googleapis.com/auth/firebase.messaging"
JST = dt.timezone(dt.timedelta(hours=9))


def next_seq() -> int:
    STATE.mkdir(parents=True, exist_ok=True)
    n = int(SEQ_FILE.read_text().strip()) if SEQ_FILE.exists() else 1
    SEQ_FILE.write_text(str(n + 1))
    return n


def log(seq: int, sent_at_ms: int, status: str, body: str) -> None:
    new = not SENT_CSV.exists()
    with SENT_CSV.open("a", encoding="utf-8") as f:
        if new:
            f.write("seq,sent_at,status,response\n")
        sent = dt.datetime.fromtimestamp(sent_at_ms / 1000, JST).isoformat(timespec="milliseconds")
        f.write(f"{seq},{sent},{status},{body.replace(',', ';').replace(chr(10), ' ')[:300]}\n")


def main() -> None:
    dry = "--dry" in sys.argv
    if not KEY_FILE.exists() or not TOKEN_FILE.exists():
        sys.exit(f"{KEY_FILE} と {TOKEN_FILE} を置いてから動かす")
    project_id = json.loads(KEY_FILE.read_text())["project_id"]
    device_token = TOKEN_FILE.read_text().strip()

    seq = next_seq() if not dry else 0
    sent_at_ms = int(time.time() * 1000)
    message = {
        "message": {
            "token": device_token,
            # data の値は文字列だけ
            "data": {"seq": str(seq), "sent_at": str(sent_at_ms)},
            "android": {"priority": "high", "ttl": "3600s"},
        }
    }
    if dry:
        print(json.dumps(message, ensure_ascii=False, indent=2))
        return

    creds = service_account.Credentials.from_service_account_file(str(KEY_FILE), scopes=[SCOPE])
    creds.refresh(google.auth.transport.requests.Request())
    try:
        r = requests.post(
            f"https://fcm.googleapis.com/v1/projects/{project_id}/messages:send",
            headers={"Authorization": f"Bearer {creds.token}", "Content-Type": "application/json"},
            json=message,
            timeout=30,
        )
        log(seq, sent_at_ms, str(r.status_code), r.text)
        if r.status_code != 200:
            sys.exit(f"送信失敗 {r.status_code}: {r.text[:300]}")
    except requests.RequestException as e:
        log(seq, sent_at_ms, "error", repr(e))
        sys.exit(f"送信失敗: {e!r}")


if __name__ == "__main__":
    main()
