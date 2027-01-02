package org.siloserver.silo.tv.iptv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.siloserver.silo.iptv.IptvAccount
import org.siloserver.silo.iptv.IptvAccountType
import org.siloserver.silo.iptv.IptvBufferSize
import org.siloserver.silo.iptv.IptvGuideTimeline
import org.siloserver.silo.iptv.IptvStreamFormat
import org.siloserver.silo.iptv.store.IptvSettings
import org.siloserver.silo.iptv.sync.IptvCloudSyncStatus
import org.siloserver.silo.iptv.ui.IptvDesignTokens
import org.siloserver.silo.iptv.viewmodel.IptvGuideUiState
import org.siloserver.silo.iptv.viewmodel.IptvGuideViewModel
import org.siloserver.silo.iptv.viewmodel.IptvVodViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class SettingsSection(
    val title: String,
    val icon: ImageVector,
    val badgeColor: Color,
) {
    ACCOUNTS("Accounts", Icons.Rounded.Person, IptvDesignTokens.IconAccountsBlue),
    TV_GUIDE("TV Guide", Icons.Rounded.GridOn, IptvDesignTokens.IconGuidePurple),
    CHANNELS("Channels", Icons.Rounded.List, IptvDesignTokens.IconChannelsGreen),
    PLAYBACK("Playback", Icons.Rounded.PlayArrow, IptvDesignTokens.IconPlaybackOrange),
    PARENTAL("Parental Controls", Icons.Rounded.Lock, IptvDesignTokens.IconParentalRed),
}

/**
 * Live TV Settings with reliable TV-remote D-pad scrolling & focus containment:
 * - Single focus target per row (no duplicate `.focusable().clickable()`).
 * - Fixed-size sections & forms use `verticalScroll` so every off-screen card is in the focus tree
 *   and scrolls smoothly into view on D-pad Up/Down.
 * - Long category lists (`Channels`, `Parental Controls`) use `LazyColumn` with one focusable item
 *   per row so Compose brings off-screen rows into view reliably.
 * - Explicit Right/Left pane handoff with `.focusGroup()` and `FocusDirection.Down -> Cancel`
 *   prevents D-pad scrolling from ever escaping into the sidebar or wiping active forms.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun IptvTvSettingsScreen(
    state: IptvGuideUiState,
    viewModel: IptvGuideViewModel,
    vodViewModel: IptvVodViewModel? = null,
    contentTopInset: Dp,
    onBack: () -> Unit,
) {
    var selectedSection by remember { mutableStateOf(SettingsSection.ACCOUNTS) }
    var showAddXtreamForm by remember { mutableStateOf(false) }
    var showAddM3uForm by remember { mutableStateOf(false) }
    var showPinEditor by remember { mutableStateOf(false) }
    var showCloudSyncUrlEditor by remember { mutableStateOf(false) }
    var activeLanSyncMode by remember { mutableStateOf<TvLanSyncMode?>(null) }
    val cloudState by viewModel.cloudSyncState.collectAsState()

    val sectionFocusRequesters = remember {
        SettingsSection.entries.associateWith { FocusRequester() }
    }
    val detailPaneFocusRequester = remember { FocusRequester() }
    val detailScrollState = rememberScrollState()
    val detailListState = rememberLazyListState()
    var detailFocusRequestNonce by remember { mutableIntStateOf(0) }

    val hasActiveSubForm = activeLanSyncMode != null ||
        showAddXtreamForm ||
        showAddM3uForm ||
        showPinEditor ||
        showCloudSyncUrlEditor

    fun clearForms() {
        showAddXtreamForm = false
        showAddM3uForm = false
        showPinEditor = false
        showCloudSyncUrlEditor = false
        activeLanSyncMode = null
    }

    LaunchedEffect(Unit) {
        repeat(5) {
            withFrameNanos { }
            if (runCatching { sectionFocusRequesters.getValue(selectedSection).requestFocus() }.isSuccess) {
                return@LaunchedEffect
            }
        }
    }

    // Reset detail scroll position when switching sections or opening/closing forms
    LaunchedEffect(selectedSection, hasActiveSubForm) {
        detailScrollState.scrollTo(0)
        runCatching { detailListState.scrollToItem(0) }
    }

    // Explicitly move focus into the right detail pane when requested (D-pad Right / form open)
    LaunchedEffect(detailFocusRequestNonce) {
        if (detailFocusRequestNonce <= 0) return@LaunchedEffect
        repeat(6) {
            withFrameNanos { }
            if (runCatching { detailPaneFocusRequester.requestFocus() }.isSuccess) {
                return@LaunchedEffect
            }
        }
    }

    BackHandler {
        when {
            activeLanSyncMode != null -> {
                activeLanSyncMode = null
                detailFocusRequestNonce++
            }
            showAddXtreamForm -> {
                showAddXtreamForm = false
                detailFocusRequestNonce++
            }
            showAddM3uForm -> {
                showAddM3uForm = false
                detailFocusRequestNonce++
            }
            showPinEditor -> {
                showPinEditor = false
                detailFocusRequestNonce++
            }
            showCloudSyncUrlEditor -> {
                showCloudSyncUrlEditor = false
                detailFocusRequestNonce++
            }
            else -> onBack()
        }
    }

    val scope = rememberCoroutineScope()
    val settingsStore = viewModel.repository.settingsStore

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(IptvDesignTokens.BackgroundBrush)
            .padding(top = contentTopInset, start = IptvDesignTokens.Tv.PageMargin, end = IptvDesignTokens.Tv.PageMargin),
    ) {
        // Header
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Live TV Settings",
                color = Color.White,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Xtream Codes & M3U",
                color = IptvDesignTokens.TextTertiary,
                fontSize = 11.sp,
                modifier = Modifier.padding(bottom = 3.dp),
            )
            Spacer(Modifier.weight(1f))
            IptvTvPillButton("Back to Guide", onClick = onBack)
        }

        Spacer(Modifier.height(14.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Left 5-section sidebar
            Column(
                modifier = Modifier
                    .width(220.dp)
                    .fillMaxHeight()
                    .focusGroup(),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                val activeCount = state.accounts.count { it.isActive }
                val visibleGroupsCount = state.allCategories.count { !it.isHidden }
                val totalGroupsCount = state.allCategories.size
                val lastEpg = state.accounts.mapNotNull { it.lastEpgSyncMs }.maxOrNull()

                SettingsSection.entries.forEach { sec ->
                    val subtitle = when (sec) {
                        SettingsSection.ACCOUNTS -> if (state.accounts.isEmpty()) "No provider" else "${state.accounts.size} provider · $activeCount active"
                        SettingsSection.TV_GUIDE -> if (lastEpg != null) "Updated ${IptvGuideTimeline.formatClockHm(lastEpg)}" else "Provider XMLTV"
                        SettingsSection.CHANNELS -> "$visibleGroupsCount of $totalGroupsCount groups shown"
                        SettingsSection.PLAYBACK -> "${state.settings.streamFormat.extension.uppercase()} · VOD ${if (state.settings.vodEnabled) "on" else "off"}"
                        SettingsSection.PARENTAL -> if (state.settings.lockAdultGroups) "Adult groups locked" else "Unlocked"
                    }
                    SettingsSidebarItem(
                        section = sec,
                        subtitle = subtitle,
                        selected = selectedSection == sec,
                        focusRequester = sectionFocusRequesters.getValue(sec),
                        onFocused = {
                            if (!hasActiveSubForm && selectedSection != sec) {
                                selectedSection = sec
                            }
                        },
                        onEnterDetail = {
                            if (selectedSection != sec) {
                                selectedSection = sec
                                clearForms()
                            }
                            detailFocusRequestNonce++
                        },
                        onClick = {
                            selectedSection = sec
                            clearForms()
                            detailFocusRequestNonce++
                        },
                    )
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Live TV settings apply to every IPTV account. Press Right or OK to scroll options.",
                    color = IptvDesignTokens.TextTertiary,
                    fontSize = 9.sp,
                    lineHeight = 13.sp,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }

            // Right Detail Pane with explicit focus containment so D-pad Up/Down scrolls smoothly
            // and never escapes sideways into the sidebar.
            val detailPaneModifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .focusRequester(detailPaneFocusRequester)
                .focusGroup()
                .focusProperties {
                    exit = { direction ->
                        when (direction) {
                            FocusDirection.Left -> sectionFocusRequesters.getValue(selectedSection)
                            FocusDirection.Down -> FocusRequester.Cancel
                            else -> FocusRequester.Default
                        }
                    }
                }

            val useLazyCategoryList = !hasActiveSubForm &&
                (selectedSection == SettingsSection.CHANNELS || selectedSection == SettingsSection.PARENTAL)

            if (useLazyCategoryList) {
                // LazyColumn with 1 focusable row per item so long category lists scroll smoothly with D-pad
                LazyColumn(
                    state = detailListState,
                    modifier = detailPaneModifier,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 36.dp),
                ) {
                    if (selectedSection == SettingsSection.CHANNELS) {
                        item(key = "ch_cap_display") { SettingsGroupCaption("DISPLAY") }
                        item(key = "ch_logos") {
                            SettingsStandaloneRowContainer {
                                SettingsToggleRow(
                                    title = "Show channel logos",
                                    checked = state.settings.showChannelLogos,
                                    onToggle = { scope.launch { settingsStore.setShowChannelLogos(it) } },
                                )
                            }
                        }
                        item(key = "ch_scroll") {
                            SettingsStandaloneRowContainer {
                                SettingsToggleRow(
                                    title = "Scroll long channel names",
                                    checked = state.settings.scrollLongChannelNames,
                                    onToggle = { scope.launch { settingsStore.setScrollLongChannelNames(it) } },
                                )
                            }
                        }
                        item(key = "ch_hide_no_guide") {
                            SettingsStandaloneRowContainer {
                                SettingsToggleRow(
                                    title = "Hide channels with no guide data",
                                    checked = state.settings.hideChannelsWithoutGuide,
                                    onToggle = { scope.launch { settingsStore.setHideChannelsWithoutGuide(it) } },
                                )
                            }
                        }

                        if (state.allCategories.isNotEmpty()) {
                            item(key = "ch_cap_groups") {
                                Spacer(Modifier.height(6.dp))
                                SettingsGroupCaption("VISIBLE GROUPS (SELECT TO SHOW / HIDE)")
                            }
                            items(state.allCategories, key = { "${it.accountId}|${it.categoryId}" }) { cat ->
                                SettingsStandaloneRowContainer {
                                    SettingsToggleRow(
                                        title = cat.name,
                                        checked = !cat.isHidden,
                                        onToggle = { visible ->
                                            scope.launch {
                                                viewModel.repository.setCategoryHidden(cat.accountId, cat.categoryId, !visible)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        // PARENTAL
                        item(key = "par_cap_restrictions") { SettingsGroupCaption("RESTRICTIONS") }
                        item(key = "par_lock_adult") {
                            SettingsStandaloneRowContainer {
                                SettingsToggleRow(
                                    title = "Lock adult groups",
                                    subtitle = "Requires PIN to view",
                                    checked = state.settings.lockAdultGroups,
                                    onToggle = { scope.launch { settingsStore.setLockAdultGroups(it) } },
                                )
                            }
                        }
                        item(key = "par_hide_locked") {
                            SettingsStandaloneRowContainer {
                                SettingsToggleRow(
                                    title = "Hide locked channels in guide",
                                    checked = state.settings.hideLockedChannelsInGuide,
                                    onToggle = { scope.launch { settingsStore.setHideLockedChannelsInGuide(it) } },
                                )
                            }
                        }
                        item(key = "par_change_pin") {
                            SettingsStandaloneRowContainer {
                                SettingsValueRow(
                                    title = "Change PIN",
                                    value = if (state.settings.hasParentalPin) "Set" else "Not set",
                                    onClick = {
                                        showPinEditor = true
                                        detailFocusRequestNonce++
                                    },
                                )
                            }
                        }

                        val adultOrLocked = state.allCategories.filter { it.isAdult || it.isLocked }
                        if (adultOrLocked.isNotEmpty()) {
                            item(key = "par_cap_locked") {
                                Spacer(Modifier.height(6.dp))
                                SettingsGroupCaption("LOCKED GROUPS (${adultOrLocked.size})")
                            }
                            items(adultOrLocked, key = { "lock_${it.accountId}|${it.categoryId}" }) { cat ->
                                SettingsStandaloneRowContainer {
                                    SettingsToggleRow(
                                        title = cat.name,
                                        checked = cat.isLocked,
                                        onToggle = { locked ->
                                            scope.launch {
                                                viewModel.repository.setCategoryLocked(cat.accountId, cat.categoryId, locked)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                // Full verticalScroll Column keeps every row/card in the focus tree at all times
                // so D-pad Up/Down scrolls smoothly from top to bottom with zero off-screen stalls.
                Column(
                    modifier = detailPaneModifier
                        .verticalScroll(detailScrollState)
                        .padding(bottom = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when {
                        activeLanSyncMode != null -> {
                            IptvTvLanSyncCard(
                                mode = activeLanSyncMode!!,
                                siloAccountLabel = state.activeSiloAccount.displayLabel,
                                viewModel = viewModel,
                                onDone = {
                                    activeLanSyncMode = null
                                    detailFocusRequestNonce++
                                },
                            )
                        }

                        showAddXtreamForm -> {
                            AddXtreamAccountCard(
                                initialVodEnabled = state.settings.vodEnabled,
                                onCancel = {
                                    showAddXtreamForm = false
                                    detailFocusRequestNonce++
                                },
                                onSubmit = { name, url, user, pass, epg, includeVod, onResult ->
                                    scope.launch {
                                        settingsStore.setVodEnabled(includeVod)
                                        viewModel.addXtreamAccount(name, url, user, pass, epg) { res ->
                                            onResult(res.exceptionOrNull()?.message)
                                            if (res.isSuccess) {
                                                if (includeVod) vodViewModel?.refreshVodCatalogNow()
                                                showAddXtreamForm = false
                                                detailFocusRequestNonce++
                                            }
                                        }
                                    }
                                },
                            )
                        }

                        showAddM3uForm -> {
                            AddM3uAccountCard(
                                initialVodEnabled = state.settings.vodEnabled,
                                onCancel = {
                                    showAddM3uForm = false
                                    detailFocusRequestNonce++
                                },
                                onSubmit = { name, url, epg, includeVod, onResult ->
                                    scope.launch {
                                        settingsStore.setVodEnabled(includeVod)
                                        viewModel.addM3uAccount(name, url, epg) { res ->
                                            onResult(res.exceptionOrNull()?.message)
                                            if (res.isSuccess) {
                                                if (includeVod) vodViewModel?.refreshVodCatalogNow()
                                                showAddM3uForm = false
                                                detailFocusRequestNonce++
                                            }
                                        }
                                    }
                                },
                            )
                        }

                        showPinEditor -> {
                            ParentalPinEditorCard(
                                hasExistingPin = state.settings.hasParentalPin,
                                onSavePin = { pin ->
                                    scope.launch {
                                        settingsStore.setParentalPin(pin)
                                        viewModel.showBanner(if (pin.isNullOrBlank()) "PIN cleared" else "Parental PIN saved")
                                        showPinEditor = false
                                        detailFocusRequestNonce++
                                    }
                                },
                                onCancel = {
                                    showPinEditor = false
                                    detailFocusRequestNonce++
                                },
                            )
                        }

                        showCloudSyncUrlEditor -> {
                            TvCloudSyncUrlEditorCard(
                                currentUrl = state.settings.cloudSyncCustomUrl,
                                onSave = { newUrl ->
                                    scope.launch {
                                        settingsStore.setCloudSyncCustomUrl(newUrl)
                                        showCloudSyncUrlEditor = false
                                        viewModel.syncCloudNow()
                                        detailFocusRequestNonce++
                                    }
                                },
                                onCancel = {
                                    showCloudSyncUrlEditor = false
                                    detailFocusRequestNonce++
                                },
                            )
                        }

                        selectedSection == SettingsSection.ACCOUNTS -> {
                            if (state.activeSiloAccount.displayLabel.isNotBlank()) {
                                Text(
                                    text = "IPTV providers are saved with your Silo account (${state.activeSiloAccount.displayLabel}) and persist across sign-out & sign-in.",
                                    color = IptvDesignTokens.TextTertiary,
                                    fontSize = 10.sp,
                                    modifier = Modifier.padding(horizontal = 4.dp),
                                )
                            }

                            state.accounts.forEach { acc ->
                                val chCount = state.allCategories.filter { it.accountId == acc.id }.size
                                val totalCh = state.visibleChannels.count { it.accountId == acc.id }
                                AccountProviderCard(
                                    account = acc,
                                    channelCount = totalCh,
                                    groupCount = chCount,
                                    isSyncing = acc.id in state.syncStatus.syncingAccountIds,
                                    onRefresh = { viewModel.refreshAccountNow(acc.id) },
                                    onRemove = { viewModel.removeAccount(acc.id) },
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                DashedAddButton(
                                    label = "Add Xtream Account",
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        showAddXtreamForm = true
                                        detailFocusRequestNonce++
                                    },
                                )
                                DashedAddButton(
                                    label = "Add M3U Playlist",
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        showAddM3uForm = true
                                        detailFocusRequestNonce++
                                    },
                                )
                            }

                            val hasBaked = viewModel.cloudSyncClient?.hasBakedDefaultUrl == true
                            SettingsGroupCaption("CLOUD SYNC")
                            SettingsCard {
                                SettingsToggleRow(
                                    title = "Auto-sync IPTV across devices",
                                    subtitle = "Encrypts & syncs your IPTV providers and favorites across devices using your Silo login",
                                    checked = state.settings.cloudSyncEnabled,
                                    onToggle = { enabled ->
                                        scope.launch {
                                            settingsStore.setCloudSyncEnabled(enabled)
                                            if (enabled) viewModel.syncCloudNow()
                                        }
                                    },
                                )
                                SettingsValueRow(
                                    title = "Sync Now",
                                    subtitle = when (cloudState.status) {
                                        IptvCloudSyncStatus.SYNCING -> "Syncing encrypted vault…"
                                        IptvCloudSyncStatus.SYNCED -> cloudState.message ?: "Synced"
                                        IptvCloudSyncStatus.ERROR -> cloudState.message ?: "Sync failed"
                                        IptvCloudSyncStatus.NOT_CONFIGURED -> if (hasBaked) "Cloud sync unavailable" else "Not configured yet"
                                        IptvCloudSyncStatus.IDLE -> "Ready"
                                    },
                                    value = if (cloudState.status == IptvCloudSyncStatus.SYNCING) "Syncing…" else "Sync",
                                    onClick = { viewModel.syncCloudNow() },
                                )
                                if (!hasBaked) {
                                    SettingsValueRow(
                                        title = "Sync Server URL",
                                        subtitle = "Enter your sync server URL or leave blank for <Silo Server>/api/iptv-sync",
                                        value = state.settings.cloudSyncCustomUrl.ifBlank { "Auto" },
                                        onClick = {
                                            showCloudSyncUrlEditor = true
                                            detailFocusRequestNonce++
                                        },
                                    )
                                }
                            }

                            SettingsGroupCaption("PHONE SYNC & ENCRYPTED BACKUP (WI-FI)")
                            SettingsCard {
                                SettingsValueRow(
                                    title = "Receive from Phone (Wi-Fi)",
                                    subtitle = "Show QR code & PIN to transfer credentials or restore a backup from your phone",
                                    value = "Open QR",
                                    onClick = {
                                        activeLanSyncMode = TvLanSyncMode.RECEIVE_FROM_PHONE
                                        detailFocusRequestNonce++
                                    },
                                )
                                if (state.accounts.isNotEmpty()) {
                                    SettingsValueRow(
                                        title = "Export Encrypted Backup to Phone",
                                        subtitle = "Download an AES-256 encrypted .silo-iptv backup to your phone over Wi-Fi",
                                        value = "Open QR",
                                        onClick = {
                                            activeLanSyncMode = TvLanSyncMode.BACKUP_TO_PHONE
                                            detailFocusRequestNonce++
                                        },
                                    )
                                }
                            }

                            SettingsGroupCaption("CONNECTION")
                            SettingsCard {
                                SettingsToggleRow(
                                    title = "Sync channels on launch",
                                    checked = state.settings.syncOnLaunch,
                                    onToggle = { scope.launch { settingsStore.setSyncOnLaunch(it) } },
                                )
                                SettingsValueRow(
                                    title = "User agent",
                                    value = state.settings.userAgent,
                                    onClick = {
                                        val presets = listOf("Silo/1.0", "IPTVSmartersPro", "TiviMate/4.7.0", "VLC/3.0.20")
                                        val next = presets[(presets.indexOf(state.settings.userAgent) + 1) % presets.size]
                                        scope.launch { settingsStore.setUserAgent(next) }
                                    },
                                )
                                SettingsValueRow(
                                    title = "Requests in the last 24 h",
                                    value = state.requestsLast24h.toString(),
                                    onClick = {},
                                )
                            }
                        }

                        selectedSection == SettingsSection.TV_GUIDE -> {
                            SettingsGroupCaption("SOURCE & SCHEDULE")
                            SettingsCard {
                                SettingsValueRow(
                                    title = "Time shift",
                                    subtitle = "Use if listings look offset from the stream",
                                    value = "${if (state.settings.epgTimeOffsetMinutes >= 0) "+" else ""}${state.settings.epgTimeOffsetMinutes / 60} h",
                                    onClick = {
                                        val nextH = ((state.settings.epgTimeOffsetMinutes / 60 + 1 + 12) % 25) - 12
                                        scope.launch { settingsStore.setEpgTimeOffsetMinutes(nextH * 60) }
                                    },
                                )
                                SettingsValueRow(
                                    title = "Refresh guide",
                                    value = "Every ${state.settings.epgRefreshHours} hours",
                                    onClick = {
                                        val list = IptvSettings.EPG_REFRESH_CHOICES
                                        val next = list[(list.indexOf(state.settings.epgRefreshHours) + 1) % list.size]
                                        scope.launch { settingsStore.setEpgRefreshHours(next) }
                                    },
                                )
                                SettingsValueRow(
                                    title = "Days to load",
                                    value = "${state.settings.epgFutureDays} days",
                                    onClick = {
                                        val list = IptvSettings.EPG_FUTURE_DAY_CHOICES
                                        val next = list[(list.indexOf(state.settings.epgFutureDays) + 1) % list.size]
                                        scope.launch { settingsStore.setEpgFutureDays(next) }
                                    },
                                )
                                SettingsToggleRow(
                                    title = "Fill in missing guide",
                                    subtitle = "Asks the provider for a channel with no listings when you rest on it",
                                    checked = state.settings.fillMissingGuide,
                                    onToggle = { scope.launch { settingsStore.setFillMissingGuide(it) } },
                                )
                                val firstAcc = state.accounts.firstOrNull()
                                if (firstAcc != null) {
                                    SettingsValueRow(
                                        title = "Refresh Guide Now",
                                        value = firstAcc.lastEpgSyncMs?.let { "Last ${IptvGuideTimeline.formatClockHm(it)}" } ?: "Never",
                                        onClick = { viewModel.refreshEpgNow(firstAcc.id) },
                                    )
                                }
                            }

                            SettingsGroupCaption("DISPLAY")
                            SettingsCard {
                                SettingsToggleRow(
                                    title = "Live preview",
                                    subtitle = "Shows channel artwork and live status in the hero card",
                                    checked = state.settings.livePreviewEnabled,
                                    onToggle = { scope.launch { settingsStore.setLivePreviewEnabled(it) } },
                                )
                            }
                        }

                        selectedSection == SettingsSection.PLAYBACK -> {
                            SettingsGroupCaption("STREAM")
                            SettingsCard {
                                SettingsValueRow(
                                    title = "Stream format",
                                    subtitle = "MPEG-TS has the shortest delay behind live; channels requiring HLS switch automatically",
                                    value = state.settings.streamFormat.displayLabel,
                                    onClick = {
                                        val next = if (state.settings.streamFormat == IptvStreamFormat.MPEG_TS) {
                                            IptvStreamFormat.HLS
                                        } else {
                                            IptvStreamFormat.MPEG_TS
                                        }
                                        scope.launch { settingsStore.setStreamFormat(next) }
                                    },
                                )
                                SettingsValueRow(
                                    title = "Buffer size",
                                    subtitle = "Fast Zap for instant channel switching; Large for unsteady networks",
                                    value = state.settings.bufferSize.label,
                                    onClick = {
                                        val all = IptvBufferSize.entries
                                        val next = all[(all.indexOf(state.settings.bufferSize) + 1) % all.size]
                                        scope.launch { settingsStore.setBufferSize(next) }
                                    },
                                )
                                SettingsToggleRow(
                                    title = "Auto-reconnect",
                                    subtitle = "Retry automatically if the stream drops",
                                    checked = state.settings.autoReconnect,
                                    onToggle = { scope.launch { settingsStore.setAutoReconnect(it) } },
                                )
                            }

                            SettingsGroupCaption("FEATURES")
                            SettingsCard {
                                SettingsToggleRow(
                                    title = "Show IPTV Movies & Series",
                                    subtitle = "Adds a Live TV | Movies | Series switcher inside Live TV (Xtream & M3U VOD)",
                                    checked = state.settings.vodEnabled,
                                    onToggle = { enabled ->
                                        scope.launch { settingsStore.setVodEnabled(enabled) }
                                    },
                                )
                                if (state.settings.vodEnabled) {
                                    val vodState = vodViewModel?.uiState?.collectAsState()?.value
                                    SettingsValueRow(
                                        title = "Refresh Movies & Series catalog",
                                        subtitle = "Sync VOD library from your active IPTV provider",
                                        value = if (vodState?.isSyncing == true) (vodState.syncMessage ?: "Syncing…") else "Sync now",
                                        onClick = {
                                            if (vodState?.isSyncing != true) {
                                                vodViewModel?.refreshVodCatalogNow()
                                            }
                                        },
                                    )
                                }
                                SettingsToggleRow(
                                    title = "Start Over & catch-up",
                                    subtitle = "On channels that support provider archive",
                                    checked = state.settings.catchUpEnabled,
                                    onToggle = { scope.launch { settingsStore.setCatchUpEnabled(it) } },
                                )
                                SettingsToggleRow(
                                    title = "Show Playback Stats HUD by default",
                                    checked = state.settings.showStatsHudByDefault,
                                    onToggle = { scope.launch { settingsStore.setShowStatsHudByDefault(it) } },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvCloudSyncUrlEditorCard(
    currentUrl: String,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var draft by remember(currentUrl) { mutableStateOf(currentUrl) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(IptvDesignTokens.Surface1)
            .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Cloud Sync Server URL", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(
            "Leave blank to use automatic Cloud Sync or enter your custom sync server URL.",
            color = IptvDesignTokens.TextSecondary,
            fontSize = 11.sp,
        )
        TvInputField(
            label = "Cloud Sync URL (optional)",
            value = draft,
            placeholder = "https://your-sync-server.example",
            onValueChange = { draft = it },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IptvTvPillButton("Save & Sync", emphasized = true) { onSave(draft) }
            IptvTvPillButton("Use Auto") { onSave("") }
            IptvTvPillButton("Cancel") { onCancel() }
        }
    }
}

/**
 * Full-screen onboarding card shown when the user opens Live TV with no IPTV accounts yet.
 * Scrollable so Xtream/M3U forms and buttons never clip on 1080p TV screens.
 */
@Composable
fun IptvTvEmptyOnboardingScreen(
    contentTopInset: Dp,
    viewModel: IptvGuideViewModel,
    vodViewModel: IptvVodViewModel? = null,
    focusRequest: Int = 0,
    onInitialContentFocus: () -> Unit = {},
    onRequestTopMenuFocus: () -> Unit,
) {
    var mode by remember { mutableStateOf<IptvAccountType?>(null) } // null = Phone Wi-Fi Sync (recommended on TV)
    val state by viewModel.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    val firstFocusRequester = remember { FocusRequester() }
    val scrollState = rememberScrollState()

    LaunchedEffect(focusRequest) {
        repeat(5) {
            withFrameNanos { }
            if (runCatching { firstFocusRequester.requestFocus() }.isSuccess) {
                onInitialContentFocus()
                return@LaunchedEffect
            }
        }
    }

    LaunchedEffect(mode) {
        scrollState.scrollTo(0)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(IptvDesignTokens.BackgroundBrush)
            .padding(top = contentTopInset, start = IptvDesignTokens.Tv.PageMargin, end = IptvDesignTokens.Tv.PageMargin),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp) {
                    onRequestTopMenuFocus()
                    true
                } else {
                    false
                }
            },
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(IptvDesignTokens.LiveRed),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Tv, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
            Column {
                Text("Set up Live TV", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Sync from your phone over Wi-Fi (fastest), or enter an Xtream Codes / M3U login.",
                    color = IptvDesignTokens.TextSecondary,
                    fontSize = 11.sp,
                )
            }
            Spacer(Modifier.weight(1f))
            IptvTvPillButton(
                label = "Sync from Phone",
                emphasized = mode == null,
                focusRequester = firstFocusRequester,
            ) { mode = null }
            IptvTvPillButton("Xtream Codes", emphasized = mode == IptvAccountType.XTREAM) { mode = IptvAccountType.XTREAM }
            IptvTvPillButton("M3U Playlist", emphasized = mode == IptvAccountType.M3U) { mode = IptvAccountType.M3U }
        }

        Spacer(Modifier.height(14.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(scrollState)
                .padding(bottom = 28.dp),
        ) {
            when (mode) {
                null -> {
                    IptvTvLanSyncCard(
                        mode = TvLanSyncMode.RECEIVE_FROM_PHONE,
                        siloAccountLabel = state.activeSiloAccount.displayLabel,
                        viewModel = viewModel,
                        onDone = onRequestTopMenuFocus,
                    )
                }
                IptvAccountType.XTREAM -> {
                    AddXtreamAccountCard(
                        initialVodEnabled = state.settings.vodEnabled,
                        onCancel = onRequestTopMenuFocus,
                        onSubmit = { name, url, user, pass, epg, includeVod, onResult ->
                            scope.launch {
                                viewModel.repository.settingsStore.setVodEnabled(includeVod)
                                viewModel.addXtreamAccount(name, url, user, pass, epg) { res ->
                                    onResult(res.exceptionOrNull()?.message)
                                    if (res.isSuccess && includeVod) {
                                        vodViewModel?.refreshVodCatalogNow()
                                    }
                                }
                            }
                        },
                    )
                }
                IptvAccountType.M3U -> {
                    AddM3uAccountCard(
                        initialVodEnabled = state.settings.vodEnabled,
                        onCancel = onRequestTopMenuFocus,
                        onSubmit = { name, url, epg, includeVod, onResult ->
                            scope.launch {
                                viewModel.repository.settingsStore.setVodEnabled(includeVod)
                                viewModel.addM3uAccount(name, url, epg) { res ->
                                    onResult(res.exceptionOrNull()?.message)
                                    if (res.isSuccess && includeVod) {
                                        vodViewModel?.refreshVodCatalogNow()
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSidebarItem(
    section: SettingsSection,
    subtitle: String,
    selected: Boolean,
    focusRequester: FocusRequester? = null,
    onFocused: () -> Unit,
    onEnterDetail: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> IptvDesignTokens.FocusBg
        selected -> IptvDesignTokens.Surface2
        else -> Color.Transparent
    }
    val fg = if (focused) IptvDesignTokens.FocusFg else Color.White

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IptvDesignTokens.Tv.SettingsRowHeight)
            .clip(RoundedCornerShape(IptvDesignTokens.Tv.SettingsRadius))
            .background(bg)
            .then(if (focused) Modifier.border(1.5.dp, Color.White, RoundedCornerShape(IptvDesignTokens.Tv.SettingsRadius)) else Modifier)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionRight) {
                    onEnterDetail()
                    true
                } else {
                    false
                }
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(section.badgeColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(section.icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(section.title, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = subtitle,
                color = if (focused) IptvDesignTokens.FocusFg.copy(alpha = 0.65f) else IptvDesignTokens.TextTertiary,
                fontSize = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AccountProviderCard(
    account: IptvAccount,
    channelCount: Int,
    groupCount: Int,
    isSyncing: Boolean,
    onRefresh: () -> Unit,
    onRemove: () -> Unit,
) {
    val dateFmt = remember { SimpleDateFormat("MMM d, yyyy", Locale.getDefault()) }
    val syncFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(IptvDesignTokens.Surface1)
            .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(IptvDesignTokens.IconAccountsBlue),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Tv, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(account.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = listOfNotNull(
                        account.serverUrl.removePrefix("http://").removePrefix("https://"),
                        account.username,
                    ).joinToString(" · "),
                    color = IptvDesignTokens.TextTertiary,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(IptvDesignTokens.SuccessGreen.copy(alpha = 0.16f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = if (isSyncing) "• SYNCING" else "• ${(account.status ?: "ACTIVE").uppercase()}",
                    color = IptvDesignTokens.ActiveBadgeGreen,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccountStatTile(
                label = "EXPIRES",
                value = account.expiresAtEpochMs?.let { dateFmt.format(Date(it)) } ?: "–",
                modifier = Modifier.weight(1f),
            )
            AccountStatTile(
                label = "CONNECTIONS",
                value = if (account.maxConnections != null) "${account.activeConnections ?: 0} of ${account.maxConnections} in use" else "–",
                modifier = Modifier.weight(1f),
            )
            AccountStatTile(
                label = "CHANNELS",
                value = "$channelCount live · $groupCount groups",
                modifier = Modifier.weight(1f),
            )
            AccountStatTile(
                label = "LAST SYNC",
                value = account.lastChannelSyncMs?.let { syncFmt.format(Date(it)) } ?: "Never",
                modifier = Modifier.weight(1f),
            )
        }

        if (!account.lastError.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(account.lastError!!, color = IptvDesignTokens.DestructiveRed, fontSize = 10.sp)
        }

        Spacer(Modifier.height(10.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IptvTvPillButton(if (isSyncing) "Syncing…" else "Refresh Now", onClick = onRefresh)
            var removeFocused by remember { mutableStateOf(false) }
            Box(
                modifier = Modifier
                    .height(32.dp)
                    .clip(CircleShape)
                    .background(if (removeFocused) IptvDesignTokens.DestructiveRed else IptvDesignTokens.Surface2)
                    .then(if (removeFocused) Modifier.border(2.dp, Color.White, CircleShape) else Modifier)
                    .onFocusChanged { removeFocused = it.isFocused }
                    .clickable(onClick = onRemove)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Remove",
                    color = if (removeFocused) Color.White else IptvDesignTokens.DestructiveRed,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun AccountStatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .padding(8.dp),
    ) {
        Text(label, color = IptvDesignTokens.TextTertiary, fontSize = 8.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
        Spacer(Modifier.height(2.dp))
        Text(value, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun DashedAddButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface1)
            .border(
                width = if (focused) 2.dp else 0.75.dp,
                color = if (focused) Color.White else IptvDesignTokens.BorderSubtle,
                shape = RoundedCornerShape(10.dp),
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val fg = if (focused) IptvDesignTokens.FocusFg else Color.White
        Icon(Icons.Rounded.Add, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun AddXtreamAccountCard(
    initialVodEnabled: Boolean = false,
    onCancel: () -> Unit,
    onSubmit: (
        name: String,
        serverUrl: String,
        username: String,
        password: String,
        epgUrl: String?,
        includeVod: Boolean,
        onError: (String?) -> Unit,
    ) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var serverUrl by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var customEpg by remember { mutableStateOf("") }
    var includeVod by remember(initialVodEnabled) { mutableStateOf(initialVodEnabled) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    SettingsCard {
        Text("Add Xtream Codes Account", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        TvInputField("Display name (optional)", name, "Home Provider") { name = it }
        TvInputField("Server URL", serverUrl, "http://line.provider.tv:8080") { serverUrl = it }
        TvInputField("Username", username, "silo_user") { username = it }
        TvInputField("Password", password, "••••••••", isPassword = true) { password = it }
        TvInputField("Custom XMLTV URL (optional)", customEpg, "Leave blank to use provider xmltv.php") { customEpg = it }
        SettingsToggleRow(
            title = "Include Movies & Series (VOD)",
            subtitle = "Also load VOD catalog and show the Live TV | Movies | Series switcher",
            checked = includeVod,
            onToggle = { includeVod = it },
        )
        if (!error.isNullOrBlank()) {
            Text(error!!, color = IptvDesignTokens.DestructiveRed, fontSize = 10.sp)
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IptvTvPillButton(if (busy) "Connecting…" else "Connect & Sync", emphasized = true) {
                if (busy) return@IptvTvPillButton
                busy = true
                error = null
                onSubmit(name, serverUrl, username, password, customEpg.takeIf { it.isNotBlank() }, includeVod) { err ->
                    busy = false
                    error = err
                }
            }
            IptvTvPillButton("Cancel", onClick = onCancel)
        }
    }
}

@Composable
internal fun AddM3uAccountCard(
    initialVodEnabled: Boolean = false,
    onCancel: () -> Unit,
    onSubmit: (
        name: String,
        playlistUrl: String,
        epgUrl: String?,
        includeVod: Boolean,
        onError: (String?) -> Unit,
    ) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var playlistUrl by remember { mutableStateOf("") }
    var epgUrl by remember { mutableStateOf("") }
    var includeVod by remember(initialVodEnabled) { mutableStateOf(initialVodEnabled) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    SettingsCard {
        Text("Add M3U / M3U8 Playlist", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        TvInputField("Playlist name", name, "My IPTV Playlist") { name = it }
        TvInputField("M3U / M3U8 URL", playlistUrl, "https://example.com/playlist.m3u8") { playlistUrl = it }
        TvInputField("XMLTV EPG URL (optional)", epgUrl, "https://example.com/epg.xml.gz") { epgUrl = it }
        SettingsToggleRow(
            title = "Include Movies & Series (VOD)",
            subtitle = "Also import VOD entries from this playlist and show the Movies & Series switcher",
            checked = includeVod,
            onToggle = { includeVod = it },
        )
        if (!error.isNullOrBlank()) {
            Text(error!!, color = IptvDesignTokens.DestructiveRed, fontSize = 10.sp)
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IptvTvPillButton(if (busy) "Importing…" else "Import Playlist", emphasized = true) {
                if (busy) return@IptvTvPillButton
                busy = true
                error = null
                onSubmit(name, playlistUrl, epgUrl.takeIf { it.isNotBlank() }, includeVod) { err ->
                    busy = false
                    error = err
                }
            }
            IptvTvPillButton("Cancel", onClick = onCancel)
        }
    }
}

@Composable
private fun ParentalPinEditorCard(
    hasExistingPin: Boolean,
    onSavePin: (String?) -> Unit,
    onCancel: () -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    SettingsCard {
        Text(if (hasExistingPin) "Change Parental PIN" else "Set Parental PIN", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        TvInputField("4-digit PIN", pin, "0000", isPassword = true) { if (it.length <= 4 && it.all(Char::isDigit)) pin = it }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IptvTvPillButton("Save PIN", emphasized = true) {
                if (pin.length == 4) onSavePin(pin)
            }
            if (hasExistingPin) {
                IptvTvPillButton("Clear PIN") { onSavePin(null) }
            }
            IptvTvPillButton("Cancel", onClick = onCancel)
        }
    }
}

@Composable
private fun TvInputField(
    label: String,
    value: String,
    placeholder: String,
    isPassword: Boolean = false,
    onValueChange: (String) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, color = IptvDesignTokens.TextTertiary, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(3.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(if (focused) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.08f))
                .border(
                    width = if (focused) 1.5.dp else 0.5.dp,
                    color = if (focused) Color.White else IptvDesignTokens.BorderSubtle,
                    shape = RoundedCornerShape(8.dp),
                )
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            if (value.isEmpty()) {
                Text(placeholder, color = IptvDesignTokens.TextMuted, fontSize = 11.sp)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 11.sp),
                cursorBrush = SolidColor(Color.White),
                visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focused = it.isFocused }
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (ev.key) {
                            Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
                            Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
                            else -> false
                        }
                    },
            )
        }
    }
}

@Composable
private fun SettingsGroupCaption(text: String) {
    Text(
        text = text,
        color = IptvDesignTokens.TextTertiary,
        fontSize = 9.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.2.sp,
        modifier = Modifier.padding(start = 6.dp, top = 4.dp, bottom = 2.dp),
    )
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(IptvDesignTokens.Surface1)
            .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        content()
    }
}

@Composable
private fun SettingsStandaloneRowContainer(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(IptvDesignTokens.Surface1)
            .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        content()
    }
}

@Composable
private fun SettingsValueRow(
    title: String,
    value: String,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fg = if (focused) IptvDesignTokens.FocusFg else Color.White
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) IptvDesignTokens.FocusBg else Color.Transparent)
            .then(if (focused) Modifier.border(1.5.dp, Color.White, RoundedCornerShape(8.dp)) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    color = if (focused) IptvDesignTokens.FocusFg.copy(alpha = 0.65f) else IptvDesignTokens.TextTertiary,
                    fontSize = 9.sp,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = value,
            color = if (focused) IptvDesignTokens.FocusFg else IptvDesignTokens.TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    subtitle: String? = null,
    onToggle: (Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fg = if (focused) IptvDesignTokens.FocusFg else Color.White
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) IptvDesignTokens.FocusBg else Color.Transparent)
            .then(if (focused) Modifier.border(1.5.dp, Color.White, RoundedCornerShape(8.dp)) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable { onToggle(!checked) }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    color = if (focused) IptvDesignTokens.FocusFg.copy(alpha = 0.65f) else IptvDesignTokens.TextTertiary,
                    fontSize = 9.sp,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .width(34.dp)
                .height(18.dp)
                .clip(CircleShape)
                .background(if (checked) IptvDesignTokens.SuccessGreen else Color.White.copy(alpha = 0.22f))
                .padding(2.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(Color.White),
            )
        }
    }
}
