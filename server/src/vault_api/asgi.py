"""`fastapi run src/vault_api/asgi.py` が探す app。設定は環境変数から読む（config.load）。"""
import logging

from vault_api.main import create_app

# 何もしないと WARNING より下は捨てられる。API 自身の INFO（ブロックを直した数など）を journal に出す
_handler = logging.StreamHandler()
_handler.setFormatter(logging.Formatter("%(levelname)s:     %(name)s: %(message)s"))
_log = logging.getLogger("vault_api")
_log.addHandler(_handler)
_log.setLevel(logging.INFO)
_log.propagate = False

app = create_app()
