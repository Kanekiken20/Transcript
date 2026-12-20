package com.livebilingual.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val speakerColors = listOf(
    Color(0xFF0F766E) to Color(0xFF2DD4BF),
    Color(0xFF1D4ED8) to Color(0xFF60A5FA),
    Color(0xFFB45309) to Color(0xFFFBBF24),
    Color(0xFFBE123C) to Color(0xFFFB7185),
    Color(0xFF047857) to Color(0xFF34D399),
    Color(0xFF475569) to Color(0xFF94A3B8)
)

@Composable
fun SpeakerBadgeChip(
    speakerId: String,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = speakerColors[(speakerId.toIntOrNull()?.minus(1) ?: 0).mod(speakerColors.size)]
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp).semantics { role = Role.Button },
        shape = RoundedCornerShape(50),
        color = palette.first.copy(alpha = 0.14f),
        contentColor = palette.second
    ) {
        Text(label, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun RenameSpeakerDialog(
    speakerId: String,
    currentName: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember(speakerId, currentName) { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename speaker") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Speaker name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onSave("") }) { Text("Reset") }
                TextButton(onClick = { onSave(name) }) { Text("Save") }
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel")
            }
        }
    )
}
