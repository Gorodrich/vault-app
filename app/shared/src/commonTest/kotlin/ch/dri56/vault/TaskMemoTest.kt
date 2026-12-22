package ch.dri56.vault

import ch.dri56.vault.ui.task.LedgerNote
import ch.dri56.vault.ui.task.TaskMemo
import ch.dri56.vault.ui.task.taskMemo
import kotlin.test.Test
import kotlin.test.assertEquals

class TaskMemoTest {
    @Test
    fun stepsAreSplitAndTitleIsNotRepeated() {
        assertEquals(
            TaskMemo(emptyList(), listOf("数字を集める", "グラフを作る", "本文"), emptyList()),
            taskMemo("下書きを書く。① 数字を集める ② グラフを作る ③ 本文", "下書きを書く"),
        )
        assertEquals(TaskMemo(emptyList(), emptyList(), emptyList()), taskMemo("手みやげを買う", "手みやげを買う"))
    }

    @Test
    fun parensBecomeSeparateLines() {
        assertEquals(
            listOf("文面は去年のもの（控え）を直す", "送信は自分で"),
            taskMemo("メールを送る（文面は去年のもの（控え）を直す）（送信は自分で）", "メールを送る").lead,
        )
        // かっこの外にも文があれば、分けない
        assertEquals(listOf("（急がない）終わったら連絡"), taskMemo("片付ける: （急がない）終わったら連絡", "片付ける").lead)
        assertEquals(listOf("（閉じていない"), taskMemo("片付ける（閉じていない", "片付ける").lead)
    }

    @Test
    fun referencesToNumbersAreNotSteps() {
        val m = taskMemo("論点①〜④（決定41）を動かす: ①再起動する ②版を合わせる。①②が入ったら知らせる", "論点")
        assertEquals(listOf("①〜④（決定41）を動かす"), m.lead)
        assertEquals(listOf("再起動する", "版を合わせる。①②が入ったら知らせる"), m.steps)
        assertEquals(listOf("① だけ書く"), taskMemo("メモ: ① だけ書く", "メモ").lead)
    }

    @Test
    fun textIsKeptWhenTitleIsNotItsHead() {
        assertEquals(listOf("券（往復）を取る"), taskMemo("券（往復）を取る", "券を取る").lead)
    }

    @Test
    fun ledgerNotesAreSeparated() {
        val m = taskMemo("本を売る（箱に入れる） （本人・候補却下 2026-12-21: まだ〈根拠: 日記〉） （本人・済 2026-12-22）", "本を売る")
        assertEquals(listOf("箱に入れる"), m.lead)
        assertEquals(
            listOf(LedgerNote("候補却下", "2026-12-21", "まだ〈根拠: 日記〉"), LedgerNote("済", "2026-12-22", "")),
            m.notes,
        )
    }

    @Test
    fun ledgerNotesMayHaveTime() {
        assertEquals(
            listOf(
                LedgerNote("済", "2026-12-22", "理由", "02:52"),
                LedgerNote("やめる", "2026-12-22", "", "14:05"),
                LedgerNote("済", "2026-12-22", "02:10 に気づいた"),
            ),
            taskMemo("本を売る （本人・済 2026-12-22 02:52: 理由） （本人・やめる 2026-12-22 14:05） （本人・済 2026-12-22: 02:10 に気づいた）", "本を売る").notes,
        )
    }

    @Test
    fun marksAndNotesWithoutReasonAreNotesToo() {
        val m = taskMemo(
            "日程を決める（前の会 2026-12-01: 欠席） （待ち 2026-12-17: 佐藤さん（会社）・返事） （本人・解除候補却下 2026-12-22〈根拠: 返事が来た〉） （本人・延期→2026-12-30 2026-12-22）",
            "日程を決める",
        )
        assertEquals(listOf("前の会 2026-12-01: 欠席"), m.lead)
        assertEquals(
            listOf(
                LedgerNote("待ち", "2026-12-17", "佐藤さん（会社）・返事"),
                LedgerNote("解除候補却下", "2026-12-22", "〈根拠: 返事が来た〉"),
                LedgerNote("延期→2026-12-30", "2026-12-22", ""),
            ),
            m.notes,
        )
    }
}
