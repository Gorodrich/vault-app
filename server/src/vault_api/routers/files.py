"""添付と資料の受け口（requirements 2節の相談タブ「添付」「共有の受け口」・3.2）。

- POST /uploads: 相談の添付。常時稼働機の一時フォルダ（Vault の外）に置き、パスを返す。アプリはメッセージにパスを書いて
  Claude に Read させる（決定済み）。claude には `--add-dir` でこのフォルダを渡す（chat_runner）。30日で消す。
- GET /uploads/{day}/{box}/thumb: 相談に添付した画像の小さな絵（JPEG）。会話に出す。画像でない・開けない形式（HEIC など）は 415、
  30日で消えた後は 404（アプリは名前の札に戻す）。
- ファイル名は、欄 `name` があればそちらを使う（multipart の filename は非 ASCII の書き方がクライアントによって違うため。
  欄の値は UTF-8 で読まれる）。
- POST /inbox: 共有の「資料として置く」。Vault の `20_資料/新規/` に元の名前で置く。取り込み（Markdown にして配置）は
  Vault の ingest スキル。ingest が扱うのはファイル（PDF・Word・画像など）なので、ここもファイルだけを受ける。
"""
from __future__ import annotations

import datetime as dt
import io
import os
import re
import shutil
import time
import uuid
from pathlib import Path

from fastapi import APIRouter, Depends, File, Form, HTTPException, Request, Response, UploadFile
from PIL import Image, ImageOps

from ..config import JST
from ..context import Ctx, get_ctx, write_op

router = APIRouter(tags=["files"])

MAX_BYTES = 50 * 1024 * 1024    # Cloudflare の無料の版の要求の上限（100MB）より小さくする
UPLOAD_DAYS = 30
THUMB_PX = 480                   # 小さな絵の長いほうの辺
INBOX_DIR = Path("20_資料") / "新規"


def safe_name(name: str | None) -> str:
    """ファイル名だけを残す（フォルダの区切り・制御文字・先頭の . を除く）。空なら「共有」"""
    base = re.split(r"[\\/]", name or "")[-1]
    base = re.sub(r"[\x00-\x1f\x7f]", "", base).strip().lstrip(".").strip()
    return base[:150] or "共有"


async def _read(file: UploadFile) -> bytes:
    data = await file.read(MAX_BYTES + 1)
    if len(data) > MAX_BYTES:
        raise HTTPException(413, f"ファイルサイズが大きすぎます（上限 {MAX_BYTES // 1024 // 1024}MB）")
    if not data:
        raise HTTPException(422, "ファイルが空です")
    return data


def purge_uploads(uploads_dir: Path, now: float | None = None) -> None:
    """UPLOAD_DAYS 日より前の日のフォルダを消す（起動のときに呼ぶ）"""
    if not uploads_dir.is_dir():
        return
    limit = (dt.datetime.fromtimestamp(now or time.time(), JST) - dt.timedelta(days=UPLOAD_DAYS)).date().isoformat()
    for d in uploads_dir.iterdir():
        if d.is_dir() and re.fullmatch(r"\d{4}-\d{2}-\d{2}", d.name) and d.name < limit:
            shutil.rmtree(d, ignore_errors=True)


@router.post("/uploads", status_code=201)
async def upload(file: UploadFile = File(...), name: str | None = Form(None), ctx: Ctx = Depends(get_ctx)):
    """相談の添付を置き、claude に渡すパスを返す。Vault は書かないので、書き込みを止めていても受ける"""
    data = await _read(file)
    day = dt.datetime.now(JST).date().isoformat()
    folder = ctx.settings.uploads_dir / day / uuid.uuid4().hex[:8]   # 同じ名前のファイルがぶつからないように
    folder.mkdir(parents=True, exist_ok=True)
    path = folder / safe_name(name or file.filename)
    path.write_bytes(data)
    return {"path": str(path), "name": path.name, "size": len(data)}


def thumbnail(path: Path) -> bytes:
    """画像を THUMB_PX に収まる JPEG にする。向きは写真の記録（EXIF）に合わせ、透けるところは白にする。開けなければ例外"""
    with Image.open(path) as im:
        im.draft("RGB", (THUMB_PX, THUMB_PX))   # JPEG は小さく読む（大きな写真でも速く、メモリも使わない）
        im = ImageOps.exif_transpose(im)
        im.thumbnail((THUMB_PX, THUMB_PX))
        im = im.convert("RGBA")
        flat = Image.new("RGB", im.size, "white")
        flat.paste(im, mask=im.getchannel("A"))
    out = io.BytesIO()
    flat.save(out, "JPEG", quality=80)
    return out.getvalue()


@router.get("/uploads/{day}/{box}/thumb")
def upload_thumb(day: str, box: str, ctx: Ctx = Depends(get_ctx)):
    # upload が作る形だけを受ける（ほかのフォルダを読ませない）
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", day, re.ASCII) or not re.fullmatch(r"[0-9a-f]{8}", box):
        raise HTTPException(404, "添付ファイルが見つかりません")
    folder = ctx.settings.uploads_dir / day / box
    path = next((p for p in folder.iterdir() if p.is_file()), None) if folder.is_dir() else None
    if path is None:
        raise HTTPException(404, "添付ファイルが見つかりません（30日で自動削除されます）")
    try:
        data = thumbnail(path)
    except (OSError, ValueError, SyntaxError, Image.DecompressionBombError):
        raise HTTPException(415, "画像として開けません") from None
    return Response(data, media_type="image/jpeg", headers={"Cache-Control": "private, max-age=86400"})


@router.post("/inbox", status_code=201)
async def inbox(request: Request, file: UploadFile = File(...), name: str | None = Form(None),
                ctx: Ctx = Depends(get_ctx)):
    """資料として置く。同じ名前があれば「名前 (2).拡張子」のように番号を付ける（前のものは上書きしない）"""
    data = await _read(file)
    name = safe_name(name or file.filename)

    def run():
        folder = ctx.settings.vault_dir / INBOX_DIR
        folder.mkdir(parents=True, exist_ok=True)
        # 書きかけを Obsidian Sync や Vault の git（5分ごと）に拾われないように、先頭が . の一時名に書き切ってから、
        # 本番の名前にハードリンクする（os.link は同じ名前があれば FileExistsError なので、同時に来ても上書きしない）
        tmp = folder / f".vault-api-{uuid.uuid4().hex}.part"
        tmp.write_bytes(data)
        try:
            stem, dot, ext = name.rpartition(".") if "." in name else (name, "", "")
            n = 1
            while True:
                path = folder / (name if n == 1 else (f"{stem} ({n}).{ext}" if dot else f"{name} ({n})"))
                try:
                    os.link(tmp, path)
                    break
                except FileExistsError:
                    n += 1
        finally:
            tmp.unlink(missing_ok=True)
        return 201, {"path": str(path.relative_to(ctx.settings.vault_dir)).replace("\\", "/"), "size": len(data)}
    return write_op(ctx, request, run, vault_lock=False)
