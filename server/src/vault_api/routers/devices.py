"""プッシュ通知の宛先の登録（requirements 4.51）。Vault には書かないので、VAULT_API_READ_ONLY でも受ける。"""
from __future__ import annotations

import base64
import binascii
from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, Path
from pydantic import BaseModel, Field

from ..context import Ctx, get_ctx

router = APIRouter(prefix="/devices", tags=["devices"])

Fid = Annotated[str, Path(pattern=r"^[A-Za-z0-9_-]{10,200}$")]


class Device(BaseModel):
    name: str = Field(min_length=1, max_length=100)   # 機種の名前（ログで見分けるため）
    key: str                                          # 通知の中身を包む AES の鍵（32バイトの base64）。端末が作る
    chat: bool = True                                 # 相談の返事を知らせるか（前の版のアプリは送らない）
    blocks: bool = False                              # 作業ブロックが変わったことを知らせるか（4.56）


@router.put("/{fid}")
def put_device(fid: Fid, body: Device, ctx: Ctx = Depends(get_ctx)):
    """登録する（もうあれば直す）。push は API が送れる状態か（鍵のファイルがあるか）。"""
    try:
        ok = len(base64.b64decode(body.key, validate=True)) == 32
    except (binascii.Error, ValueError):
        ok = False
    if not ok:
        raise HTTPException(422, "key は32バイトの base64 で指定してください")
    ctx.db.put_device(fid, body.name, body.key, body.chat, body.blocks)
    if not body.blocks:
        ctx.block_push.forget(fid)
    return {"push": ctx.push is not None and ctx.push.ready}


@router.delete("/{fid}")
def delete_device(fid: Fid, ctx: Ctx = Depends(get_ctx)):
    ctx.db.delete_device(fid)
    ctx.block_push.forget(fid)
    return {}
