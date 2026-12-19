"""FastAPI のアプリを組み立てる。動かすときの入口は asgi.py、動かし方は server/README.md。"""
from __future__ import annotations

from fastapi import APIRouter, Depends, FastAPI

from . import config
from .auth import AccessVerifier
from .context import Ctx
from .db import Db
from .routers import days, diary, projects, status, tasks
from .vault import Vault


def create_app(settings: config.Settings | None = None) -> FastAPI:
    settings = settings or config.load()
    ctx = Ctx(settings=settings, vault=Vault(settings.vault_dir), db=Db(settings.state_dir / "vault-api.db"))
    ctx.db.purge()

    app = FastAPI(title="vault-api", docs_url=None if not settings.auth_disabled else "/docs", redoc_url=None,
                  openapi_url=None if not settings.auth_disabled else "/openapi.json")
    app.state.ctx = ctx
    v1 = APIRouter(prefix="/v1", dependencies=[Depends(AccessVerifier(settings))])
    for r in (days.router, diary.router, tasks.router, projects.router, status.router):
        v1.include_router(r)
    app.include_router(v1)
    return app
