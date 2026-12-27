"""プロジェクト（requirements 3.2）。"""
from __future__ import annotations

from dataclasses import asdict

from fastapi import APIRouter, Depends, HTTPException

from ..context import Ctx, get_ctx
from ..vault import OTHER_GROUP

router = APIRouter(prefix="/projects", tags=["projects"])


def _last_moved(name: str, tasks: list, research: dict) -> str | None:
    """最後に動いた日: タスクの完了日と相談記録の更新日の新しい方（保存せず計算する）。"""
    days = [t.dates["done"].isoformat() for t in tasks if t.project == name and t.dates.get("done")]
    days += [r["updated"] for r in research.get(name, []) if r["updated"]]
    return max(days) if days else None


def _summary(p, tasks, research) -> dict:
    d = asdict(p)
    d.pop("milestones")
    d["last_moved"] = _last_moved(p.name, tasks, research)
    d["open_tasks"] = sum(1 for t in tasks if t.project == p.name and t.status == "open")
    return d


@router.get("")
def list_projects(ctx: Ctx = Depends(get_ctx)):
    """group ごとの進行中のプロジェクト。group の順はタグ辞書の表の順で、最後に「その他」。"""
    ledger, archived = ctx.vault.tasks()
    tasks = ledger + archived
    research = ctx.vault.research_updates()
    order = [name for name, _ in ctx.vault.group_rules()] + [OTHER_GROUP]
    groups: dict[str, list] = {g: [] for g in order}
    for p in ctx.vault.projects():
        groups.setdefault(p.group, []).append(_summary(p, tasks, research))
    return {"groups": [{"group": g, "projects": ps} for g, ps in groups.items()]}


@router.get("/{name}")
def get_project(name: str, ctx: Ctx = Depends(get_ctx)):
    p = next((p for p in ctx.vault.projects() if p.name == name), None)
    if p is None:
        raise HTTPException(404, f"進行中のプロジェクト {name} が見つかりません")
    ledger, archived = ctx.vault.tasks()
    research = ctx.vault.research_updates()
    view = ctx.task_view()
    mine = [(t, False) for t in ledger if t.project == name] + [(t, True) for t in archived if t.project == name]
    return dict(
        _summary(p, ledger + archived, research),
        milestones=p.milestones,
        tasks=[view(t, a) for t, a in mine if t.id],
        research=sorted(research.get(name, []), key=lambda r: r["updated"], reverse=True),
    )
