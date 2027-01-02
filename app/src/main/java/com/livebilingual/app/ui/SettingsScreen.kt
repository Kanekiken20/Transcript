package com.livebilingual.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.livebilingual.app.model.AppPreferences
import com.livebilingual.app.model.EnginePreference
import com.livebilingual.app.model.SonioxRegion
import com.livebilingual.app.model.ThemeMode
import com.livebilingual.app.model.TinyAsrLanguage
import com.livebilingual.app.transcription.ApiService
import com.livebilingual.app.transcription.KeyTestResult
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    prefs: AppPreferences,
    apiService: ApiService,
    notificationsGranted: Boolean,
    onSetTheme: (ThemeMode) -> Unit,
    onSetPreferBuiltInMic: (Boolean) -> Unit,
    onSetEngine: (EnginePreference) -> Unit,
    onSetTinyAsrLanguage: (TinyAsrLanguage) -> Unit,
    onSetSonioxRegion: (SonioxRegion) -> Unit,
    onSetRawVerbatimMode: (Boolean) -> Unit,
    onSetGeminiBilingualLock: (Boolean) -> Unit,
    onSetCaptionBgAlpha: (Int) -> Unit,
    onSetClickThroughLocked: (Boolean) -> Unit,
    onSaveGeminiKey: (String) -> Unit,
    onSaveDeepgramKey: (String) -> Unit,
    onSaveSonioxKey: (String) -> Unit,
    onRequestIgnoreBatteryOptimizations: () -> Unit,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var geminiInput by remember { mutableStateOf("") }
    var deepgramInput by remember { mutableStateOf("") }
    var sonioxInput by remember { mutableStateOf("") }
    var testingGemini by remember { mutableStateOf(false) }
    var testingDeepgram by remember { mutableStateOf(false) }
    var testingSoniox by remember { mutableStateOf(false) }
    var geminiResult by remember { mutableStateOf<KeyTestResult?>(null) }
    var deepgramResult by remember { mutableStateOf<KeyTestResult?>(null) }
    var sonioxResult by remember { mutableStateOf<KeyTestResult?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Appearance", style = MaterialTheme.typography.titleSmall)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { idx, mode ->
                        SegmentedButton(
                            selected = prefs.themeMode == mode,
                            onClick = { onSetTheme(mode) },
                            shape = SegmentedButtonDefaults.itemShape(idx, ThemeMode.entries.size)
                        ) {
                            Text(mode.label)
                        }
                    }
                }
            }

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Live Transcription Engine", style = MaterialTheme.typography.titleSmall)
                val engineRows = listOf(
                    listOf(EnginePreference.TINYASR_LOCAL, EnginePreference.SONIOX_LIVE),
                    listOf(EnginePreference.GEMINI_PRIMARY, EnginePreference.DEEPGRAM_NOVA3)
                )
                engineRows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        row.forEach { engine ->
                            val selected = prefs.enginePreference == engine
                            val badge = when (engine) {
                                EnginePreference.TINYASR_LOCAL -> "Offline · No key"
                                EnginePreference.SONIOX_LIVE -> if (prefs.hasSonioxKey) "Key saved · ${prefs.sonioxRegion.label}" else "Needs API key"
                                EnginePreference.GEMINI_PRIMARY -> if (prefs.hasGeminiKey) "Key saved" else "Needs API key"
                                EnginePreference.DEEPGRAM_NOVA3 -> if (prefs.hasDeepgramKey) "Key saved" else "Needs API key"
                            }
                            SelectableOptionCard(
                                title = engine.label,
                                subtitle = badge,
                                selected = selected,
                                onClick = { onSetEngine(engine) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                Text(
                    text = when (prefs.enginePreference) {
                        EnginePreference.TINYASR_LOCAL -> "TinyASR v11 + TinyLID · 100% on-device real-time English & Egyptian Arabic"
                        EnginePreference.GEMINI_PRIMARY -> "Gemini Live · Raw Verbatim cloud streaming"
                        EnginePreference.SONIOX_LIVE -> "Soniox stt-rt-v6 · Pure ASR + Live Diarization (${prefs.sonioxRegion.label})"
                        EnginePreference.DEEPGRAM_NOVA3 -> "Deepgram Nova-3 · Multilingual streaming + Diarization"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("TinyASR On-Device Language", style = MaterialTheme.typography.titleSmall)
                val langRows = listOf(
                    listOf(TinyAsrLanguage.AUTO, TinyAsrLanguage.ENGLISH),
                    listOf(TinyAsrLanguage.ARABIC_EGYPTIAN, TinyAsrLanguage.ARABIC)
                )
                langRows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        row.forEach { lang ->
                            SelectableOptionCard(
                                title = lang.shortLabel,
                                subtitle = when (lang) {
                                    TinyAsrLanguage.AUTO -> "TinyLID auto-switch"
                                    TinyAsrLanguage.ENGLISH -> "en-US (v11)"
                                    TinyAsrLanguage.ARABIC_EGYPTIAN -> "ar-EG dialect"
                                    TinyAsrLanguage.ARABIC -> "MSA / General"
                                },
                                selected = prefs.tinyAsrLanguage == lang,
                                onClick = { onSetTinyAsrLanguage(lang) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                Text(
                    text = "Auto uses TinyLID to switch between English and Egyptian Arabic per utterance while running only one active session at a time. Single-language mode uses half the memory.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Audio & Multi-Hour Stability", style = MaterialTheme.typography.titleSmall)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Raw Verbatim Mode", style = MaterialTheme.typography.bodyLarge)
                        Text("Preserve fillers, slang, and original wording; disables Deepgram smart formatting.", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = prefs.rawVerbatimMode, onCheckedChange = onSetRawVerbatimMode)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Gemini Bilingual Lock", style = MaterialTheme.typography.bodyLarge)
                        Text("Anchor transcription to English and Egyptian Arabic.", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = prefs.geminiBilingualLock, onCheckedChange = onSetGeminiBilingualLock)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Prefer Built-in Microphone", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = "Keeps Bluetooth earbuds in high-quality media mode instead of switching to SCO.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = prefs.preferBuiltInMic,
                        onCheckedChange = onSetPreferBuiltInMic
                    )
                }

                OutlinedButton(
                    onClick = onRequestIgnoreBatteryOptimizations,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text("Allow Unrestricted Battery Usage (1–5 hr Sessions)")
                }
            }

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Floating Captions Background", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "${prefs.captionBgAlphaPercent}%",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                }

                Slider(
                    value = prefs.captionBgAlphaPercent.toFloat(),
                    onValueChange = { onSetCaptionBgAlpha(it.roundToInt().coerceIn(55, 100)) },
                    valueRange = 55f..100f
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF0F172A).copy(alpha = prefs.captionBgAlphaPercent / 100f))
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = "عملت deploy للـ APK والترجمة شغالة تمام.",
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            textDirection = TextDirection.Content,
                            shadow = Shadow(
                                color = Color.Black,
                                offset = Offset(0f, 2f),
                                blurRadius = 4f
                            )
                        )
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Click-Through Lock", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = if (notificationsGranted) {
                                "Taps pass through the floating box. Unlock anytime via the notification or Main Screen."
                            } else {
                                "Notifications are off — you must unlock Click-Through Lock from the Main Screen."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (notificationsGranted) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                    }
                    Switch(
                        checked = prefs.clickThroughLocked,
                        onCheckedChange = onSetClickThroughLocked
                    )
                }
            }

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Encrypted API Keys", style = MaterialTheme.typography.titleSmall)

                Text(
                    text = "Gemini: ${if (prefs.hasGeminiKey) "Saved" else "Not set"} · " +
                        "Soniox: ${if (prefs.hasSonioxKey) "Saved (${prefs.sonioxRegion.label})" else "Not set"} · " +
                        "Deepgram: ${if (prefs.hasDeepgramKey) "Saved" else "Not set"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text("Soniox Project Region", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SonioxRegion.entries.forEachIndexed { idx, region ->
                        SegmentedButton(
                            selected = prefs.sonioxRegion == region,
                            onClick = { onSetSonioxRegion(region) },
                            shape = SegmentedButtonDefaults.itemShape(idx, SonioxRegion.entries.size)
                        ) {
                            Text(
                                region.label,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Text(
                    text = "Soniox API keys are scoped to their project region (US, EU, JP, or IN). Auto checks all regions automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = sonioxInput,
                    onValueChange = { sonioxInput = it; sonioxResult = null },
                    label = { Text("Update Soniox API Key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                testingSoniox = true
                                val res = apiService.testSonioxKey(sonioxInput, prefs.sonioxRegion)
                                sonioxResult = res
                                if (res.ok && res.detectedSonioxRegion != null && prefs.sonioxRegion == SonioxRegion.AUTO) {
                                    onSetSonioxRegion(res.detectedSonioxRegion)
                                }
                                testingSoniox = false
                            }
                        },
                        enabled = !testingSoniox && sonioxInput.isNotBlank(),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        if (testingSoniox) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        else Text("Test Key")
                    }
                    Button(
                        onClick = {
                            onSaveSonioxKey(sonioxInput)
                            sonioxInput = ""
                        },
                        enabled = sonioxInput.isNotBlank(),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("Save Soniox Key") }
                }
                sonioxResult?.let { res ->
                    Text(
                        text = res.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (res.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }

                OutlinedTextField(
                    value = geminiInput,
                    onValueChange = {
                        geminiInput = it
                        geminiResult = null
                    },
                    label = { Text("Update Gemini API Key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                testingGemini = true
                                geminiResult = apiService.testGeminiKey(geminiInput)
                                testingGemini = false
                            }
                        },
                        enabled = !testingGemini && geminiInput.isNotBlank(),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        if (testingGemini) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Test Key")
                        }
                    }
                    Button(
                        onClick = {
                            onSaveGeminiKey(geminiInput)
                            geminiInput = ""
                        },
                        enabled = geminiInput.isNotBlank(),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Save Gemini Key")
                    }
                }
                geminiResult?.let { res ->
                    Text(
                        text = res.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (res.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }

                OutlinedTextField(
                    value = deepgramInput,
                    onValueChange = {
                        deepgramInput = it
                        deepgramResult = null
                    },
                    label = { Text("Update Deepgram API Key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                testingDeepgram = true
                                deepgramResult = apiService.testDeepgramKey(deepgramInput)
                                testingDeepgram = false
                            }
                        },
                        enabled = !testingDeepgram && deepgramInput.isNotBlank(),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        if (testingDeepgram) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("Test Key")
                        }
                    }
                    Button(
                        onClick = {
                            onSaveDeepgramKey(deepgramInput)
                            deepgramInput = ""
                        },
                        enabled = deepgramInput.isNotBlank(),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Save Deepgram Key")
                    }
                }
                deepgramResult?.let { res ->
                    Text(
                        text = res.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (res.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }

                Text(
                    text = "TinyASR Local runs completely offline on your phone. Cloud providers only receive audio when selected or used for failover/summarization.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SelectableOptionCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) colors.primaryContainer else colors.surfaceVariant.copy(alpha = 0.6f),
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) colors.primary else colors.outline.copy(alpha = 0.35f)
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (selected) colors.onPrimaryContainer.copy(alpha = 0.8f) else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
