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

/**
 * 活動日の中での順番（分）。4時より前は日付をまたいだものとして後ろに置く（活動日は朝4時で切り替わる）。
 * 読めなければ null。
 */
internal fun minutesInDay(time: String?): Int? {
    val parts = time?.split(":") ?: return null
    if (parts.size != 2) return null
    val h = parts[0].toIntOrNull() ?: return null
    val m = parts[1].toIntOrNull() ?: return null
    val base = h * 60 + m
    return if (h < DAY_START_HOUR) base + 24 * 60 else base
}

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

    val out = mutableListOf<Keyed>()
    var order = 0
    var lastKey = -1
    for (n in d.notes) {
        val k = minutesInDay(n.time) ?: lastKey
        lastKey = k
        out += Keyed(k, order++, DiaryItem.Note(n))
    }
    val untimed = mutableListOf<DiaryItem>()
    d.habits.wake?.let { t ->
        minutesInDay(t)?.let { out += Keyed(it, 10_000 + order++, DiaryItem.Auto(t, "☀", "起床")) }
    }
    for (task in d.doneTasks) {
        val item = DiaryItem.Auto(task.time, "✓", task.title, task.id)
        val k = minutesInDay(task.time)
        if (k == null) untimed += item else out += Keyed(k, 10_000 + order++, item)
    }
    d.habits.bedtime?.let { t ->
        minutesInDay(t)?.let { out += Keyed(it, 10_000 + order++, DiaryItem.Auto(t, "☾", "就寝")) }
    }
    return out.sortedWith(compareBy({ it.key }, { it.order })).map { it.item } + untimed
}
