# vault-api（常時稼働機の API）

決めた内容は `docs/requirements.md` の3節（API）と5節（配置）。ここは動かし方だけ。

| 場所 | 中身 |
|---|---|
| `src/vault_api/` | FastAPI のアプリ。入口は `asgi.py` |
| `tests/` | 試験。架空の Vault を一時フォルダに作る |
| `scripts/google_authorize.py` | Google カレンダーの認可を取る（obsidian で1回だけ） |
| `scripts/dev_snapshot.py` | 開発用。Vault の写しを一時フォルダに作る |
| `deploy/` | obsidian に置く systemd のファイルと設定の見本 |

今ある API（最初の版。requirements 1節）: `/v1/status`、`/v1/days/{日付}/summary`・`cards`・`plan`・`triage/{morning|night}`・`notes`、日記（`diary`・`notes/{行}` の PATCH と DELETE・`habits`。2026-12-20）、`/v1/tasks`（一覧・詳細・done・cancel・reopen・due・wait・unwait-candidate・candidate）、`/v1/projects`、相談（`/v1/chats`・`{id}`・`messages`・`events`（SSE）・`stop`。2026-12-20）、添付と資料の受け口（`/v1/uploads`・`/v1/inbox`。2026-12-20）、Google カレンダー（`/v1/calendar`・`calendar/selection`・`calendar/own`、`/v1/days/{日付}/calendar`・`blocks`、`/v1/blocks/{id}`。2026-12-23）。

書き込みは `VAULT_API_READ_ONLY=1`（既定）のあいだ 503 を返す。

台帳・日次ノートは routine_bot も書くので、Vault の task_cards.py の `file_lock`（fcntl のファイルロック）で排他にする。台帳のロックは task_cards.py の関数が中で取り、日次ノートのロックは API が取る（Vault の構築方針 決定事項41）。ロックが10秒取れなければ 503 を返し、アプリが送り直す。Windows では fcntl がないのでロックしない（メインPCの試験では効かない）。

## メインPCで試す
Windows では `PYTHONUTF8=1` が要る（Vault の task_cards.py が文字コードを指定せずに読むため）。

```sh
cd server
PYTHONUTF8=1 uv run pytest          # 試験。Vault の task_cards.py・status.py は Z: から写して使う
```

Vault の写しを相手に動かす（Z: は読むだけ。写し先はリポジトリの外にする）:

```sh
PYTHONUTF8=1 uv run python scripts/dev_snapshot.py <写し先>
PYTHONUTF8=1 VAULT_API_VAULT_DIR=<写し先> VAULT_API_STATE_DIR=<写し先>/../state \
  VAULT_API_AUTH_DISABLED=1 VAULT_API_READ_ONLY=0 \
  uv run fastapi dev src/vault_api/asgi.py
# http://127.0.0.1:8000/docs で試せる（AUTH_DISABLED のときだけ出る）
```

## obsidian に置く（1回だけ）
順番が大事: **Access のアプリを作ってから**トンネルに経路を足す（経路だけだと誰でも届くため）。

uv が既にあれば（`command -v uv`）、下の uv を入れる行は飛ばす。

1. Cloudflare（ダッシュボード）
   1. Zero Trust の Access > Applications で「Self-hosted and private」を作る。ホスト名 `vault.56dri.ch`。ポリシーは動作を **Service Auth** にし、このアプリ用に作ったサービストークンだけを含める。「401 Response for Service Auth policies」を有効にする。できたアプリの **AUD タグ** を控える。
   2. サービストークンの ID・シークレットは Bitwarden に保存する（requirements 2節の設定）。
   3. Networking > Tunnels で「Create a tunnel」→ 名前（例 `obsidian-vault`）→ Debian 系を選び、出てくるコマンドを obsidian で実行する（cloudflared が入り、サービスとして動く）。
   4. そのトンネルの Routes で「Published application」: サブドメイン `vault`、ドメイン `56dri.ch`、Service URL `http://localhost:<番号>`。
2. obsidian（akihiro で。`sudo` の行は本人が打つ）

   ```sh
   ss -ltn                                   # 空いている番号を選ぶ
   curl -LsSf https://astral.sh/uv/install.sh | sh   # uv（~/.local/bin に入る）。既にあれば飛ばす
   git clone https://github.com/Gorodrich/vault-app.git ~/vault-app
   mkdir -p ~/.config/vault-api && cp ~/vault-app/server/deploy/vault-api.env.example ~/.config/vault-api/env
   nano ~/.config/vault-api/env              # チームのドメイン・AUD・番号を入れる
   chmod 600 ~/.config/vault-api/env
   cd ~/vault-app/server && uv sync --locked --no-dev

   sudo cp ~/vault-app/server/deploy/vault-api.service /etc/systemd/system/
   sudo systemctl daemon-reload
   sudo systemctl enable --now vault-api
   systemctl status vault-api
   ```

   家のフォルダが `/home/akihiro` でなければ、`vault-api.service` の中のパスを直す。
3. 確かめる（トークンは Bitwarden の値。履歴に残さないよう `read -s` で入れる）

   ```sh
   curl -i https://vault.56dri.ch/v1/status                       # 401（トークンなし）になること
   read -s CF_ID; read -s CF_SECRET                               # 貼り付けても画面に出ない
   curl -H "CF-Access-Client-Id: $CF_ID" -H "CF-Access-Client-Secret: $CF_SECRET" https://vault.56dri.ch/v1/status
   unset CF_ID CF_SECRET
   ```

## 更新
```sh
cd ~/vault-app && git pull
cd server && uv sync --locked --no-dev
sudo systemctl restart vault-api
```

API は Vault の task_cards.py・status.py を起動時に読み込む。Vault 側でこれらが変わったときも `vault-api` を再起動する。

⚠ API を再起動すると、動いている相談の `claude -p`・agy も止まる（返事は途中で終わり、次の起動で `interrupted` になる）。再起動の前に `/v1/status` の `chats_running` が 0 か確かめる（requirements 5節）。

## 相談（claude -p）
相談は `~/.local/bin/claude`（`VAULT_API_CLAUDE` で変えられる）を、Vault の中で `--permission-mode auto --model opus`（`VAULT_API_CHAT_MODEL`）で動かす。routine_bot のチャットと同じ claude のログインを使う。出力は `~/.local/state/vault-api/vault-api.db` の `chat_events` にたまる。添付は `~/.local/state/vault-api/uploads/` に置き（30日で消す）、claude に `--add-dir` で渡す。

新しい相談で Gemini を選んだ会話は、Vault の `90_システム/scripts/agy_vault.sh`（書き込みを制限する柵つき）で agy を動かす。モデルは `VAULT_API_AGY_MODEL`（既定 `gemini-4-neon-high`）。agy のログインは、先に対話で済ませておく。`POST /v1/chats` に `"agent":"gemini"` を付けると試せる（省略すると claude）。

会話ごとのモデルは `"model"` で選ぶ（選べるものは `chat_runner.py` の `MODELS`。Gemini の名前は `agy models` の1列目）。省略した会話と、選べるようになる前の会話は、上の既定で動く。

トークンつきで試す（返事は SSE で流れ、終わると閉じる）:

```sh
curl -H "CF-Access-Client-Id: $CF_ID" -H "CF-Access-Client-Secret: $CF_SECRET" -H 'Content-Type: application/json' \
  -d '{"text":"「OK」とだけ返して"}' https://vault.56dri.ch/v1/chats          # 返った chat.id を使う
curl -N -H "CF-Access-Client-Id: $CF_ID" -H "CF-Access-Client-Secret: $CF_SECRET" https://vault.56dri.ch/v1/chats/<id>/events
```

## Google カレンダーにつなぐ（1回だけ）
認可のファイル `~/.config/vault-api/google.json` がない間、カレンダーの API は `not_connected` を返すだけで、ほかは今までどおり動く。

1. メインPCから、クライアントの JSON（Google Cloud の「デスクトップ アプリ」）を obsidian に写し、ポートをつないで入る。

   ```sh
   scp <クライアントの JSON> obsidian:client.json
   ssh -L 8765:127.0.0.1:8765 obsidian
   ```
2. そのまま obsidian で動かし、出てきた URL をメインPCのブラウザで開いて許可する。専用カレンダー「Vault」を作った Google アカウントを選ぶ。

   ```sh
   chmod 600 ~/client.json
   cd ~/vault-app/server && python3 scripts/google_authorize.py ~/client.json
   rm ~/client.json      # 要る値は google.json に入った
   ```

API の再起動は要らない。つながると、API が1分ごとに台帳の変化を見て、済み・取りやめのタスクのブロックを灰色にする（昨日から先の分。`VAULT_API_READ_ONLY=1` の間はしない）。やり直すときも同じ手順でよい。

⚠ Google アカウントの画面でこのアプリの許可を取り消すと、スマホのアプリと API の両方が外れる。

## プッシュ通知を送れるようにする（1回だけ）
Firebase のサービスアカウントの鍵を `~/.config/vault-api/fcm.json` に置く（ない間は送らないだけ）。試験で使った鍵があれば、それを写す。再起動は要らない。

```sh
install -m 600 ~/.config/fcm-probe/service-account.json ~/.config/vault-api/fcm.json
```

送ったこと・送れなかったことは `journalctl -u vault-api` に出る（題や中身は出さない）。

## とどまった場所の名前
場所の名前は、OpenStreetMap から作った一覧（SQLite）で引く。外のサービスに位置は送らない。一覧は `~/.local/state/vault-api/places.db` に置く。ない間は、座標つきの記録を受けずに 503 を返す（アプリが持っていて、置いた後に送り直す）。新しい店などを入れるには、年に1〜2回作り直す。

1. メインPCで作る（元データは約2.6GB。[Geofabrik](https://download.geofabrik.de/asia/japan.html) から落とす。できたら消してよい）。

   ```sh
   cd server
   curl -L -o japan-latest.osm.pbf https://download.geofabrik.de/asia/japan-latest.osm.pbf
   uv run --script scripts/build_places.py japan-latest.osm.pbf places.db
   ```

2. `places.db` を常時稼働機に写し、名前を変えて置く（途中のファイルを読ませないため）。再起動は要らない。

   ```sh
   mv places.db.new ~/.local/state/vault-api/places.db
   ```

地図のデータは © OpenStreetMap contributors（[ODbL](https://www.openstreetmap.org/copyright)）。

## 日記の材料
夜の締めで日記を頼まれると、その日のとどまった場所と予定を `~/.local/state/vault-api/diary/YYYY-MM-DD.md` に書く（30日で消す）。Vault の `status.py --diary` が読む。書けなくても日記の頼みは通り、理由は `journalctl -u vault-api` に出る。

## 書き込みを有効にする
`~/.config/vault-api/env` の `VAULT_API_READ_ONLY=1` を `0` にして `sudo systemctl restart vault-api`。`/v1/status` の `read_only` が `false` になる。止めるときは `1` に戻して再起動する。
