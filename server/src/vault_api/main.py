"""FastAPI のアプリを組み立てる。動かすときの入口は asgi.py、動かし方は server/README.md。"""
from __future__ import annotations

import asyncio
import signal
import threading
from contextlib import asynccontextmanager
from typing import Callable

from fastapi import APIRouter, Depends, FastAPI

from . import config
from .autoplace import AutoPlacer
from .auth import AccessVerifier
from .block_push import BlockPush
from .bot_queue import BotQueue
from .calendar_service import CalendarService
from .chat_runner import ChatRunner
from .context import Ctx
from .db import Db
from .google_calendar import GoogleCalendar
from .places import Places
from .push import Push
from .remote import RemoteSessions
from .routers import calendar, chats, days, devices, diary, files, projects, status, stays, tasks
from .vault import Vault


def on_stop_signal(fn: Callable[[], None]) -> None:
    """止める合図（SIGTERM・Ctrl+C）が来たら、uvicorn の処理に加えて fn を呼ぶ。uvicorn は開いている応答が閉じるのを
    待ってから lifespan の後片付けに進むので、閉じないかもしれない配信は、ここで閉じる（4.55）。"""
    if threading.current_thread() is not threading.main_thread():   # 試験（TestClient）は別のスレッドで動く
        return
    loop = asyncio.get_running_loop()

    def chain(prev):
        def handler(sig, frame):
            loop.call_soon_threadsafe(fn)
            prev(sig, frame)
        return handler

    for s in (signal.SIGTERM, signal.SIGINT):
        prev = signal.getsignal(s)
        if callable(prev):
            signal.signal(s, chain(prev))


def create_app(settings: config.Settings | None = None) -> FastAPI:
    settings = settings or config.load()
    db = Db(settings.state_dir / "vault-api.db")
    ctx = Ctx(settings=settings, vault=Vault(settings.vault_dir), db=db, chats=ChatRunner(settings, db),
              bot=BotQueue(settings.routine_dir))
    ctx.remote = RemoteSessions(settings, db, ctx.chats._append, ctx.chats.wake)
    ctx.calendar = CalendarService(settings, ctx.vault, db, GoogleCalendar(settings.google_file))
    ctx.auto = AutoPlacer(settings, ctx.vault, db, ctx.bot, ctx.calendar)
    ctx.calendar.auto = ctx.auto.run
    ctx.places = Places(settings.places_file)
    ctx.push = Push(settings.fcm_file, db)
    ctx.block_push = BlockPush(settings, db, ctx.calendar, ctx.push)
    ctx.calendar.notify = ctx.block_push.run
    ctx.chats.on_end = ctx.push.chat_ended
    ctx.db.purge()
    files.purge_uploads(settings.uploads_dir)
    settings.uploads_dir.mkdir(parents=True, exist_ok=True)   # claude に --add-dir で渡すので、先に作っておく

    @asynccontextmanager
    async def lifespan(_app):
        await ctx.remote.startup()
        ctx.calendar.startup()
        on_stop_signal(ctx.chats.close_streams)
        yield
        ctx.calendar.shutdown()
        await ctx.remote.shutdown()
        await ctx.chats.shutdown()   # 止めるときは動いている claude も止める（次の起動で interrupted にする）

    app = FastAPI(title="vault-api", lifespan=lifespan, docs_url=None if not settings.auth_disabled else "/docs", redoc_url=None,
                  openapi_url=None if not settings.auth_disabled else "/openapi.json")
    app.state.ctx = ctx
    v1 = APIRouter(prefix="/v1", dependencies=[Depends(AccessVerifier(settings))])
    for r in (days.router, diary.router, tasks.router, projects.router, status.router, chats.router, files.router,
              calendar.router, devices.router, stays.router):
        v1.include_router(r)
    app.include_router(v1)
    return app
