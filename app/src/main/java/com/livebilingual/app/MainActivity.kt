package com.livebilingual.app

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.livebilingual.app.audio.TranscriptionForegroundService
import com.livebilingual.app.audio.TranscriptionRuntime
import com.livebilingual.app.core.BidiHelper
import com.livebilingual.app.core.PreferencesStore
import com.livebilingual.app.model.AppPreferences
import com.livebilingual.app.model.AudioSourceMode
import com.livebilingual.app.model.EnginePreference
import com.livebilingual.app.model.SessionMeta
import com.livebilingual.app.model.SessionRecord
import com.livebilingual.app.storage.SessionStorage
import com.livebilingual.app.transcription.ApiService
import com.livebilingual.app.ui.ApiKeySetupSheet
import com.livebilingual.app.ui.HistoryListScreen
import com.livebilingual.app.ui.LiveBilingualTheme
import com.livebilingual.app.ui.MainScreen
import com.livebilingual.app.ui.SessionDetailScreen
import com.livebilingual.app.ui.SettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface ScreenRoute {
    data object Main : ScreenRoute
    data object History : ScreenRoute
    data class SessionDetail(val sessionId: String) : ScreenRoute
    data object Settings : ScreenRoute
}

class MainActivity : ComponentActivity() {

    private lateinit var prefsStore: PreferencesStore
    private lateinit var sessionStorage: SessionStorage
    private val apiService = ApiService()

    private var pendingStartMode: AudioSourceMode? = null
    private var pendingExportRecord: SessionRecord? = null

    private val requestMicPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true || hasRecordAudioPermission()
        if (!micGranted) {
            TranscriptionRuntime.postMessage("Microphone permission is required for live transcription.")
            pendingStartMode = null
            return@registerForActivityResult
        }
        val mode = pendingStartMode ?: return@registerForActivityResult
        pendingStartMode = null
        launchCaptureAfterPermissions(mode)
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ContextCompat.startForegroundService(
                this,
                TranscriptionForegroundService.startDeviceAudioIntent(this, result.resultCode, data)
            )
        } else {
            TranscriptionRuntime.postMessage("Device audio capture permission was denied.")
        }
    }

    private val exportMarkdownLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri: Uri? ->
        val record = pendingExportRecord
        pendingExportRecord = null
        if (uri != null && record != null) {
            runCatching {
                checkNotNull(contentResolver.openOutputStream(uri)).use { out ->
                    out.write(SessionStorage.formatMarkdown(record).toByteArray(Charsets.UTF_8))
                }
                TranscriptionRuntime.postMessage("Exported ${record.meta.label}.md")
            }.onFailure {
                TranscriptionRuntime.postMessage("Could not write Markdown file.")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val studio = application as StudioApplication
        prefsStore = studio.preferences
        sessionStorage = studio.sessions

        setContent {
            val prefs by prefsStore.preferencesFlow.collectAsState(initial = AppPreferences())
            val runtime by TranscriptionRuntime.state.collectAsState()
            val scope = rememberCoroutineScope()
            val snackbarHostState = remember { SnackbarHostState() }

            var route by remember { mutableStateOf<ScreenRoute>(ScreenRoute.Main) }
            var selectedAudioMode by rememberSaveable { mutableStateOf(AudioSourceMode.MIC) }
            var showApiKeySheet by remember { mutableStateOf(false) }
            var sessions by remember { mutableStateOf<List<SessionMeta>>(emptyList()) }

            LaunchedEffect(Unit) {
                TranscriptionRuntime.snackbarMessages.collect { msg ->
                    snackbarHostState.showSnackbar(msg)
                }
            }

            var deletion by remember { mutableStateOf<SessionMeta?>(null) }
            LaunchedEffect(route) {
                if (route == ScreenRoute.History) {
                    sessions = withContext(Dispatchers.IO) { sessionStorage.listSessions() }
                }
            }

            BackHandler(enabled = route != ScreenRoute.Main) {
                route = when (route) {
                    is ScreenRoute.SessionDetail -> ScreenRoute.History
                    else -> ScreenRoute.Main
                }
            }

            LiveBilingualTheme(themeMode = prefs.themeMode) {
                deletion?.let { target ->
                    val current = target.label == runtime.activeSessionLabel
                    val inUse = current && runtime.connectionState != com.livebilingual.app.model.ConnectionState.IDLE
                    AlertDialog(
                        onDismissRequest = { deletion = null },
                        title = { Text(if (inUse) "Session in progress" else "Delete " + target.label + "?") },
                        text = {
                            Text(
                                if (inUse) "Stop transcription before deleting this session."
                                else "This removes the transcript and its summary from this phone."
                            )
                        },
                        confirmButton = {
                            if (!inUse) TextButton(onClick = {
                                deletion = null
                                scope.launch {
                                    sessions = withContext(Dispatchers.IO) {
                                        sessionStorage.deleteSession(target.id)
                                        sessionStorage.listSessions()
                                    }
                                    if (current) TranscriptionRuntime.update { com.livebilingual.app.model.LiveRuntimeState() }
                                    route = ScreenRoute.History
                                }
                            }) { Text("Delete") }
                        },
                        dismissButton = { TextButton(onClick = { deletion = null }) { Text("Cancel") } }
                    )
                }
                when (val currentRoute = route) {
                    ScreenRoute.Main -> {
                        MainScreen(
                            runtime = runtime,
                            prefs = prefs,
                            selectedAudioMode = selectedAudioMode,
                            snackbarHostState = snackbarHostState,
                            onSelectAudioMode = { selectedAudioMode = it },
                            onSelectEngine = { engine ->
                                scope.launch { prefsStore.setEnginePreference(engine) }
                            },
                            onSelectTinyAsrLanguage = { lang ->
                                scope.launch { prefsStore.setTinyAsrLanguage(lang) }
                            },
                            onToggleFloatingCaptions = {
                                if (!prefs.floatingCaptionsEnabled && !Settings.canDrawOverlays(this)) {
                                    TranscriptionRuntime.postMessage("Grant 'Display over other apps' permission for Floating Captions.")
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:$packageName")
                                    )
                                    startActivity(intent)
                                } else {
                                    val next = !prefs.floatingCaptionsEnabled
                                    scope.launch { prefsStore.setFloatingCaptionsEnabled(next) }
                                    startService(TranscriptionForegroundService.toggleOverlayIntent(this, next))
                                }
                            },
                            onUnlockClickThrough = {
                                scope.launch { prefsStore.setClickThroughLocked(false) }
                                if (runtime.floatingOverlayActive) {
                                    startService(TranscriptionForegroundService.toggleLockIntent(this))
                                }
                            },
                            onOpenHistory = {
                                route = ScreenRoute.History
                            },
                            onOpenSettings = { route = ScreenRoute.Settings },
                            onStartListening = {
                                if (!prefs.isReadyToTranscribe) {
                                    showApiKeySheet = true
                                } else {
                                    beginCaptureFlow(selectedAudioMode)
                                }
                            },
                            onStopListening = {
                                startService(TranscriptionForegroundService.stopIntent(this))
                            },
                            onNewSession = {
                                TranscriptionRuntime.update { com.livebilingual.app.model.LiveRuntimeState() }
                            },
                            onRenameSpeaker = { id, name ->
                                startService(TranscriptionForegroundService.renameSpeakerIntent(this, id, name))
                            }
                        )
                    }

                    ScreenRoute.History -> {
                        HistoryListScreen(
                            sessions = sessions,
                            onSelectSession = { id -> route = ScreenRoute.SessionDetail(id) },
                            onDeleteSession = { id ->
                                deletion = sessions.find { it.id == id }
                            },
                            onBack = { route = ScreenRoute.Main }
                        )
                    }

                    is ScreenRoute.SessionDetail -> {
                        var loaded by remember(currentRoute.sessionId) { mutableStateOf<SessionRecord?>(null) }
                        LaunchedEffect(currentRoute.sessionId, sessions) {
                            loaded = withContext(Dispatchers.IO) { sessionStorage.loadSession(currentRoute.sessionId) }
                            if (loaded == null) route = ScreenRoute.History
                        }
                        val record = loaded
                        if (record == null) {
                            androidx.compose.material3.CircularProgressIndicator()
                        } else {
                            SessionDetailScreen(
                                record = record,
                                hasGeminiKey = prefs.hasGeminiKey,
                                onCopyTranscript = { rec ->
                                    val plain = rec.segments.joinToString("\n") { seg ->
                                        val speaker = rec.meta.resolveSpeakerLabel(seg.speakerId)
                                        "[${BidiHelper.formatOffsetBadge(seg.offsetMs)}] " +
                                            (speaker?.let { "$it: " } ?: "") + seg.text
                                    }
                                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText(rec.meta.label, plain))
                                    TranscriptionRuntime.postMessage("Copied ${rec.meta.label} to clipboard.")
                                },
                                onExportMarkdown = { rec ->
                                    pendingExportRecord = rec
                                    val fileName = "${rec.meta.label.lowercase().replace(" ", "_")}.md"
                                    exportMarkdownLauncher.launch(fileName)
                                },
                                onSummarize = { rec ->
                                    val key = prefsStore.getGeminiApiKey().orEmpty()
                                    val transcript = rec.segments.joinToString("\n") { seg ->
                                        val speaker = rec.meta.resolveSpeakerLabel(seg.speakerId)
                                        "[${BidiHelper.formatOffsetBadge(seg.offsetMs)}] " +
                                            (speaker?.let { "$it: " } ?: "") + seg.text
                                    }
                                    val res = apiService.summarizeTranscript(key, rec.meta.label, transcript)
                                    res.onSuccess { summary ->
                                        withContext(Dispatchers.IO) {
                                            sessionStorage.saveSummary(rec.meta.id, summary)
                                            sessionStorage.listSessions()
                                        }.also { sessions = it }
                                    }
                                    res
                                },
                                onIdentifySpeakers = { rec ->
                                    val key = prefsStore.getGeminiApiKey().orEmpty()
                                    apiService.identifySpeakersInTranscript(key, rec.segments).fold(
                                        onSuccess = { identified ->
                                            val savedSegments = withContext(Dispatchers.IO) {
                                                sessionStorage.updateSegmentSpeakers(rec.meta.id, identified.assignments)
                                            }
                                            if (!savedSegments) {
                                                Result.failure(IllegalStateException("Could not save speaker assignments."))
                                            } else {
                                                withContext(Dispatchers.IO) {
                                                    sessionStorage.updateSpeakerNames(rec.meta.id, identified.speakerNames)
                                                    sessionStorage.listSessions()
                                                }.also { sessions = it }
                                                Result.success(Unit)
                                            }
                                        },
                                        onFailure = { Result.failure(it) }
                                    )
                                },
                                onRenameSpeaker = { id, name ->
                                    scope.launch(Dispatchers.IO) {
                                        val names = record.meta.speakerNames.toMutableMap()
                                        if (name.isBlank()) names.remove(id) else names[id] = name.trim()
                                        sessionStorage.updateSpeakerNames(record.meta.id, names)
                                        val latestSessions = sessionStorage.listSessions()
                                        withContext(Dispatchers.Main) {
                                            sessions = latestSessions
                                            if (TranscriptionRuntime.state.value.activeSessionLabel == record.meta.label) {
                                                TranscriptionRuntime.renameSpeaker(id, name)
                                            }
                                        }
                                    }
                                },
                                onDelete = {
                                    deletion = record.meta
                                },
                                onBack = { route = ScreenRoute.History }
                            )
                        }
                    }

                    ScreenRoute.Settings -> {
                        SettingsScreen(
                            prefs = prefs,
                            apiService = apiService,
                            notificationsGranted = hasNotificationsPermission(),
                            onSetTheme = { mode -> scope.launch { prefsStore.setThemeMode(mode) } },
                            onSetPreferBuiltInMic = { prefer ->
                                scope.launch { prefsStore.setPreferBuiltInMic(prefer) }
                            },
                            onSetEngine = { eng ->
                                scope.launch { prefsStore.setEnginePreference(eng) }
                            },
                            onSetTinyAsrLanguage = { lang ->
                                scope.launch { prefsStore.setTinyAsrLanguage(lang) }
                            },
                            onSetSonioxRegion = { region ->
                                scope.launch { prefsStore.setSonioxRegion(region) }
                            },
                            onSetRawVerbatimMode = { enabled ->
                                scope.launch { prefsStore.setRawVerbatimMode(enabled) }
                            },
                            onSetGeminiBilingualLock = { enabled ->
                                scope.launch { prefsStore.setGeminiBilingualLock(enabled) }
                            },
                            onSetCaptionBgAlpha = { alpha ->
                                scope.launch { prefsStore.setCaptionBgAlpha(alpha) }
                            },
                            onSetClickThroughLocked = { locked ->
                                scope.launch { prefsStore.setClickThroughLocked(locked) }
                                if (locked && !hasNotificationsPermission()) {
                                    TranscriptionRuntime.postMessage(
                                        "Notifications are disabled — unlock Click-Through Lock from the Main Screen."
                                    )
                                }
                            },
                            onSaveGeminiKey = { key ->
                                scope.launch {
                                    prefsStore.saveGeminiApiKey(key)
                                    TranscriptionRuntime.postMessage("Gemini API key saved securely.")
                                }
                            },
                            onSaveDeepgramKey = { key ->
                                scope.launch {
                                    prefsStore.saveDeepgramApiKey(key)
                                    TranscriptionRuntime.postMessage("Deepgram API key saved securely.")
                                }
                            },
                            onSaveSonioxKey = { key ->
                                scope.launch {
                                    prefsStore.saveSonioxApiKey(key)
                                    TranscriptionRuntime.postMessage("Soniox API key saved securely.")
                                }
                            },
                            onRequestIgnoreBatteryOptimizations = {
                                requestIgnoreBatteryOptimizations()
                            },
                            onBack = { route = ScreenRoute.Main }
                        )
                    }
                }

                if (showApiKeySheet) {
                    ApiKeySetupSheet(
                        apiService = apiService,
                        keystoreInvalidated = prefs.keystoreInvalidated,
                        sonioxRegion = prefs.sonioxRegion,
                        onUseOfflineTinyAsr = {
                            lifecycleScope.launch {
                                prefsStore.setEnginePreference(EnginePreference.TINYASR_LOCAL)
                                showApiKeySheet = false
                                TranscriptionRuntime.postMessage("TinyASR Local selected — ready to transcribe offline.")
                            }
                        },
                        onSaveKeys = { geminiKey, sonioxKey, deepgramKey, detectedSonioxRegion ->
                            lifecycleScope.launch {
                                if (geminiKey.isNotBlank()) prefsStore.saveGeminiApiKey(geminiKey)
                                if (sonioxKey.isNotBlank()) prefsStore.saveSonioxApiKey(sonioxKey)
                                if (deepgramKey.isNotBlank()) prefsStore.saveDeepgramApiKey(deepgramKey)
                                if (detectedSonioxRegion != null) prefsStore.setSonioxRegion(detectedSonioxRegion)
                                prefsStore.setEnginePreference(
                                    when {
                                        geminiKey.isNotBlank() -> EnginePreference.GEMINI_PRIMARY
                                        sonioxKey.isNotBlank() -> EnginePreference.SONIOX_LIVE
                                        else -> EnginePreference.DEEPGRAM_NOVA3
                                    }
                                )
                                showApiKeySheet = false
                            }
                        },
                        onDismiss = { showApiKeySheet = false }
                    )
                }
            }
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasNotificationsPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun beginCaptureFlow(mode: AudioSourceMode) {
        val needed = ArrayList<String>()
        if (!hasRecordAudioPermission()) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationsPermission()) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isNotEmpty()) {
            pendingStartMode = mode
            requestMicPermissionLauncher.launch(needed.toTypedArray())
        } else {
            launchCaptureAfterPermissions(mode)
        }
    }

    private fun launchCaptureAfterPermissions(mode: AudioSourceMode) {
        if (mode == AudioSourceMode.DEVICE_AUDIO) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
        } else {
            ContextCompat.startForegroundService(
                this,
                TranscriptionForegroundService.startMicIntent(this)
            )
        }
    }

    private fun requestIgnoreBatteryOptimizations() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }.onFailure {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }
}
