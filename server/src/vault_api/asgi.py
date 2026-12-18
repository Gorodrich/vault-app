"""`fastapi run src/vault_api/asgi.py` が探す app。設定は環境変数から読む（config.load）。"""
from vault_api.main import create_app

app = create_app()
