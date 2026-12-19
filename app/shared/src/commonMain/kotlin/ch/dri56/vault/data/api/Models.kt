package ch.dri56.vault.data.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * GET /v1/days/{date}/summary の応答（server/src/vault_api/routers/days.py の summary）。
 * 今はまだ使わない項目（plan_tasks など）は読まない。使うときに足す。
 */
@Serializable
data class DaySummary(
    val date: String,
    /** 期限切れ（待ちの印のあるものは除く） */
    val overdue: Int,
    /** 期限が今日から7日以内（待ちの印のあるものは除く） */
    @SerialName("due_soon") val dueSoon: Int,
    /** 待ちの印のあるもの */
    val waiting: Int,
    @SerialName("yesterday_notes") val yesterdayNotes: Int = 0,
    /** /today が書いた日次ノートの「## 自動」欄 */
    val auto: String = "",
    val plan: List<String> = emptyList(),
    val hold: List<String> = emptyList(),
    @SerialName("morning_done") val morningDone: Boolean = false,
    @SerialName("night_done") val nightDone: Boolean = false,
)

/** GET /v1/status の応答（routers/status.py） */
@Serializable
data class ApiStatus(
    val ok: Boolean,
    val version: String,
    @SerialName("read_only") val readOnly: Boolean,
    /** API の側の活動日 */
    val today: String,
    @SerialName("vault_reachable") val vaultReachable: Boolean,
)

/** タスクの画面の形（triage.task_json）。待ちの一覧では wait_days も付く */
@Serializable
data class TaskView(
    val id: String,
    val status: String,
    val title: String,
    val body: String = "",
    val due: String? = null,
    val start: String? = null,
    val done: String? = null,
    val cancelled: String? = null,
    val tags: List<String> = emptyList(),
    val links: List<String> = emptyList(),
    val project: String? = null,
    val group: String? = null,
    val wait: WaitMark? = null,
    val candidate: Candidate? = null,
    @SerialName("unwait_candidate") val unwaitCandidate: Candidate? = null,
    val archived: Boolean = false,
    @SerialName("wait_days") val waitDays: Int? = null,
)

/** 〔待ち YYYY-MM-DD: 相手・何を〕 */
@Serializable
data class WaitMark(val since: String, val what: String)

/** 〔完了候補〕・〔待ち解除候補〕 */
@Serializable
data class Candidate(val date: String, val reason: String)

/**
 * カードを出す理由（triage.ORDER の順）: overdue 期限切れ・due_soon 期限7日以内・next プロジェクトの次の一手・
 * started 🛫 が今日以前・held 前に保留にした・weekly 週1回
 */
@Serializable
data class Card(val reason: String, val task: TaskView)

/** GET /v1/days/{date}/cards の応答 */
@Serializable
data class CardsResponse(
    val date: String,
    val kind: String,
    val cards: List<Card>,
    val waiting: List<TaskView> = emptyList(),
)

@Serializable
internal data class PlanBody(val plan: List<String>, val hold: List<String>)

@Serializable
internal data class ActionBody(val at: String? = null, val reason: String? = null)

@Serializable
internal data class DueBody(val due: String?, val at: String? = null, val reason: String? = null)

/** 書き込みの応答（done・cancel・reopen・due・wait） */
@Serializable
internal data class TaskResponse(val task: TaskView? = null)

/** 409 の応答（今のタスクつき）と、FastAPI のほかのエラー */
@Serializable
internal data class ErrorBody(val detail: kotlinx.serialization.json.JsonElement? = null, val task: TaskView? = null)
