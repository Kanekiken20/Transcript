package com.livebilingual.app

import com.livebilingual.app.core.SecretScrubber
import com.livebilingual.app.transcription.DeepgramSentenceAccumulator
import com.livebilingual.app.transcription.GeminiServerFrame
import com.livebilingual.app.transcription.WsParsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WsParsersAndScrubberTest {

    @Test
    fun buildsExactGeminiSetupFrameWithModelsPrefixAndResumptionHandle() {
        val initial = WsParsers.buildGeminiSetupJson()
        assertTrue(initial.contains("\"model\":\"models/gemini-transcribe-live-1\""))
        assertTrue(initial.contains("\"responseModalities\":[\"TEXT\"]"))
        assertTrue(initial.contains("\"languageCodes\":[]"))

        val resumed = WsParsers.buildGeminiSetupJson("handle_abc123")
        assertTrue(resumed.contains("\"handle\":\"handle_abc123\""))
    }

    @Test
    fun parsesGeminiInterimFinalGoAwayAndResumptionFrames() {
        val setup = WsParsers.parseGeminiFrame("""{"setupComplete":{}}""")
        assertTrue(setup.contains(GeminiServerFrame.SetupComplete))

        val interim = WsParsers.parseGeminiFrame(
            """{"serverContent":{"interimInputTranscription":{"text":"عملت deploy"}}}"""
        )
        assertEquals(GeminiServerFrame.Interim("عملت deploy"), interim.first())

        val finalFrame = WsParsers.parseGeminiFrame(
            """{"serverContent":{"inputTranscription":{"text":"عملت deploy للـ APK."}}}"""
        )
        assertEquals(GeminiServerFrame.Final("عملت deploy للـ APK."), finalFrame.first())

        val goAway = WsParsers.parseGeminiFrame("""{"goAway":{"timeLeft":"12s"}}""")
        assertEquals(GeminiServerFrame.GoAway("12s"), goAway.first())

        val resume = WsParsers.parseGeminiFrame(
            """{"sessionResumptionUpdate":{"newHandle":"tok_99","resumable":true}}"""
        )
        assertEquals(GeminiServerFrame.SessionResumption("tok_99", true), resume.first())
    }

    @Test
    fun accumulatesDeepgramFinalSegmentsUntilSpeechFinalAndDeduplicatesReplays() {
        val acc = DeepgramSentenceAccumulator()
        val f1 = WsParsers.parseDeepgramFrame(
            """{"type":"Results","is_final":false,"speech_final":false,"channel":{"alternatives":[{"transcript":"hello"}]}}"""
        )
        assertNotNull(f1)
        val (p1, fin1) = acc.onFrame(f1!!)
        assertEquals("hello", p1)
        assertNull(fin1)

        val f2 = WsParsers.parseDeepgramFrame(
            """{"type":"Results","is_final":true,"speech_final":false,"channel":{"alternatives":[{"transcript":"hello team"}]}}"""
        )!!
        val (p2, fin2) = acc.onFrame(f2)
        assertEquals("hello team", p2)
        assertNull(fin2)

        val f3 = WsParsers.parseDeepgramFrame(
            """{"type":"Results","is_final":true,"speech_final":true,"channel":{"alternatives":[{"transcript":"يلا نبدأ."}]}}"""
        )!!
        val (p3, fin3) = acc.onFrame(f3)
        assertNull(p3)
        assertEquals("hello team يلا نبدأ.", fin3)

        assertFalse(WsParsers.shouldAcceptFinal("hello team يلا نبدأ.", "hello team يلا نبدأ.", 1200L))
        assertTrue(WsParsers.shouldAcceptFinal("hello team يلا نبدأ.", "hello team يلا نبدأ.", 6000L))
    }

    @Test
    fun scrubsApiKeysFromUrlsAndHeaders() {
        val raw = "Failed wss://generativelanguage.googleapis.com/ws?key=AIzaSySecret123456789012345678 " +
            "Authorization: Token dg_secret_999 x-goog-api-key: my_secret_key"
        val scrubbed = SecretScrubber.scrub(raw)
        assertFalse(scrubbed.contains("AIzaSySecret"))
        assertFalse(scrubbed.contains("dg_secret_999"))
        assertFalse(scrubbed.contains("my_secret_key"))
        assertTrue(scrubbed.contains("key=<REDACTED>"))
        assertTrue(scrubbed.contains("Authorization: Token <REDACTED>"))
        assertTrue(scrubbed.contains("x-goog-api-key: <REDACTED>"))
    }

    @Test
    fun parsesTurnBoundaryAndProtectsLongInterimSpeechFromResetWipe() {
        val turnEnd = WsParsers.parseGeminiFrame("""{"serverContent":{"turnComplete":true}}""")
        assertTrue(turnEnd.contains(GeminiServerFrame.TurnBoundary))

        val interrupted = WsParsers.parseGeminiFrame("""{"serverContent":{"interrupted":true}}""")
        assertTrue(interrupted.contains(GeminiServerFrame.TurnBoundary))

        val longSpeech = "We have been talking for two minutes straight about the architecture and deployment plan"
        // Normal continuation should NOT prematurely flush
        assertFalse(
            WsParsers.shouldFlushInterimBeforePartial(
                longSpeech,
                "$longSpeech for the release"
            )
        )
        // Sudden short unrelated hypothesis after singing/mumbling MUST flush previous speech first
        assertTrue(WsParsers.shouldFlushInterimBeforePartial(longSpeech, "la la"))

        assertTrue(
            WsParsers.shouldFlushInterimBeforePartial(
                "We have been talking for two minutes straight",
                "We need"
            )
        )
    }

    @Test
    fun tailsLongFloatingOverlayLinesSoNewestWordsStayVisible() {
        val longLine = "word ".repeat(60).trim()
        val tailed = WsParsers.tailOverlayLines(listOf("First line", longLine), maxChars = 60)
        assertTrue(tailed.contains("First line"))
        assertTrue(tailed.contains("…"))
        assertTrue(tailed.endsWith("word"))
    }
}
