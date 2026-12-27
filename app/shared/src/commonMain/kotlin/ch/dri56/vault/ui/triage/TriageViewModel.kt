package ch.dri56.vault.ui.triage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ch.dri56.vault.data.DayClock
import ch.dri56.vault.data.JST
import ch.dri56.vault.data.activityDay
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.Card
import ch.dri56.vault.data.api.DaySummary
import ch.dri56.vault.data.api.Habits
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.calendar.CalEvent
import ch.dri56.vault.data.calendar.CalResult
import ch.dri56.vault.data.calendar.VaultCalendar
import ch.dri56.vault.data.sync.Op
import ch.dri56.vault.data.sync.OpSender
import ch.dri56.vault.data.api.DiaryDraft
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.serialization.json.JsonElement

/**
 * スワイプの向き（Vault 側の決定: 右＝今日やる・左＝保留・上＝済み・下＝取りやめ）。
 * 夜の締めでは、右は「明日やる」（翌日のノートの plan）、左は「保留」（明日の朝のカードに出す）。
 */
enum class Swipe(val label: String, val nightLabel: String) {
    Right("今日やる", "明日やる"), Left("保留", "保留"), Up("済み", "済み"), Down("取りやめ", "取りやめ"),
}

/**
 * 振り分けの流れ（要件 2）。
 * - 朝: 要約（件数と予定）→ カード → 待ちの一覧 → 終わり（結果を踏まえた今日の提案。要件 4.53）。WaitingOnly は今日タブの「待ち N」から開いたとき
 * - 夜: やり残しのカード → 習慣の値（まだ入っていないものだけ）→ 日記の下書き → 終わり（就寝）
 */
enum class Step { Loading, Summary, Cards, Waiting, Habits, Draft, End }

/** 振り分けた1枚（「戻す」のため）。planIndex は夜の左（今日の plan から外した位置） */
private data class Sorted(val card: Card, val swipe: Swipe, val op: Op? = null, val planIndex: Int = -1)

class TriageViewModel(
    private val api: VaultApi,
    private val sender: OpSender,
    /** true なら待ちの一覧だけ（今日タブの「待ち N」から） */
    val waitingOnly: Boolean,
    /** true なら夜の締め */
    val night: Boolean = false,
    private val days: DayClock,
    private val calendar: VaultCalendar,
) : ViewModel() {
    /** 振り分ける活動日（読み込みのときに API に聞く。寝るまでは日付をまたいでも前日） */
    var day: LocalDate by mutableStateOf(days.today())
        private set
    val tomorrow: LocalDate get() = day.plus(DatePeriod(days = 1))

    fun label(s: Swipe): String = if (night) s.nightLabel else s.label

    /** 夜: 今日の習慣の値（GET /diary）と、開いたときに空だった項目（それだけを聞く） */
    var habits by mutableStateOf(Habits())
        private set
    var askHabits by mutableStateOf<List<String>>(emptyList())
        private set

    /** 夜: 明日の plan・hold（右＝明日やる で plan に足す） */
    private val tPlan = mutableListOf<String>()
    private val tHold = mutableListOf<String>()
    var tomorrowCount by mutableStateOf(0)
        private set
    var heldCount by mutableStateOf(0)
        private set

    var step by mutableStateOf(Step.Loading)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    var summary by mutableStateOf<DaySummary?>(null)
        private set

    /** まだ振り分けていないカード（先頭が今のカード） */
    val deck = mutableStateListOf<Card>()
    val waiting = mutableStateListOf<TaskView>()
    /** 開いたときのカードの数。進み具合を出すのに使う */
    var cardTotal by mutableStateOf(0)
        private set
    /** 今のカードが何枚目か（理由を聞いている間は、そのカードのまま） */
    val cardNumber: Int get() = (cardTotal - deck.size + if (asking == null) 1 else 0).coerceIn(1, cardTotal.coerceAtLeast(1))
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
            if (history.isEmpty()) day = days.refresh()   // 振り分けを始めたら日付を変えない
            val s = async { api.daySummary(day) }
            val c = async { api.cards(day, if (night) "night" else "morning") }
            val t = if (night) async { api.daySummary(tomorrow) } else null
            val d = if (night) async { api.diary(day) } else null
            val sr = s.await()
            val cr = c.await()
            val tr = t?.await()
            val dr = d?.await()
            val results = listOfNotNull(sr, cr, tr, dr)
            val err = results.filterIsInstance<ApiResult.Failure>().firstOrNull()?.message
                ?: if (results.any { it is ApiResult.NotConfigured }) "API に未接続です。設定から接続先を入力してください" else null
            if (err != null || sr !is ApiResult.Ok || cr !is ApiResult.Ok ||
                (night && (tr !is ApiResult.Ok || dr !is ApiResult.Ok))) {
                loadError = err ?: "読み込めませんでした"
                return@launch
            }
            summary = sr.value
            plan.clear(); plan += sr.value.plan
            hold.clear(); hold += sr.value.hold
            planCount = plan.size
            deck.clear(); deck += cr.value.cards
            cardTotal = deck.size
            waiting.clear(); waiting += cr.value.waiting
            history.clear()
            if (night && tr is ApiResult.Ok && dr is ApiResult.Ok) {
                tPlan.clear(); tPlan += tr.value.plan
                tHold.clear(); tHold += tr.value.hold
                tomorrowCount = tPlan.size
                heldCount = 0
                val h = dr.value.habits
                habits = h
                askHabits = missingHabits(h)
                step = if (deck.isEmpty()) afterCards() else Step.Cards
            } else {
                step = if (waitingOnly) Step.Waiting else Step.Summary
                seen.clear(); seen += deck.map { it.task.id }; seen += waiting.map { it.id }
                if (!waitingOnly) {
                    launch { events = (calendar.day(day).events as? CalResult.Ok)?.value.orEmpty() }
                    (api.todayDraft(day) as? ApiResult.Ok)?.let { r ->
                        // 読んでいる間に頼んだもの（requestProposal）を、古い結果で上書きしない
                        if (proposal == null && r.value.req != null) {
                            proposal = r.value
                            if (r.value.working) followProposal()
                        }
                    }
                }
            }
        }
    }

    fun start() {
        step = if (deck.isEmpty()) afterCards() else Step.Cards
    }

    /** カードが尽きたあと: 朝は待ちの一覧、夜は習慣の値（聞くものがなければ日記の下書き） */
    private fun afterCards(): Step = when {
        !night -> Step.Waiting
        askHabits.isNotEmpty() -> Step.Habits
        else -> Step.Draft
    }

    /** 夜: 習慣の値を1つ書く（日記タブと同じ PATCH。API が手動欄に「訂正: 〜」も足す） */
    fun setHabit(key: String, value: JsonElement, apply: (Habits) -> Habits) {
        habits = apply(habits)
        enqueue(Op.Habits(day, mapOf(key to value)))
    }

    fun habitsDone() {
        step = Step.Draft
    }

    // ---------- 夜: 日記の下書き（構築方針 決定事項43） ----------
    // API は routine_bot に diary を頼むだけ（Bot が claude -p /diary を動かし、日記欄・習慣値・タスク・知識まで書く）。
    // 振り返りの一言は聞かない（7-3。日中の一言と自動の記録で作る）。直すときは手動欄に「訂正: 〜」を足して頼み直す。

    /** その日の最後の頼みと結果。null は読み込み前 */
    var draft by mutableStateOf<DiaryDraft?>(null)
        private set
    /** できた「## 日記」欄 */
    var diaryText by mutableStateOf("")
        private set
    var draftError by mutableStateOf<String?>(null)
        private set
    private var poller: Job? = null
    /** Bot が2分たっても頼みを受けていない（routine_bot が止まっているかもしれない） */
    var notPickedUp by mutableStateOf(false)
        private set

    /** 下書きの段に入ったとき。まだ頼んでいなければ頼み、頼んであれば結果を待つ */
    fun enterDraft() {
        if (draft != null) return
        viewModelScope.launch {
            when (val r = api.diaryDraft(day)) {
                is ApiResult.Ok -> {
                    if (r.value.req == null) requestDraft() else { draft = r.value; follow() }
                }
                is ApiResult.Failure -> { draftError = r.message; draft = DiaryDraft() }
                is ApiResult.Conflict -> { draftError = r.message; draft = DiaryDraft() }
                ApiResult.NotConfigured -> { draftError = "API に未接続です。設定から接続先を入力してください"; draft = DiaryDraft() }
            }
        }
    }

    /** 頼む（作り直しも同じ）。fix があれば先に手動欄へ「訂正: 〜」を足す（送信待ちの順で、頼みより先に書かれる） */
    fun requestDraft(fix: String? = null) {
        val f = fix?.trim().orEmpty()
        if (f.isNotEmpty()) enqueue(Op.Note(day, if (f.startsWith("訂正")) f else "訂正: $f"))
        val op = Op.DiaryDraft(day)
        draftError = null
        diaryText = ""
        draft = DiaryDraft(req = op.key, status = "sent", requestedAt = op.at.toString())
        enqueue(op)
        follow()
    }

    /** 終わるまで5秒ごとに読み直す。終わったら日記欄を読む */
    private fun follow() {
        poller?.cancel()
        poller = viewModelScope.launch {
            var waited = 0
            notPickedUp = false
            while (draft?.working == true) {
                delay(5_000)
                waited += 5
                notPickedUp = draft?.status == "sent" && waited >= 120
                when (val r = api.diaryDraft(day)) {
                    is ApiResult.Ok -> if (r.value.req == draft?.req) { draft = r.value; draftError = null }
                    is ApiResult.Failure -> draftError = r.message      // つながらない間も待ち続ける
                    else -> Unit
                }
            }
            if (draft?.status == "done") {
                (api.diary(day) as? ApiResult.Ok)?.let { diaryText = it.value.diary }
            }
        }
    }

    fun draftDone() {
        poller?.cancel()
        step = Step.End
    }

    /** 夜の終わり。sleep なら「就寝」の一言を足す（diary の「就寝 〜」の項目。時計の記録のほうが優先される） */
    fun finishNight(sleep: Boolean, onDone: () -> Unit) {
        if (sleep) {
            enqueue(Op.Note(day, "就寝"))
            enqueue(Op.Sleep(day))
        }
        enqueue(Op.TriageDone(day, "night"))
        onDone()
    }

    /**
     * 上（済み）・下（取りやめ）にしたカード。理由を聞いている間は deck から外しておき、
     * 送ると振り分けたことになり、やめるとカードを先頭に戻す（Discord のボタンと同じく、理由は空でも可。要件 1節の課題）
     */
    var asking by mutableStateOf<Pair<Card, Swipe>?>(null)
        private set

    fun swipe(dir: Swipe) {
        val card = deck.firstOrNull() ?: return
        deck.removeAt(0)
        if (dir == Swipe.Up || dir == Swipe.Down) {
            asking = card to dir
            return
        }
        sort(card, dir, null)
    }

    /** 理由を聞いたカードを振り分ける（reason は空なら null） */
    fun answer(reason: String?) {
        val (card, dir) = asking ?: return
        asking = null
        sort(card, dir, reason)
    }

    /** 理由を聞くのをやめた: カードを先頭に戻す */
    fun cancelAsking() {
        val (card, _) = asking ?: return
        asking = null
        deck.add(0, card)
    }

    private fun sort(card: Card, dir: Swipe, reason: String?) {
        val id = card.task.id
        var planIndex = -1
        val op = when {
            // 夜の右: 明日のノートの plan に足す（今日の plan はそのまま。今日やると決めた記録を残す）
            night && dir == Swipe.Right -> { tHold -= id; if (id !in tPlan) tPlan += id; enqueueTomorrow(); null }
            // 夜の左: 今日の plan から hold へ移す（翌朝「前に保留にした」でカードに出る）
            night && dir == Swipe.Left -> {
                planIndex = plan.indexOf(id)
                plan -= id; if (id !in hold) hold += id; heldCount++; enqueuePlan(); null
            }
            dir == Swipe.Right -> { hold -= id; if (id !in plan) plan += id; enqueuePlan(); null }
            // 保留は台帳を変えず、hold に書くだけ（翌朝また候補に出る）
            dir == Swipe.Left -> { plan -= id; if (id !in hold) hold += id; enqueuePlan(); null }
            dir == Swipe.Up -> Op.Action(card.task, "done", reason).also(::enqueue)
            else -> Op.Action(card.task, "cancel", reason).also(::enqueue)
        }
        history += Sorted(card, dir, op, planIndex)
        if (deck.isEmpty()) step = afterCards()
    }

    /** 直前の1枚を戻す。台帳を変えたもの（済み・取りやめ）は reopen を送る */
    fun undo() {
        val last = history.removeLastOrNull() ?: return
        val id = last.card.task.id
        when (last.swipe) {
            Swipe.Right, Swipe.Left -> when {
                night && last.swipe == Swipe.Right -> { tPlan -= id; enqueueTomorrow() }
                night -> {
                    hold -= id; heldCount--
                    if (id !in plan) plan.add(last.planIndex.coerceIn(0, plan.size), id)
                    enqueuePlan()
                }
                else -> { plan -= id; hold -= id; enqueuePlan() }
            }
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
    fun changeDue(card: Card, due: LocalDate?, reason: String?) {
        deck.remove(card)
        enqueue(Op.Due(card.task, due, reason))
        if (deck.isEmpty() && step == Step.Cards) step = afterCards()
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
        if (!waitingOnly) {
            val first = summary?.morningDone != true
            enqueue(Op.TriageDone(day, "morning"))
            summary = summary?.copy(morningDone = true)
            // 初めて終えたときだけ自動で頼む。後から足した分は「作り直す」で頼む
            if (first && canPropose) requestProposal(redo = false)
        }
        step = Step.End
    }

    // ---------- 朝: 今日の提案（/today。要件 4.53） ----------
    // 振り分けを終えてから頼む。routine_bot が plan・hold を踏まえて日次ノートの「## 自動」欄（summary の auto）に書く

    /** 今日の予定（要約に出す） */
    var events by mutableStateOf<List<CalEvent>>(emptyList())
        private set
    /** その日の最後の頼みと結果。頼んでいなければ null */
    var proposal by mutableStateOf<DiaryDraft?>(null)
        private set
    var proposalNotPickedUp by mutableStateOf(false)
        private set
    private var proposalPoller: Job? = null
    /** 開いたときにあったカードと待ち（提案を作る間に増えたものを見分ける） */
    private val seen = mutableSetOf<String>()
    /** 提案を作る間に増えたカード（前夜のメールなどから足されたタスク） */
    val added = mutableStateListOf<Card>()

    val canPropose: Boolean get() = canPropose(day, Clock.System.now())

    fun requestProposal(redo: Boolean) {
        val op = Op.TodayDraft(day, redo)
        proposal = DiaryDraft(req = op.key, status = "sent", requestedAt = op.at.toString())
        enqueue(op)
        followProposal()
    }

    private fun followProposal() {
        proposalPoller?.cancel()
        proposalPoller = viewModelScope.launch {
            var waited = 0
            proposalNotPickedUp = false
            while (proposal?.working == true) {
                delay(5_000)
                waited += 5
                proposalNotPickedUp = proposal?.status == "sent" && waited >= 120
                (api.todayDraft(day) as? ApiResult.Ok)?.let { if (it.value.req == proposal?.req) proposal = it.value }
            }
            proposalNotPickedUp = false
            if (proposal?.status != "done") return@launch
            (api.daySummary(day) as? ApiResult.Ok)?.let { summary = it.value }
            (api.cards(day, "morning") as? ApiResult.Ok)?.let { r ->
                val new = r.value.cards.filter { it.task.id !in seen }
                seen += new.map { it.task.id }
                if (step == Step.Summary) {
                    deck += new
                    cardTotal += new.size
                } else {
                    added += new
                }
            }
        }
    }

    /** 終わりの画面から、増えたカードの振り分けへ */
    fun sortAdded() {
        deck += added
        cardTotal += added.size
        added.clear()
        step = Step.Cards
    }

    private fun enqueuePlan() {
        planCount = plan.size
        // 送るのは、その時点の一覧全体（API は置き換える）。順に送るので最後のものが残る
        enqueue(Op.Plan(day, plan.toList(), hold.toList()))
    }

    private fun enqueueTomorrow() {
        tomorrowCount = tPlan.size
        enqueue(Op.Plan(tomorrow, tPlan.toList(), tHold.toList()))
    }

    private fun enqueue(op: Op) {
        sending++
        val result = sender.submit(op)
        viewModelScope.launch {
            when (val r = result.await()) {
                is ApiResult.Conflict -> {
                    conflicted += op.key
                    notices += "${op.label}: ${r.message}" + (r.task?.let { "（現在: ${statusLabel(it)}）" } ?: "")
                }
                is ApiResult.Failure -> if (r.retryable) queued++ else notices += "${op.label}: ${r.message}"
                ApiResult.NotConfigured -> queued++
                is ApiResult.Ok -> Unit   // 送信待ちに残ったものは、つながったら WorkManager が送る
            }
            sending--
        }
    }
}

/** 朝の提案を頼めるか: /today は暦の今日の分しか作れないので、その日の朝4時から24時まで（API と同じ） */
internal fun canPropose(day: LocalDate, now: Instant): Boolean =
    day == activityDay(now) && day == now.toLocalDateTime(JST).date

/** 夜の締めで聞く習慣の値: まだ入っていないもの（要件 2 の日記タブ）。起床・就寝・睡眠は自動で入るので聞かない */
internal fun missingHabits(h: Habits): List<String> = buildList {
    if (h.mood == null) add("mood")
    if (h.exercise == null) add("exercise")
    if (h.studyH == null) add("study_h")
}

internal fun statusLabel(t: TaskView): String = when (t.status) {
    "done" -> "済み${t.done?.let { " $it" } ?: ""}"
    "cancelled" -> "取りやめ${t.cancelled?.let { " $it" } ?: ""}"
    "open" -> if (t.wait != null) "待ち" else "未完了"
    else -> t.status
}
