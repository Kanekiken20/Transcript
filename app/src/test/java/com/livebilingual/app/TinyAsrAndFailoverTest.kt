package com.livebilingual.app

import com.livebilingual.app.model.AppPreferences
import com.livebilingual.app.model.ConnectionState
import com.livebilingual.app.model.EnginePreference
import com.livebilingual.app.model.SonioxRegion
import com.livebilingual.app.model.TinyAsrLanguage
import com.livebilingual.app.model.TranscriptEvent
import com.livebilingual.app.tinyasr.TinyAsrBackend
import com.livebilingual.app.tinyasr.TinyAsrEventsParser
import com.livebilingual.app.tinyasr.TinyAsrModelStore
import com.livebilingual.app.tinyasr.TinyAsrStreamController
import com.livebilingual.app.transcription.FailoverTranscriptionClient
import com.livebilingual.app.transcription.LiveTranscriptionClient
import com.livebilingual.app.transcription.SonioxTokenAccumulator
import com.livebilingual.app.transcription.TinyAsrLiveAdapter
import com.livebilingual.app.transcription.WsParsers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TinyAsrAndFailoverTest {

    private class FakeTinyAsrBackend : TinyAsrBackend {
        var nextModelHandle = 100L
        var nextSessionHandle = 1000L
        var nextLidHandle = 5000L

        val modelPathsByHandle = mutableMapOf<Long, String>()
        val sessionLangByHandle = mutableMapOf<Long, String>()
        val freedModels = mutableListOf<Long>()
        val freedSessions = mutableListOf<Long>()
        val freedLids = mutableListOf<Long>()

        var failLoadCount = 0
        var onSessionPush: (lang: String, pcm: FloatArray) -> String? = { _, _ -> "[]" }
        var onSessionFinish: (lang: String) -> String? = { _ -> "[]" }
        var onLidDetect: (sampleCount: Int, candidates: String) -> String? = { _, _ ->
            """{"speechSamples":0,"detected":false}"""
        }

        override fun version(): Int = 11
        override fun pinBigCores(): Int = 2

        override fun load(modelPath: String, vadPath: String, threads: Int): Long {
            if (failLoadCount > 0) {
                failLoadCount--
                throw IllegalStateException("corrupted model file")
            }
            val handle = nextModelHandle++
            modelPathsByHandle[handle] = modelPath
            return handle
        }

        override fun modelLanguages(model: Long): String =
            if (modelPathsByHandle[model]?.contains("ar") == true) "ar,ar-EG" else "en-US,en-GB"

        override fun freeModel(model: Long) {
            freedModels.add(model)
        }

        override fun sessionNew(model: Long, language: String, beam: Int, lowCpu: Boolean): Long {
            val handle = nextSessionHandle++
            sessionLangByHandle[handle] = language
            return handle
        }

        override fun sessionPush(session: Long, pcm: FloatArray, count: Int): String? {
            val lang = sessionLangByHandle[session] ?: error("Unknown session $session")
            return onSessionPush(lang, pcm.copyOf(count))
        }

        override fun sessionFinish(session: Long): String? {
            val lang = sessionLangByHandle[session] ?: error("Unknown session $session")
            return onSessionFinish(lang)
        }

        override fun sessionFree(session: Long) {
            freedSessions.add(session)
        }

        override fun lidLoad(lidPath: String, vadPath: String, threads: Int): Long = nextLidHandle++

        override fun lidDetect(lid: Long, pcm: FloatArray, count: Int, candidates: String): String? =
            onLidDetect(count, candidates)

        override fun lidFree(lid: Long) {
            freedLids.add(lid)
        }
    }

    @Test
    fun parsesTinyAsrEventsIncludingJoinPartialAndEou() {
        val raw = """
            [
              {"type":"commit","words":[{"text":"Hello","start":0.1,"end":0.4},{"text":",","start":0.4,"end":0.45,"join":true},{"text":"world.","start":0.5,"end":0.8}]},
              {"type":"partial","open":[{"text":"تمام","start":1.0,"end":1.2}],"tail":[{"text":"كده","start":1.2,"end":1.5}]},
              {"type":"eou","at":1.6,"p":0.91}
            ]
        """.trimIndent()
        val parsed = TinyAsrEventsParser.parse(raw)
        assertEquals(listOf("Hello, world."), parsed.committedLines)
        assertEquals("تمام كده", parsed.partialText)
        assertTrue(parsed.hasPartialEvent)
        assertTrue(parsed.endOfTurn)
        assertEquals(0.91, parsed.eouProbability ?: 0.0, 0.001)
    }

    @Test
    fun parsesTinyLidDetectionJson() {
        val detected = TinyAsrEventsParser.parseLid("""{"speechSamples":24000,"detected":true,"lang":"ar-EG","p":0.9234}""")
        assertNotNull(detected)
        assertTrue(detected!!.detected)
        assertEquals("ar-EG", detected.language)
        assertEquals(1.5f, detected.speechSeconds, 0.001f)
        assertEquals(0.9234f, detected.probability, 0.0001f)

        val silence = TinyAsrEventsParser.parseLid("""{"speechSamples":0,"detected":false}""")
        assertNotNull(silence)
        assertFalse(silence!!.detected)
        assertNull(silence.language)
    }

    @Test
    fun autoControllerSwitchesLanguageMidUtteranceClearsStaleInterimAndReplaysBufferedAudio() {
        val backend = FakeTinyAsrBackend()
        val replayedSizes = mutableListOf<Pair<String, Int>>()
        var confidentSaved: String? = null

        backend.onLidDetect = { sampleCount, candidates ->
            assertEquals("en-US,ar-EG", candidates)
            """{"speechSamples":$sampleCount,"detected":true,"lang":"ar-EG","p":0.93}"""
        }
        backend.onSessionPush = { lang, pcm ->
            replayedSizes.add(lang to pcm.size)
            if (lang == "ar-EG") {
                """[{"type":"partial","open":[{"text":"ازيك يا باشا"}],"tail":[]}]"""
            } else {
                """[{"type":"partial","open":[{"text":"is eye yak ya basha hello"}],"tail":[]}]"""
            }
        }
        backend.onSessionFinish = { lang ->
            if (lang == "ar-EG") {
                """[{"type":"commit","words":[{"text":"ازيك"},{"text":"يا"},{"text":"باشا"}]}]"""
            } else {
                "[]"
            }
        }

        val controller = TinyAsrStreamController(
            backend = backend,
            languageMode = TinyAsrLanguage.AUTO,
            englishModelHandle = 1L,
            arabicModelHandle = 2L,
            lidHandle = 3L,
            beam = 0,
            lowCpu = false,
            engineName = "TinyASR Local",
            initialAutoLanguage = "en-US",
            onConfidentLanguage = { confidentSaved = it }
        )

        val startEvents = controller.start()
        assertEquals(1, startEvents.size)
        assertTrue((startEvents.first() as TranscriptEvent.Status).message.contains("English"))

        // Push 1.3s of voiced audio in 100ms (1600-sample) chunks; switch fires at 1.2s (12 * 1600)
        val allEvents = mutableListOf<TranscriptEvent>()
        repeat(13) {
            allEvents.addAll(controller.pushChunk(FloatArray(1600) { 0.1f }))
        }
        allEvents.addAll(controller.finish())
        controller.close()

        assertEquals("ar-EG", controller.currentLanguageCode)
        assertEquals("ar-EG", confidentSaved)
        assertTrue(replayedSizes.any { it.first == "ar-EG" && it.second == 12 * 1600 })
        val clearIndex = allEvents.indexOfFirst { it is TranscriptEvent.ClearInterim }
        val arabicPartialIndex = allEvents.indexOfFirst { it is TranscriptEvent.Partial && it.text == "ازيك يا باشا" }
        assertTrue("ClearInterim must be emitted before replayed Arabic partial", clearIndex in 0 until arabicPartialIndex)
        assertTrue(allEvents.any { it is TranscriptEvent.Status && it.message.contains("Egyptian Arabic") })
        assertEquals(
            listOf("ازيك يا باشا"),
            allEvents.filterIsInstance<TranscriptEvent.Final>().map { it.text }
        )
    }

    @Test
    fun autoControllerTrimsLongSilenceToShortPreRollBeforeSpeechOnset() {
        val backend = FakeTinyAsrBackend()
        val lidSampleCounts = mutableListOf<Int>()
        val replayedSizes = mutableListOf<Int>()

        backend.onLidDetect = { sampleCount, _ ->
            lidSampleCounts.add(sampleCount)
            """{"speechSamples":19200,"detected":true,"lang":"ar-EG","p":0.95}"""
        }
        backend.onSessionPush = { lang, pcm ->
            if (lang == "ar-EG") replayedSizes.add(pcm.size)
            "[]"
        }

        val controller = TinyAsrStreamController(
            backend = backend,
            languageMode = TinyAsrLanguage.AUTO,
            englishModelHandle = 1L,
            arabicModelHandle = 2L,
            lidHandle = 3L,
            beam = 0,
            lowCpu = false,
            engineName = "TinyASR Local",
            initialAutoLanguage = "en-US"
        )
        controller.start()

        // 10 seconds of pure silence must NOT trigger LID or bloat replay buffer
        repeat(100) {
            controller.pushChunk(FloatArray(1600) { 0f })
        }
        assertTrue("Silence alone must not run TinyLID", lidSampleCounts.isEmpty())

        // Now speak 1.2s of Arabic: replay must contain ONLY 0.5s pre-roll + 1.2s speech (27,200 samples)
        repeat(12) {
            controller.pushChunk(FloatArray(1600) { 0.12f })
        }
        controller.close()

        assertEquals(listOf(8_000 + 19_200), lidSampleCounts)
        assertEquals(listOf(8_000 + 19_200), replayedSizes)
    }

    @Test
    fun autoControllerRescuesShortUtteranceBeforeWrongLanguageCommit() {
        val backend = FakeTinyAsrBackend()
        backend.onLidDetect = { sampleCount, _ ->
            """{"speechSamples":$sampleCount,"detected":true,"lang":"ar-EG","p":0.89}"""
        }
        backend.onSessionPush = { lang, _ ->
            if (lang == "en-US") {
                """[{"type":"commit","words":[{"text":"the"},{"text":"mum"}]}]"""
            } else {
                """[{"type":"partial","open":[{"text":"تمام"}],"tail":[]}]"""
            }
        }
        backend.onSessionFinish = { lang ->
            if (lang == "ar-EG") {
                """[{"type":"commit","words":[{"text":"تمام"},{"text":"كده"}]}]"""
            } else {
                "[]"
            }
        }

        val controller = TinyAsrStreamController(
            backend = backend,
            languageMode = TinyAsrLanguage.AUTO,
            englishModelHandle = 1L,
            arabicModelHandle = 2L,
            lidHandle = 3L,
            beam = 0,
            lowCpu = false,
            engineName = "TinyASR Local",
            initialAutoLanguage = "en-US"
        )
        controller.start()
        val events = controller.pushChunk(FloatArray(8000) { 0.2f })
        controller.close()

        val finals = events.filterIsInstance<TranscriptEvent.Final>().map { it.text }
        assertEquals(listOf("تمام كده"), finals)
        assertFalse(finals.contains("the mum"))
        assertTrue(events.any { it is TranscriptEvent.ClearInterim })
    }

    @Test
    fun autoControllerHandlesMultiTurnBilingualEnglishArabicEnglishConversation() {
        val backend = FakeTinyAsrBackend()
        var currentTurnLang = "en-US"
        backend.onLidDetect = { sampleCount, _ ->
            """{"speechSamples":$sampleCount,"detected":true,"lang":"$currentTurnLang","p":0.94}"""
        }
        var chunksInCurrentLang = 0
        backend.onSessionPush = { lang, _ ->
            chunksInCurrentLang++
            if (lang == currentTurnLang && chunksInCurrentLang >= 13) {
                chunksInCurrentLang = 0
                val text = if (lang == "en-US") "Ship it." else "يلا بينا."
                """[{"type":"commit","words":[{"text":"$text"}]}]"""
            } else {
                """[{"type":"partial","open":[{"text":"..."}],"tail":[]}]"""
            }
        }

        val controller = TinyAsrStreamController(
            backend = backend,
            languageMode = TinyAsrLanguage.AUTO,
            englishModelHandle = 1L,
            arabicModelHandle = 2L,
            lidHandle = 3L,
            beam = 0,
            lowCpu = false,
            engineName = "TinyASR Local",
            initialAutoLanguage = "en-US"
        )
        controller.start()
        val finals = mutableListOf<String>()

        // Turn 1: English
        currentTurnLang = "en-US"
        repeat(13) {
            finals += controller.pushChunk(FloatArray(1600) { 0.1f })
                .filterIsInstance<TranscriptEvent.Final>().map { it.text }
        }
        // Turn 2: Egyptian Arabic
        currentTurnLang = "ar-EG"
        chunksInCurrentLang = 0
        repeat(24) {
            finals += controller.pushChunk(FloatArray(1600) { 0.1f })
                .filterIsInstance<TranscriptEvent.Final>().map { it.text }
        }
        // Turn 3: Back to English
        currentTurnLang = "en-US"
        chunksInCurrentLang = 0
        repeat(24) {
            finals += controller.pushChunk(FloatArray(1600) { 0.1f })
                .filterIsInstance<TranscriptEvent.Final>().map { it.text }
        }
        controller.close()

        assertEquals(listOf("Ship it.", "يلا بينا.", "Ship it."), finals)
    }

    @Test
    fun emitsClearInterimWhenPartialBecomesEmptyAfterNoiseBlip() {
        val backend = FakeTinyAsrBackend()
        var call = 0
        backend.onSessionPush = { _, _ ->
            call++
            if (call == 1) """[{"type":"partial","open":[{"text":"uh"}],"tail":[]}]"""
            else """[{"type":"partial","open":[],"tail":[]}]"""
        }

        val controller = TinyAsrStreamController(
            backend = backend,
            languageMode = TinyAsrLanguage.ENGLISH,
            englishModelHandle = 1L,
            arabicModelHandle = 0L,
            lidHandle = 0L,
            beam = 0,
            lowCpu = false,
            engineName = "TinyASR Local"
        )
        controller.start()
        val e1 = controller.pushChunk(FloatArray(1600) { 0.05f })
        val e2 = controller.pushChunk(FloatArray(1600) { 0.0f })
        controller.close()

        assertTrue(e1.any { it is TranscriptEvent.Partial && it.text == "uh" })
        assertTrue(e2.any { it is TranscriptEvent.ClearInterim })
    }

    @Test
    fun tinyAsrAdapterSelfHealsCorruptedModelAndFlushesFinalWordsOnCleanEof() = runTest {
        val backend = FakeTinyAsrBackend().apply {
            failLoadCount = 1
            onSessionPush = { _, _ -> """[{"type":"partial","open":[{"text":"testing"}],"tail":[]}]""" }
            onSessionFinish = { _ -> """[{"type":"commit","words":[{"text":"Testing"},{"text":"complete."}]}]""" }
        }
        var reinstallCalls = 0
        val fakeEn = File("en.tzf")
        val fakeVad = File("silero_vad.onnx")

        val adapter = TinyAsrLiveAdapter(
            language = TinyAsrLanguage.ENGLISH,
            hasBackupEngine = false,
            prepareFiles = {
                TinyAsrModelStore.PreparedFiles(
                    englishModel = fakeEn,
                    arabicModel = null,
                    vad = fakeVad,
                    lid = null
                )
            },
            reinstallFile = {
                reinstallCalls++
                if (it == TinyAsrModelStore.ENGLISH_FILE) fakeEn else fakeVad
            },
            backendProvider = { backend }
        )

        val pcmChunk = ByteArray(3200) { idx -> if (idx % 2 == 0) 0 else 16 }
        val events = adapter.stream(flowOf(pcmChunk)).toList()

        assertTrue(reinstallCalls >= 1)
        assertTrue(events.any { it is TranscriptEvent.Partial && it.text == "testing" })
        assertTrue(events.any { it is TranscriptEvent.Final && it.text == "Testing complete." })
        assertEquals(1, backend.freedModels.size)
        assertEquals(1, backend.freedSessions.size)
    }

    @Test
    fun failoverClientPropagatesCleanEofAndFallsBackToTinyAsrLocal() = runTest {
        var sawCleanEofOnBackup = false
        val client = FailoverTranscriptionClient(
            preference = EnginePreference.SONIOX_LIVE,
            geminiApiKey = null,
            deepgramApiKey = null,
            sonioxApiKey = "sk-test",
            adapterFactory = { engine, hasBackup ->
                object : LiveTranscriptionClient {
                    override val engineName: String = engine.label
                    override fun stream(pcm16kMonoChunks: Flow<ByteArray>): Flow<TranscriptEvent> = flow {
                        if (engine == EnginePreference.SONIOX_LIVE) {
                            assertTrue(hasBackup)
                            emit(TranscriptEvent.Error("Soniox rejected key", shouldFailover = true))
                        } else {
                            assertEquals(EnginePreference.TINYASR_LOCAL, engine)
                            pcm16kMonoChunks.collect {
                                emit(TranscriptEvent.Partial("offline partial"))
                            }
                            sawCleanEofOnBackup = true
                            emit(TranscriptEvent.Final("offline final"))
                        }
                    }
                }
            }
        )

        val events = client.stream(flowOf(ByteArray(3200) { 1 })).toList()
        assertTrue(sawCleanEofOnBackup)
        assertTrue(events.any { it is TranscriptEvent.Status && it.state == ConnectionState.RECONNECTING && it.activeEngine == "TinyASR Local" })
        assertTrue(events.any { it is TranscriptEvent.Final && it.text == "offline final" })
    }

    @Test
    fun sonioxConfigOmitsDeprecatedApiKeyAndParsesHttpErrorsAndRegions() {
        val cfg = WsParsers.buildSonioxConfigJson(includeLanguageHints = true)
        assertFalse(cfg.contains("api_key"))
        assertTrue(cfg.contains("\"model\":\"stt-rt-v6\""))
        assertTrue(cfg.contains("\"audio_format\":\"pcm_s16le\""))
        assertTrue(cfg.contains("\"enable_endpoint_detection\":true"))

        assertEquals("sk_abc", WsParsers.normalizeSonioxApiKey("  Bearer sk_abc \n"))
        assertEquals(
            listOf(SonioxRegion.US, SonioxRegion.EU, SonioxRegion.JP, SonioxRegion.IN),
            SonioxRegion.AUTO.orderedEndpoints()
        )
        assertEquals(
            listOf(SonioxRegion.EU, SonioxRegion.US, SonioxRegion.JP, SonioxRegion.IN),
            SonioxRegion.EU.orderedEndpoints()
        )
        assertEquals(
            "Invalid API key (unauthenticated)",
            WsParsers.parseSonioxHttpError("""{"status_code":401,"error_type":"unauthenticated","message":"Invalid API key"}""")
        )

        val acc = SonioxTokenAccumulator()
        val endEvents = acc.onFrame(
            WsParsers.parseSonioxFrame("""{"tokens":[{"text":"hello","is_final":false}],"finished":true}""")!!
        )
        assertEquals(1, endEvents.size)
        assertEquals("hello", (endEvents.single() as TranscriptEvent.Final).text)
    }

    @Test
    fun offlineTinyAsrPreferenceIsReadyWithoutAnyCloudKeys() {
        val cloudOnly = AppPreferences(enginePreference = EnginePreference.SONIOX_LIVE)
        assertFalse(cloudOnly.isReadyToTranscribe)
        assertFalse(cloudOnly.isSelectedEngineConfigured)

        val mismatchedCloud = AppPreferences(
            enginePreference = EnginePreference.SONIOX_LIVE,
            hasGeminiKey = true
        )
        assertTrue(mismatchedCloud.isReadyToTranscribe)
        assertFalse(mismatchedCloud.isSelectedEngineConfigured)

        val offline = AppPreferences(enginePreference = EnginePreference.TINYASR_LOCAL)
        assertTrue(offline.isReadyToTranscribe)
        assertTrue(offline.isSelectedEngineConfigured)
    }

    @Test
    fun tinyAsrAdapterEmitsDistinctUnpackingAndLoadingStatusOnFirstRun() = runTest {
        val backend = FakeTinyAsrBackend()
        val adapter = TinyAsrLiveAdapter(
            language = TinyAsrLanguage.ENGLISH,
            hasBackupEngine = false,
            prepareFiles = {
                TinyAsrModelStore.PreparedFiles(
                    englishModel = File("en.tzf"),
                    arabicModel = null,
                    vad = File("silero_vad.onnx"),
                    lid = null
                )
            },
            isFilesReady = { false },
            backendProvider = { backend }
        )

        val statuses = adapter.stream(flowOf(ByteArray(3200)))
            .toList()
            .filterIsInstance<TranscriptEvent.Status>()
            .map { it.message }

        assertTrue(statuses.any { it.contains("Unpacking", ignoreCase = true) })
        assertTrue(statuses.any { it.contains("Loading TinyASR engine", ignoreCase = true) })
        assertTrue(statuses.any { it.contains("Listening offline", ignoreCase = true) })
    }

    @Test
    fun parsesMalformedTinyAsrAndTinyLidJsonSafelyWithoutCrashing() {
        val emptyAsr = TinyAsrEventsParser.parse("not json {{{")
        assertTrue(emptyAsr.committedLines.isEmpty())
        assertNull(emptyAsr.partialText)
        assertFalse(emptyAsr.endOfTurn)

        assertNull(TinyAsrEventsParser.parseLid("corrupted"))
        assertNull(TinyAsrEventsParser.parseLid(""))

        val clampedLid = TinyAsrEventsParser.parseLid("""{"speechSamples":-5,"detected":true,"lang":"ar-EG","p":1.5}""")
        assertNotNull(clampedLid)
        assertEquals(0L, clampedLid!!.speechSamples)
        assertEquals(1.0f, clampedLid.probability, 0.0001f)
    }

    @Test
    fun tinyAsrEouFollowedByCommitDoesNotDuplicateSentence() {
        val backend = FakeTinyAsrBackend()
        var step = 0
        backend.onSessionPush = { _, _ ->
            step++
            when (step) {
                1 -> """[{"type":"partial","open":[{"text":"Hello everyone"}],"tail":[]}]"""
                // TinyASR v11 emits diagnostic EOU (~0.24s silence) before freezing Commit (~0.48s silence)
                2 -> """[{"type":"eou","at":1.2,"p":0.94}]"""
                else -> """[{"type":"commit","words":[{"text":"Hello"},{"text":"everyone."}]}]"""
            }
        }

        val controller = TinyAsrStreamController(
            backend = backend,
            languageMode = TinyAsrLanguage.ENGLISH,
            englishModelHandle = 1L,
            arabicModelHandle = 0L,
            lidHandle = 0L,
            beam = 0,
            lowCpu = false,
            engineName = "TinyASR Local"
        )
        controller.start()
        val e1 = controller.pushChunk(FloatArray(1600) { 0.1f })
        val e2 = controller.pushChunk(FloatArray(1600) { 0f })
        val e3 = controller.pushChunk(FloatArray(1600) { 0f })
        controller.close()

        assertTrue(e1.any { it is TranscriptEvent.Partial && it.text == "Hello everyone" })
        assertFalse("Diagnostic EOU must not emit FlushInterim", e2.any { it is TranscriptEvent.FlushInterim })
        assertEquals(listOf("Hello everyone."), e3.filterIsInstance<TranscriptEvent.Final>().map { it.text })
    }

    @Test
    fun quietSpeakerBelowRmsThresholdStillTriggersSpeechOnsetAndLidSwitch() {
        val backend = FakeTinyAsrBackend()
        backend.onLidDetect = { sampleCount, _ ->
            """{"speechSamples":$sampleCount,"detected":true,"lang":"ar-EG","p":0.92}"""
        }
        backend.onSessionPush = { lang, _ ->
            if (lang == "en-US") """[{"type":"partial","open":[{"text":"whisper"}],"tail":[]}]"""
            else """[{"type":"partial","open":[{"text":"همس"}],"tail":[]}]"""
        }

        val controller = TinyAsrStreamController(
            backend = backend,
            languageMode = TinyAsrLanguage.AUTO,
            englishModelHandle = 1L,
            arabicModelHandle = 2L,
            lidHandle = 3L,
            beam = 0,
            lowCpu = false,
            engineName = "TinyASR Local",
            initialAutoLanguage = "en-US"
        )
        controller.start()
        // Very quiet speech (0.001f < SPEECH_ONSET_RMS), yet ASR emits a partial -> onset must trigger!
        repeat(13) {
            controller.pushChunk(FloatArray(1600) { 0.001f })
        }
        controller.close()

        assertEquals("ar-EG", controller.currentLanguageCode)
    }

    @Test
    fun explicitTinyAsrLocalPreferenceNeverFailsOverToCloudProviders() {
        val client = FailoverTranscriptionClient(
            preference = EnginePreference.TINYASR_LOCAL,
            geminiApiKey = "AIzaTestKey12345678901234567890",
            deepgramApiKey = "dg_test_key",
            sonioxApiKey = "sx_test_key",
            adapterFactory = { engine, _ ->
                object : LiveTranscriptionClient {
                    override val engineName: String = engine.label
                    override fun stream(pcm16kMonoChunks: Flow<ByteArray>): Flow<TranscriptEvent> = flowOf()
                }
            }
        )
        assertEquals(listOf(EnginePreference.TINYASR_LOCAL), client.configuredEngines())
    }
}
