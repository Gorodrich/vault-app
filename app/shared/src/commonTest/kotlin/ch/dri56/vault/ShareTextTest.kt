package ch.dri56.vault

import ch.dri56.vault.ui.share.SharedText
import ch.dri56.vault.ui.share.kindLabel
import ch.dri56.vault.ui.share.sharedText
import ch.dri56.vault.ui.share.sizeLabel
import kotlin.test.Test
import kotlin.test.assertEquals

/** 共有の受け口で、受け取ったものをどう見せるか */
class ShareTextTest {
    @Test
    fun linkIsSplitIntoTitleAndUrl() {
        val want = SharedText(true, "冬の星空の見つけ方", "example.com/winter-stars")
        assertEquals(want, sharedText("冬の星空の見つけ方 https://example.com/winter-stars"))
        assertEquals(want, sharedText("冬の星空の見つけ方\nhttps://example.com/winter-stars/"))
        assertEquals(SharedText(true, "example.com", "example.com/a"), sharedText("https://example.com/a"))
    }

    @Test
    fun plainTextStaysText() {
        assertEquals(SharedText(false, "買うもの", "牛乳\n卵"), sharedText("買うもの\n\n牛乳\n卵"))
        assertEquals(SharedText(false, "一行だけ", null), sharedText(" 一行だけ "))
        // URL が2つ・文が何行もあるものは、リンクの共有とみなさない
        assertEquals(false, sharedText("https://a.example https://b.example").link)
        assertEquals(false, sharedText("一行目\n二行目\nhttps://a.example").link)
    }

    @Test
    fun labels() {
        assertEquals("1.4MB", sizeLabel(1_500_000))
        assertEquals("50.0MB", sizeLabel(50 * 1024 * 1024))
        assertEquals("2KB", sizeLabel(2_100))
        assertEquals("PDF", kindLabel("a.PDF", "application/octet-stream"))
        assertEquals("画像", kindLabel("a.jpg", "image/jpeg"))
        assertEquals("ファイル", kindLabel("a.docx", "application/x"))
    }
}
