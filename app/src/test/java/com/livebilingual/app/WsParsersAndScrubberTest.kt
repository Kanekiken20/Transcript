package com.livebilingual.app

import com.livebilingual.app.core.SecretScrubber
import com.livebilingual.app.transcription.DeepgramSentenceAccumulator
import com.livebilingual.app.transcription.GeminiServerFrame
import com.livebilingual.app.transcription.SonioxTokenAccumulator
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
        val initial = WsParsers.buildGeminiSetupJson(geminiBilingualLock = false)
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
    fun buildsUpgradedGeminiSetupWithSystemInstructionAndLanguageCodes() {
        val locked = org.json.JSONObject(WsParsers.buildGeminiSetupJson())
            .getJSONObject("setup")
        assertEquals(0.0, locked.getJSONObject("generationConfig").getDouble("temperature"), 0.0)
        assertTrue(locked.has("systemInstruction"))
        assertEquals(
            listOf("en-US", "ar-EG"),
            (0 until locked.getJSONObject("inputAudioTranscription").getJSONArray("languageCodes").length())
                .map { locked.getJSONObject("inputAudioTranscription").getJSONArray("languageCodes").getString(it) }
        )
        assertTrue(locked.has("realtimeInputConfig"))
        val auto = org.json.JSONObject(WsParsers.buildGeminiSetupJson(geminiBilingualLock = false))
            .getJSONObject("setup").getJSONObject("inputAudioTranscription").getJSONArray("languageCodes")
        assertEquals(0, auto.length())
    }

    @Test
    fun parsesTurnBoundaryAndIgnoresModelTurnText() {
        val frames = WsParsers.parseGeminiFrame(
            """{"serverContent":{"modelTurn":{"parts":[{"text":"commentary"}]},"inputTranscription":{"text":"spoken"},"turnComplete":true}}"""
        )
        assertTrue(frames.contains(GeminiServerFrame.TurnBoundary))
        assertTrue(frames.contains(GeminiServerFrame.Final("spoken")))
        assertFalse(frames.any { it is GeminiServerFrame.Interim && it.text == "commentary" })
        assertFalse(frames.any { it is GeminiServerFrame.Final && it.text == "commentary" })
    }

    @Test
    fun accumulatesSonioxTokensWithSpeakerSwitchAndEndToken() {
        val accumulator = SonioxTokenAccumulator()
        val provisional1 = accumulator.onFrame(
            WsParsers.parseSonioxFrame("""{"tokens":[{"text":"the","is_final":false,"speaker":"1"}]}""")!!
        )
        val provisional2 = accumulator.onFrame(
            WsParsers.parseSonioxFrame("""{"tokens":[{"text":"there","is_final":false,"speaker":"1"}]}""")!!
        )
        assertEquals("the", (provisional1.single() as com.livebilingual.app.model.TranscriptEvent.Partial).text)
        assertEquals("there", (provisional2.single() as com.livebilingual.app.model.TranscriptEvent.Partial).text)
        val switched = accumulator.onFrame(
            WsParsers.parseSonioxFrame(
                """{"tokens":[{"text":"Hel","is_final":true,"speaker":"1"},{"text":"lo","is_final":true,"speaker":"1"},{"text":" مرحبا","is_final":true,"speaker":"2"},{"text":"<end>","is_final":true,"speaker":"2"}]}"""
            )!!
        )
        val finals = switched.filterIsInstance<com.livebilingual.app.model.TranscriptEvent.Final>()
        assertEquals(listOf("Hello", "مرحبا"), finals.map { it.text })
        assertEquals(listOf("1", "2"), finals.map { it.speakerId })
        assertFalse(finals.any { it.text.contains("<end>") })
    }

    @Test
    fun groupsDeepgramMultiSpeakerWordsIntoSeparateRuns() {
        val parsed = WsParsers.parseDeepgramFrame(
            """{"type":"Results","is_final":true,"channel":{"alternatives":[{"transcript":"hello there","words":[{"word":"hello","speaker":0},{"word":"there","speaker":1}]}]}}"""
        )!!
        assertEquals(listOf("1", "2"), parsed.speakerRuns.map { it.speakerId })
        assertEquals(listOf("hello", "there"), parsed.speakerRuns.map { it.text })
    }

    @Test
    fun scrubsGeminiDeepgramAndSonioxApiKeys() {
        val scrubbed = SecretScrubber.scrub(
            """{"api_key":"soniox-secret"} Authorization: Bearer dg-secret?key=AIzaSy12345678901234567890"""
        )
        assertFalse(scrubbed.contains("soniox-secret"))
        assertFalse(scrubbed.contains("dg-secret"))
        assertFalse(scrubbed.contains("AIzaSy"))
        assertTrue(scrubbed.contains("\"api_key\":\"<REDACTED>\""))
    }

    @Test
    fun protectsLongInterimSpeechFromResetWipe() {
        val turnEnd = WsParsers.parseGeminiFrame("""{"serverContent":{"turnComplete":true}}""")
        assertTrue(turnEnd.contains(GeminiServerFrame.TurnBoundary))

        val interrupted = WsParsers.parseGeminiFrame("""{"serverContent":{"interrupted":true}}""")
        assertTrue(interrupted.contains(GeminiServerFrame.TurnBoundary))

        val longSpeech = "We have been talking for two minutes straight about the architecture and deployment plan"
        assertFalse(
            WsParsers.shouldFlushInterimBeforePartial(
                longSpeech,
                "$longSpeech for the release"
            )
        )
        assertTrue(WsParsers.shouldFlushInterimBeforePartial(longSpeech, "la la"))
        assertTrue(
            WsParsers.shouldFlushInterimBeforePartial(
                "We have been talking for two minutes straight",
                "We need"
            )
        )
    }

    @Test
    fun parsesTurnBoundaryAndIgnoresModelTurnText() {
        val modelTurn = WsParsers.parseGeminiFrame(
            """{"serverContent":{"modelTurn":{"parts":[{"text":"spoken by the assistant"}]},"inputTranscription":{"text":"actual transcript"},"turnComplete":true}}"""
        )
        assertTrue(modelTurn.any { it is GeminiServerFrame.Final && it.text == "actual transcript" })
        assertTrue(modelTurn.contains(GeminiServerFrame.TurnBoundary))
        assertFalse(modelTurn.any { it is GeminiServerFrame.Final && it.text == "spoken by the assistant" })
        assertFalse(modelTurn.any { it is GeminiServerFrame.Interim && it.text == "spoken by the assistant" })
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
