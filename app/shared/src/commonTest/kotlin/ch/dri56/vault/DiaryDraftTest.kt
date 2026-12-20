package ch.dri56.vault

import ch.dri56.vault.data.api.DiaryDraft
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** GET /v1/days/{date}/diary-draft（server/src/vault_api/routers/diary.py の _draft_json）を読めるか */
class DiaryDraftTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun noRequest() {
        val d = json.decodeFromString<DiaryDraft>("""{"req": null, "status": null}""")
        assertNull(d.req)
        assertFalse(d.working)
    }

    @Test
    fun workingAndDone() {
        val sent = json.decodeFromString<DiaryDraft>(
            """{"req": "r1", "requested_at": "2026-12-21T23:30:00+09:00", "status": "sent", "started": null,
               "finished": null, "summary": "", "report": ""}""",
        )
        assertTrue(sent.working)
        assertEquals("2026-12-21T23:30:00+09:00", sent.requestedAt)
        val done = json.decodeFromString<DiaryDraft>(
            """{"req": "r1", "requested_at": "2026-12-21T23:30:00+09:00", "status": "done",
               "started": "2026-12-21T23:30:20+09:00", "finished": "2026-12-21T23:31:10+09:00",
               "summary": "要約", "report": "全文"}""",
        )
        assertFalse(done.working)
        assertEquals("要約", done.summary)
        assertFalse(json.decodeFromString<DiaryDraft>("""{"req": "r1", "status": "error", "summary": "理由"}""").working)
    }
}
