package ch.dri56.vault

import ch.dri56.vault.data.api.DiaryNote
import ch.dri56.vault.data.api.DiaryResponse
import ch.dri56.vault.data.api.DoneTask
import ch.dri56.vault.data.api.Habits
import ch.dri56.vault.ui.diary.DiaryItem
import ch.dri56.vault.ui.diary.buildTimeline
import ch.dri56.vault.ui.diary.dayStartMinutes
import ch.dri56.vault.ui.diary.habitsEntered
import ch.dri56.vault.ui.diary.habitsLine
import ch.dri56.vault.ui.diary.isHabitFix
import ch.dri56.vault.ui.diary.minutesInDay
import ch.dri56.vault.ui.diary.normalizeTime
import ch.dri56.vault.ui.triage.missingHabits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class DiaryTest {
    private val json = Json { ignoreUnknownKeys = true }

    /** server の試験（tests/test_api.py の NOTE_1220）で GET /v1/days/2026-12-20/diary が返したもの（2026-12-20） */
    private val sample = """
        {"date": "2026-12-20", "exists": true, "summary": "", "habits": {"wake": "09:05", "bedtime": null, "sleep": 7.1, "exercise": true, "study_h": 2.5, "mood": 3, "raw": {"wake": "09:05", "bedtime": "", "sleep": "7.1", "exercise": "true", "study_h": "2.5", "mood": "3"}}, "diary": "### 流れ\n- 09:05 起床", "notes": [{"index": 0, "time": "09:10", "text": "朝ごはん\n続きの行", "processed": true, "raw": "09:10 朝ごはん\n  続きの行"}, {"index": 1, "time": null, "text": "時刻のない一言", "processed": false, "raw": "時刻のない一言"}, {"index": 2, "time": "12:00", "text": "昼", "processed": false, "raw": "12:00 昼"}], "done_tasks": [{"id": "near01", "title": "近い期限", "time": "13:30"}]}
    """

    @Test
    fun readsDiary() {
        val d = json.decodeFromString<DiaryResponse>(sample)
        assertEquals(Habits(wake = "09:05", sleep = 7.1, exercise = true, studyH = 2.5, mood = 3), d.habits)
        assertEquals(3, d.notes.size)
        assertEquals("09:10 朝ごはん\n  続きの行", d.notes[0].raw)
        assertTrue(d.notes[0].processed)
        assertNull(d.notes[1].time)
        assertEquals("13:30", d.doneTasks.single().time)
    }

    @Test
    fun timelineMixesNotesAndAutoRecords() {
        val d = json.decodeFromString<DiaryResponse>(sample).let {
            it.copy(
                habits = it.habits.copy(bedtime = "01:15"),
                doneTasks = it.doneTasks + DoneTask("x1", "ボタンで済ませた", null),
            )
        }
        val labels = buildTimeline(d).map {
            when (it) {
                is DiaryItem.Note -> "一言:" + it.note.text.lineSequence().first()
                is DiaryItem.Auto -> "${it.kind}:" + it.text
            }
        }
        // 起床 09:05 → 09:10 の一言 → 時刻のない一言（書かれた位置のまま）→ 12:00 → 13:30 の済み → 就寝 01:15（日付をまたぐので後ろ）→ 時刻のない済み
        assertEquals(
            listOf("Wake:起床", "一言:朝ごはん", "一言:時刻のない一言", "一言:昼", "Done:近い期限", "Bedtime:就寝", "Done:ボタンで済ませた"),
            labels,
        )
    }

    @Test
    fun habitsFoldOnlyWhenNothingIsLeftToEnter() {
        val h = Habits(wake = "07:05", sleep = 7.3, exercise = false, studyH = 0.0, mood = 4)
        // 就寝はその日のうちに入らないので、畳むかどうかには使わない
        assertTrue(habitsEntered(h))
        assertFalse(habitsEntered(h.copy(studyH = null)))
        assertEquals("気分 4 ・ 運動 なし ・ 勉強 0h ・ 睡眠 7.3h", habitsLine(h))
        assertEquals("気分 -- ・ 運動 -- ・ 勉強 -- ・ 睡眠 --", habitsLine(Habits()))
    }

    /** 習慣の値の訂正の行（API が足す）も列に並べ（画面で薄く出して長押しで消せる）、isHabitFix で見分ける */
    @Test
    fun timelineKeepsHabitFixesAndMarksThem() {
        val base = json.decodeFromString<DiaryResponse>(sample)
        val fixes = listOf("訂正: 起床 07:30", "訂正: 気分 空", "訂正: 勉強 1.5h", "訂正: 「昼」を消す")
            .mapIndexed { i, t -> DiaryNote(3 + i, "14:0$i", t, false, "14:0$i $t") }
        val notes = buildTimeline(base.copy(notes = base.notes + fixes)).filterIsInstance<DiaryItem.Note>().map { it.note }
        assertEquals(7, notes.size)
        assertEquals(listOf("訂正: 起床 07:30", "訂正: 気分 空", "訂正: 勉強 1.5h"), notes.filter(::isHabitFix).map { it.text })
    }

    /** 夜の締めで聞くのは、まだ入っていない気分・運動・勉強だけ（起床・就寝・睡眠は聞かない） */
    @Test
    fun nightAsksOnlyMissingHabits() {
        assertEquals(listOf("mood", "exercise", "study_h"), missingHabits(Habits(wake = "07:00", sleep = 6.5)))
        assertEquals(listOf("study_h"), missingHabits(Habits(mood = 3, exercise = false)))
        assertEquals(emptyList(), missingHabits(Habits(mood = 3, exercise = true, studyH = 0.0)))
    }

    @Test
    fun minutesWrapAtFour() {
        assertEquals(9 * 60 + 5, minutesInDay("09:05"))
        assertEquals(24 * 60 + 75, minutesInDay("01:15"))
        assertNull(minutesInDay("x"))
        assertEquals(24 * 60 + 5 * 60 + 38, minutesInDay("05:38", startMin = 15 * 60 + 59))
    }

    /** 寝ずに4時を過ぎて書いた一言・訂正は、昼の一言より下に出る（2026-12-19 の夜の締め。活動日は起きてから寝るまで） */
    @Test
    fun timelineKeepsLateNightAfterDay() {
        fun n(i: Int, time: String, text: String) = DiaryNote(i, time, text, false, "$time $text")
        val d = DiaryResponse(
            date = "2026-12-19", exists = true,
            notes = listOf(n(0, "15:59", "API の書き込みの試験"), n(1, "05:38", "訂正: 気分 3"), n(2, "05:39", "就寝")),
        )
        assertEquals(15 * 60 + 59, dayStartMinutes(d))
        assertEquals(listOf("API の書き込みの試験", "訂正: 気分 3", "就寝"),
            buildTimeline(d).filterIsInstance<DiaryItem.Note>().map { it.note.text })
        // 訂正の行の時刻は活動日の始まりに使わない
        assertEquals(15 * 60 + 59, dayStartMinutes(d.copy(notes = listOf(n(0, "05:38", "訂正: 気分 3")) + d.notes)))
    }

    @Test
    fun normalizesTimeInput() {
        assertEquals("07:30", normalizeTime("7:30"))
        assertEquals("07:30", normalizeTime("0730"))
        assertEquals("23:05", normalizeTime("23：05"))
        assertNull(normalizeTime("25:00"))
        assertNull(normalizeTime("7:3"))
    }
}
