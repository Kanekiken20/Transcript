package com.livebilingual.app.ui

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
import androidx.compose.foundation.layout.align
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import com.livebilingual.app.model.LiveRuntimeState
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
    onToggleFloatingCaptions: () -> Unit,
    onUnlockClickThrough: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onStartListening: () -> Unit,
    onStopListening: () -> Unit,
    onRenameSpeaker: (String, String) -> Unit = { _, _ -> }
) {
    val isActive = runtime.connectionState == ConnectionState.LISTENING ||
        runtime.connectionState == ConnectionState.CONNECTING ||
        runtime.connectionState == ConnectionState.RECONNECTING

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

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "LiveBilingual",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (isActive) runtime.activeEngineLabel else prefs.enginePreference.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = onToggleFloatingCaptions,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            AppIcons.Captions,
                            contentDescription = "Toggle Floating Captions",
                            tint = if (prefs.floatingCaptionsEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    IconButton(onClick = onOpenHistory, modifier = Modifier.size(48.dp)) {
                        Icon(AppIcons.History, contentDescription = "Session History")
                    }
                    IconButton(onClick = onOpenSettings, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 2.dp,
                shadowElevation = 4.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        AudioLevelBars(
                            level = if (isActive) runtime.audioLevel else 0f,
                            active = isActive
                        )
                        Column {
                            Text(
                                text = BidiHelper.formatDurationClock(runtime.elapsedMs),
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = FontFamily.Monospace
                                )
                            )
                            Text(
                                text = runtime.statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (runtime.connectionState == ConnectionState.ERROR) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    ExtendedFloatingActionButton(
                        onClick = { if (isActive) onStopListening() else onStartListening() },
                        containerColor = if (isActive) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        contentColor = if (isActive) {
                            MaterialTheme.colorScheme.onError
                        } else {
                            MaterialTheme.colorScheme.onPrimary
                        },
                        modifier = Modifier.heightIn(min = 52.dp)
                    ) {
                        Icon(
                            imageVector = if (isActive) {
                                AppIcons.Stop
                            } else if (selectedAudioMode == AudioSourceMode.DEVICE_AUDIO) {
                                AppIcons.Speaker
                            } else {
                                AppIcons.Mic
                            },
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (isActive) "Stop Listening" else "Start Listening")
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                SegmentedButton(
                    selected = selectedAudioMode == AudioSourceMode.MIC,
                    onClick = { onSelectAudioMode(AudioSourceMode.MIC) },
                    enabled = !isActive,
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) {
                    Text("Mic Mode")
                }
                SegmentedButton(
                    selected = selectedAudioMode == AudioSourceMode.DEVICE_AUDIO,
                    onClick = { onSelectAudioMode(AudioSourceMode.DEVICE_AUDIO) },
                    enabled = !isActive,
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) {
                    Text("Device Audio")
                }
            }

            if (prefs.clickThroughLocked && prefs.floatingCaptionsEnabled) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Floating captions click-through locked",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onUnlockClickThrough,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(AppIcons.Unlock, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Unlock Captions")
                    }
                }
            }

            runtime.warningBanner?.let { warning ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.14f))
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = warning,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))

            if (runtime.segments.isEmpty() && runtime.interimText.isBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (isActive) "Listening for speech…" else "Ready to transcribe",
                            style = MaterialTheme.typography.headlineSmall
                        )
                        Text(
                            text = "Real-time English & Egyptian Arabic (ar-EG) verbatim captions. Mixed sentences keep their original script and reading order.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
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
                                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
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
                                        style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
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
                        if (active) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outline
                    )
            )
        }
    }
}
