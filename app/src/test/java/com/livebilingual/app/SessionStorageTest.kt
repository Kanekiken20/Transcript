package com.livebilingual.app

import com.livebilingual.app.model.AudioSourceMode
import com.livebilingual.app.model.TranscriptSegment
import com.livebilingual.app.storage.SessionStorage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class SessionStorageTest {

    @Test
    fun appendsJsonlIncrementallyAvoidsCollisionsAfterDeleteAndExportsMarkdown() = runTest {
        val tempDir: File = Files.createTempDirectory("lb_storage_test").toFile()
        try {
            val counter = AtomicInteger(1)
            val storage = SessionStorage(tempDir) { counter.getAndIncrement() }

            val seg1 = TranscriptSegment("s1", "عملت deploy للـ APK", 1_000_000L, 1_500L, true)
            val seg2 = TranscriptSegment("s2", "Everything looks solid.", 1_006_000L, 7_500L, false)

            val session1 = storage.createSessionWithFirstSegment(1_000_000L, AudioSourceMode.MIC, seg1)
            assertEquals("Session 1", session1.label)
            storage.appendSegment(session1.id, seg2, 7_500L)

            val session2 = storage.createSessionWithFirstSegment(
                2_000_000L,
                AudioSourceMode.DEVICE_AUDIO,
                TranscriptSegment("s3", "Podcast audio line", 2_002_000L, 2_000L, false)
            )
            assertEquals("Session 2", session2.label)

            storage.deleteSession(session1.id)
            val session3 = storage.createSessionWithFirstSegment(
                3_000_000L,
                AudioSourceMode.MIC,
                TranscriptSegment("s4", "Third session start", 3_001_000L, 1_000L, false)
            )
            assertEquals("Session 3", session3.label)
            assertNotEquals(session1.filename, session3.filename)

            File(tempDir, session2.filename).appendText("{\"id\":\"corrupt\", truncated json\n")
            val loaded2 = storage.loadSession(session2.id)
            assertNotNull(loaded2)
            assertEquals(1, loaded2!!.segments.size)
            assertEquals("Podcast audio line", loaded2.segments.first().text)

            storage.saveSummary(session2.id, "## Summary\n- Tested crash recovery.")
            val reloaded = storage.loadSession(session2.id)!!
            val md = SessionStorage.formatMarkdown(reloaded)
            assertTrue(md.contains("# Session 2"))
            assertTrue(md.contains("## Summary"))
            assertTrue(md.contains("**[00:02]** Podcast audio line"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
