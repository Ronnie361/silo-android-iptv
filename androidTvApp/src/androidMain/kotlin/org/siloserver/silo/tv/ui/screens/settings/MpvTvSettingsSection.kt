package org.siloserver.silo.tv.ui.screens.settings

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

private val TvBackBufferChoicesMb = listOf(32, 64, 128)

/**
 * Isolated MPV Player Engine settings group for Android TV Playback Settings.
 * Matches Silo TV's native focusable `SettingsGroup` / `SettingsToggleRow` / `SettingsValueRow`.
 */
@Composable
internal fun TvMpvPlayerEngineGroup() {
    val store: MpvSettingsStore = koinInject()
    val settings by store.settings.collectAsState(initial = MpvSettings())
    val scope = rememberCoroutineScope()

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
            label = "MPV Hardware Decoding",
            value = settings.hwdecMode.label,
            onClick = {
                val all = MpvHwDecMode.entries
                val next = all[(all.indexOf(settings.hwdecMode) + 1) % all.size]
                scope.launch { store.setHwdecMode(next) }
            },
            caption = "Press Select to cycle: Auto (Safe) / Hardware Direct / Software",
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
            onClick = {
                val idx = TvBackBufferChoicesMb.indexOf(settings.backBufferMb).coerceAtLeast(0)
                val next = TvBackBufferChoicesMb[(idx + 1) % TvBackBufferChoicesMb.size]
                scope.launch { store.setBackBufferMb(next) }
            },
            caption = "In-RAM rewind cache (auto-capped on low-RAM 32-bit boxes)",
        )
        SettingsToggleRow(
            label = "MPV Audio Passthrough",
            checked = settings.audioPassthrough,
            onCheckedChange = { enabled -> scope.launch { store.setAudioPassthrough(enabled) } },
            caption = "Pass AC3 / EAC3 / DTS-HD / TrueHD over HDMI/SPDIF",
        )
    }
}
