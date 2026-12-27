"""Claude Code の会話の記録（~/.claude/projects/*/<session_id>.jsonl）を、相談の出力（chat_events）の形にする（requirements 4.55）。

記録の形は公式に固定されていない（2026-12-28 に常駐機で 2.1.347〜2.1.358 の実物を見て決めた）。
本人の発言は、本人のものと確かに分かる行だけを拾い、知らない形は出さずに飛ばす。
- type=user で origin.kind=human: 本人の発言（スラッシュコマンド・圧縮の要約・通知・ほかの Claude の文には、この印がない）
- type=attachment の queued_command で origin.kind=human: Claude の作業中に届いた本人の発言（user の行にならない）
- type=assistant、ツールの結果の user の行、Stop フックの差し戻し: stream-json と同じ形にそろえる
"""
from __future__ import annotations

import datetime as dt
import json
from pathlib import Path

from .chat_runner import _trim
from .config import JST

STOP_FEEDBACK = "Stop hook feedback:"   # app の ChatTranscript.kt とそろえる


def read_new(path: Path, offset: int) -> tuple[list[dict], int]:
    """offset から後ろの、改行まで書かれた行と、次に読む位置。読めない行は飛ばす。"""
    size = path.stat().st_size
    if size <= offset:
        return [], size     # 縮んでいたら（書き直された）、いまの終わりから読み直す
    with path.open("rb") as f:
        f.seek(offset)
        data = f.read(size - offset)
    end = data.rfind(b"\n") + 1
    out = []
    for raw in data[:end].splitlines():
        try:
            line = json.loads(raw)
        except ValueError:
            continue
        if isinstance(line, dict):
            out.append(line)
    return out, offset + end


def _blocks(content: object) -> list[dict]:
    if isinstance(content, str):
        return [{"type": "text", "text": content}]
    return [b for b in content if isinstance(b, dict)] if isinstance(content, list) else []


def _text(blocks: list[dict]) -> str:
    return "\n".join(b["text"] for b in blocks if b.get("type") == "text" and isinstance(b.get("text"), str)).strip()


def _mine(content: object) -> tuple[str, dict] | None:
    """本人の発言。画像は数だけを残す（中身は大きいので持たない）。"""
    blocks = _blocks(content)
    text, images = _text(blocks), sum(b.get("type") == "image" for b in blocks)
    return ("user", {"text": text, "via": "claude_app", "images": images}) if text or images else None


def _human(d: dict) -> bool:
    origin = d.get("origin")
    return isinstance(origin, dict) and origin.get("kind") == "human" and not d.get("isMeta")


def _without_images(block: dict) -> dict:
    """ツールの結果の画像（base64）を文にする。"""
    if isinstance(block.get("content"), list):
        block = block | {"content": [{"type": "text", "text": "（画像）"} if isinstance(b, dict) and b.get("type") == "image" else b
                                     for b in block["content"]]}
    return block


def convert(line: dict) -> tuple[str, dict] | None:
    """記録の1行を (kind, data) にする。会話に出さない行は None。"""
    if line.get("isSidechain") or line.get("isCompactSummary"):
        return None
    if line.get("type") == "attachment":
        a = line.get("attachment")
        if isinstance(a, dict) and a.get("type") == "queued_command" and a.get("commandMode") == "prompt" and _human(a):
            return _mine(a.get("prompt"))
        return None
    msg = line.get("message")
    if line.get("type") not in ("user", "assistant") or not isinstance(msg, dict):
        return None
    if line["type"] == "user" and _human(line):
        return _mine(msg.get("content"))
    blocks = _blocks(msg.get("content"))
    if line["type"] == "assistant":
        if msg.get("model") == "<synthetic>" and not line.get("isApiErrorMessage"):
            return None     # Claude Code が自分で入れる埋め草
        keep = [b for b in blocks if b.get("type") in ("text", "tool_use")]
    else:
        keep = [_without_images(b) for b in blocks if b.get("type") == "tool_result"]
        if not keep and (text := _text(blocks)).startswith(STOP_FEEDBACK):
            keep = [{"type": "text", "text": text}]
    if not keep:
        return None
    return "claude", _trim({"type": line["type"], "parent_tool_use_id": None, "message": {"role": line["type"], "content": keep}})


def line_at(line: dict) -> str | None:
    """行の時刻（UTC）を日本時間の ISO 形式にする。"""
    try:
        return dt.datetime.fromisoformat(line["timestamp"]).astimezone(JST).isoformat(timespec="seconds")
    except (KeyError, TypeError, ValueError):
        return None
