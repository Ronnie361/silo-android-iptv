package org.siloserver.silo.android.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.mpv.MpvDeinterlaceMode
import org.siloserver.silo.mpv.MpvHwDecMode
import org.siloserver.silo.mpv.MpvSettings
import org.siloserver.silo.mpv.MpvSettingsStore
import org.siloserver.silo.mpv.MpvVideoOutput

private val BackBufferPresetsMb = listOf(32, 64, 128, 256)

/**
 * Isolated MPV Player Engine settings section for Silo Phone Playback Settings.
 * Controls built-in libmpv independently for Silo VOD and Live TV (IPTV).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MpvPlayerEngineSection() {
    val store: MpvSettingsStore = koinInject()
    val settings by store.settings.collectAsState(initial = MpvSettings())
    val scope = rememberCoroutineScope()

    var showBackBufferDialog by remember { mutableStateOf(false) }
    var showMpvConfDialog by remember { mutableStateOf(false) }

    val activeCustomLineCount = remember(settings.customMpvConf) {
        settings.customMpvConf
            .lineSequence()
            .map { it.trim() }
            .count { it.isNotEmpty() && !it.startsWith("#") }
    }

    SettingsSection(
        title = "MPV Player Engine (libmpv)",
        footer = "Switch between ExoPlayer (default) and built-in libmpv independently for Silo VOD and Live TV. Changes take effect on the next video or channel.",
    ) {
        SettingsSwitchRow(
            label = "Use MPV for Silo VOD",
            description = "Movies & Series (FFmpeg + libass + large in-RAM rewind cache)",
            checked = settings.vodUseMpv,
            onCheckedChange = { enabled -> scope.launch { store.setVodUseMpv(enabled) } },
            showDivider = false,
        )
        SettingsSwitchRow(
            label = "Use MPV for Live TV (IPTV)",
            description = "Helpful for interlaced, non-standard TS, or quirky live feeds",
            checked = settings.iptvUseMpv,
            onCheckedChange = { enabled -> scope.launch { store.setIptvUseMpv(enabled) } },
        )
        SettingsDropdownRow(
            label = "MPV Video Output",
            value = settings.videoOutput.label,
            options = MpvVideoOutput.entries.map { it.label },
            onOptionSelected = { label ->
                MpvVideoOutput.entries.firstOrNull { it.label == label }?.let { vo ->
                    scope.launch { store.setVideoOutput(vo) }
                }
            },
            description = "Auto is best for most devices; try GPU Compat or MediaCodec Direct for green screens",
        )
        SettingsDropdownRow(
            label = "MPV Hardware Decoding",
            value = settings.hwdecMode.label,
            options = MpvHwDecMode.entries.map { it.label },
            onOptionSelected = { label ->
                MpvHwDecMode.entries.firstOrNull { it.label == label }?.let { mode ->
                    scope.launch { store.setHwdecMode(mode) }
                }
            },
            description = "Auto (Safe) uses copy-back on phones and zero-copy MediaCodec on Android TV",
        )
        SettingsDropdownRow(
            label = "MPV Deinterlacing",
            value = settings.deinterlaceMode.label,
            options = MpvDeinterlaceMode.entries.map { it.label },
            onOptionSelected = { label ->
                MpvDeinterlaceMode.entries.firstOrNull { it.label == label }?.let { mode ->
                    scope.launch { store.setDeinterlaceMode(mode) }
                }
            },
        )
        SettingsNavigationRow(
            label = "MPV Rewind Back-Buffer",
            value = "${settings.backBufferMb} MB",
            description = "Tap to pick a preset or enter a custom MB size (${MpvSettingsStore.MIN_BACK_BUFFER_MB}–${MpvSettingsStore.MAX_BACK_BUFFER_MB} MB)",
            onClick = { showBackBufferDialog = true },
        )
        SettingsNavigationRow(
            label = "Custom mpv.conf",
            value = if (activeCustomLineCount == 0) "Default" else "$activeCustomLineCount lines",
            description = "Write custom libmpv directives (e.g. demuxer-max-bytes, sub-font-size, deband)",
            onClick = { showMpvConfDialog = true },
        )
        SettingsSwitchRow(
            label = "MPV Audio Passthrough (HDMI/SPDIF)",
            description = "Pass AC3 / EAC3 / DTS-HD / TrueHD directly to receiver",
            checked = settings.audioPassthrough,
            onCheckedChange = { enabled -> scope.launch { store.setAudioPassthrough(enabled) } },
        )
    }

    if (showBackBufferDialog) {
        var textValue by remember(settings.backBufferMb) { mutableStateOf(settings.backBufferMb.toString()) }
        val parsed = textValue.trim().toIntOrNull()
        val isValid = parsed != null && parsed in MpvSettingsStore.MIN_BACK_BUFFER_MB..MpvSettingsStore.MAX_BACK_BUFFER_MB
        AlertDialog(
            onDismissRequest = { showBackBufferDialog = false },
            title = { Text("MPV Rewind Back-Buffer") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Retained in RAM behind the playhead for instant rewind without re-buffering. Auto-capped safely on low-RAM devices.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        BackBufferPresetsMb.forEach { preset ->
                            FilterChip(
                                selected = parsed == preset,
                                onClick = { textValue = preset.toString() },
                                label = { Text("$preset MB") },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = textValue,
                        onValueChange = { raw ->
                            if (raw.length <= 4 && raw.all(Char::isDigit)) textValue = raw
                        },
                        label = { Text("Custom size (MB)") },
                        supportingText = {
                            Text(
                                if (isValid || textValue.isEmpty()) {
                                    "Range: ${MpvSettingsStore.MIN_BACK_BUFFER_MB}–${MpvSettingsStore.MAX_BACK_BUFFER_MB} MB"
                                } else {
                                    "Enter a number between ${MpvSettingsStore.MIN_BACK_BUFFER_MB} and ${MpvSettingsStore.MAX_BACK_BUFFER_MB}"
                                },
                            )
                        },
                        isError = textValue.isNotEmpty() && !isValid,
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
                        parsed?.let { mb -> scope.launch { store.setBackBufferMb(mb) } }
                        showBackBufferDialog = false
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showBackBufferDialog = false }) { Text("Cancel") }
            },
        )
    }

    if (showMpvConfDialog) {
        var draft by remember(settings.customMpvConf) { mutableStateOf(settings.customMpvConf) }
        AlertDialog(
            onDismissRequest = { showMpvConfDialog = false },
            title = { Text("Custom mpv.conf") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "One option per line (# for comments). Takes effect on the next video or channel.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        placeholder = {
                            Text(
                                text = "# Example:\ndemuxer-max-bytes=150MiB\ndemuxer-max-back-bytes=128MiB\nsub-font-size=50\ndeband=yes",
                                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                            )
                        },
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                        minLines = 6,
                        maxLines = 12,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch { store.setCustomMpvConf(draft) }
                        showMpvConfDialog = false
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { draft = "" }) { Text("Clear") }
                    TextButton(onClick = { showMpvConfDialog = false }) { Text("Cancel") }
                }
            },
        )
    }
}
