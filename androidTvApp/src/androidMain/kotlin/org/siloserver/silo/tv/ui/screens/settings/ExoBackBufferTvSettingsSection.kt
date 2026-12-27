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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import org.siloserver.silo.common.player.ExoBackBufferStore

private val TvExoBackBufferChoicesMb = listOf(0, 64, 128, 256, 512)

/**
 * Isolated ExoPlayer Rewind Back-Buffer settings group for Android TV Playback Settings.
 */
@Composable
internal fun TvExoBackBufferGroup() {
    val store: ExoBackBufferStore = koinInject()
    val backBufferMb by store.backBufferMb.collectAsState(initial = ExoBackBufferStore.cachedBackBufferMb())
    val safeMaxMb = remember(store) { store.deviceSafeMaxBackBufferMb() }
    val scope = rememberCoroutineScope()
    var showDialog by remember { mutableStateOf(false) }

    SettingsGroup(title = "Rewind Buffer (ExoPlayer)") {
        SettingsValueRow(
            label = "ExoPlayer Rewind Back-Buffer",
            value = if (backBufferMb <= 0) "Auto" else "$backBufferMb MB",
            onClick = { showDialog = true },
            caption = "Instant rewind in RAM (up to 512 MB · safe heap cap on this TV: ${safeMaxMb} MB)",
        )
    }

    if (showDialog) {
        var textValue by remember(backBufferMb) {
            mutableStateOf(if (backBufferMb <= 0) "" else backBufferMb.toString())
        }
        val firstPresetRequester = remember { FocusRequester() }
        val parsed = textValue.trim().toIntOrNull()
        val isAuto = textValue.isBlank() || parsed == 0
        val isValid = isAuto || (parsed != null && parsed in ExoBackBufferStore.MIN_MANUAL_BACK_BUFFER_MB..ExoBackBufferStore.MAX_MANUAL_BACK_BUFFER_MB)

        LaunchedEffect(Unit) {
            repeat(4) {
                withFrameNanos { }
                if (runCatching { firstPresetRequester.requestFocus() }.isSuccess) return@LaunchedEffect
            }
        }

        Dialog(onDismissRequest = { showDialog = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF161820))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                    .padding(20.dp),
            ) {
                Text("ExoPlayer Rewind Back-Buffer", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Choose a preset or enter a custom MB size (${ExoBackBufferStore.MIN_MANUAL_BACK_BUFFER_MB}–${ExoBackBufferStore.MAX_MANUAL_BACK_BUFFER_MB} MB). Safe cap on this TV: ${safeMaxMb} MB.",
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvExoBackBufferChoicesMb.forEachIndexed { idx, preset ->
                        val selected = if (preset == 0) isAuto else parsed == preset
                        TvBackBufferDialogButton(
                            label = if (preset == 0) "Auto" else "${preset}M",
                            selected = selected,
                            focusRequester = if (idx == 0) firstPresetRequester else null,
                            onClick = { textValue = if (preset == 0) "" else preset.toString() },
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
                    if (textValue.isEmpty()) {
                        Text(
                            "Auto (adaptive) — or type 16–512",
                            color = Color.White.copy(alpha = 0.4f),
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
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
                    TvBackBufferDialogButton("Cancel", selected = false) { showDialog = false }
                    TvBackBufferDialogButton("Save", selected = isValid) {
                        if (isValid) {
                            val nextMb = if (isAuto) 0 else (parsed ?: 0)
                            scope.launch { store.setBackBufferMb(nextMb) }
                            showDialog = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvBackBufferDialogButton(
    label: String,
    selected: Boolean,
    focusRequester: FocusRequester? = null,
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
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
