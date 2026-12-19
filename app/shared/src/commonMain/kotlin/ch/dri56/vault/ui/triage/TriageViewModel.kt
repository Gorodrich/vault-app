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
import ch.dri56.vault.data.sync.Op
import ch.dri56.vault.data.sync.OpSender
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

/** スワイプの向き（Vault 側の決定: 右＝今日やる・左＝保留・上＝済み・下＝取りやめ） */
enum class Swipe(val label: String) {
    Right("今日やる"), Left("保留"), Up("済み"), Down("取りやめ"),
}

/** 朝の振り分けの流れ（要件 2: 要約 → カード → 待ちの一覧 → 終わり）。WaitingOnly は今日タブの「待ち N」から開いたとき */
enum class Step { Loading, Summary, Cards, Waiting, End }

/** 振り分けた1枚（「戻す」のため） */
private data class Sorted(val card: Card, val swipe: Swipe, val op: Op? = null)

class TriageViewModel(
    private val api: VaultApi,
    private val sender: OpSender,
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

    /** 知らせ（409 で食い違った・断られた） */
    val notices = mutableStateListOf<String>()
    /** この画面から送って、まだ結果の来ていない数 */
    var sending by mutableStateOf(0)
        private set
    /** つながらず送信待ちに残った数（この画面から送ったもの） */
    var queued by mutableStateOf(0)
        private set

    /** 409 になった操作の key */
    private val conflicted = mutableSetOf<String>()

    init {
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
                viewModelScope.launch {
                    when {
                        sender.discard(op) -> Unit               // まだ送っていないなら、送らずに取り消すだけ
                        op.key in conflicted -> Unit             // ほかで先に閉じられていた。それは戻さない
                        else -> enqueue(Op.Action(last.card.task, "reopen"))
                    }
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
        if (!waitingOnly) enqueue(Op.TriageDone(day, "morning"))
        step = Step.End
    }

    private fun enqueuePlan() {
        planCount = plan.size
        // 送るのは、その時点の一覧全体（API は置き換える）。順に送るので最後のものが残る
        enqueue(Op.Plan(day, plan.toList(), hold.toList()))
    }

    private fun enqueue(op: Op) {
        sending++
        val result = sender.submit(op)
        viewModelScope.launch {
            when (val r = result.await()) {
                is ApiResult.Conflict -> {
                    conflicted += op.key
                    notices += "${op.label}: ${r.message}" + (r.task?.let { "（今: ${statusLabel(it)}）" } ?: "")
                }
                is ApiResult.Failure -> if (r.retryable) queued++ else notices += "${op.label}: ${r.message}"
                ApiResult.NotConfigured -> queued++
                is ApiResult.Ok -> Unit   // 送信待ちに残ったものは、つながったら WorkManager が送る
            }
            sending--
        }
    }
}

internal fun statusLabel(t: TaskView): String = when (t.status) {
    "done" -> "済み${t.done?.let { " $it" } ?: ""}"
    "cancelled" -> "取りやめ${t.cancelled?.let { " $it" } ?: ""}"
    "open" -> if (t.wait != null) "待ち" else "未完了"
    else -> t.status
}
