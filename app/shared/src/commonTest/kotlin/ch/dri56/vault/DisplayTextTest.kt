package ch.dri56.vault

import ch.dri56.vault.ui.parts.isOverdue
import ch.dri56.vault.ui.parts.shortDate
import ch.dri56.vault.ui.parts.taskIdIn
import ch.dri56.vault.ui.parts.withoutLeadingDate
import ch.dri56.vault.ui.parts.withoutTaskId
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DisplayTextTest {
    private val today = LocalDate(2026, 12, 22)

    @Test
    fun taskIdIsHiddenButCanBeRead() {
        assertEquals("過去問 3回目を解く", withoutTaskId("過去問 3回目を解く（🆔 quiz03）"))
        assertEquals("過去問 3回目を解く", withoutTaskId("過去問 3回目を解く (🆔 quiz03)"))
        assertEquals("下書きを書いて送る", withoutTaskId("下書きを書いて🆔 rprt01 送る").replace(" ", ""))
        assertEquals("（家で）本を読む", withoutTaskId("（家で）本を読む"))
        assertEquals("quiz03", taskIdIn("過去問 3回目を解く（🆔 quiz03）"))
        assertNull(taskIdIn("番号のない一手"))
    }

    @Test
    fun leadingDateOfFileNameIsHidden() {
        assertEquals("過去問の進め方", withoutLeadingDate("2026-12-19_過去問の進め方"))
        assertEquals("過去問の進め方", withoutLeadingDate("過去問の進め方"))
        assertEquals("2026-12-19", withoutLeadingDate("2026-12-19"))
    }

    @Test
    fun datesAreShort() {
        assertEquals("12/3", shortDate("2026-12-03", today))
        assertEquals("2027/1/24", shortDate("2027-01-24", today))
        assertEquals("未定", shortDate("未定", today))
        assertTrue(isOverdue("2026-12-21", today))
        assertFalse(isOverdue("2026-12-22", today))
        assertFalse(isOverdue(null, today))
    }
}
