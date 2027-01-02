package com.livebilingual.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.livebilingual.app.R
import android.animation.ValueAnimator
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.livebilingual.app.core.BidiHelper
import com.livebilingual.app.model.AppPreferences
import com.livebilingual.app.model.AudioSourceMode
import com.livebilingual.app.model.ConnectionState
import com.livebilingual.app.model.EnginePreference
import com.livebilingual.app.model.LiveRuntimeState
import com.livebilingual.app.model.TinyAsrLanguage
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    runtime: LiveRuntimeState,
    prefs: AppPreferences,
    selectedAudioMode: AudioSourceMode,
    snackbarHostState: SnackbarHostState,
    onSelectAudioMode: (AudioSourceMode) -> Unit,
    onSelectEngine: (EnginePreference) -> Unit = {},
    onSelectTinyAsrLanguage: (TinyAsrLanguage) -> Unit = {},
    onToggleFloatingCaptions: () -> Unit,
    onUnlockClickThrough: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onStartListening: () -> Unit,
    onStopListening: () -> Unit,
    onNewSession: () -> Unit,
    onRenameSpeaker: (String, String) -> Unit = { _, _ -> }
) {
    val isActive = runtime.connectionState == ConnectionState.LISTENING ||
        runtime.connectionState == ConnectionState.CONNECTING ||
        runtime.connectionState == ConnectionState.RECONNECTING
    val isFinishing = isActive && runtime.statusMessage.startsWith("Finishing")

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var isNearBottom by remember { mutableStateOf(true) }
    var editingSpeakerId by remember { mutableStateOf<String?>(null) }
    val itemCount = runtime.segments.size + if (runtime.interimText.isNotBlank()) 1 else 0

    LaunchedEffect(itemCount, runtime.interimText.length / 28) {
        if (itemCount > 0) {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val nearBottom = itemCount <= 2 || lastVisible >= (itemCount - 3)
            isNearBottom = nearBottom
            if (nearBottom) {
                listState.scrollToItem(itemCount - 1)
            }
        }
    }
    LaunchedEffect(listState, itemCount) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { lastVisible -> isNearBottom = itemCount <= 2 || lastVisible >= itemCount - 3 }
    }

    var preview by rememberSaveable { mutableStateOf(false) }
    var large by rememberSaveable { mutableStateOf(false) }
    val ready = prefs.isReadyToTranscribe
    val isOfflineEngine = prefs.enginePreference == EnginePreference.TINYASR_LOCAL
    val mode = if (isActive) runtime.audioMode else selectedAudioMode
    val colors = MaterialTheme.colorScheme
    val lime = Color(0xFFC0F881)
    val ink = Color(0xFF152822)
    val shape = RoundedCornerShape(24.dp)
    val caption = MaterialTheme.typography.bodyLarge.copy(
        fontSize = if (large) 26.sp else 19.sp,
        lineHeight = if (large) 38.sp else 29.sp,
        textDirection = TextDirection.Content
    )
    val empty = runtime.segments.isEmpty() && runtime.interimText.isBlank()
    val demo = preview && !isActive && empty
    BackHandler(demo) { preview = false }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_launcher_foreground), null,
                    Modifier.size(44.dp).background(ink, RoundedCornerShape(15.dp)), tint = lime)
                Text("LiveBilingual", Modifier.weight(1f).padding(start = 10.dp),
                    fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = onOpenHistory) { Icon(AppIcons.History, "Session library") }
                IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, "Settings") }
            }
        },
        bottomBar = {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 18.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onToggleFloatingCaptions) {
                        Icon(AppIcons.Captions, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(7.dp))
                        Text(if (prefs.floatingCaptionsEnabled) "Captions on" else "Float captions")
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { large = !large }) { Text(if (large) "Smaller text" else "Larger text") }
                }
                Button(onClick = {
                    preview = false
                    when {
                        isActive -> onStopListening()
                        !empty -> onNewSession()
                        else -> onStartListening()
                    }
                }, enabled = !isFinishing, modifier = Modifier.fillMaxWidth().heightIn(min = 62.dp), shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isActive) colors.error else lime,
                        contentColor = if (isActive) colors.onError else ink
                    )) {
                    Box(Modifier.size(15.dp).background(LocalContentColor.current,
                        RoundedCornerShape(if (isActive) 3.dp else 10.dp)))
                    Spacer(Modifier.width(12.dp))
                    Text(when {
                        isFinishing -> "Finishing…"
                        isActive -> "Stop transcription"
                        !empty -> "New session"
                        !ready -> "Set up transcription"
                        else -> "Start transcription"
                    }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (prefs.clickThroughLocked && prefs.floatingCaptionsEnabled) {
                TextButton(onClick = onUnlockClickThrough) { Text("Unlock floating captions") }
            }
            runtime.warningBanner?.let { Text(it, Modifier.padding(horizontal = 20.dp), color = colors.error) }
            if (isActive || !empty) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).background(ink, shape).padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AudioLevelBars(runtime.audioLevel, isActive)
                    Column(Modifier.weight(1f)) {
                        Text(if (runtime.connectionState == ConnectionState.IDLE) "Session complete" else runtime.statusMessage,
                            color = lime, style = MaterialTheme.typography.labelLarge)
                        Text(runtime.activeEngineLabel, color = Color.White, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(BidiHelper.formatDurationClock(runtime.elapsedMs), color = Color.White, fontFamily = FontFamily.Monospace)
                }
            }
            if (empty) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (!isActive) {
                        Column(Modifier.fillMaxWidth().background(ink, shape).padding(22.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("STUDIO", color = lime, letterSpacing = 2.sp, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.weight(1f))
                                Text(
                                    when {
                                        isOfflineEngine -> "TinyASR · Offline"
                                        ready -> prefs.enginePreference.label
                                        else -> "Setup needed"
                                    },
                                    color = if (isOfflineEngine) lime else Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = if (isOfflineEngine) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                            Text("Live transcript", fontSize = 32.sp, letterSpacing = (-1).sp,
                                fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(
                                if (isOfflineEngine) "Offline  ·  ${prefs.tinyAsrLanguage.label}"
                                else "English   /   عربي مصري",
                                color = Color(0xFFD6E9DE),
                                fontSize = 17.sp
                            )
                            Waveform(lime, mode)
                        }
                        Text("Audio source", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                        Row(Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(18.dp)).padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            AudioSourceMode.entries.forEach { source ->
                                val selected = source == mode
                                Box(Modifier.weight(1f).clip(RoundedCornerShape(15.dp))
                                    .background(if (selected) colors.onBackground else Color.Transparent)
                                    .selectable(selected, role = Role.RadioButton) { onSelectAudioMode(source) }
                                    .heightIn(min = 50.dp), contentAlignment = Alignment.Center) {
                                    Text(if (source == AudioSourceMode.MIC) "Microphone" else "Device audio",
                                        color = if (selected) colors.background else colors.onSurfaceVariant,
                                        fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(18.dp)).padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            val quickEngines = listOf(
                                EnginePreference.TINYASR_LOCAL to "TinyASR Offline",
                                EnginePreference.SONIOX_LIVE to "Soniox",
                                EnginePreference.GEMINI_PRIMARY to "Gemini",
                                EnginePreference.DEEPGRAM_NOVA3 to "Deepgram"
                            )
                            quickEngines.forEach { (eng, title) ->
                                val selected = prefs.enginePreference == eng
                                Box(
                                    Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                                        .background(if (selected) colors.onBackground else Color.Transparent)
                                        .selectable(selected, role = Role.RadioButton) { onSelectEngine(eng) }
                                        .heightIn(min = 42.dp)
                                        .padding(horizontal = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (eng == EnginePreference.TINYASR_LOCAL) "TinyASR" else title,
                                        color = if (selected) colors.background else colors.onSurfaceVariant,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        if (isOfflineEngine) {
                            Row(
                                Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(16.dp)).padding(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                TinyAsrLanguage.entries.forEach { lang ->
                                    val selected = prefs.tinyAsrLanguage == lang
                                    Box(
                                        Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                                            .background(if (selected) colors.primary else Color.Transparent)
                                            .selectable(selected, role = Role.RadioButton) { onSelectTinyAsrLanguage(lang) }
                                            .heightIn(min = 38.dp)
                                            .padding(horizontal = 4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = lang.shortLabel,
                                            color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        } else if (!prefs.isSelectedEngineConfigured && ready) {
                            Text(
                                "${prefs.enginePreference.label} key is not saved yet — backup engine will be used, or add its key in Settings.",
                                color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Text(
                            when {
                                isOfflineEngine && mode == AudioSourceMode.MIC ->
                                    "Pick up voices around you. Runs 100% on-device with TinyASR — no audio leaves your phone."
                                isOfflineEngine ->
                                    "Capture sound from apps that allow sharing. Runs 100% on-device with TinyASR — no audio leaves your phone."
                                mode == AudioSourceMode.MIC ->
                                    "Pick up voices around you. Audio streams to your configured providers."
                                else ->
                                    "Capture sound from apps that allow sharing. Audio streams to your configured providers."
                            },
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium
                        )
                        if (runtime.connectionState == ConnectionState.ERROR) Text(runtime.statusMessage, color = colors.error)
                        if (!ready) Text("Connect a provider key, or switch to TinyASR above for offline captions.", fontWeight = FontWeight.Medium)
                        TextButton(onClick = { preview = !preview }) { Text(if (demo) "Close preview" else "Preview bilingual captions") }
                    } else {
                        Text("Listening for speech…", style = caption)
                    }
                    if (demo) {
                        Column(Modifier.fillMaxWidth().background(colors.surfaceVariant, shape).padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Sample  ·  No audio captured", color = colors.primary, fontWeight = FontWeight.Bold)
                            Text("هنراجع الـ design بكرة؟", Modifier.fillMaxWidth(), style = caption)
                            Text("Yes, at ten. تمام كده؟", Modifier.fillMaxWidth(), style = caption)
                        }
                    }
                }
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(runtime.segments, key = { it.id }) { seg ->
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = BidiHelper.formatOffsetBadge(seg.offsetMs),
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    seg.speakerId?.let { speakerId ->
                                        SpeakerBadgeChip(
                                            speakerId = speakerId,
                                            label = runtime.resolveSpeakerLabel(speakerId) ?: "Speaker $speakerId",
                                            onClick = { editingSpeakerId = speakerId }
                                        )
                                    }
                                }
                                Text(
                                    text = seg.text,
                                    style = caption,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        if (runtime.interimText.isNotBlank()) {
                            item(key = "live_interim") {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Live",
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        runtime.interimSpeakerId?.let { speakerId ->
                                            SpeakerBadgeChip(
                                                speakerId = speakerId,
                                                label = runtime.resolveSpeakerLabel(speakerId) ?: "Speaker $speakerId",
                                                onClick = { editingSpeakerId = speakerId }
                                            )
                                        }
                                    }
                                    Text(
                                        text = runtime.interimText,
                                        style = caption,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                    if (isActive && !isNearBottom) {
                        TextButton(
                            onClick = {
                                if (itemCount > 0) {
                                    scope.launch { listState.animateScrollToItem(itemCount - 1) }
                                }
                            },
                            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
                        ) {
                            Text("Jump to live")
                        }
                    }
                }
            }
        }
    }
    editingSpeakerId?.let { id ->
        RenameSpeakerDialog(
            speakerId = id,
            currentName = runtime.speakerNames[id] ?: "Speaker $id",
            onSave = { name ->
                onRenameSpeaker(id, name)
                editingSpeakerId = null
            },
            onDismiss = { editingSpeakerId = null }
        )
    }
}

@Composable
private fun AudioLevelBars(level: Float, active: Boolean) {
    val animatorsEnabled = ValueAnimator.areAnimatorsEnabled()
    val weights = listOf(0.45f, 0.8f, 1.0f, 0.72f, 0.5f)
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier.height(24.dp)
    ) {
        weights.forEach { w ->
            val targetDp = if (active) {
                (4f + (level * w * 24f)).coerceIn(4f, 24f).dp
            } else {
                4.dp
            }
            val heightDp by animateDpAsState(
                targetValue = targetDp,
                label = "audioLevelBar"
            )
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(if (animatorsEnabled) heightDp else targetDp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(
                        if (active) Color(0xFFC0F881)
                        else MaterialTheme.colorScheme.outline
                    )
            )
        }
    }
}

@Composable
private fun Waveform(color: Color, mode: AudioSourceMode) {
    Canvas(Modifier.fillMaxWidth().height(72.dp)) {
        val step = size.width / 54
        repeat(54) { i ->
            val x = (i + .5f) * step
            val phase = if (mode == AudioSourceMode.MIC) i else 53 - i
            val envelope = kotlin.math.sin(phase * .19).toFloat()
            val h = size.height * (.035f + envelope * envelope * (.13f + (phase * 17 % 13) / 41f))
            drawLine(color.copy(alpha = .44f + h / size.height),
                Offset(x, center.y - h), Offset(x, center.y + h), step * .60f, StrokeCap.Round)
        }
    }
}
