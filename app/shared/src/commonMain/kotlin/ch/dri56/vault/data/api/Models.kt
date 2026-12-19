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
