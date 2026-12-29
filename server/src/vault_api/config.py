"""設定。すべて環境変数から読む（obsidian では systemd の EnvironmentFile）。"""
from __future__ import annotations

import datetime as dt
import json
import os
from dataclasses import dataclass
from pathlib import Path

JST = dt.timezone(dt.timedelta(hours=9))


def _flag(name: str, default: bool) -> bool:
    v = os.environ.get(name)
    if v is None or v == "":
        return default
    return v.strip().lower() in ("1", "true", "yes", "on")


WAKE_UNREAD = dt.timedelta(minutes=5)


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
    # routine_bot の状態ファイル（読むだけ）。`morning_done`（朝の処理が済んだ日）から今日の活動日を決める
    routine_state: Path | None = None
    # routine_bot への頼みごとの列（requests.jsonl）と結果（results/）のフォルダ（構築方針 決定事項43）。None なら頼めない
    routine_dir: Path | None = None
    # Google カレンダーの認可（scripts/google_authorize.py が作る。4.48）。None・ファイルがない間はつながない
    google_file: Path | None = None
    # プッシュ通知（FCM）のサービスアカウントの鍵（4.51）。None・ファイルがない間は送らない
    fcm_file: Path | None = None
    # 場所の名前の一覧（4.52。scripts/build_places.py が作る）。None・ファイルがない間は、座標つきの記録を受けない
    places_file: Path | None = None
    # これより前の時刻は前日の活動日とみなす（routine_bot の DAY_START_HOUR と同じ）
    day_start_hour: int = 4
    # 相談（requirements 2節の相談タブ）で動かす claude のコマンド。試験では偽物（python のスクリプト）にする
    claude_cmd: tuple[str, ...] = ("claude",)
    # 会話にモデルの指定がないとき（前の版のアプリと、4.62 より前の会話）に使う。agy_model も同じ
    chat_model: str = "opus"
    # 相談で Gemini を選んだときに動かすコマンド（4.60）。None なら Vault の agy_vault.sh（書き込みを制限する柵が付く。
    # agy を直接呼ばない）。試験では偽物にする
    agy_cmd: tuple[str, ...] | None = None
    agy_model: str = "gemini-4-neon-high"
    chat_timeout: int = 30 * 60   # 1回の返事にかけてよい秒数（routine_bot のチャットと同じ）
    # 相談を Claude アプリで続けるときに使う tmux（remote.py）。試験では偽物にする
    tmux_cmd: tuple[str, ...] = ("tmux",)
    # Claude Code の会話の記録（*/<session_id>.jsonl）。Claude アプリで話した分をここから読む（4.55）
    claude_projects: Path = Path.home() / ".claude" / "projects"

    @property
    def agy_command(self) -> tuple[str, ...]:
        return self.agy_cmd or ("bash", str(self.vault_dir / "90_システム" / "scripts" / "agy_vault.sh"))

    @property
    def uploads_dir(self) -> Path:
        """相談の添付の置き場所（Vault の外。30日で消す。routers/files.py）"""
        return self.state_dir / "uploads"

    @property
    def diary_material_dir(self) -> Path:
        """日記の材料の置き場所（diary_material.py。Vault の status.py --diary が読む）"""
        return self.state_dir / "diary"

    def activity_day(self, now: dt.datetime | None = None) -> dt.date:
        """時刻だけで決める活動日（朝4時で切り替わる）。routine_bot の状態が読めないときの決め方。"""
        now = now or dt.datetime.now(JST)
        return (now.astimezone(JST) - dt.timedelta(hours=self.day_start_hour)).date()

    @property
    def wake_file(self) -> Path:
        """アプリから受けた最後の起床（day・at・received）。routine_bot が列を読むまでの間も、新しい活動日を返すため（4.53）"""
        return self.state_dir / "wake.json"

    def wake(self) -> dict | None:
        try:
            d = json.loads(self.wake_file.read_text(encoding="utf-8"))
            return {"day": dt.date.fromisoformat(d["day"]), "at": d["at"], "received": dt.datetime.fromisoformat(d["received"])}
        except (OSError, ValueError, KeyError, TypeError):
            return None

    def set_wake(self, day: dt.date, at: dt.datetime) -> None:
        """同じ日・前の日の起床で上書きしない（最初の起床を残す）。"""
        old = self.wake()
        if old and old["day"] >= day:
            return
        self.state_dir.mkdir(parents=True, exist_ok=True)
        tmp = self.wake_file.with_suffix(".tmp")
        tmp.write_text(json.dumps({"day": day.isoformat(), "at": at.isoformat(timespec="seconds"),
                                   "received": dt.datetime.now(JST).isoformat(timespec="seconds")}), encoding="utf-8")
        tmp.replace(self.wake_file)

    def can_wake(self, now: dt.datetime | None = None) -> bool:
        """起床を受けられるか: 朝4時を過ぎていて、活動日がまだ前日のまま。"""
        return self.current_day(now) < self.activity_day(now)

    def wake_unread(self, now: dt.datetime | None = None) -> bool:
        """受けた起床に routine_bot が WAKE_UNREAD 以上追いついていない（Bot が止まっているかもしれない）。"""
        w = self.wake()
        if w is None or self.routine_state is None or w["day"] != self.current_day(now):
            return False
        done = self._morning_done()
        return (done is None or done < w["day"]) and (now or dt.datetime.now(JST)) - w["received"] > WAKE_UNREAD

    def _morning_done(self) -> dt.date | None:
        if self.routine_state is None:
            return None
        try:
            v = json.loads(self.routine_state.read_text(encoding="utf-8")).get("morning_done")
            return dt.date.fromisoformat(v) if isinstance(v, str) else None
        except (OSError, ValueError, AttributeError):
            return None

    def current_day(self, now: dt.datetime | None = None) -> dt.date:
        """今の活動日。routine_bot の current_day と同じ: 寝るまでは日付をまたいでも前日で、朝の処理（起床ボタンか
        正午の自動実行、アプリの起床）が済んだら切り替わる。済んだ日が30時間より前、または状態が読めなければ4時で決める。
        now が過去で、そのあとに朝の処理が済んでいる（済んだ日が4時の決め方より後）ときも4時で決める。"""
        now = (now or dt.datetime.now(JST)).astimezone(JST)
        base = self.activity_day(now)
        w = self.wake()
        done = max((d for d in (self._morning_done(), w and w["day"]) if d), default=None)
        if done is not None and (now - dt.timedelta(hours=30)).date() <= done < base:
            return done
        return base


def day_prompt(settings: Settings) -> str:
    """相談の claude・agy への指示に足す、今の活動日。0時を過ぎてから済みにしたタスクの ✅ が翌日の日付になるのを防ぐ。"""
    return (f"いまの活動日は {settings.current_day().isoformat()}（寝るまでは、0時を過ぎても前の日のまま数える）。"
            "本人が今済ませたと言ったタスクの完了日・取りやめの日には、暦の今日ではなくこの日付を使う。"
            "本人が別の日を言ったときはその日にする。"
            "task スキルに task_cards.py --close --by user の手順があれば、今済ませたものは --date と --at を省いて実行する"
            "（活動日と今の時刻はコマンドが入れる。--date だけを渡すと時刻が残らない）。")


def load() -> Settings:
    home = Path.home()
    state_dir = Path(os.environ.get("VAULT_API_STATE_DIR", str(home / ".local" / "state" / "vault-api")))
    return Settings(
        vault_dir=Path(os.environ.get("VAULT_API_VAULT_DIR", "/opt/vault")),
        state_dir=state_dir,
        team_domain=(os.environ.get("VAULT_API_TEAM_DOMAIN") or "").rstrip("/") or None,
        aud=os.environ.get("VAULT_API_AUD") or None,
        auth_disabled=_flag("VAULT_API_AUTH_DISABLED", False),
        read_only=_flag("VAULT_API_READ_ONLY", True),
        routine_state=Path(os.environ.get("VAULT_API_ROUTINE_STATE",
                                          str(home / ".local" / "state" / "routine-bot" / "state.json"))),
        routine_dir=Path(os.environ.get("VAULT_API_ROUTINE_DIR", str(home / ".local" / "state" / "routine-bot"))),
        google_file=Path(os.environ.get("VAULT_API_GOOGLE", str(home / ".config" / "vault-api" / "google.json"))),
        fcm_file=Path(os.environ.get("VAULT_API_FCM", str(home / ".config" / "vault-api" / "fcm.json"))),
        places_file=Path(os.environ.get("VAULT_API_PLACES", str(state_dir / "places.db"))),
        # systemd の PATH に頼らず、routine_bot と同じ場所の claude を使う（requirements 5節）
        claude_cmd=(os.environ.get("VAULT_API_CLAUDE", str(home / ".local" / "bin" / "claude")),),
        chat_model=os.environ.get("VAULT_API_CHAT_MODEL") or "opus",
        agy_model=os.environ.get("VAULT_API_AGY_MODEL") or "gemini-4-neon-high",
    )
