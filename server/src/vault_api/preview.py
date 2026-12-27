"""相談の一覧に出す、最後の発言の抜粋（requirements 4.46）。Markdown の記号を落とした1行にする。"""
from __future__ import annotations

import re

PREVIEW_MAX = 80
_READ_MAX = 2_000   # 長い返事でも、頭のこれだけを見れば足りる
# アプリが発言の後ろに付ける添付の一覧（app の ChatViewModels.kt の ATTACH_HEAD・ATTACH_ONLY とそろえる）
_ATTACH_HEAD = "\n\n📎 添付（Read で読める）:\n"
_ATTACH_ONLY = "添付を見てほしい。"


def plain(text: str) -> str:
    """Markdown を1行の文にする。表の罫線・コードの囲み・見出しや箇条書きの印・強調を落とす"""
    out = []
    for line in text[:_READ_MAX].splitlines():
        s = line.strip()
        if not s or s.startswith("```") or re.fullmatch(r"[-*_\s|:]+", s):
            continue
        s = re.sub(r"^(?:>\s*)*(?:#{1,6}\s+|[-*+]\s+(?:\[[ xX]\]\s+)?|\d+[.)]\s+)?", "", s)
        if s.startswith("|"):
            s = " ".join(c.strip() for c in s.strip("|").split("|") if c.strip())
        out.append(s)
    s = " ".join(out)
    s = re.sub(r"!?\[\[(?:[^\]|]*\|)?([^\]]+)\]\]", r"\1", s)      # [[ノート|別名]]
    s = re.sub(r"!?\[([^\]]*)\]\([^)]*\)", r"\1", s)               # [字](URL)
    s = re.sub(r"\*\*|__|~~|`", "", s)
    s = re.sub(r"\s+", " ", s).strip()
    return s if len(s) <= PREVIEW_MAX else s[:PREVIEW_MAX] + "…"


def user_preview(text: str) -> str:
    """本人の発言。添付のパスは出さず、添付だけなら名前を出す"""
    body, head, files = text.rpartition(_ATTACH_HEAD)
    if not head:
        return plain(text)
    if body.strip() == _ATTACH_ONLY:
        return plain("添付: " + "、".join(re.split(r"[\\/]", l)[-1] for l in files.splitlines()))
    return plain(body)


def event_preview(kind: str, data: dict) -> tuple[str, str] | None:
    """chat_events の1件から (誰か, 抜粋)。文のないもの（ツールの呼び出し・結果・サブエージェントの行など）は None"""
    if kind == "user":
        text = user_preview(data.get("text") or "")
        text = text or ("画像" if data.get("images") else "")   # Claude アプリから画像だけを送った
        return ("user", text) if text else None
    if kind != "claude" or data.get("type") != "assistant" or data.get("parent_tool_use_id"):
        return None
    content = (data.get("message") or {}).get("content")
    if not isinstance(content, list):
        return None
    for block in reversed(content):
        if isinstance(block, dict) and block.get("type") == "text":
            text = plain(block.get("text") or "")
            if text:
                return "assistant", text
    return None
