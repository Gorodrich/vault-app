"""とどまった場所（requirements 4.52）。Vault には書かないので、VAULT_API_READ_ONLY でも受ける。

端末は、登録してある場所（自宅など）なら名前だけを、それ以外は座標を送る。座標は名前と候補を引くのに使うだけで、残さない。
"""
from __future__ import annotations

import datetime as dt
from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, Path
from pydantic import AwareDatetime, BaseModel, Field, field_validator, model_validator

from ..config import JST
from ..context import Ctx, get_ctx

router = APIRouter(prefix="/stays", tags=["stays"])

StayId = Annotated[str, Path(pattern=r"^[A-Za-z0-9-]{8,64}$")]
Name = Annotated[str, Field(min_length=1, max_length=100)]


def _one_line(v: str | None) -> str | None:
    if v is None:
        return None
    v = " ".join(v.split())
    if not v:
        raise ValueError("名前が空です")
    return v


class Stay(BaseModel):
    """いつも全部を送る（着いたときと離れたときの2回。送り直しても同じになる）。"""
    start: AwareDatetime
    end: AwareDatetime | None = None      # まだいれば null
    name: Name | None = None              # 端末に登録してある場所の名前。あれば座標は送られてこない
    lat: float | None = Field(default=None, ge=-90, le=90)
    lon: float | None = Field(default=None, ge=-180, le=180)
    acc: float = Field(default=50, ge=0, le=100_000)

    _name = field_validator("name")(_one_line)

    @model_validator(mode="after")
    def check(self):
        if self.name is None and (self.lat is None or self.lon is None):
            raise ValueError("name または lat・lon が必要です")
        if self.end is not None and self.end < self.start:
            raise ValueError("end が start より前です")
        return self


class Rename(BaseModel):
    name: Name

    _name = field_validator("name")(_one_line)


def _iso(t: dt.datetime | None) -> str | None:
    return t.astimezone(JST).isoformat(timespec="seconds") if t else None


@router.put("/{stay_id}")
def put_stay(stay_id: StayId, body: Stay, ctx: Ctx = Depends(get_ctx)):
    """記録する（もうあれば時刻を直す）。本人が付けた名前は変えない。引いた名前は、座標が来るたびに引き直す
    （名前の付け方や一覧を直したら、端末の送り直しで前の記録も直る）。"""
    old = ctx.db.stay(stay_id)
    if old and old["named"]:
        name, named, candidates = old["name"], True, old["candidates"]
    elif body.name is not None:
        name, named, candidates = body.name, True, []   # 登録した場所（自宅など）の周りの店は残さない
    elif not ctx.places.ready and old:
        name, named, candidates = old["name"], False, old["candidates"]
    elif not ctx.places.ready:
        # 名前を引けないまま受けると、座標を捨てて名前が分からなくなる。端末に残させて、後で送り直させる
        raise HTTPException(503, "地名データベース（places.db）が配置されていません")
    else:
        (name, candidates), named = ctx.places.lookup(body.lat, body.lon, body.acc), False
    ctx.db.put_stay(stay_id, _iso(body.start), _iso(body.end), name, named, candidates)
    return ctx.db.stay(stay_id)


@router.patch("/{stay_id}")
def rename_stay(stay_id: StayId, body: Rename, ctx: Ctx = Depends(get_ctx)):
    """名前を本人が直す。"""
    if not ctx.db.rename_stay(stay_id, body.name):
        raise HTTPException(404, "記録が見つかりません")
    return ctx.db.stay(stay_id)
