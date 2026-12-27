package org.siloserver.silo.tv.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.mpv.MpvDeinterlaceMode
import org.siloserver.silo.mpv.MpvHwDecMode
import org.siloserver.silo.mpv.MpvSettings
import org.siloserver.silo.mpv.MpvSettingsStore
import org.siloserver.silo.mpv.MpvVideoOutput

private val TvBackBufferChoicesMb = listOf(16, 32, 64, 128, 256)

/**
 * Isolated MPV Player Engine settings group for Android TV Playback Settings.
 * Matches Silo TV's native focusable `SettingsGroup` / `SettingsToggleRow` / `SettingsValueRow`.
 */
@Composable
internal fun TvMpvPlayerEngineGroup() {
    val store: MpvSettingsStore = koinInject()
    val settings by store.settings.collectAsState(initial = MpvSettings())
    val scope = rememberCoroutineScope()

    var showBackBufferDialog by remember { mutableStateOf(false) }
    var showMpvConfDialog by remember { mutableStateOf(false) }

    val customLineCount = remember(settings.customMpvConf) {
        settings.customMpvConf
            .lineSequence()
            .map { it.trim() }
            .count { it.isNotEmpty() && !it.startsWith("#") }
    }

    SettingsGroup(title = "MPV Player Engine (libmpv)") {
        SettingsToggleRow(
            label = "Use MPV for Silo VOD",
            checked = settings.vodUseMpv,
            onCheckedChange = { enabled -> scope.launch { store.setVodUseMpv(enabled) } },
            caption = "Use built-in libmpv instead of ExoPlayer for Movies & Series",
        )
        SettingsToggleRow(
            label = "Use MPV for Live TV (IPTV)",
            checked = settings.iptvUseMpv,
            onCheckedChange = { enabled -> scope.launch { store.setIptvUseMpv(enabled) } },
            caption = "Helpful for interlaced, non-standard TS, or quirky live channels",
        )
        SettingsValueRow(
            label = "MPV Video Output",
            value = settings.videoOutput.label,
            onClick = {
                val all = MpvVideoOutput.entries
                val next = all[(all.indexOf(settings.videoOutput) + 1) % all.size]
                scope.launch { store.setVideoOutput(next) }
            },
            caption = "Auto uses TV-safe GPU Compat; try MediaCodec Direct if any green screen occurs",
        )
        SettingsValueRow(
            label = "MPV Hardware Decoding",
            value = settings.hwdecMode.label,
            onClick = {
                val all = MpvHwDecMode.entries
                val next = all[(all.indexOf(settings.hwdecMode) + 1) % all.size]
                scope.launch { store.setHwdecMode(next) }
            },
            caption = "Auto (Safe) uses zero-copy MediaCodec on Android TV; Software (CPU) as fallback",
        )
        SettingsValueRow(
            label = "MPV Deinterlacing",
            value = settings.deinterlaceMode.label,
            onClick = {
                val all = MpvDeinterlaceMode.entries
                val next = all[(all.indexOf(settings.deinterlaceMode) + 1) % all.size]
                scope.launch { store.setDeinterlaceMode(next) }
            },
            caption = "Press Select to cycle: Auto / Always On / Off",
        )
        SettingsValueRow(
            label = "MPV Rewind Back-Buffer",
            value = "${settings.backBufferMb} MB",
            onClick = { showBackBufferDialog = true },
            caption = "Pick a preset or enter a custom MB value (${MpvSettingsStore.MIN_BACK_BUFFER_MB}–${MpvSettingsStore.MAX_BACK_BUFFER_MB} MB)",
        )
        SettingsValueRow(
            label = "Custom mpv.conf",
            value = if (customLineCount == 0) "Default" else "$customLineCount lines",
            onClick = { showMpvConfDialog = true },
            caption = "Edit custom libmpv directives (applied on next video or channel)",
        )
        SettingsToggleRow(
            label = "MPV Audio Passthrough",
            checked = settings.audioPassthrough,
            onCheckedChange = { enabled -> scope.launch { store.setAudioPassthrough(enabled) } },
            caption = "Pass AC3 / EAC3 / DTS-HD / TrueHD over HDMI/SPDIF",
        )
    }

    if (showBackBufferDialog) {
        var textValue by remember(settings.backBufferMb) { mutableStateOf(settings.backBufferMb.toString()) }
        val parsed = textValue.trim().toIntOrNull()
        val isValid = parsed != null && parsed in MpvSettingsStore.MIN_BACK_BUFFER_MB..MpvSettingsStore.MAX_BACK_BUFFER_MB
        Dialog(onDismissRequest = { showBackBufferDialog = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF161820))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                    .padding(20.dp),
            ) {
                Text("MPV Rewind Back-Buffer (MB)", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Choose a preset or type a custom value (${MpvSettingsStore.MIN_BACK_BUFFER_MB}–${MpvSettingsStore.MAX_BACK_BUFFER_MB} MB). Auto-capped safely on low-RAM TV boxes.",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvBackBufferChoicesMb.forEach { preset ->
                        TvMpvDialogButton(
                            label = "${preset}M",
                            selected = parsed == preset,
                            onClick = { textValue = preset.toString() },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF222531))
                        .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    BasicTextField(
                        value = textValue,
                        onValueChange = { raw ->
                            if (raw.length <= 4 && raw.all(Char::isDigit)) textValue = raw
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = TextStyle(color = Color.White, fontSize = 15.sp, fontFamily = FontFamily.Monospace),
                        cursorBrush = SolidColor(Color.White),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                ) {
                    TvMpvDialogButton("Cancel", selected = false) { showBackBufferDialog = false }
                    TvMpvDialogButton("Save", selected = isValid) {
                        if (isValid && parsed != null) {
                            scope.launch { store.setBackBufferMb(parsed) }
                            showBackBufferDialog = false
                        }
                    }
                }
            }
        }
    }

    if (showMpvConfDialog) {
        var draft by remember(settings.customMpvConf) { mutableStateOf(settings.customMpvConf) }
        Dialog(onDismissRequest = { showMpvConfDialog = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF161820))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                    .padding(20.dp),
            ) {
                Text("Custom mpv.conf", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "One option per line (# for comments). Takes effect on the next video or channel.",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF222531))
                        .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
                        .padding(12.dp),
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            "# Example:\ndemuxer-max-bytes=128MiB\nsub-font-size=50\ndeband=yes",
                            color = Color.White.copy(alpha = 0.35f),
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = TextStyle(color = Color.White, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                        cursorBrush = SolidColor(Color.White),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                ) {
                    TvMpvDialogButton("Clear", selected = false) { draft = "" }
                    TvMpvDialogButton("Cancel", selected = false) { showMpvConfDialog = false }
                    TvMpvDialogButton("Save", selected = true) {
                        scope.launch { store.setCustomMpvConf(draft) }
                        showMpvConfDialog = false
                    }
                }
            }
        }
    }
}

@Composable
private fun TvMpvDialogButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> Color.White
        selected -> Color.White.copy(alpha = 0.22f)
        else -> Color.White.copy(alpha = 0.10f)
    }
    val fg = if (focused) Color.Black else Color.White
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
