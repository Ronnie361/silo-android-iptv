package org.siloserver.silo.tv.ui.screens.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.i18n.displayUppercase
import org.siloserver.silo.common.ui.settings.TheatreGlassColors
import org.siloserver.silo.iptv.IptvAccount
import org.siloserver.silo.iptv.IptvAccountType
import org.siloserver.silo.iptv.IptvBufferSize
import org.siloserver.silo.iptv.IptvGuideTimeline
import org.siloserver.silo.iptv.IptvStreamFormat
import org.siloserver.silo.iptv.store.IptvSettings
import org.siloserver.silo.iptv.sync.IptvCloudSyncStatus
import org.siloserver.silo.iptv.viewmodel.IptvGuideViewModel
import org.siloserver.silo.iptv.viewmodel.IptvVodViewModel
import org.siloserver.silo.tv.iptv.AddM3uAccountCard
import org.siloserver.silo.tv.iptv.AddXtreamAccountCard
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction
import org.siloserver.silo.tv.ui.components.TvDialogActionStyle

/**
 * Native Live TV (IPTV) section inside the main Silo TV Settings screen.
 *
 * Uses one focusable row per [TvSettingsPaneList] item so D-pad Up/Down
 * scrolling works smoothly across every setting without stalling, and reuses
 * the scrollable Xtream / M3U add-account cards (with the VOD toggle).
 */
@Composable
internal fun TvIptvSettingsPane(
    firstFocusRequester: FocusRequester,
    viewModel: IptvGuideViewModel = koinViewModel(),
    vodViewModel: IptvVodViewModel = koinViewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    val vodState by vodViewModel.uiState.collectAsState()
    val cloudState by viewModel.cloudSyncState.collectAsState()
    val scope = rememberCoroutineScope()
    val settingsStore = viewModel.repository.settingsStore

    var addFormMode by remember { mutableStateOf<IptvAccountType?>(null) }
    var manageAccount by remember { mutableStateOf<IptvAccount?>(null) }
    var wasShowingForm by remember { mutableStateOf(false) }

    val formScrollState = rememberScrollState()
    LaunchedEffect(addFormMode) {
        if (addFormMode != null) {
            wasShowingForm = true
            formScrollState.scrollTo(0)
        } else if (wasShowingForm) {
            wasShowingForm = false
            runCatching { firstFocusRequester.requestFocus() }
        }
    }

    BackHandler(enabled = addFormMode != null) {
        addFormMode = null
    }

    if (addFormMode != null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(formScrollState)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (addFormMode == IptvAccountType.XTREAM) {
                AddXtreamAccountCard(
                    initialVodEnabled = state.settings.vodEnabled,
                    onCancel = { addFormMode = null },
                    onSubmit = { name, url, user, pass, epg, includeVod, onResult ->
                        scope.launch {
                            settingsStore.setVodEnabled(includeVod)
                            viewModel.addXtreamAccount(name, url, user, pass, epg) { res ->
                                onResult(res.exceptionOrNull()?.message)
                                if (res.isSuccess) {
                                    if (includeVod) vodViewModel.refreshVodCatalogNow()
                                    addFormMode = null
                                }
                            }
                        }
                    },
                )
            } else {
                AddM3uAccountCard(
                    initialVodEnabled = state.settings.vodEnabled,
                    onCancel = { addFormMode = null },
                    onSubmit = { name, url, epg, includeVod, onResult ->
                        scope.launch {
                            settingsStore.setVodEnabled(includeVod)
                            viewModel.addM3uAccount(name, url, epg) { res ->
                                onResult(res.exceptionOrNull()?.message)
                                if (res.isSuccess) {
                                    if (includeVod) vodViewModel.refreshVodCatalogNow()
                                    addFormMode = null
                                }
                            }
                        }
                    },
                )
            }
        }
        return
    }

    TvSettingsPaneList {
        state.bannerMessage?.takeIf { it.isNotBlank() }?.let { msg ->
            item(key = "iptv_banner") {
                TvSettingsStatusBanner(text = msg, isWarning = false)
            }
        }

        // --- Movies & Series (VOD) ---
        item(key = "iptv_hdr_vod") {
            IptvSectionHeader("Movies & Series (VOD)")
        }
        item(key = "iptv_vod_toggle") {
            SettingsToggleRow(
                label = "Show IPTV Movies & Series",
                checked = state.settings.vodEnabled,
                onCheckedChange = { enabled ->
                    scope.launch {
                        settingsStore.setVodEnabled(enabled)
                        if (enabled) vodViewModel.refreshVodCatalogNow()
                    }
                },
                caption = "Adds a Live TV | Movies | Series switcher inside Live TV for Xtream and M3U VOD libraries.",
                focusRequester = firstFocusRequester,
            )
        }
        if (state.settings.vodEnabled) {
            item(key = "iptv_vod_refresh") {
                SettingsValueRow(
                    label = "Refresh Movies & Series catalog",
                    value = if (vodState.isSyncing) (vodState.syncMessage ?: "Syncing…") else "Sync now",
                    onClick = {
                        if (!vodState.isSyncing) vodViewModel.refreshVodCatalogNow()
                    },
                    caption = "Fetches the latest Movies and Series listings from your connected IPTV providers.",
                )
            }
        }

        // --- Providers & Playlists ---
        item(key = "iptv_hdr_accounts") {
            IptvSectionHeader("Providers & Playlists")
        }
        if (state.accounts.isEmpty()) {
            item(key = "iptv_no_accounts") {
                TvSettingsStatusBanner(
                    text = "No IPTV playlists added yet. Add an Xtream account or M3U playlist below to start watching Live TV.",
                    isWarning = false,
                )
            }
        } else {
            state.accounts.forEach { acc ->
                val isSyncing = acc.id in state.syncStatus.syncingAccountIds
                val totalCh = state.visibleChannels.count { it.accountId == acc.id }
                val groupCount = state.allCategories.count { it.accountId == acc.id }
                val typeLabel = if (acc.type == IptvAccountType.XTREAM) "Xtream" else "M3U"
                item(key = "iptv_acc_${acc.id}") {
                    SettingsValueRow(
                        label = acc.name,
                        supportingText = "$typeLabel • $totalCh channels • $groupCount groups",
                        value = if (isSyncing) "Syncing…" else "Manage",
                        onClick = { manageAccount = acc },
                        caption = "Select to refresh channels and EPG or remove this IPTV provider.",
                    )
                }
            }
        }
        item(key = "iptv_add_xtream") {
            SettingsActionRow(
                label = "Add Xtream Account",
                onClick = { addFormMode = IptvAccountType.XTREAM },
                caption = "Connect an Xtream Codes provider with optional Movies & Series (VOD) import.",
            )
        }
        item(key = "iptv_add_m3u") {
            SettingsActionRow(
                label = "Add M3U Playlist",
                onClick = { addFormMode = IptvAccountType.M3U },
                caption = "Import an M3U or M3U8 playlist with optional XMLTV EPG and VOD entries.",
            )
        }

        // --- Cloud Sync ---
        item(key = "iptv_hdr_sync") {
            IptvSectionHeader("Cloud Sync")
        }
        item(key = "iptv_cloud_auto") {
            SettingsToggleRow(
                label = "Auto-sync IPTV across devices",
                checked = state.settings.cloudSyncEnabled,
                onCheckedChange = { enabled ->
                    scope.launch {
                        settingsStore.setCloudSyncEnabled(enabled)
                        if (enabled) viewModel.syncCloudNow()
                    }
                },
                caption = "Encrypts and syncs your IPTV providers and favorites across devices using your Silo login.",
            )
        }
        item(key = "iptv_cloud_now") {
            val hasBaked = viewModel.cloudSyncClient?.hasBakedDefaultUrl == true
            val syncStatusText = when (cloudState.status) {
                IptvCloudSyncStatus.SYNCING -> "Syncing encrypted vault…"
                IptvCloudSyncStatus.SYNCED -> cloudState.message ?: "Synced"
                IptvCloudSyncStatus.ERROR -> cloudState.message ?: "Sync failed"
                IptvCloudSyncStatus.NOT_CONFIGURED -> if (hasBaked) "Cloud sync unavailable" else "Not configured yet"
                IptvCloudSyncStatus.IDLE -> "Ready"
            }
            SettingsValueRow(
                label = "Sync Now",
                supportingText = syncStatusText,
                value = if (cloudState.status == IptvCloudSyncStatus.SYNCING) "Syncing…" else "Sync",
                onClick = { viewModel.syncCloudNow() },
                caption = "Immediately push and pull encrypted IPTV playlists and favorites.",
            )
        }

        // --- Playback ---
        item(key = "iptv_hdr_playback") {
            IptvSectionHeader("Playback")
        }
        item(key = "iptv_stream_format") {
            SettingsValueRow(
                label = "Stream format",
                value = state.settings.streamFormat.displayLabel,
                onClick = {
                    val next = if (state.settings.streamFormat == IptvStreamFormat.MPEG_TS) {
                        IptvStreamFormat.HLS
                    } else {
                        IptvStreamFormat.MPEG_TS
                    }
                    scope.launch { settingsStore.setStreamFormat(next) }
                },
                caption = "MPEG-TS has the shortest delay behind live; channels requiring HLS switch automatically.",
            )
        }
        item(key = "iptv_buffer_size") {
            SettingsValueRow(
                label = "Buffer size",
                value = state.settings.bufferSize.label,
                onClick = {
                    val all = IptvBufferSize.entries
                    val next = all[(all.indexOf(state.settings.bufferSize) + 1) % all.size]
                    scope.launch { settingsStore.setBufferSize(next) }
                },
                caption = "Fast Zap for instant channel switching; Large for unsteady networks.",
            )
        }
        item(key = "iptv_auto_reconnect") {
            SettingsToggleRow(
                label = "Auto-reconnect",
                checked = state.settings.autoReconnect,
                onCheckedChange = { scope.launch { settingsStore.setAutoReconnect(it) } },
                caption = "Retry automatically if the live stream drops.",
            )
        }
        item(key = "iptv_catchup") {
            SettingsToggleRow(
                label = "Start Over & catch-up",
                checked = state.settings.catchUpEnabled,
                onCheckedChange = { scope.launch { settingsStore.setCatchUpEnabled(it) } },
                caption = "Enable Start Over and catch-up playback on channels that support provider archive.",
            )
        }
        item(key = "iptv_stats_hud") {
            SettingsToggleRow(
                label = "Show Playback Stats HUD by default",
                checked = state.settings.showStatsHudByDefault,
                onCheckedChange = { scope.launch { settingsStore.setShowStatsHudByDefault(it) } },
                caption = "Display stream resolution, codec, and buffer info automatically during live playback.",
            )
        }

        // --- Guide & Channels ---
        item(key = "iptv_hdr_guide") {
            IptvSectionHeader("Guide & Channels")
        }
        item(key = "iptv_sync_launch") {
            SettingsToggleRow(
                label = "Sync channels on launch",
                checked = state.settings.syncOnLaunch,
                onCheckedChange = { scope.launch { settingsStore.setSyncOnLaunch(it) } },
                caption = "Refresh playlists automatically when opening Live TV.",
            )
        }
        item(key = "iptv_logos") {
            SettingsToggleRow(
                label = "Show channel logos",
                checked = state.settings.showChannelLogos,
                onCheckedChange = { scope.launch { settingsStore.setShowChannelLogos(it) } },
                caption = "Display provider logos beside channel names in the guide.",
            )
        }
        item(key = "iptv_scroll_names") {
            SettingsToggleRow(
                label = "Scroll long channel names",
                checked = state.settings.scrollLongChannelNames,
                onCheckedChange = { scope.launch { settingsStore.setScrollLongChannelNames(it) } },
                caption = "Marquee long channel names when focused in the TV guide.",
            )
        }
        item(key = "iptv_hide_no_guide") {
            SettingsToggleRow(
                label = "Hide channels with no guide data",
                checked = state.settings.hideChannelsWithoutGuide,
                onCheckedChange = { scope.launch { settingsStore.setHideChannelsWithoutGuide(it) } },
                caption = "Only show channels that have EPG program listings.",
            )
        }
        item(key = "iptv_live_preview") {
            SettingsToggleRow(
                label = "Live preview",
                checked = state.settings.livePreviewEnabled,
                onCheckedChange = { scope.launch { settingsStore.setLivePreviewEnabled(it) } },
                caption = "Show channel artwork and live program status in the hero card.",
            )
        }
        item(key = "iptv_epg_offset") {
            SettingsValueRow(
                label = "EPG time shift",
                value = "${if (state.settings.epgTimeOffsetMinutes >= 0) "+" else ""}${state.settings.epgTimeOffsetMinutes / 60} h",
                onClick = {
                    val nextH = ((state.settings.epgTimeOffsetMinutes / 60 + 1 + 12) % 25) - 12
                    scope.launch { settingsStore.setEpgTimeOffsetMinutes(nextH * 60) }
                },
                caption = "Adjust guide times if program listings are offset from the live stream.",
            )
        }
        item(key = "iptv_epg_refresh_hours") {
            SettingsValueRow(
                label = "Refresh guide interval",
                value = "Every ${state.settings.epgRefreshHours} hours",
                onClick = {
                    val list = IptvSettings.EPG_REFRESH_CHOICES
                    val next = list[(list.indexOf(state.settings.epgRefreshHours) + 1) % list.size]
                    scope.launch { settingsStore.setEpgRefreshHours(next) }
                },
                caption = "How often Silo refreshes XMLTV guide data in the background.",
            )
        }
        item(key = "iptv_epg_days") {
            SettingsValueRow(
                label = "Guide days to load",
                value = "${state.settings.epgFutureDays} days",
                onClick = {
                    val list = IptvSettings.EPG_FUTURE_DAY_CHOICES
                    val next = list[(list.indexOf(state.settings.epgFutureDays) + 1) % list.size]
                    scope.launch { settingsStore.setEpgFutureDays(next) }
                },
                caption = "How many upcoming days of TV listings to store locally.",
            )
        }
        item(key = "iptv_epg_fill_missing") {
            SettingsToggleRow(
                label = "Fill in missing guide",
                checked = state.settings.fillMissingGuide,
                onCheckedChange = { scope.launch { settingsStore.setFillMissingGuide(it) } },
                caption = "Asks the provider for listings when you rest on a channel with no guide data.",
            )
        }
        state.accounts.firstOrNull()?.let { firstAcc ->
            item(key = "iptv_epg_refresh_now") {
                SettingsValueRow(
                    label = "Refresh Guide Now",
                    value = firstAcc.lastEpgSyncMs?.let { "Last ${IptvGuideTimeline.formatClockHm(it)}" } ?: "Never",
                    onClick = { viewModel.refreshEpgNow(firstAcc.id) },
                    caption = "Download the latest XMLTV guide data right now.",
                )
            }
        }

        // --- Parental Controls ---
        item(key = "iptv_hdr_parental") {
            IptvSectionHeader("Parental Controls")
        }
        item(key = "iptv_lock_adult") {
            SettingsToggleRow(
                label = "Lock adult groups",
                checked = state.settings.lockAdultGroups,
                onCheckedChange = { scope.launch { settingsStore.setLockAdultGroups(it) } },
                caption = "Require your Live TV parental PIN before opening adult channel groups.",
            )
        }
        item(key = "iptv_hide_locked") {
            SettingsToggleRow(
                label = "Hide locked channels in guide",
                checked = state.settings.hideLockedChannelsInGuide,
                onCheckedChange = { scope.launch { settingsStore.setHideLockedChannelsInGuide(it) } },
                caption = "Hide locked channel groups from the Live TV guide until unlocked.",
            )
        }
    }

    manageAccount?.let { acc ->
        TvDialog(
            title = acc.name,
            message = "Refresh channels and EPG from this provider, or remove it from this device.",
            onDismissRequest = { manageAccount = null },
            actions = listOf(
                TvDialogAction(
                    label = "Refresh Now",
                    onClick = {
                        viewModel.refreshAccountNow(acc.id)
                        manageAccount = null
                    },
                    style = TvDialogActionStyle.Primary,
                ),
                TvDialogAction(
                    label = "Remove Account",
                    onClick = {
                        viewModel.removeAccount(acc.id)
                        manageAccount = null
                    },
                    style = TvDialogActionStyle.Destructive,
                ),
                TvDialogAction(
                    label = stringResource(CommonR.string.common_cancel),
                    onClick = { manageAccount = null },
                ),
            ),
        )
    }
}

@Composable
private fun IptvSectionHeader(title: String) {
    Text(
        text = title.displayUppercase(),
        style = SettingsGroupHeaderStyle(),
        color = TheatreGlassColors.SecondaryText,
        modifier = Modifier.padding(start = 10.dp, top = 8.dp, bottom = 2.dp),
    )
}
