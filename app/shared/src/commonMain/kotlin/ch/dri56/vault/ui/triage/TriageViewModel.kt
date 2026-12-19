package ch.dri56.vault.ui.triage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ch.dri56.vault.data.activityDay
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.Card
import ch.dri56.vault.data.api.DaySummary
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.VaultApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** スワイプの向き（Vault 側の決定: 右＝今日やる・左＝保留・上＝済み・下＝取りやめ） */
enum class Swipe(val label: String) {
    Right("今日やる"), Left("保留"), Up("済み"), Down("取りやめ"),
}

/** 朝の振り分けの流れ（要件 2: 要約 → カード → 待ちの一覧 → 終わり）。WaitingOnly は今日タブの「待ち N」から開いたとき */
enum class Step { Loading, Summary, Cards, Waiting, End }

/**
 * API への書き込み1つ。key は Idempotency-Key（送り直しでも変えない）。
 * いまは送信待ち（Room・WorkManager）を通さず、画面が開いている間に順に送る。つながらなかったものは failed に残し、
 * 「もう一度送る」で同じ key のまま送り直す。送信待ちを作るときに、ここを Room の outbox へ入れる形に替える。
 */
sealed class Op(val label: String) {
    @OptIn(ExperimentalUuidApi::class)
    val key: String = Uuid.random().toString()
    val at: Instant = Clock.System.now()

    class Plan(val day: LocalDate, val plan: List<String>, val hold: List<String>) : Op("今日やる・保留の一覧")
    class Action(val task: TaskView, val action: String) : Op("「${task.title}」を${actionLabel(action)}")
    class Due(val task: TaskView, val due: LocalDate?) :
        Op(if (due == null) "「${task.title}」の期限を外す" else "「${task.title}」の期限を $due に")
    class Unwait(val task: TaskView) : Op("「${task.title}」の待ちを外す")
    class RejectUnwait(val task: TaskView) : Op("「${task.title}」の待ち解除候補を退ける")
    class TriageDone(val day: LocalDate) : Op("朝の振り分けを終えた印")
}

private fun actionLabel(action: String) = when (action) {
    "done" -> "済みに"
    "cancel" -> "取りやめに"
    "reopen" -> "未完了に戻す"
    else -> action
}

/** 振り分けた1枚（「戻す」のため） */
private data class Sorted(val card: Card, val swipe: Swipe, val op: Op? = null)

class TriageViewModel(
    private val api: VaultApi,
    /** true なら待ちの一覧だけ（今日タブの「待ち N」から） */
    val waitingOnly: Boolean,
) : ViewModel() {
    val day: LocalDate = activityDay()

    var step by mutableStateOf(Step.Loading)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    var summary by mutableStateOf<DaySummary?>(null)
        private set

    /** まだ振り分けていないカード（先頭が今のカード） */
    val deck = mutableStateListOf<Card>()
    val waiting = mutableStateListOf<TaskView>()
    private val history = mutableStateListOf<Sorted>()
    val canUndo: Boolean get() = history.isNotEmpty()
    val sortedCount: Int get() = history.size

    /** 今日の plan・hold（API の日次ノートの値から始め、スワイプで足す） */
    private val plan = mutableListOf<String>()
    private val hold = mutableListOf<String>()
    var planCount by mutableStateOf(0)
        private set

    /** 送れなかった書き込み（送り直せるもの） */
    val failed = mutableStateListOf<Op>()
    /** 知らせ（409 で食い違った・断られた） */
    val notices = mutableStateListOf<String>()
    var sending by mutableStateOf(0)
        private set

    private val queue = Channel<Op>(Channel.UNLIMITED)
    /** 409 になった操作の key */
    private val conflicted = mutableSetOf<String>()

    init {
        viewModelScope.launch { for (op in queue) send(op) }
        load()
    }

    fun load() {
        step = Step.Loading
        loadError = null
        viewModelScope.launch {
            val s = async { api.daySummary(day) }
            val c = async { api.cards(day, "morning") }
            val sr = s.await()
            val cr = c.await()
            val err = listOf(sr, cr).filterIsInstance<ApiResult.Failure>().firstOrNull()?.message
                ?: if (sr is ApiResult.NotConfigured) "API につながっていない。設定で接続を入れる" else null
            if (err != null || sr !is ApiResult.Ok || cr !is ApiResult.Ok) {
                loadError = err ?: "読み込めなかった"
                return@launch
            }
            summary = sr.value
            plan.clear(); plan += sr.value.plan
            hold.clear(); hold += sr.value.hold
            planCount = plan.size
            deck.clear(); deck += cr.value.cards
            waiting.clear(); waiting += cr.value.waiting
            history.clear()
            step = if (waitingOnly) Step.Waiting else Step.Summary
        }
    }

    fun start() {
        step = if (deck.isEmpty()) Step.Waiting else Step.Cards
    }

    fun swipe(dir: Swipe) {
        val card = deck.firstOrNull() ?: return
        deck.removeAt(0)
        val id = card.task.id
        val op = when (dir) {
            Swipe.Right -> { hold -= id; if (id !in plan) plan += id; enqueuePlan(); null }
            // 保留は台帳を変えず、hold に書くだけ（翌朝また候補に出る）
            Swipe.Left -> { plan -= id; if (id !in hold) hold += id; enqueuePlan(); null }
            Swipe.Up -> Op.Action(card.task, "done").also(::enqueue)
            Swipe.Down -> Op.Action(card.task, "cancel").also(::enqueue)
        }
        history += Sorted(card, dir, op)
        if (deck.isEmpty()) step = Step.Waiting
    }

    /** 直前の1枚を戻す。台帳を変えたもの（済み・取りやめ）は reopen を送る */
    fun undo() {
        val last = history.removeLastOrNull() ?: return
        val id = last.card.task.id
        when (last.swipe) {
            Swipe.Right, Swipe.Left -> { plan -= id; hold -= id; enqueuePlan() }
            Swipe.Up, Swipe.Down -> {
                val op = last.op!!
                when {
                    op in failed -> failed -= op                 // 送れていないなら、送らずに戻すだけ
                    op.key in conflicted -> Unit                 // ほかで先に閉じられていた。それは戻さない
                    else -> enqueue(Op.Action(last.card.task, "reopen"))
                }
            }
        }
        deck.add(0, last.card)
        step = Step.Cards
    }

    /** タップの操作: 期限を変える（null は期限を外して寝かせる）。どちらも今日の振り分けからは外す */
    fun changeDue(card: Card, due: LocalDate?) {
        deck.remove(card)
        enqueue(Op.Due(card.task, due))
        if (deck.isEmpty() && step == Step.Cards) step = Step.Waiting
    }

    fun unwait(task: TaskView) {
        waiting.remove(task)
        enqueue(Op.Unwait(task))
    }

    fun rejectUnwait(task: TaskView) {
        val i = waiting.indexOf(task)
        if (i >= 0) waiting[i] = task.copy(unwaitCandidate = null)
        enqueue(Op.RejectUnwait(task))
    }

    /** 待ちの一覧の「OK」。朝の流れなら終えた印を送る */
    fun finishWaiting() {
        if (!waitingOnly) enqueue(Op.TriageDone(day))
        step = Step.End
    }

    fun retryFailed() {
        val ops = failed.toList()
        failed.clear()
        ops.forEach(::enqueue)
    }

    private fun enqueuePlan() {
        planCount = plan.size
        // 送るのは、その時点の一覧全体（API は置き換える）。順に送るので最後のものが残る
        enqueue(Op.Plan(day, plan.toList(), hold.toList()))
    }

    private fun enqueue(op: Op) {
        sending++
        queue.trySend(op)
    }

    private suspend fun send(op: Op) {
        val r: ApiResult<Any?> = when (op) {
            is Op.Plan -> api.putPlan(op.day, op.plan, op.hold, op.key)
            is Op.Action -> api.taskAction(op.task.id, op.action, op.at, op.key)
            is Op.Due -> api.putDue(op.task.id, op.due, op.at, op.key)
            is Op.Unwait -> api.deleteWait(op.task.id, op.key)
            is Op.RejectUnwait -> api.deleteUnwaitCandidate(op.task.id, op.key)
            is Op.TriageDone -> api.putTriageDone(op.day, "morning", op.key)
        }
        when (r) {
            // 新しい一覧が通ったので、送れなかった古い plan は要らない
            is ApiResult.Ok -> if (op is Op.Plan) failed.removeAll { it is Op.Plan }
            is ApiResult.Conflict -> {
                conflicted += op.key
                notices += "${op.label}: ${r.message}" + (r.task?.let { "（今: ${statusLabel(it)}）" } ?: "")
            }
            is ApiResult.Failure ->
                if (r.retryable) {
                    // plan は後のものが前のものを含むので、送れなかった古い plan は捨てる
                    if (op is Op.Plan) failed.removeAll { it is Op.Plan }
                    failed += op
                } else {
                    notices += "${op.label}: ${r.message}"
                }
            ApiResult.NotConfigured -> failed += op
        }
        sending--
    }
}

internal fun statusLabel(t: TaskView): String = when (t.status) {
    "done" -> "済み${t.done?.let { " $it" } ?: ""}"
    "cancelled" -> "取りやめ${t.cancelled?.let { " $it" } ?: ""}"
    "open" -> if (t.wait != null) "待ち" else "未完了"
    else -> t.status
}
