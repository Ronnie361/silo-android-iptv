package org.siloserver.silo.android.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.mpv.MpvDeinterlaceMode
import org.siloserver.silo.mpv.MpvHwDecMode
import org.siloserver.silo.mpv.MpvSettings
import org.siloserver.silo.mpv.MpvSettingsStore

private val BackBufferChoicesMb = listOf(32, 64, 128)

/**
 * Isolated MPV Player Engine settings section for Silo Phone Playback Settings.
 * Controls built-in libmpv independently for Silo VOD and Live TV (IPTV).
 */
@Composable
internal fun MpvPlayerEngineSection() {
    val store: MpvSettingsStore = koinInject()
    val settings by store.settings.collectAsState(initial = MpvSettings())
    val scope = rememberCoroutineScope()

    SettingsSection(
        title = "MPV Player Engine (libmpv)",
        footer = "Switch between ExoPlayer (default) and built-in libmpv independently for Silo VOD and Live TV. Takes effect immediately on the next video or channel.",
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
            label = "MPV Hardware Decoding",
            value = settings.hwdecMode.label,
            options = MpvHwDecMode.entries.map { it.label },
            onOptionSelected = { label ->
                MpvHwDecMode.entries.firstOrNull { it.label == label }?.let { mode ->
                    scope.launch { store.setHwdecMode(mode) }
                }
            },
            description = "Auto (Safe) is best for most devices; Hardware Direct is fastest for 4K",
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
        SettingsDropdownRow(
            label = "MPV Rewind Back-Buffer",
            value = "${settings.backBufferMb} MB",
            options = BackBufferChoicesMb.map { "$it MB" },
            onOptionSelected = { label ->
                label.removeSuffix(" MB").toIntOrNull()?.let { mb ->
                    scope.launch { store.setBackBufferMb(mb) }
                }
            },
            description = "Retained in RAM behind playhead for instant rewind without buffering",
        )
        SettingsSwitchRow(
            label = "MPV Audio Passthrough (HDMI/SPDIF)",
            description = "Pass AC3 / EAC3 / DTS-HD / TrueHD directly to receiver",
            checked = settings.audioPassthrough,
            onCheckedChange = { enabled -> scope.launch { store.setAudioPassthrough(enabled) } },
        )
    }
}
