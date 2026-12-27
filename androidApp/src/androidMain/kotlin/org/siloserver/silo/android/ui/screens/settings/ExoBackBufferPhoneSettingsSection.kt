package org.siloserver.silo.android.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.player.ExoBackBufferStore

private val ExoBackBufferPresetsMb = listOf(0, 64, 128, 256, 512)

/**
 * Isolated ExoPlayer Rewind Back-Buffer settings section for Phone/Tablet Playback Settings.
 * Lets the user set Auto or a manual back-buffer budget up to 512 MB (clamped safely to heap).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExoBackBufferPhoneSettingsSection() {
    val store: ExoBackBufferStore = koinInject()
    val backBufferMb by store.backBufferMb.collectAsState(initial = ExoBackBufferStore.cachedBackBufferMb())
    val safeMaxMb = remember(store) { store.deviceSafeMaxBackBufferMb() }
    val scope = rememberCoroutineScope()
    var showDialog by remember { mutableStateOf(false) }

    val valueLabel = if (backBufferMb <= 0) "Auto" else "$backBufferMb MB"

    SettingsSection(
        title = "Rewind Buffer (ExoPlayer)",
        footer = "Keeps played media in RAM behind the playhead so rewinding plays immediately without re-buffering. Safe heap cap on this device: ${safeMaxMb} MB. Applies on the next video or channel.",
    ) {
        SettingsNavigationRow(
            label = "ExoPlayer Rewind Back-Buffer",
            value = valueLabel,
            description = "Pick Auto or a manual size (${ExoBackBufferStore.MIN_MANUAL_BACK_BUFFER_MB}–${ExoBackBufferStore.MAX_MANUAL_BACK_BUFFER_MB} MB)",
            onClick = { showDialog = true },
            showDivider = false,
        )
    }

    if (showDialog) {
        var textValue by remember(backBufferMb) {
            mutableStateOf(if (backBufferMb <= 0) "" else backBufferMb.toString())
        }
        val parsed = textValue.trim().toIntOrNull()
        val isAuto = textValue.isBlank() || parsed == 0
        val isValid = isAuto || (parsed != null && parsed in ExoBackBufferStore.MIN_MANUAL_BACK_BUFFER_MB..ExoBackBufferStore.MAX_MANUAL_BACK_BUFFER_MB)

        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("ExoPlayer Rewind Back-Buffer") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Retained in RAM behind the playhead for instant rewind. Safe heap cap on this device: ${safeMaxMb} MB (larger values auto-clamp safely).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ExoBackBufferPresetsMb.forEach { preset ->
                            val selected = if (preset == 0) isAuto else parsed == preset
                            FilterChip(
                                selected = selected,
                                onClick = { textValue = if (preset == 0) "" else preset.toString() },
                                label = { Text(if (preset == 0) "Auto" else "$preset MB") },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = textValue,
                        onValueChange = { raw ->
                            if (raw.length <= 4 && raw.all(Char::isDigit)) textValue = raw
                        },
                        label = { Text("Custom size (MB, blank = Auto)") },
                        supportingText = {
                            Text(
                                if (isValid) {
                                    "Range: ${ExoBackBufferStore.MIN_MANUAL_BACK_BUFFER_MB}–${ExoBackBufferStore.MAX_MANUAL_BACK_BUFFER_MB} MB (or blank for Auto)"
                                } else {
                                    "Enter ${ExoBackBufferStore.MIN_MANUAL_BACK_BUFFER_MB}–${ExoBackBufferStore.MAX_MANUAL_BACK_BUFFER_MB} MB"
                                },
                            )
                        },
                        isError = !isValid,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = isValid,
                    onClick = {
                        val nextMb = if (isAuto) 0 else (parsed ?: 0)
                        scope.launch { store.setBackBufferMb(nextMb) }
                        showDialog = false
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) { Text("Cancel") }
            },
        )
    }
}
