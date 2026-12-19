package ch.dri56.vault.ui.diary

import ch.dri56.vault.data.DAY_START_HOUR
import ch.dri56.vault.data.api.DiaryNote
import ch.dri56.vault.data.api.DiaryResponse

/** 日記タブの列の1行（要件 2 の日記タブ: 一言と自動の記録を時刻順の1本の列に混ぜる） */
sealed interface DiaryItem {
    /** 並べる時刻（"HH:MM"）。ないものは null */
    val time: String?

    /** 一言（濃く出す） */
    data class Note(val note: DiaryNote) : DiaryItem {
        override val time get() = note.time
    }

    /** 自動の記録（アイコンつきで薄く出す）。taskId があればタップでタスクの詳細 */
    data class Auto(override val time: String?, val mark: String, val text: String, val taskId: String? = null) : DiaryItem
}

/** "HH:MM" を0時からの分にする。読めなければ null */
private fun minutesOf(time: String?): Int? {
    val parts = time?.split(":") ?: return null
    if (parts.size != 2) return null
    val h = parts[0].toIntOrNull() ?: return null
    val m = parts[1].toIntOrNull() ?: return null
    return h * 60 + m
}

/**
 * 活動日の中での順番（分）。活動日は起きてから寝るまでなので（diary スキルの2節。2026-12-20 本人）、
 * 活動日の始まり [startMin] より前の時刻は、日付をまたいだものとして後ろに置く。読めなければ null。
 * [startMin] の既定は朝4時（起床も一言の時刻も分からないとき）。
 */
internal fun minutesInDay(time: String?, startMin: Int = DAY_START_HOUR * 60): Int? {
    val base = minutesOf(time) ?: return null
    return if (base < startMin) base + 24 * 60 else base
}

/**
 * 活動日の始まり（分）: 起床と、最初の時刻つきの一言（習慣の値の訂正の行は除く。行頭は直した時刻なので）の早いほう。
 * どちらもなければ朝4時。寝ずに4時を過ぎて書いた一言（例 05:38）が、昼の一言より上に出ないようにする。
 */
internal fun dayStartMinutes(d: DiaryResponse): Int =
    listOfNotNull(minutesOf(d.habits.wake), d.notes.firstNotNullOfOrNull { n -> if (isHabitFix(n)) null else minutesOf(n.time) })
        .minOrNull() ?: (DAY_START_HOUR * 60)

private val HABIT_FIX = Regex("""^訂正:\s*(起床|就寝|気分|運動|勉強)\s+\S+$""")

/**
 * 習慣の値の訂正の行（日記タブで値を直すと API が手動欄に足す「訂正: 気分 4」など。構築方針 決定事項42）。
 * 列には薄く出し、長押しで消せるようにする（2026-12-20 obsidian 側と合意。初めは出さなかった）。
 * 「訂正: 「〜」を消す」は普通の一言として出す。
 */
internal fun isHabitFix(n: DiaryNote): Boolean = HABIT_FIX.matches(n.text)

/**
 * 一言と自動の記録を1本の列にする。
 * - 習慣の値の訂正の行も一言として並べる（画面で薄く出す。isHabitFix）。
 * - 時刻のない一言は、書かれた位置のまま（直前の一言の時刻に続けて）置く。先頭なら一番上。
 * - 自動の記録: 起床・済ませたタスク・就寝。時刻のないタスク（Discord のボタンなどで済ませたもの）は最後にまとめる。
 * - 同じ時刻なら一言を先にする。
 */
fun buildTimeline(d: DiaryResponse): List<DiaryItem> {
    data class Keyed(val key: Int, val order: Int, val item: DiaryItem)

    val start = dayStartMinutes(d)
    fun key(t: String?) = minutesInDay(t, start)
    val out = mutableListOf<Keyed>()
    var order = 0
    var lastKey = -1
    for (n in d.notes) {
        val k = key(n.time) ?: lastKey
        lastKey = k
        out += Keyed(k, order++, DiaryItem.Note(n))
    }
    val untimed = mutableListOf<DiaryItem>()
    d.habits.wake?.let { t ->
        key(t)?.let { out += Keyed(it, 10_000 + order++, DiaryItem.Auto(t, "☀", "起床")) }
    }
    for (task in d.doneTasks) {
        val item = DiaryItem.Auto(task.time, "✓", task.title, task.id)
        val k = key(task.time)
        if (k == null) untimed += item else out += Keyed(k, 10_000 + order++, item)
    }
    d.habits.bedtime?.let { t ->
        key(t)?.let { out += Keyed(it, 10_000 + order++, DiaryItem.Auto(t, "☾", "就寝")) }
    }
    return out.sortedWith(compareBy({ it.key }, { it.order })).map { it.item } + untimed
}
