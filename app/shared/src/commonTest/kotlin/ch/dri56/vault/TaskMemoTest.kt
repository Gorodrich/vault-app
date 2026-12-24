package ch.dri56.vault

import ch.dri56.vault.ui.task.LedgerNote
import ch.dri56.vault.ui.task.TaskMemo
import ch.dri56.vault.ui.task.codeText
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

    /** 題の行＋字下げの行（構築方針 決定事項46）。API は改行でつないで返す */
    @Test
    fun indentedLines() {
        val m = taskMemo("本を売る\n箱に入れる\n（急がない）（送料は店が持つ）\n（本人・済 2026-12-22 02:52: 店で）\n（本人・戻す 2026-12-23）", "本を売る")
        assertEquals(listOf("箱に入れる", "急がない", "送料は店が持つ"), m.lead)
        assertEquals(listOf("済", "戻す"), m.notes.map { it.label })
        assertEquals("02:52", m.notes.first().time)
        val s = taskMemo("下書きを書く\n去年のものを見る\n① 数字を集める\n② グラフを作る\n（完了候補 2026-12-23: メール）", "下書きを書く")
        assertEquals(listOf("去年のものを見る"), s.lead)
        assertEquals(listOf("数字を集める", "グラフを作る"), s.steps)
        val e = taskMemo("提出物を送る\n①学生証の画像 ②資格の証明書\n郵送でもよい\n（本人・延期→2026-12-25 2026-12-24: 待つ）", "提出物を送る")
        assertEquals(listOf("学生証の画像", "資格の証明書"), e.steps)
        assertEquals(listOf("郵送でもよい"), e.lead)
        assertEquals("延期→2026-12-25", e.notes.single().label)
    }

    /** 関連するノートの欄に出る名前は、補足の終わりに並べただけなら繰り返さない */
    @Test
    fun linksAreNotRepeated() {
        val links = listOf("手順のノート", "別のノート")
        fun lead(body: String) = taskMemo(body, "再起動する", links).lead
        assertEquals(listOf("`restart a`。夜に。"), lead("再起動する（`restart a`。夜に。手順のノート）"))
        assertEquals(listOf("夜に。"), lead("再起動する\n夜に。手順のノート、別のノート"))
        assertEquals(emptyList(), lead("再起動する\n手順のノート・別のノート"))
        assertEquals(listOf("詳しくは手順のノート"), lead("再起動する\n詳しくは手順のノート"))
        assertEquals(listOf("手順のノートを見る"), lead("再起動する\n手順のノートを見る"))
    }

    @Test
    fun codeMarksAreRemoved() {
        val t = codeText("夜に `restart a` と `b` を打つ")
        assertEquals("夜に restart a と b を打つ", t.text)
        assertEquals(listOf("restart a", "b"), t.spanStyles.map { t.text.substring(it.start, it.end) })
        assertEquals("閉じていない ` はそのまま", codeText("閉じていない ` はそのまま").text)
    }
}
