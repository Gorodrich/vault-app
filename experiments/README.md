# 最初の試験（FCM の届き方・HyperOS の位置記録）

決めた内容は `docs/requirements.md` の6節。ここは動かし方だけ。

| 場所 | 中身 |
|---|---|
| `probe/` | 13T に入れる試験用アプリ（Android、Kotlin）。使い捨て |
| `fcm-sender/` | 常時稼働機に置く送信スクリプトと systemd のタイマー（30分ごと） |
| `analyze_probe.py` | メインPCで、送った記録と受けた記録を突き合わせる |

## 1. 試験用アプリを 13T に入れる
1. 13T を USB でつなぎ、Android Studio の上の端末の欄で 13T を選んで ▶（Run）。
2. アプリの画面で、上から順に押す。
   1. 「1. 通知・位置・身体活動を許可」→ すべて許可（位置は「正確」を選ぶ）
   2. 「2. 位置を『常に許可』にする」→ 設定画面で「常に許可」
   3. 「3. 電池の最適化の設定を開く」→ このアプリを最適化しない
   4. 「4. アプリの設定を開く」→ 自動起動をオン、バッテリーセーバーを「制限なし」（HyperOS の文言は端末で確かめる）
   5. 「5. 記録を始める」
3. 「状態」がすべて ✅ になっているかを見る。
4. 「トークンをコピー」して、常時稼働機の `~/.config/fcm-probe/token` に1行で保存する（下の 2.）。

## 2. 送信スクリプトを常時稼働機に置く
メインPCから `fcm-sender/` の3ファイルと、Firebase のサービスアカウントの鍵（JSON）を常時稼働機に送ってから、常時稼働機で:

```sh
mkdir -p ~/.local/share/fcm-probe ~/.config/fcm-probe ~/.config/systemd/user
mv fcm_probe_send.py ~/.local/share/fcm-probe/
mv fcm-probe.service fcm-probe.timer ~/.config/systemd/user/
mv <鍵のファイル>.json ~/.config/fcm-probe/service-account.json
nano ~/.config/fcm-probe/token          # アプリからコピーしたトークンを1行で貼る
chmod 600 ~/.config/fcm-probe/*

python3 -m venv ~/.local/share/fcm-probe/venv
~/.local/share/fcm-probe/venv/bin/pip install google-auth requests

# 1通だけ手で送り、13T に「受信 #1」の通知が出るか見る
~/.local/share/fcm-probe/venv/bin/python ~/.local/share/fcm-probe/fcm_probe_send.py

# 30分ごとのタイマーを動かす（ログインしていなくても動くように linger を有効にする）
# 「Failed to connect to user scope bus」と出たら、先に linger を有効にして XDG_RUNTIME_DIR を指定する（2026-12-18 obsidian で発生）
sudo loginctl enable-linger "$USER"
export XDG_RUNTIME_DIR=/run/user/$(id -u)
systemctl --user daemon-reload
systemctl --user enable --now fcm-probe.timer
loginctl enable-linger "$USER"
systemctl --user list-timers fcm-probe.timer
```

鍵とトークンは、リポジトリにも Vault にも置かない。置き場所は Vault の「トークンの保管場所」に書く。

## 3. 机の上で Doze を試す（任意）
USB でつないだまま、メインPCで（`adb` は Android SDK の `platform-tools` にある）:

```sh
adb shell dumpsys deviceidle force-idle      # Doze に入れる
~/.local/share/fcm-probe/venv/bin/python ~/.local/share/fcm-probe/fcm_probe_send.py   # ← 常時稼働機で1通送る
adb shell dumpsys deviceidle unforce
adb shell dumpsys battery reset
adb shell am get-standby-bucket ch.dri56.probe
```

## 4. 3日間ふだんどおりに使う
- 毎晩、アプリの「CSV を共有」で `probe.csv` をメインPCに送る（Google ドライブなど）。
- とどまった場所の答え合わせのため、その日に実際にいた場所（自宅・大学・バイト先など）を一言で残しておく。

## 5. 集計する
常時稼働機の `~/.local/state/fcm-probe/sent.csv` と、13T の `probe.csv` をメインPCに置いて:

```sh
python experiments/analyze_probe.py sent.csv probe.csv
```

- `probe.csv` には位置（緯度・経度）が入る。リポジトリには入れない。
- 記録の `priority=1` は高優先度、`priority=2` は通常の優先度（`original` は送ったときの優先度。下げられたかが分かる）。
