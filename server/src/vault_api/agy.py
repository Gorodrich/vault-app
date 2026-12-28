"""Antigravity CLI（agy）の stream-json を、相談の出力（claude の stream-json の形）にする（requirements 4.60）。

アプリの ChatTranscript.kt と preview.py をそのまま使うため。形は公式の headless のページと、常時稼働機での実物から。
- agent_response の text_delta は断片なので、step_index ごとにためて、終わったら assistant の text 1件にする。
- tool は、始まりを tool_use、終わりを tool_result にする。終わりは DONE か、失敗・拒否の ERROR。
- subagent は Agent の tool_use にする。DONE は起動したことの印で、結果は後の本文に出る。
"""
from __future__ import annotations

import json

# agy のツール → (claude のツール, 引数の名前の対応)。ないものは名前も引数もそのまま出す。
# 実際に流れる名前は init の tools の一覧と違う（1.6.4 で確かめた）。一覧のほうの名前も、変わったときのために入れておく
_PATH = {"Path": "file_path"}
TOOLS = {
    "run_command": ("Bash", {"CommandLine": "command"}),
    "read_file": ("Read", _PATH),
    "view_file": ("Read", _PATH),
    "write_file": ("Write", _PATH),             # 書いた中身・置き換えた文は入っていない
    "write_to_file": ("Write", _PATH),
    "edit_file": ("Edit", _PATH),
    "replace_file_content": ("Edit", _PATH),
    "multi_replace_file_content": ("Edit", _PATH),
    "search_web": ("WebSearch", {}),
}


def user_line(text: str) -> bytes:
    """標準入力に渡す1行。"""
    return (json.dumps({"event": "user", "message": {"content": text}}, ensure_ascii=False) + "\n").encode()


def _text(v) -> str:
    return v if isinstance(v, str) else "" if v is None else json.dumps(v, ensure_ascii=False)


class AgyConverter:
    """1回の返事の間だけ使う。[prefix] は tool_use の id の頭（会話の中で重ならないように、発言ごとに変える）。"""

    def __init__(self, prefix: str):
        self.prefix = prefix
        self.conversation_id: str | None = None
        self.result: dict | None = None
        self.said = False                       # 本文を1つでも出したか
        self._texts: dict[int, list[str]] = {}
        self._tools: set[int] = set()           # tool_use を出した step

    def feed(self, line: dict) -> list[dict]:
        kind = line.get("event")
        body = line.get(kind) if isinstance(kind, str) else None
        body = body if isinstance(body, dict) else {}
        if kind in ("init", "result"):
            self.conversation_id = line.get("conversation_id") or body.get("conversation_id") or self.conversation_id
        if kind == "result":
            self.result = body
            out = self.flush()
            response = _text(body.get("response"))
            if not self.said and response.strip():      # 断片が来なかったときも、答えは出す
                out += self._say(response)
            return out
        if kind != "step_update":
            return []
        owner = body.get("conversation_id")
        if owner and self.conversation_id and owner != self.conversation_id:    # サブエージェントの中の行
            return []
        step, done = body.get("step_index"), body.get("state") in ("DONE", "ERROR")
        if body.get("step_type") == "agent_response":
            self._texts.setdefault(step, []).append(_text(body.get("text_delta")))
            return self._say("".join(self._texts.pop(step))) if done else []
        if body.get("step_type") in ("tool", "subagent"):
            return self._tool(step, done, body)
        return []

    def flush(self) -> list[dict]:
        """終わりの印が来ていない本文を出す（途中で止めたときに、そこまでの文を残す）。"""
        texts, self._texts = self._texts, {}
        return [l for parts in texts.values() for l in self._say("".join(parts))]

    def _say(self, text: str) -> list[dict]:
        if not text.strip():
            return []
        self.said = True
        return [self._line("assistant", {"type": "text", "text": text})]

    @staticmethod
    def _line(role: str, block: dict) -> dict:
        return {"type": role, "parent_tool_use_id": None, "message": {"role": role, "content": [block]}}

    def _tool(self, step, done: bool, body: dict) -> list[dict]:
        info = body.get("tool_info")
        info = info if isinstance(info, dict) else {}
        params = info.get("parameters")
        params = params if isinstance(params, dict) else {}
        subs = body.get("subagent_info")
        subs = subs.get("subagents") if isinstance(subs, dict) else None
        if isinstance(subs, list) and subs:
            subs = [s for s in subs if isinstance(s, dict)]
            info = {**info, "name": "Agent"}
            params = {"description": "、".join(_text(s.get("role") or s.get("type_name")) for s in subs),
                      "prompt": "\n\n".join(_text(s.get("initial_prompt")) for s in subs)}
        use_id, out = f"{self.prefix}-{step}", []
        # 引数がまだ来ていなければ、来るか終わるまで待つ
        if step not in self._tools and (params or done):
            self._tools.add(step)
            raw = info.get("name") or body.get("tool_name") or "tool"
            if raw == "call_mcp_tool" and params.get("ToolName"):   # claude の MCP のツールの名前の形にする
                raw = f"mcp__{params.get('ServerName') or 'mcp'}__{params['ToolName']}"
                args = params.get("Arguments")
                params = args if isinstance(args, dict) else {}
            name, keys = TOOLS.get(raw, (raw, {}))
            out.append(self._line("assistant", {"type": "tool_use", "id": use_id, "name": name,
                                                "input": {keys.get(k, k): v for k, v in params.items()}}))
        if done:
            error = info.get("error")
            message = error.get("message") if isinstance(error, dict) else error
            content = "\n".join(t for t in (_text(message), _text(info.get("output"))) if t)
            out.append(self._line("user", {"type": "tool_result", "tool_use_id": use_id, "content": content,
                                           "is_error": bool(error) or body.get("state") == "ERROR"}))
        return out
