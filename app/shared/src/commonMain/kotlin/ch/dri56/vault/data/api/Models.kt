package ch.dri56.vault.data.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * GET /v1/days/{date}/summary の応答（server/src/vault_api/routers/days.py の summary）。
 * 今はまだ使わない項目は読まない。使うときに足す。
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
    /** 「今日やる」の帯（plan のうち未完了のもの、plan の順） */
    @SerialName("plan_tasks") val planTasks: List<TaskView> = emptyList(),
    @SerialName("morning_done") val morningDone: Boolean = false,
    @SerialName("night_done") val nightDone: Boolean = false,
    /** 起床を送れる（朝4時を過ぎたのに、活動日がまだ前日のまま） */
    @SerialName("can_wake") val canWake: Boolean = false,
    /** 起床が routine_bot に届いていない（5分たっても追いつかない） */
    @SerialName("wake_unread") val wakeUnread: Boolean = false,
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
    /** 常時稼働機の Claude Code のログインの終わり。読めなければ null */
    @SerialName("claude_sign_in") val claudeSignIn: ClaudeSignIn? = null,
)

/** PUT /v1/devices/{fid}（プッシュ通知の宛先）。key は通知の中身を包む鍵 */
@Serializable
data class DeviceBody(val name: String, val key: String, val chat: Boolean, val blocks: Boolean)

/** push は、常時稼働機に FCM の鍵があって送れる状態か */
@Serializable
data class DeviceResponse(val push: Boolean = false)

/** `claude auth status` の `Sign-in ends:` の後ろ（[text] はそのまま、[until] はかっこの中の時刻） */
@Serializable
data class ClaudeSignIn(val text: String = "", val until: String? = null)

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
    /** 所要時間（台帳の 〔所要 45分〕。Claude の見積もりか、本人の値） */
    val estimate: Estimate? = null,
    val archived: Boolean = false,
    @SerialName("wait_days") val waitDays: Int? = null,
    /** GET /tasks/{id} だけに付く。アプリから済ませた時刻など（API の SQLite の記録） */
    val events: List<TaskEvent> = emptyList(),
)

/** user は本人が決めた値か（違えば Claude の見積もり。本人の値は Claude が上書きしない） */
@Serializable
data class Estimate(val minutes: Int, val user: Boolean = false)

/** PUT /v1/tasks/{id}/estimate。null は外す */
@Serializable
internal data class EstimateBody(val minutes: Int?)

/** kind は done・cancelled・reopen、at は ISO 8601 */
@Serializable
data class TaskEvent(val kind: String, val at: String)

/** POST /v1/days/{date}/notes（一言。at は書いた時刻） */
@Serializable
internal data class NoteBody(val text: String, val at: String? = null)

@Serializable
internal data class WaitBody(val what: String, val at: String? = null)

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

/** GET /v1/projects の各プロジェクト（routers/projects.py の _summary）。md の frontmatter にないものは "" */
@Serializable
data class ProjectSummary(
    val name: String,
    val group: String,
    val summary: String = "",
    /** 次の一手（frontmatter の next） */
    val next: String = "",
    val deadline: String = "",
    /** 「# 現状」節 */
    val current: String = "",
    @SerialName("current_updated") val currentUpdated: String = "",
    /** 最後に動いた日（タスクの完了日と相談記録の更新日の新しい方。API が計算する） */
    @SerialName("last_moved") val lastMoved: String? = null,
    @SerialName("open_tasks") val openTasks: Int = 0,
)

@Serializable
data class ProjectGroup(val group: String, val projects: List<ProjectSummary>)

@Serializable
data class ProjectsResponse(val groups: List<ProjectGroup>)

@Serializable
data class TasksResponse(val tasks: List<TaskView>)

@Serializable
data class Milestone(val date: String, val content: String, val state: String = "", val done: Boolean = false)

/** プロジェクトに project: "[[名前]]" でつながる相談記録 */
@Serializable
data class Research(val name: String, val status: String = "", val updated: String = "", val summary: String = "")

/** GET /v1/projects/{name} */
@Serializable
data class ProjectDetail(
    val name: String,
    val group: String,
    val summary: String = "",
    val next: String = "",
    val deadline: String = "",
    val current: String = "",
    @SerialName("current_updated") val currentUpdated: String = "",
    @SerialName("last_moved") val lastMoved: String? = null,
    @SerialName("open_tasks") val openTasks: Int = 0,
    val milestones: List<Milestone> = emptyList(),
    val tasks: List<TaskView> = emptyList(),
    val research: List<Research> = emptyList(),
)

// ---------- 日記（server/src/vault_api/routers/diary.py） ----------

/** 習慣の値（日次ノートの frontmatter。構築方針 4.3）。読めない・空の値は null */
@Serializable
data class Habits(
    /** "HH:MM" */
    val wake: String? = null,
    /** "HH:MM"（日付をまたいでも時刻のまま） */
    val bedtime: String? = null,
    /** 前の活動日の就寝から起床までの時間 */
    val sleep: Double? = null,
    val exercise: Boolean? = null,
    @SerialName("study_h") val studyH: Double? = null,
    /** 1〜5 */
    val mood: Int? = null,
)

/** 「## 手動」欄の1項目。index は手動欄の中の順番、raw は読んだときの形（直す・消すときに送り返す） */
@Serializable
data class DiaryNote(
    val index: Int,
    /** 行頭の "HH:MM"。Obsidian で直接書いた行などは null */
    val time: String? = null,
    /** 本文（時刻と #処理済み を除く。続きの行は改行でつなぐ） */
    val text: String,
    /** 日記に反映済み（#処理済み） */
    val processed: Boolean = false,
    val raw: String,
)

/** その日に済ませたタスク。time は台帳の注記か API の記録にあるものだけ（なければ null） */
@Serializable
data class DoneTask(val id: String? = null, val title: String, val time: String? = null)

/**
 * とどまった場所（要件 4.52。server の routers/stays.py）。時刻は時差つきの ISO 形式、end が null ならまだいる。
 * named は、名前を本人が付けたか（false なら地図の一覧から引いたもの）
 */
@Serializable
data class StayView(
    val id: String,
    val start: String,
    val end: String? = null,
    val name: String,
    val named: Boolean = false,
    /** ほかの名前の候補（近い順の店・施設・建物）。null なら、候補を返さない古い API */
    val candidates: List<String>? = null,
)

/** PUT /v1/stays/{id}。登録してある場所なら name だけ、それ以外は lat・lon・acc だけを入れる */
@Serializable
data class StayBody(
    val start: String,
    val end: String? = null,
    val name: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val acc: Double? = null,
)

@Serializable
data class StayRenameBody(val name: String)

/** GET /v1/days/{date}/diary */
@Serializable
data class DiaryResponse(
    val date: String,
    /** 日次ノートがあるか */
    val exists: Boolean = false,
    val summary: String = "",
    val habits: Habits = Habits(),
    /** 「## 日記」欄（diary スキルが書く）。空ならまだない */
    val diary: String = "",
    val notes: List<DiaryNote> = emptyList(),
    @SerialName("done_tasks") val doneTasks: List<DoneTask> = emptyList(),
    /** その日の4時から次の日の4時までに、少しでもいた場所 */
    val stays: List<StayView> = emptyList(),
)

/**
 * GET /v1/days/{date}/diary-draft（夜の締めの日記の下書き。構築方針 決定事項43）。その日の最後の頼みと、routine_bot の結果。
 * status: null（頼んでいない）・sent（Bot がまだ受けていない。30秒ごとに読む）・queued・running・done・error。
 * summary は短い要約（600字以内）、report は diary の結果の全文（足したタスク・完了にしたタスク・知識・保留）。error なら理由
 */
@Serializable
data class DiaryDraft(
    val req: String? = null,
    @SerialName("requested_at") val requestedAt: String? = null,
    val status: String? = null,
    val started: String? = null,
    val finished: String? = null,
    val summary: String = "",
    val report: String = "",
    /** 朝の提案だけ: 時間割りをタイムラインに置いた結果（要件 4.54）。まだなら null */
    val placement: Placement? = null,
    @SerialName("placement_error") val placementError: String? = null,
) {
    /** まだ終わっていない（待って読み直す） */
    val working: Boolean get() = status in setOf("sent", "queued", "running")
}

/** placed は置いた数、skipped は空きがなくて置けなかったもの */
@Serializable
data class Placement(val placed: Int = 0, val skipped: List<SkippedBlock> = emptyList())

@Serializable
data class SkippedBlock(val id: String, val title: String = "", val reason: String = "")

@Serializable
internal data class DraftBody(val at: String)

/** POST /v1/days/{date}/today-draft。redo は本人が「作り直す」を押したとき */
@Serializable
internal data class TodayDraftBody(val at: String, val redo: Boolean)

/** PATCH /v1/days/{date}/notes/{index} */
@Serializable
internal data class NoteEditBody(val raw: String, val text: String)

/** DELETE /v1/days/{date}/notes/{index} */
@Serializable
internal data class NoteDeleteBody(val raw: String)

// ---------- 相談（routers/chats.py。要件 4.17） ----------

/** 1つの会話（db.Db.chats の行と running） */
@Serializable
data class ChatView(
    val id: String,
    val title: String,
    @SerialName("task_id") val taskId: String? = null,
    val project: String? = null,
    @SerialName("session_id") val sessionId: String? = null,
    /** 最後の返事がどう終わったか: running・done・error・stopped・interrupted */
    val status: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
    /** いま返事を作っている */
    val running: Boolean = false,
    /** Claude アプリで続けている間の claude.ai/code の URL（続けていなければ null） */
    @SerialName("remote_url") val remoteUrl: String? = null,
    /** 最後の発言が誰のものか（user・assistant）と、その抜粋。一覧にだけ入る（古い API なら null） */
    @SerialName("last_role") val lastRole: String? = null,
    @SerialName("last_preview") val lastPreview: String? = null,
    /** 相談の相手（[AGENT_CLAUDE]・[AGENT_GEMINI]）。作るときに決まり、変わらない（要件 4.60）。古い API なら claude */
    val agent: String = AGENT_CLAUDE,
    /** 選んだモデルの ID（[ChatModel]。要件 4.62）。選べるようになる前の会話と、古い API なら null */
    val model: String? = null,
) {
    val isGemini: Boolean get() = agent == AGENT_GEMINI

    /** 会話の題の下に出すモデル（題の幅を残すため、Claude は「Opus 5.6」だけ）。モデルが分からない会話（選べるようになる前のもの）は、相手の名前を出す */
    val modelLabel: String get() = ChatModel.of(model)?.label?.removePrefix("Claude ") ?: model ?: if (isGemini) "Gemini" else "Claude"
}

const val AGENT_CLAUDE = "claude"
const val AGENT_GEMINI = "gemini"

/** 新しい相談で選べるモデル（要件 4.62）。id は API の chat_runner.py の MODELS と同じ。先頭が、まだ選んでいないときのもの */
enum class ChatModel(val id: String, val agent: String, val label: String) {
    Opus55("claude-opus-5-5", AGENT_CLAUDE, "Claude Opus 5.5"),
    Opus56("claude-opus-5-6", AGENT_CLAUDE, "Claude Opus 5.6"),
    Sonnet56("claude-sonnet-5-6", AGENT_CLAUDE, "Claude Sonnet 5.6"),
    Neon("gemini-4-neon-high", AGENT_GEMINI, "Gemini 4 Neon"),
    Helium("gemini-helium-high", AGENT_GEMINI, "Gemini 4 Helium"),
    ;

    companion object {
        fun of(id: String?): ChatModel? = entries.find { it.id == id }

        /** 端末に覚えた前の選択。前の版は相手（claude・gemini）だけを覚えていた */
        fun saved(value: String?): ChatModel? = of(value) ?: entries.find { it.agent == value }
    }
}

@Serializable
data class ChatsResponse(val chats: List<ChatView>)

@Serializable
data class ChatResponse(val chat: ChatView)

@Serializable
data class StopResponse(val stopped: Boolean, val chat: ChatView)

/** POST /v1/chats/{id}/remote の応答 */
@Serializable
data class RemoteResponse(val url: String, val chat: ChatView)

/** DELETE /v1/chats/{id}/remote の応答 */
@Serializable
data class EndRemoteResponse(val ended: Boolean, val chat: ChatView)

@Serializable
internal data class NewChatBody(val text: String, @SerialName("task_id") val taskId: String?, val agent: String, val model: String)

@Serializable
internal data class MessageBody(val text: String)

/**
 * GET /v1/chats/{id}/events の1件。kind は SSE の event（user・claude・end・remote）、data は API が保存した中身
 * （user は {"text"}。Claude アプリからの分は {"text","via","images"}、claude は stream-json の1行そのまま（gemini の会話も API がこの形に直す）、end は {"status","detail"}、
 * remote は Claude アプリで続けた印 {"state":"start","url"} か {"state":"end","reason","synced"}）。
 */
data class ChatEvent(val seq: Int, val kind: String, val at: String, val data: kotlinx.serialization.json.JsonObject)

/** POST /v1/uploads の応答（相談の添付。path は常時稼働機の上のパス） */
@Serializable
data class UploadResult(val path: String, val name: String, val size: Int)

/** POST /v1/inbox の応答（path は Vault の中の場所。例 20_資料/新規/資料.pdf） */
@Serializable
data class InboxResult(val path: String, val size: Int)
