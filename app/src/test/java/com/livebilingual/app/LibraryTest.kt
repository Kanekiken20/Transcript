package com.livebilingual.app

import com.livebilingual.app.model.AudioSourceMode
import com.livebilingual.app.model.SessionMeta
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTest {
    private val session = SessionMeta(
        id = "1", sessionNumber = 1, label = "Session 1", filename = "private.jsonl",
        startedAtMs = 0, updatedAtMs = 10, durationMs = 10, audioMode = AudioSourceMode.MIC,
        segmentCount = 1, previewText = "هنراجع الـ Design بكرة؟",
        speakerNames = mapOf("0" to "مريم"), summaryMarkdown = "Check layout"
    )

    @Test fun searchesVisibleMetadataInBothScripts() {
        listOf("  ", "session 1", "  DESIGN ", "بكرة", "مريم", "layout").forEach {
            assertTrue(it, session.matchesLibraryQuery(it))
        }
        assertFalse(session.matchesLibraryQuery("private.jsonl"))
        assertFalse(session.copy(summaryMarkdown = null).matchesLibraryQuery("layout"))
    }
}
