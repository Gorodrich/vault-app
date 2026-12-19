# vault-api（常時稼働機の API）

決めた内容は `docs/requirements.md` の3節（API）と5節（配置）。ここは動かし方だけ。

| 場所 | 中身 |
|---|---|
| `src/vault_api/` | FastAPI のアプリ。入口は `asgi.py` |
| `tests/` | 試験。架空の Vault を一時フォルダに作る |
| `scripts/dev_snapshot.py` | 開発用。Vault の写しを一時フォルダに作る |
| `deploy/` | obsidian に置く systemd のファイルと設定の見本 |

今ある API（最初の版。requirements 1節）: `/v1/status`、`/v1/days/{日付}/summary`・`cards`・`plan`・`triage/{morning|night}`・`notes`、日記（`diary`・`notes/{行}` の PATCH と DELETE・`habits`。2026-12-20）、`/v1/tasks`（一覧・詳細・done・cancel・reopen・due・wait・unwait-candidate・candidate）、`/v1/projects`。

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

## 書き込みを有効にする
`~/.config/vault-api/env` の `VAULT_API_READ_ONLY=1` を `0` にして `sudo systemctl restart vault-api`。`/v1/status` の `read_only` が `false` になる。止めるときは `1` に戻して再起動する。
