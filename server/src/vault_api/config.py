"""設定。すべて環境変数から読む（obsidian では systemd の EnvironmentFile）。"""
from __future__ import annotations

import datetime as dt
import os
from dataclasses import dataclass
from pathlib import Path

JST = dt.timezone(dt.timedelta(hours=9))


def _flag(name: str, default: bool) -> bool:
    v = os.environ.get(name)
    if v is None or v == "":
        return default
    return v.strip().lower() in ("1", "true", "yes", "on")


@dataclass(frozen=True)
class Settings:
    vault_dir: Path
    state_dir: Path
    # Cloudflare Access（3.1）。例 https://<チーム>.cloudflareaccess.com
    team_domain: str | None
    aud: str | None
    # メインPCでの開発だけで使う。Access の JWT を確かめない
    auth_disabled: bool
    # 書き込みを止める。Vault 側で台帳のロック（requirements 7節の2）が入るまで既定で止める
    read_only: bool
    # これより前の時刻は前日の活動日とみなす（routine_bot の DAY_START_HOUR と同じ）
    day_start_hour: int = 4

    def activity_day(self, now: dt.datetime | None = None) -> dt.date:
        now = now or dt.datetime.now(JST)
        return (now.astimezone(JST) - dt.timedelta(hours=self.day_start_hour)).date()


def load() -> Settings:
    home = Path.home()
    return Settings(
        vault_dir=Path(os.environ.get("VAULT_API_VAULT_DIR", "/opt/vault")),
        state_dir=Path(os.environ.get("VAULT_API_STATE_DIR", str(home / ".local" / "state" / "vault-api"))),
        team_domain=(os.environ.get("VAULT_API_TEAM_DOMAIN") or "").rstrip("/") or None,
        aud=os.environ.get("VAULT_API_AUD") or None,
        auth_disabled=_flag("VAULT_API_AUTH_DISABLED", False),
        read_only=_flag("VAULT_API_READ_ONLY", True),
    )
