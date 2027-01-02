package com.livebilingual.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.livebilingual.app.model.SonioxRegion
import com.livebilingual.app.transcription.ApiService
import com.livebilingual.app.transcription.KeyTestResult
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApiKeySetupSheet(
    apiService: ApiService,
    keystoreInvalidated: Boolean,
    sonioxRegion: SonioxRegion = SonioxRegion.AUTO,
    onUseOfflineTinyAsr: () -> Unit = {},
    onSaveKeys: (geminiKey: String, sonioxKey: String, deepgramKey: String, detectedSonioxRegion: SonioxRegion?) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    var geminiKey by remember { mutableStateOf("") }
    var deepgramKey by remember { mutableStateOf("") }
    var sonioxKey by remember { mutableStateOf("") }
    var testingGemini by remember { mutableStateOf(false) }
    var testingDeepgram by remember { mutableStateOf(false) }
    var testingSoniox by remember { mutableStateOf(false) }
    var geminiResult by remember { mutableStateOf<KeyTestResult?>(null) }
    var deepgramResult by remember { mutableStateOf<KeyTestResult?>(null) }
    var sonioxResult by remember { mutableStateOf<KeyTestResult?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding()
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Set up transcription",
                style = MaterialTheme.typography.titleLarge
            )
            if (keystoreInvalidated) {
                Text(
                    text = "Your device security key changed. Re-enter your API key to re-encrypt it securely, or use TinyASR offline.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                Text(
                    text = "Start offline right away with bundled TinyASR v11, or connect a cloud provider key for cloud streaming and AI summaries.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            FilledTonalButton(
                onClick = onUseOfflineTinyAsr,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
            ) {
                Text("Use TinyASR Offline (No API Key Needed)")
            }

            HorizontalDivider()

            OutlinedTextField(
                value = geminiKey,
                onValueChange = {
                    geminiKey = it
                    geminiResult = null
                },
                label = { Text("Gemini API Key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            testingGemini = true
                            geminiResult = apiService.testGeminiKey(geminiKey)
                            testingGemini = false
                        }
                    },
                    enabled = !testingGemini && geminiKey.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    if (testingGemini) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Test Key")
                    }
                }
                geminiResult?.let { res ->
                    Text(
                        text = res.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (res.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            OutlinedTextField(
                value = sonioxKey,
                onValueChange = {
                    sonioxKey = it
                    sonioxResult = null
                },
                label = { Text("Soniox API Key (Auto-detects US / EU / JP / IN)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            testingSoniox = true
                            sonioxResult = apiService.testSonioxKey(sonioxKey, sonioxRegion)
                            testingSoniox = false
                        }
                    },
                    enabled = !testingSoniox && sonioxKey.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    if (testingSoniox) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Text("Test Soniox")
                }
                sonioxResult?.let { res ->
                    Text(
                        text = res.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (res.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            OutlinedTextField(
                value = deepgramKey,
                onValueChange = { deepgramKey = it; deepgramResult = null },
                label = { Text("Deepgram API Key (Optional Backup — Nova-3)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            testingDeepgram = true
                            deepgramResult = apiService.testDeepgramKey(deepgramKey)
                            testingDeepgram = false
                        }
                    },
                    enabled = !testingDeepgram && deepgramKey.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    if (testingDeepgram) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Test Deepgram")
                    }
                }
                deepgramResult?.let { res ->
                    Text(
                        text = res.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (res.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Text(
                text = "Cloud free-tier audio may be reviewed by providers. TinyASR Local keeps audio strictly on-device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = {
                    onSaveKeys(
                        geminiKey,
                        sonioxKey,
                        deepgramKey,
                        sonioxResult?.detectedSonioxRegion
                    )
                },
                enabled = geminiKey.isNotBlank() || sonioxKey.isNotBlank() || deepgramKey.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
            ) {
                Text("Save cloud keys")
            }
        }
    }
}
