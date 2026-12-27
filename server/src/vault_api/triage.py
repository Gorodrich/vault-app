"""朝の振り分け・夜の締めのカードを選ぶ（requirements 2節「朝のカードに出すタスク」）。画面に出す形もここで作る。"""
from __future__ import annotations

import datetime as dt
import hashlib
import re

NEAR_DAYS = 7        # 毎朝出す期限の範囲（status.py の /today と同じ）
HOLD_LOOKBACK = 7    # 何日前までの保留を見るか
NEXT_ID_RE = re.compile(r"🆔\s*([A-Za-z0-9_-]+)")
ORDER = {"overdue": 0, "due_soon": 1, "next": 2, "started": 3, "held": 4, "weekly": 5}


def next_ids(vault) -> dict[str, str]:
    """進行中のプロジェクトの next に書かれた 🆔 → プロジェクト名（構築方針 決定事項41。🆔 のない next はカードにしない）。"""
    out: dict[str, str] = {}
    for p in vault.projects():
        for i in NEXT_ID_RE.findall(p.next or ""):
            out.setdefault(i, p.name)
    return out


def weekly_slot(task_id: str) -> int:
    """週1回のカードを出す曜日（0=月〜6=日）。🆔 から計算し、台帳には書かない。"""
    return int(hashlib.sha1(task_id.encode()).hexdigest(), 16) % 7


def task_json(vault, t, archived: bool, group: str) -> dict:
    d = t.dates
    return {
        "id": t.id,
        "status": t.status,
        "title": vault.tc.title_of(t.body),
        "body": t.body,
        "due": d["due"].isoformat() if d.get("due") else None,
        "start": d["start"].isoformat() if d.get("start") else None,
        "done": d["done"].isoformat() if d.get("done") else None,
        "cancelled": d["cancelled"].isoformat() if d.get("cancelled") else None,
        "tags": t.tags,
        "links": t.links,
        "project": t.project,
        "group": group,
        "wait": {"since": t.wait[0], "what": t.wait[1]} if t.wait else None,
        "candidate": {"date": t.candidate[0], "reason": t.candidate[1]} if t.candidate else None,
        "unwait_candidate": ({"date": t.unwait_candidate[0], "reason": t.unwait_candidate[1]}
                             if getattr(t, "unwait_candidate", None) else None),
        # 所要時間。user は本人が決めた値か（違えば Claude の見積もり）
        "estimate": ({"minutes": t.estimate[0], "user": t.estimate[1]} if getattr(t, "estimate", None) else None),
        "archived": archived,
    }


def last_triage(vault, day: dt.date) -> dict[str, str]:
    """day より前の直近 HOLD_LOOKBACK 日で、各タスクが最後に振り分けられた先（"plan" か "hold"）。"""
    out: dict[str, str] = {}
    for back in range(HOLD_LOOKBACK, 0, -1):   # 古い日から順に上書きし、新しい日を残す
        plan, hold = vault.plan_hold(day - dt.timedelta(days=back))
        for i in plan:
            out[i] = "plan"
        for i in hold:
            out[i] = "hold"
    return out


def morning_cards(vault, day: dt.date, open_tasks: list) -> tuple[list[tuple[object, str]], list]:
    """(カードにするタスクと出す理由, 待ちのタスク)。今日すでに振り分けたものは出さない。"""
    plan, hold = vault.plan_hold(day)
    sorted_today = set(plan) | set(hold)
    previous = last_triage(vault, day)
    nexts = next_ids(vault)
    near = day + dt.timedelta(days=NEAR_DAYS)
    cards, waiting = [], []
    for t in open_tasks:
        if not t.id:
            continue
        if t.wait:
            waiting.append(t)
            continue
        if t.id in sorted_today:
            continue
        due, start = t.dates.get("due"), t.dates.get("start")
        if start and start > day:
            continue                                   # 🛫 が明日以降は出さない
        if due and due < day:
            reason = "overdue"
        elif due and due <= near:
            reason = "due_soon"
        elif t.id in nexts:
            reason = "next"                            # プロジェクトの次の一手
        elif start:
            reason = "started"                         # 🛫 が今日以前
        elif previous.get(t.id) == "hold":
            reason = "held"
        elif weekly_slot(t.id) == day.weekday():
            reason = "weekly"                          # 期限も 🛫 もない、または期限が8日以上先
        else:
            continue
        cards.append((t, reason))
    far = dt.date.max
    cards.sort(key=lambda c: (ORDER[c[1]], c[0].dates.get("due") or far))
    waiting.sort(key=lambda t: t.wait[0])
    return cards, waiting


def night_cards(vault, day: dt.date, open_tasks: list) -> list:
    """今日の plan のうち、まだ済んでいないもの（plan の順）。

    夜の締めで振り分けたものは出さない（開き直したら残りから続ける）: 右（明日やる）は翌日の plan に入り、
    今日の plan にも残るので、翌日の plan にあるものを除く。左（保留）は今日の plan から hold へ移るので、もともと出ない。
    """
    plan, _ = vault.plan_hold(day)
    tomorrow, _ = vault.plan_hold(day + dt.timedelta(days=1))
    by_id = {t.id: t for t in open_tasks if t.id}
    return [by_id[i] for i in plan if i in by_id and i not in tomorrow]
