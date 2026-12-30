package org.siloserver.silo.android.iptv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CalendarViewWeek
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.ViewList
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import org.siloserver.silo.iptv.IptvChannel
import org.siloserver.silo.iptv.IptvGuideTimeline
import org.siloserver.silo.iptv.IptvProgram
import org.siloserver.silo.iptv.ui.IptvChannelLogoTile
import org.siloserver.silo.iptv.ui.IptvDesignTokens
import org.siloserver.silo.iptv.viewmodel.IptvFilterChip
import org.siloserver.silo.iptv.viewmodel.IptvGuideUiState
import org.siloserver.silo.iptv.viewmodel.IptvSidebarCategory

/**
 * Touch-optimized Phone / Tablet Live TV Guide sharing `silo-apple`'s visual language.
 * Downsamples logos via [IptvChannelLogoTile] and loads EPG lazily around the visible viewport.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IptvPhoneGuideScreen(
    state: IptvGuideUiState,
    programsFlow: StateFlow<Map<String, List<IptvProgram>>>,
    nowFlow: StateFlow<Long>,
    bannerFlow: StateFlow<String?>,
    bottomPadding: Dp,
    onSelectCategory: (String) -> Unit,
    onUnlockCategory: (String, String, (Boolean) -> Unit) -> Unit,
    onSetFilter: (IptvFilterChip) -> Unit,
    onShiftDay: (Int) -> Unit,
    onJumpToNow: () -> Unit,
    onVisibleRangeChanged: (Int, Int) -> Unit,
    onWatchLive: (IptvChannel, IptvProgram?) -> Unit,
    onStartOver: (IptvChannel, IptvProgram) -> Unit,
    onToggleFavorite: (IptvChannel) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    headerSwitcher: (@Composable () -> Unit)? = null,
) {
    var showTimelineGrid by remember { mutableStateOf(false) }
    var showGroupPicker by remember { mutableStateOf(false) }
    var focusGroupSearch by remember { mutableStateOf(false) }
    var pendingLockedCategory by remember { mutableStateOf<IptvSidebarCategory?>(null) }

    val selectedCategory = remember(state.sidebarCategories, state.selectedCategoryId) {
        state.sidebarCategories.firstOrNull { it.id == state.selectedCategoryId }
            ?: state.sidebarCategories.firstOrNull()
    }
    val categoryStripState = rememberLazyListState()
    LaunchedEffect(state.selectedCategoryId, state.sidebarCategories) {
        val idx = state.sidebarCategories.indexOfFirst { it.id == state.selectedCategoryId }
        if (idx >= 0) {
            runCatching { categoryStripState.animateScrollToItem(idx) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(IptvDesignTokens.BackgroundBrush)
            .statusBarsPadding(),
    ) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(IptvDesignTokens.LiveRed),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Live TV",
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onOpenSearch) {
                Icon(Icons.Rounded.Search, contentDescription = "Search channels & programs", tint = Color.White)
            }
            IconButton(onClick = { showTimelineGrid = !showTimelineGrid }) {
                Icon(
                    imageVector = if (showTimelineGrid) Icons.Rounded.ViewList else Icons.Rounded.CalendarViewWeek,
                    contentDescription = if (showTimelineGrid) "Channel list view" else "EPG timeline view",
                    tint = Color.White,
                )
            }
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, contentDescription = "Live TV Settings", tint = Color.White)
            }
        }

        headerSwitcher?.invoke()

        // IPTV Group Dropdown Bar + dedicated Group Search trigger
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(IptvDesignTokens.Surface2)
                    .border(0.75.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(12.dp))
                    .clickable {
                        focusGroupSearch = false
                        showGroupPicker = true
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val activeCat = selectedCategory
                when {
                    activeCat?.isSpecialFavorites == true ->
                        Icon(Icons.Rounded.Star, contentDescription = null, tint = IptvDesignTokens.WarningYellow, modifier = Modifier.size(16.dp))
                    activeCat?.isLocked == true ->
                        Icon(Icons.Rounded.Lock, contentDescription = null, tint = IptvDesignTokens.TextSecondary, modifier = Modifier.size(15.dp))
                    else ->
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = IptvDesignTokens.TextSecondary, modifier = Modifier.size(16.dp))
                }
                Text(
                    text = activeCat?.name ?: "All Groups",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (activeCat != null) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(IptvDesignTokens.SurfaceChip)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "${activeCat.count}",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Choose IPTV group",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }

            // Dedicated "Search Groups" button right beside the dropdown
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(IptvDesignTokens.Surface1)
                    .border(0.75.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(12.dp))
                    .clickable {
                        focusGroupSearch = true
                        showGroupPicker = true
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "Search groups",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Groups (${state.sidebarCategories.size})",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Quick-scroll category chip strip (auto-syncs with dropdown selection)
        LazyRow(
            state = categoryStripState,
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(state.sidebarCategories, key = { it.id }, contentType = { "cat_chip" }) { cat ->
                val selected = cat.id == state.selectedCategoryId
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (selected) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface1)
                        .border(
                            0.5.dp,
                            if (selected) Color.Transparent else IptvDesignTokens.BorderSubtle,
                            CircleShape,
                        )
                        .clickable {
                            if (cat.isLocked) pendingLockedCategory = cat else onSelectCategory(cat.id)
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    val fg = if (selected) IptvDesignTokens.FocusFg else Color.White
                    if (cat.isSpecialFavorites) {
                        Icon(Icons.Rounded.Star, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
                    } else if (cat.isLocked) {
                        Icon(Icons.Rounded.Lock, contentDescription = null, tint = fg, modifier = Modifier.size(13.dp))
                    }
                    Text(cat.name, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = cat.count.toString(),
                        color = fg.copy(alpha = 0.65f),
                        fontSize = 11.sp,
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Filter chips + day switcher (in timeline mode)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IptvFilterChip.entries.forEach { chip ->
                val active = state.filterChip == chip
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (active) IptvDesignTokens.SurfaceChip else IptvDesignTokens.Surface1)
                        .clickable { onSetFilter(chip) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = chip.label,
                        color = if (active) Color.White else IptvDesignTokens.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (showTimelineGrid) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(IptvDesignTokens.Surface1)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = "Previous day",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp).clickable { onShiftDay(-1) },
                    )
                    Text(
                        text = if (state.dayOffset == 0) "Today" else "${if (state.dayOffset > 0) "+" else ""}${state.dayOffset}d",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 4.dp).clickable(onClick = onJumpToNow),
                    )
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "Next day",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp).clickable { onShiftDay(1) },
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        PhoneBannerRow(bannerFlow = bannerFlow, syncMessage = state.syncStatus.statusMessage)

        if (state.visibleChannels.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(bottom = bottomPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "No channels in this category.",
                    color = IptvDesignTokens.TextTertiary,
                    fontSize = 14.sp,
                )
            }
        } else if (showTimelineGrid) {
            PhoneEpgTimelineView(
                state = state,
                programsFlow = programsFlow,
                nowFlow = nowFlow,
                bottomPadding = bottomPadding,
                onVisibleRangeChanged = onVisibleRangeChanged,
                onWatchLive = onWatchLive,
                onStartOver = onStartOver,
                modifier = Modifier.weight(1f),
            )
        } else {
            PhoneChannelListView(
                state = state,
                programsFlow = programsFlow,
                nowFlow = nowFlow,
                bottomPadding = bottomPadding,
                onVisibleRangeChanged = onVisibleRangeChanged,
                onWatchLive = onWatchLive,
                onToggleFavorite = onToggleFavorite,
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (showGroupPicker) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val searchFocusRequester = remember { FocusRequester() }
        var groupQuery by remember { mutableStateOf("") }
        LaunchedEffect(focusGroupSearch) {
            if (focusGroupSearch) {
                runCatching { searchFocusRequester.requestFocus() }
            }
        }
        val filteredGroups = remember(state.sidebarCategories, groupQuery) {
            val q = groupQuery.trim()
            if (q.isEmpty()) {
                state.sidebarCategories
            } else {
                state.sidebarCategories.filter { it.name.contains(q, ignoreCase = true) }
            }
        }
        ModalBottomSheet(
            onDismissRequest = { showGroupPicker = false },
            sheetState = sheetState,
            containerColor = Color(0xFF14161D),
            contentColor = Color.White,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.82f)
                    .padding(horizontal = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "IPTV Groups",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${filteredGroups.size} of ${state.sidebarCategories.size}",
                        color = IptvDesignTokens.TextTertiary,
                        fontSize = 12.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = groupQuery,
                    onValueChange = { groupQuery = it },
                    placeholder = { Text("Search IPTV groups…", color = IptvDesignTokens.TextTertiary) },
                    leadingIcon = {
                        Icon(Icons.Rounded.Search, contentDescription = null, tint = IptvDesignTokens.TextSecondary)
                    },
                    trailingIcon = {
                        if (groupQuery.isNotEmpty()) {
                            IconButton(onClick = { groupQuery = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear search", tint = IptvDesignTokens.TextSecondary)
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color.White.copy(alpha = 0.5f),
                        unfocusedBorderColor = IptvDesignTokens.BorderSubtle,
                        cursorColor = Color.White,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(searchFocusRequester),
                )
                Spacer(Modifier.height(10.dp))
                if (filteredGroups.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "No groups matching \"$groupQuery\"",
                            color = IptvDesignTokens.TextTertiary,
                            fontSize = 14.sp,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        items(filteredGroups, key = { it.id }, contentType = { "group_picker_row" }) { cat ->
                            val isSelected = cat.id == state.selectedCategoryId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) IptvDesignTokens.Surface2 else Color.Transparent)
                                    .clickable {
                                        showGroupPicker = false
                                        if (cat.isLocked) {
                                            pendingLockedCategory = cat
                                        } else {
                                            onSelectCategory(cat.id)
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                when {
                                    cat.isSpecialFavorites ->
                                        Icon(Icons.Rounded.Star, contentDescription = null, tint = IptvDesignTokens.WarningYellow, modifier = Modifier.size(18.dp))
                                    cat.isLocked ->
                                        Icon(Icons.Rounded.Lock, contentDescription = null, tint = IptvDesignTokens.TextTertiary, modifier = Modifier.size(16.dp))
                                    else ->
                                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = IptvDesignTokens.TextSecondary, modifier = Modifier.size(18.dp))
                                }
                                Text(
                                    text = cat.name,
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = cat.count.toString(),
                                    color = IptvDesignTokens.TextTertiary,
                                    fontSize = 12.sp,
                                )
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "Selected",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingLockedCategory?.let { locked ->
        var pin by remember { mutableStateOf("") }
        var wrong by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { pendingLockedCategory = null },
            title = { Text("Unlock ${locked.name}") },
            text = {
                Column {
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { if (it.length <= 4 && it.all(Char::isDigit)) { pin = it; wrong = false } },
                        label = { Text("4-digit PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    if (wrong) {
                        Spacer(Modifier.height(6.dp))
                        Text("Incorrect PIN", color = IptvDesignTokens.DestructiveRed, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onUnlockCategory(locked.id, pin) { ok ->
                        if (ok) pendingLockedCategory = null else wrong = true
                    }
                }) { Text("Unlock") }
            },
            dismissButton = {
                TextButton(onClick = { pendingLockedCategory = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun PhoneBannerRow(bannerFlow: StateFlow<String?>, syncMessage: String?) {
    val msg by bannerFlow.collectAsState()
    val banner = msg ?: syncMessage
    if (!banner.isNullOrBlank()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(IptvDesignTokens.Surface2)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(banner, color = Color.White, fontSize = 12.sp)
        }
    }
}

@Composable
private fun PhoneChannelListView(
    state: IptvGuideUiState,
    programsFlow: StateFlow<Map<String, List<IptvProgram>>>,
    nowFlow: StateFlow<Long>,
    bottomPadding: Dp,
    onVisibleRangeChanged: (Int, Int) -> Unit,
    onWatchLive: (IptvChannel, IptvProgram?) -> Unit,
    onToggleFavorite: (IptvChannel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val programsMap by programsFlow.collectAsState()
    val now by nowFlow.collectAsState()
    val listState = rememberLazyListState()

    LaunchedEffect(listState, state.selectedCategoryId) {
        snapshotFlow {
            val info = listState.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()?.index ?: 0
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 20
            first to last
        }
            .distinctUntilChanged()
            .collect { (first, last) -> onVisibleRangeChanged(first, last) }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomPadding + 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(
            items = state.visibleChannels,
            key = { "${it.accountId}|${it.channelKey}" },
            contentType = { "channel_card" },
        ) { ch ->
            val progs = programsMap["${ch.accountId}|${ch.channelKey}"].orEmpty()
            val liveProg = progs.firstOrNull { it.isLiveAt(now) }
            val nextProg = progs.firstOrNull { it.startUtcMs >= (liveProg?.endUtcMs ?: now) }
            val isFav = state.channelPrefs["${ch.accountId}|${ch.channelKey}"]?.isFavorite == true

            PhoneChannelRowCard(
                channel = ch,
                liveProgram = liveProg,
                nextProgram = nextProg,
                nowMs = now,
                showLogo = state.settings.showChannelLogos,
                isFavorite = isFav,
                onWatch = { onWatchLive(ch, liveProg) },
                onToggleFavorite = { onToggleFavorite(ch) },
            )
        }
    }
}

@Composable
private fun PhoneChannelRowCard(
    channel: IptvChannel,
    liveProgram: IptvProgram?,
    nextProgram: IptvProgram?,
    nowMs: Long,
    showLogo: Boolean,
    isFavorite: Boolean,
    onWatch: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(IptvDesignTokens.Surface1)
            .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(12.dp))
            .clickable(onClick = onWatch)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IptvChannelLogoTile(
            channelKey = channel.channelKey,
            channelName = channel.name,
            logoUrl = channel.logoUrl,
            showLogo = showLogo,
            tileSize = 46.dp,
            cornerRadius = 10.dp,
            decodeSizePx = 96,
            fallbackFontSize = 12.sp,
        )

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "${channel.number}",
                    color = IptvDesignTokens.TextTertiary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = channel.name,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (channel.hasArchive) {
                    Icon(
                        Icons.Rounded.History,
                        contentDescription = "Catch-up available",
                        tint = IptvDesignTokens.TextTertiary,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }

            Spacer(Modifier.height(3.dp))

            if (liveProgram != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(IptvDesignTokens.LiveRed))
                    Text(
                        text = liveProgram.title,
                        color = IptvDesignTokens.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${IptvGuideTimeline.formatDurationHuman(liveProgram.endUtcMs - nowMs)} left",
                        color = IptvDesignTokens.TextTertiary,
                        fontSize = 11.sp,
                    )
                }
                Spacer(Modifier.height(5.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.16f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(liveProgram.progressAt(nowMs))
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(Color.White),
                    )
                }
                if (nextProgram != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Next ${IptvGuideTimeline.formatClockHm(nextProgram.startUtcMs)} · ${nextProgram.title}",
                        color = IptvDesignTokens.TextTertiary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Text("Live stream · No guide data", color = IptvDesignTokens.TextTertiary, fontSize = 12.sp)
            }
        }

        IconButton(onClick = onToggleFavorite) {
            Icon(
                imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = "Toggle favourite",
                tint = if (isFavorite) IptvDesignTokens.WarningYellow else IptvDesignTokens.TextTertiary,
            )
        }
    }
}

@Composable
private fun PhoneEpgTimelineView(
    state: IptvGuideUiState,
    programsFlow: StateFlow<Map<String, List<IptvProgram>>>,
    nowFlow: StateFlow<Long>,
    bottomPadding: Dp,
    onVisibleRangeChanged: (Int, Int) -> Unit,
    onWatchLive: (IptvChannel, IptvProgram?) -> Unit,
    onStartOver: (IptvChannel, IptvProgram) -> Unit,
    modifier: Modifier = Modifier,
) {
    val programsMap by programsFlow.collectAsState()
    val now by nowFlow.collectAsState()
    val listState = rememberLazyListState()
    val hScroll = rememberScrollState()
    val density = LocalDensity.current
    val dpPerMin = 3.2f
    val channelColW = 108.dp
    val windowMinutes = ((state.windowEndMs - state.windowStartMs) / 60_000L).toInt().coerceAtLeast(60)
    val slotCount = windowMinutes / 30
    val slotW = (30 * dpPerMin).dp
    val trackW = (windowMinutes * dpPerMin).dp
    val showNow = now in state.windowStartMs..state.windowEndMs
    val nowX = (((now - state.windowStartMs) / 60_000f) * dpPerMin).dp

    LaunchedEffect(listState, state.selectedCategoryId) {
        snapshotFlow {
            val info = listState.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()?.index ?: 0
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 20
            first to last
        }
            .distinctUntilChanged()
            .collect { (first, last) -> onVisibleRangeChanged(first, last) }
    }

    LaunchedEffect(state.dayOffset, state.windowStartMs) {
        if (state.dayOffset == 0) {
            val mins = ((nowFlow.value - state.windowStartMs) / 60_000f).coerceAtLeast(0f)
            val px = with(density) { ((mins - 15f).coerceAtLeast(0f) * dpPerMin).dp.toPx() }
            hScroll.scrollTo(px.toInt())
        } else {
            hScroll.scrollTo(0)
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(channelColW + 6.dp))
            Box(modifier = Modifier.weight(1f).horizontalScroll(hScroll)) {
                Row(modifier = Modifier.width(trackW)) {
                    for (s in 0 until slotCount) {
                        val ms = state.windowStartMs + s * IptvGuideTimeline.HALF_HOUR_MS
                        Text(
                            text = IptvGuideTimeline.formatClockHm(ms),
                            color = IptvDesignTokens.TextTertiary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.width(slotW),
                        )
                    }
                }
                if (showNow) {
                    Box(
                        modifier = Modifier
                            .offset(x = (nowX - 18.dp).coerceAtLeast(0.dp))
                            .clip(CircleShape)
                            .background(IptvDesignTokens.LiveRed)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    ) {
                        Text(IptvGuideTimeline.formatClockHm(now), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = bottomPadding + 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(
                    items = state.visibleChannels,
                    key = { "tl_${it.accountId}|${it.channelKey}" },
                    contentType = { "tl_row" },
                ) { ch ->
                    val progs = programsMap["${ch.accountId}|${ch.channelKey}"].orEmpty()
                    val liveProg = progs.firstOrNull { it.isLiveAt(now) }
                    Row(
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .width(channelColW)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(8.dp))
                                .background(IptvDesignTokens.Surface1)
                                .clickable { onWatchLive(ch, liveProg) }
                                .padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IptvChannelLogoTile(
                                channelKey = ch.channelKey,
                                channelName = ch.name,
                                logoUrl = ch.logoUrl,
                                showLogo = state.settings.showChannelLogos,
                                tileSize = 26.dp,
                                cornerRadius = 6.dp,
                                decodeSizePx = 72,
                                fallbackFontSize = 9.sp,
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = ch.name,
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Box(modifier = Modifier.weight(1f).fillMaxHeight().horizontalScroll(hScroll)) {
                            Box(modifier = Modifier.width(trackW).fillMaxHeight()) {
                                if (progs.isEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .width(180.dp)
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(IptvDesignTokens.Surface1)
                                            .clickable { onWatchLive(ch, null) }
                                            .padding(8.dp),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        Text(ch.name, color = IptvDesignTokens.TextSecondary, fontSize = 12.sp, maxLines = 1)
                                    }
                                } else {
                                    for (prog in progs) {
                                        val s = maxOf(prog.startUtcMs, state.windowStartMs)
                                        val e = minOf(prog.endUtcMs, state.windowEndMs)
                                        if (e <= s) continue
                                        val x = (((s - state.windowStartMs) / 60_000f) * dpPerMin).dp
                                        val w = (((e - s) / 60_000f) * dpPerMin).dp - 4.dp
                                        if (w < 16.dp) continue
                                        val live = prog.isLiveAt(now)
                                        val past = prog.isPastAt(now)
                                        Box(
                                            modifier = Modifier
                                                .offset(x = x)
                                                .width(w)
                                                .fillMaxHeight()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(
                                                    when {
                                                        live -> IptvDesignTokens.Surface2
                                                        past -> IptvDesignTokens.SurfacePast
                                                        else -> IptvDesignTokens.Surface1
                                                    },
                                                )
                                                .clickable {
                                                    if (past && ch.hasArchive) onStartOver(ch, prog) else onWatchLive(ch, prog)
                                                }
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                        ) {
                                            Column(verticalArrangement = Arrangement.Center, modifier = Modifier.fillMaxSize()) {
                                                Text(
                                                    text = prog.title,
                                                    color = if (past) IptvDesignTokens.TextTertiary else Color.White,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = "${IptvGuideTimeline.formatClockHm(prog.startUtcMs)} – ${IptvGuideTimeline.formatClockHm(prog.endUtcMs)}",
                                                    color = IptvDesignTokens.TextTertiary,
                                                    fontSize = 10.sp,
                                                    maxLines = 1,
                                                )
                                            }
                                            if (live) {
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomStart)
                                                        .fillMaxWidth(prog.progressAt(now))
                                                        .height(2.dp)
                                                        .background(Color.White),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (showNow) {
                val scrollDp = with(density) { hScroll.value.toDp() }
                val lineX = 8.dp + channelColW + 6.dp + nowX - scrollDp
                if (lineX > channelColW + 10.dp) {
                    Box(
                        modifier = Modifier
                            .offset(x = lineX)
                            .width(1.5.dp)
                            .fillMaxHeight()
                            .background(IptvDesignTokens.LiveRed),
                    )
                }
            }
        }
    }
}
