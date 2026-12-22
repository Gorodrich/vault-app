package ch.dri56.vault

import ch.dri56.vault.ui.noteBody
import kotlin.test.Test
import kotlin.test.assertEquals

class NoteBodyTest {
    @Test
    fun dropsTemplateComment() {
        assertEquals("### 予定\n- 10:00 定例", noteBody("<!-- 説明\n2行目 -->\n### 予定\n- 10:00 定例\n"))
        assertEquals("", noteBody("<!-- 説明 -->\n"))
    }
}
