package org.siloserver.silo.tv.iptv

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.siloserver.silo.iptv.IptvChannel
import org.siloserver.silo.iptv.IptvGuideTimeline
import org.siloserver.silo.iptv.IptvProgram
import org.siloserver.silo.iptv.ui.IptvChannelLogoTile
import org.siloserver.silo.iptv.ui.IptvDesignTokens
import org.siloserver.silo.iptv.viewmodel.IptvGuideHero
import org.siloserver.silo.iptv.viewmodel.IptvGuideMode
import org.siloserver.silo.iptv.viewmodel.IptvGuideUiState
import org.siloserver.silo.iptv.viewmodel.IptvSidebarCategory

/**
 * 10-foot Android TV Live TV Guide modeled on `silo-apple`'s
 * `01-guide-categories-focused.png` and `02-guide-epg-focused.png`.
 *
 * Optimised for 32-bit Android TV boxes:
 * - Hero state, mode, clock, EPG map, and banner are observed in scoped child
 *   composables so D-pad focus moves NEVER recompose the EPG grid or sidebar.
 * - Sidebar/EPG slide uses GPU-only `graphicsLayer { translationX }` (zero relayout).
 * - Channel logos are downsampled explicitly via [IptvChannelLogoTile].
 */
@Composable
fun IptvTvGuideScreen(
    state: IptvGuideUiState,
    heroFlow: StateFlow<IptvGuideHero>,
    modeFlow: StateFlow<IptvGuideMode>,
    nowFlow: StateFlow<Long>,
    programsFlow: StateFlow<Map<String, List<IptvProgram>>>,
    bannerFlow: StateFlow<String?>,
    contentTopInset: Dp,
    focusRequest: Int = 0,
    onInitialContentFocus: () -> Unit = {},
    onContentUpFallbackChanged: ((((Boolean) -> Boolean)?) -> Unit)? = null,
    onSelectCategory: (String) -> Unit,
    onUnlockCategory: (String, String, (Boolean) -> Unit) -> Unit,
    onSetMode: (IptvGuideMode) -> Unit,
    onHeroFocus: (IptvChannel, IptvProgram?) -> Unit,
    onVisibleRangeChanged: (Int, Int) -> Unit,
    onWatchLive: (IptvChannel, IptvProgram?) -> Unit,
    onStartOver: (IptvChannel, IptvProgram) -> Unit,
    onToggleFavorite: (IptvChannel) -> Unit,
    onToggleReminder: (IptvChannel, IptvProgram) -> Unit,
    onCycleFilter: () -> Unit,
    onShiftDay: (Int) -> Unit,
    onJumpToNow: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestTopMenuFocus: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val horizontalScroll = rememberScrollState()
    val sidebarListState = rememberLazyListState()
    val epgListState = rememberLazyListState()
    val density = LocalDensity.current

    val mode by modeFlow.collectAsState()
    val heroPrimaryFocusRequester = remember { FocusRequester() }
    val toolbarFocusRequester = remember { FocusRequester() }
    val sidebarSelectedFocusRequester = remember { FocusRequester() }
    val gridTargetFocusRequester = remember { FocusRequester() }
    var pendingPinCategory by remember { mutableStateOf<IptvSidebarCategory?>(null) }
    var showGroupSearchDialog by remember { mutableStateOf(false) }
    var groupFilterQuery by remember { mutableStateOf("") }
    var focusTransitionNonce by remember { mutableIntStateOf(0) }
    var lastFocusedChannelIndex by remember(state.selectedCategoryId) { mutableIntStateOf(0) }

    val filteredCategories = remember(state.sidebarCategories, groupFilterQuery) {
        val q = groupFilterQuery.trim()
        if (q.isEmpty()) state.sidebarCategories else state.sidebarCategories.filter { it.name.contains(q, ignoreCase = true) }
    }
    val selectedCategoryIndex = remember(filteredCategories, state.selectedCategoryId) {
        filteredCategories.indexOfFirst { it.id == state.selectedCategoryId }.coerceAtLeast(0)
    }

    val isSidebarMode = mode == IptvGuideMode.SIDEBAR
    val shiftPx = with(density) { (IptvDesignTokens.Tv.SidebarWidth + 14.dp).toPx() }
    val epgTranslationX by animateFloatAsState(
        targetValue = if (isSidebarMode) shiftPx else 0f,
        animationSpec = IptvDesignTokens.easeTween(320),
        label = "epgTranslationX",
    )
    val epgAlpha by animateFloatAsState(
        targetValue = if (isSidebarMode) 0.48f else 1f,
        animationSpec = IptvDesignTokens.easeTween(320),
        label = "epgOpacity",
    )

    suspend fun requestFocusWithFrames(requester: FocusRequester, attempts: Int = 6): Boolean {
        repeat(attempts) {
            if (runCatching { requester.requestFocus() }.isSuccess) return true
            withFrameNanos { }
        }
        return false
    }

    // Register shell Up fallback so any unhandled Up inside Live TV returns cleanly to the top bar
    DisposableEffect(onContentUpFallbackChanged, onRequestTopMenuFocus) {
        onContentUpFallbackChanged?.invoke {
            onRequestTopMenuFocus()
            true
        }
        onDispose { onContentUpFallbackChanged?.invoke(null) }
    }

    // Frame-safe focus handoff on tab entry, shell focusRequest, mode transitions, and dialog close
    LaunchedEffect(focusRequest, mode, focusTransitionNonce, pendingPinCategory == null, !showGroupSearchDialog, state.sidebarCategories.isNotEmpty()) {
        if (pendingPinCategory != null || showGroupSearchDialog) return@LaunchedEffect
        withFrameNanos { }
        if (mode == IptvGuideMode.SIDEBAR) {
            if (filteredCategories.isNotEmpty()) {
                val targetIdx = selectedCategoryIndex.coerceIn(0, filteredCategories.lastIndex)
                runCatching { sidebarListState.scrollToItem(targetIdx) }
                withFrameNanos { }
                if (requestFocusWithFrames(sidebarSelectedFocusRequester)) {
                    onInitialContentFocus()
                }
            } else if (requestFocusWithFrames(heroPrimaryFocusRequester)) {
                onInitialContentFocus()
            }
        } else {
            if (state.visibleChannels.isNotEmpty()) {
                val targetRow = lastFocusedChannelIndex.coerceIn(0, state.visibleChannels.lastIndex)
                runCatching { epgListState.scrollToItem(targetRow) }
                withFrameNanos { }
                if (requestFocusWithFrames(gridTargetFocusRequester)) {
                    onInitialContentFocus()
                }
            } else if (requestFocusWithFrames(toolbarFocusRequester)) {
                onInitialContentFocus()
            }
        }
    }

    // Scroll timeline to current time on open or day switch
    LaunchedEffect(state.dayOffset, state.windowStartMs) {
        if (state.dayOffset == 0) {
            val minutesFromStart = ((nowFlow.value - state.windowStartMs) / 60_000f).coerceAtLeast(0f)
            val targetPx = with(density) { ((minutesFromStart - 25f).coerceAtLeast(0f) * IptvDesignTokens.Tv.DpPerMinute).dp.toPx() }
            horizontalScroll.scrollTo(targetPx.toInt())
        } else {
            horizontalScroll.scrollTo(0)
        }
    }

    BackHandler(enabled = !isSidebarMode && pendingPinCategory == null && !showGroupSearchDialog) {
        onSetMode(IptvGuideMode.SIDEBAR)
        focusTransitionNonce++
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(IptvDesignTokens.BackgroundBrush),
    ) {
        // Scoped hero glow layer (only recomposes when hero channel changes)
        IptvHeroGlowLayer(heroFlow = heroFlow)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = contentTopInset),
        ) {
            // --- Top Hero Banner (scoped to heroFlow + nowFlow) ---
            IptvGuideHeroSection(
                heroFlow = heroFlow,
                nowFlow = nowFlow,
                catchUpEnabled = state.settings.catchUpEnabled,
                showChannelLogos = state.settings.showChannelLogos,
                primaryFocusRequester = heroPrimaryFocusRequester,
                onWatchLive = onWatchLive,
                onStartOver = onStartOver,
                onToggleFavorite = onToggleFavorite,
                onToggleReminder = onToggleReminder,
                onOpenSettings = onOpenSettings,
                onMoveUpToTopMenu = onRequestTopMenuFocus,
                onMoveDownToLowerPane = {
                    focusTransitionNonce++
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = IptvDesignTokens.Tv.PageMargin),
            )

            Spacer(Modifier.height(10.dp))

            // --- Lower Split: Categories Sidebar + GPU-Translated EPG Grid ---
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = IptvDesignTokens.Tv.PageMargin)
                        .focusProperties { canFocus = !isSidebarMode }
                        .graphicsLayer {
                            translationX = epgTranslationX
                            alpha = epgAlpha
                        },
                ) {
                    IptvGuideToolbar(
                        state = state,
                        nowFlow = nowFlow,
                        showCategoryBackPill = !isSidebarMode,
                        firstFocusRequester = toolbarFocusRequester,
                        onMoveUpToHero = {
                            if (runCatching { heroPrimaryFocusRequester.requestFocus() }.isFailure) {
                                onRequestTopMenuFocus()
                            }
                        },
                        onMoveDownToGrid = {
                            if (state.visibleChannels.isNotEmpty()) {
                                focusTransitionNonce++
                            }
                        },
                        onBackToCategories = {
                            onSetMode(IptvGuideMode.SIDEBAR)
                            focusTransitionNonce++
                        },
                        onOpenSearch = onOpenSearch,
                        onCycleFilter = onCycleFilter,
                        onJumpToNow = {
                            onJumpToNow()
                            scope.launch {
                                val mins = ((nowFlow.value - state.windowStartMs) / 60_000f).coerceAtLeast(0f)
                                val px = with(density) { ((mins - 25f).coerceAtLeast(0f) * IptvDesignTokens.Tv.DpPerMinute).dp.toPx() }
                                horizontalScroll.animateScrollTo(px.toInt())
                            }
                        },
                        onShiftDay = onShiftDay,
                        onOpenSettings = onOpenSettings,
                    )

                    Spacer(Modifier.height(8.dp))

                    IptvEpgGrid(
                        state = state,
                        programsFlow = programsFlow,
                        nowFlow = nowFlow,
                        listState = epgListState,
                        horizontalScroll = horizontalScroll,
                        targetFocusIndex = lastFocusedChannelIndex.coerceIn(0, (state.visibleChannels.size - 1).coerceAtLeast(0)),
                        targetItemFocusRequester = gridTargetFocusRequester,
                        onVisibleRangeChanged = onVisibleRangeChanged,
                        onFocusEnteredGrid = { rowIdx ->
                            lastFocusedChannelIndex = rowIdx
                            if (modeFlow.value == IptvGuideMode.SIDEBAR) onSetMode(IptvGuideMode.GRID)
                        },
                        onUpFromFirstRow = {
                            if (runCatching { toolbarFocusRequester.requestFocus() }.isFailure) {
                                if (runCatching { heroPrimaryFocusRequester.requestFocus() }.isFailure) {
                                    onRequestTopMenuFocus()
                                }
                            }
                        },
                        onLeftFromFirstColumn = {
                            onSetMode(IptvGuideMode.SIDEBAR)
                            focusTransitionNonce++
                        },
                        onHeroFocus = onHeroFocus,
                        onWatchLive = onWatchLive,
                        onStartOver = onStartOver,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                }

                // Sliding Categories Sidebar (left)
                androidx.compose.animation.AnimatedVisibility(
                    visible = isSidebarMode,
                    enter = slideInHorizontally(IptvDesignTokens.easeTween(320)) { -it } + fadeIn(IptvDesignTokens.easeTween(240)),
                    exit = slideOutHorizontally(IptvDesignTokens.easeTween(320)) { -it } + fadeOut(IptvDesignTokens.easeTween(220)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = IptvDesignTokens.Tv.PageMargin)
                        .width(IptvDesignTokens.Tv.SidebarWidth)
                        .fillMaxHeight(),
                ) {
                    IptvCategoriesSidebar(
                        categories = filteredCategories,
                        totalCategoryCount = state.sidebarCategories.size,
                        selectedCategoryId = state.selectedCategoryId,
                        selectedIndex = selectedCategoryIndex,
                        activeFilterQuery = groupFilterQuery,
                        listState = sidebarListState,
                        selectedFocusRequester = sidebarSelectedFocusRequester,
                        onOpenGroupSearch = { showGroupSearchDialog = true },
                        onClearGroupFilter = { groupFilterQuery = "" },
                        onMoveUpToHero = {
                            if (runCatching { heroPrimaryFocusRequester.requestFocus() }.isFailure) {
                                onRequestTopMenuFocus()
                            }
                        },
                        onSelectCategory = { cat ->
                            if (cat.isLocked) {
                                pendingPinCategory = cat
                            } else {
                                onSelectCategory(cat.id)
                            }
                        },
                        onEnterGrid = {
                            if (state.visibleChannels.isNotEmpty()) {
                                onSetMode(IptvGuideMode.GRID)
                                focusTransitionNonce++
                            }
                        },
                        onOpenSettings = onOpenSettings,
                    )
                }
            }
        }

        // Scoped transient status / sync banner
        IptvBannerOverlay(
            bannerFlow = bannerFlow,
            syncStatusMessage = state.syncStatus.statusMessage,
            modifier = Modifier.align(Alignment.BottomCenter),
        )

        if (showGroupSearchDialog) {
            IptvTvGroupSearchDialog(
                categories = state.sidebarCategories,
                initialQuery = groupFilterQuery,
                onQueryChange = { groupFilterQuery = it },
                onSelectCategory = { cat ->
                    showGroupSearchDialog = false
                    if (cat.isLocked) {
                        pendingPinCategory = cat
                    } else {
                        onSelectCategory(cat.id)
                        onSetMode(IptvGuideMode.GRID)
                        focusTransitionNonce++
                    }
                },
                onDismiss = {
                    showGroupSearchDialog = false
                    focusTransitionNonce++
                },
            )
        }

        pendingPinCategory?.let { lockedCat ->
            IptvPinUnlockDialog(
                categoryName = lockedCat.name,
                onDismiss = {
                    pendingPinCategory = null
                    focusTransitionNonce++
                },
                onSubmitPin = { pin, onWrong ->
                    onUnlockCategory(lockedCat.id, pin) { ok ->
                        if (ok) {
                            pendingPinCategory = null
                            focusTransitionNonce++
                        } else {
                            onWrong()
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun IptvHeroGlowLayer(heroFlow: StateFlow<IptvGuideHero>) {
    val hero by heroFlow.collectAsState()
    val heroTint by animateColorAsState(
        targetValue = IptvDesignTokens.channelTint(hero.channel?.channelKey ?: "default"),
        animationSpec = IptvDesignTokens.easeTween(450),
        label = "heroGlowTint",
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val center = Offset(size.width * 0.80f, size.height * 0.24f)
                val radius = size.width * 0.48f
                val brush = Brush.radialGradient(
                    colors = listOf(heroTint.copy(alpha = 0.32f), Color.Transparent),
                    center = center,
                    radius = radius,
                )
                onDrawBehind {
                    drawCircle(brush = brush, radius = radius, center = center)
                }
            },
    )
}

@Composable
private fun IptvBannerOverlay(
    bannerFlow: StateFlow<String?>,
    syncStatusMessage: String?,
    modifier: Modifier = Modifier,
) {
    val msg by bannerFlow.collectAsState()
    val banner = msg ?: syncStatusMessage
    if (!banner.isNullOrBlank()) {
        Box(
            modifier = modifier
                .padding(bottom = 16.dp)
                .clip(CircleShape)
                .background(IptvDesignTokens.HudPanelBg)
                .border(0.5.dp, IptvDesignTokens.BorderSubtle, CircleShape)
                .padding(horizontal = 16.dp, vertical = 7.dp),
        ) {
            Text(text = banner, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun IptvGuideHeroSection(
    heroFlow: StateFlow<IptvGuideHero>,
    nowFlow: StateFlow<Long>,
    catchUpEnabled: Boolean,
    showChannelLogos: Boolean,
    primaryFocusRequester: FocusRequester,
    onWatchLive: (IptvChannel, IptvProgram?) -> Unit,
    onStartOver: (IptvChannel, IptvProgram) -> Unit,
    onToggleFavorite: (IptvChannel) -> Unit,
    onToggleReminder: (IptvChannel, IptvProgram) -> Unit,
    onOpenSettings: () -> Unit,
    onMoveUpToTopMenu: () -> Unit,
    onMoveDownToLowerPane: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hero by heroFlow.collectAsState()
    val now by nowFlow.collectAsState()
    val channel = hero.channel
    val program = hero.program
    val heroTint = remember(channel?.channelKey) {
        IptvDesignTokens.channelTint(channel?.channelKey ?: "default")
    }

    val isLive = program == null || program.isLiveAt(now)
    val isPast = program != null && program.isPastAt(now)
    val isUpcoming = program != null && program.isUpcomingAt(now)
    val canArchive = channel?.hasArchive == true && catchUpEnabled && program != null

    Row(
        modifier = modifier
            .height(152.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionUp -> {
                        onMoveUpToTopMenu()
                        true
                    }
                    Key.DirectionDown -> {
                        onMoveDownToLowerPane()
                        true
                    }
                    else -> false
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val (pillBg, pillText) = when {
                    isLive -> IptvDesignTokens.LiveRed to "LIVE"
                    isPast -> IptvDesignTokens.SurfaceChip to "CATCH-UP"
                    else -> IptvDesignTokens.SurfaceChip to "UP NEXT"
                }
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(pillBg)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isLive) {
                        Box(modifier = Modifier.size(5.dp).clip(CircleShape).background(Color.White))
                    }
                    Text(
                        text = pillText,
                        color = Color.White,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.9.sp,
                    )
                }
                if (channel != null) {
                    Text(
                        text = "${channel.number} · ${channel.name}",
                        color = IptvDesignTokens.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = IptvGuideTimeline.formatClockHm(now),
                    color = IptvDesignTokens.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Spacer(Modifier.height(4.dp))

            Text(
                text = program?.title ?: channel?.name ?: "Live TV",
                color = IptvDesignTokens.TextPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(4.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (program != null) {
                    val startStr = IptvGuideTimeline.formatClockHm(program.startUtcMs)
                    val endStr = IptvGuideTimeline.formatClockHm(program.endUtcMs)
                    val durStr = IptvGuideTimeline.formatDurationHuman(program.durationMs)
                    Text(
                        text = "$startStr – $endStr · $durStr",
                        color = IptvDesignTokens.TextSecondary,
                        fontSize = 11.sp,
                    )
                    if (isLive) {
                        val progress = program.progressAt(now)
                        Box(
                            modifier = Modifier
                                .width(56.dp)
                                .height(3.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.22f)),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(progress)
                                    .height(3.dp)
                                    .clip(CircleShape)
                                    .background(Color.White),
                            )
                        }
                        val leftStr = IptvGuideTimeline.formatDurationHuman(program.endUtcMs - now)
                        Text(text = "$leftStr left", color = IptvDesignTokens.TextSecondary, fontSize = 11.sp)
                    }
                } else {
                    Text(
                        text = "Live broadcast · No guide listings",
                        color = IptvDesignTokens.TextTertiary,
                        fontSize = 11.sp,
                    )
                }
                if (channel?.hasArchive == true) {
                    HeroMetaBadge("CATCH-UP")
                }
            }

            Spacer(Modifier.height(4.dp))

            Text(
                text = program?.description ?: "Select any channel or programme below to tune in immediately.",
                color = IptvDesignTokens.TextSecondary,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(8.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (channel != null) {
                    if (isPast && canArchive && program != null) {
                        IptvTvPillButton(
                            label = "Play from Start",
                            icon = Icons.Rounded.Replay,
                            emphasized = true,
                            focusRequester = primaryFocusRequester,
                            onClick = { onStartOver(channel, program) },
                        )
                    } else if (isUpcoming && program != null) {
                        IptvTvPillButton(
                            label = if (hero.hasReminder) "Reminder Set" else "Remind Me",
                            icon = if (hero.hasReminder) Icons.Rounded.NotificationsActive else Icons.Rounded.Notifications,
                            emphasized = true,
                            focusRequester = primaryFocusRequester,
                            onClick = { onToggleReminder(channel, program) },
                        )
                    } else {
                        IptvTvPillButton(
                            label = "Watch Live",
                            icon = Icons.Rounded.PlayArrow,
                            emphasized = true,
                            focusRequester = primaryFocusRequester,
                            onClick = { onWatchLive(channel, program) },
                        )
                    }

                    if (isLive && canArchive && program != null) {
                        IptvTvPillButton(
                            label = "Start Over",
                            icon = Icons.Rounded.Replay,
                            onClick = { onStartOver(channel, program) },
                        )
                    }

                    IptvTvCircleIconButton(
                        icon = if (hero.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        tint = if (hero.isFavorite) IptvDesignTokens.WarningYellow else Color.White,
                        onClick = { onToggleFavorite(channel) },
                    )
                }

                IptvTvCircleIconButton(
                    icon = Icons.Rounded.Settings,
                    focusRequester = if (channel == null) primaryFocusRequester else null,
                    onClick = onOpenSettings,
                )
            }
        }

        Spacer(Modifier.width(20.dp))

        // Right-side Preview Artwork Tile (visual only so D-pad stays on the crisp action row)
        Box(
            modifier = Modifier
                .width(IptvDesignTokens.Tv.HeroPreviewWidth)
                .height(IptvDesignTokens.Tv.HeroPreviewHeight)
                .clip(RoundedCornerShape(IptvDesignTokens.Tv.HeroPreviewRadius))
                .background(Brush.linearGradient(listOf(heroTint.copy(alpha = 0.85f), Color(0xFF0A1116))))
                .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(IptvDesignTokens.Tv.HeroPreviewRadius)),
        ) {
            if (showChannelLogos && !channel?.logoUrl.isNullOrBlank()) {
                val context = LocalContext.current
                val logoReq = remember(channel?.logoUrl) {
                    ImageRequest.Builder(context)
                        .data(channel?.logoUrl)
                        .size(192, 192)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = logoReq,
                    contentDescription = channel?.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(84.dp)
                        .alpha(0.88f),
                )
            } else {
                Text(
                    text = channel?.name?.take(3)?.uppercase() ?: "TV",
                    color = Color.White.copy(alpha = 0.25f),
                    fontSize = 36.sp,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(IptvDesignTokens.LiveRed)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(modifier = Modifier.size(4.dp).clip(CircleShape).background(Color.White))
                    Text("LIVE", color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                }
                if (channel != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text("CH ${channel.number}", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f))))
                    .padding(10.dp),
            ) {
                Text(
                    text = "NOW ON ${channel?.name?.uppercase() ?: "LIVE TV"}",
                    color = IptvDesignTokens.TextTertiary,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    maxLines = 1,
                )
                Text(
                    text = program?.title ?: channel?.name ?: "–",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (program != null && program.isLiveAt(now)) {
                    Spacer(Modifier.height(5.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.25f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(program.progressAt(now))
                                .height(2.5.dp)
                                .clip(CircleShape)
                                .background(Color.White),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroMetaBadge(label: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .border(0.5.dp, Color.White.copy(alpha = 0.3f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(
            text = label,
            color = IptvDesignTokens.TextSecondary,
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
        )
    }
}

@Composable
private fun IptvCategoriesSidebar(
    categories: List<IptvSidebarCategory>,
    totalCategoryCount: Int,
    selectedCategoryId: String,
    selectedIndex: Int,
    activeFilterQuery: String,
    listState: LazyListState,
    selectedFocusRequester: FocusRequester,
    onOpenGroupSearch: () -> Unit,
    onClearGroupFilter: () -> Unit,
    onMoveUpToHero: () -> Unit,
    onSelectCategory: (IptvSidebarCategory) -> Unit,
    onEnterGrid: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "GROUPS",
                color = IptvDesignTokens.TextTertiary,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
            )
            Text(
                text = if (activeFilterQuery.isBlank()) "$totalCategoryCount groups" else "${categories.size}/$totalCategoryCount",
                color = IptvDesignTokens.TextTertiary,
                fontSize = 9.sp,
            )
        }

        // D-pad-friendly Group Search button (replaces inline BasicTextField to prevent IME focus traps)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            var searchBtnFocused by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (searchBtnFocused) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface1)
                    .border(
                        width = if (searchBtnFocused) 1.5.dp else 0.5.dp,
                        color = if (searchBtnFocused) Color.White else IptvDesignTokens.BorderSubtle,
                        shape = RoundedCornerShape(8.dp),
                    )
                    .onFocusChanged { searchBtnFocused = it.isFocused }
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (ev.key) {
                            Key.DirectionUp -> {
                                onMoveUpToHero()
                                true
                            }
                            Key.DirectionLeft -> true
                            Key.DirectionRight -> {
                                if (activeFilterQuery.isEmpty()) {
                                    onEnterGrid()
                                    true
                                } else {
                                    false
                                }
                            }
                            else -> false
                        }
                    }
                    .focusable()
                    .clickable(onClick = onOpenGroupSearch)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = "Search groups",
                    tint = if (searchBtnFocused) IptvDesignTokens.FocusFg else IptvDesignTokens.TextSecondary,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = if (activeFilterQuery.isBlank()) "Search groups…" else "\"$activeFilterQuery\"",
                    color = if (searchBtnFocused) IptvDesignTokens.FocusFg else if (activeFilterQuery.isBlank()) IptvDesignTokens.TextSecondary else Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (activeFilterQuery.isNotEmpty()) {
                var clearFocused by remember { mutableStateOf(false) }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (clearFocused) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface2)
                        .onFocusChanged { clearFocused = it.isFocused }
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp) {
                                onMoveUpToHero()
                                true
                            } else if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionRight) {
                                onEnterGrid()
                                true
                            } else {
                                false
                            }
                        }
                        .focusable()
                        .clickable(onClick = onClearGroupFilter),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Clear filter",
                        tint = if (clearFocused) IptvDesignTokens.FocusFg else Color.White,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            itemsIndexed(categories, key = { _, c -> c.id }) { idx, cat ->
                val isSelected = cat.id == selectedCategoryId
                var isFocused by remember { mutableStateOf(false) }
                val bg = when {
                    isFocused -> IptvDesignTokens.FocusBg
                    isSelected -> IptvDesignTokens.Surface2
                    else -> Color.Transparent
                }
                val fg = if (isFocused) IptvDesignTokens.FocusFg else IptvDesignTokens.TextPrimary

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IptvDesignTokens.Tv.CategoryRowHeight)
                        .graphicsLayer {
                            val s = if (isFocused) 1.02f else 1f
                            scaleX = s
                            scaleY = s
                        }
                        .clip(RoundedCornerShape(IptvDesignTokens.Tv.CategoryRadius))
                        .background(bg)
                        .then(
                            if (isFocused) {
                                Modifier.border(1.5.dp, Color.White, RoundedCornerShape(IptvDesignTokens.Tv.CategoryRadius))
                            } else {
                                Modifier
                            },
                        )
                        .then(if (idx == selectedIndex) Modifier.focusRequester(selectedFocusRequester) else Modifier)
                        .onFocusChanged {
                            isFocused = it.isFocused
                            if (it.isFocused && !cat.isLocked) {
                                onSelectCategory(cat)
                            }
                        }
                        .onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (ev.key) {
                                Key.DirectionRight -> {
                                    if (cat.isLocked) onSelectCategory(cat) else onEnterGrid()
                                    true
                                }
                                Key.DirectionLeft -> true
                                else -> false
                            }
                        }
                        .focusable()
                        .clickable {
                            onSelectCategory(cat)
                            if (!cat.isLocked) onEnterGrid()
                        }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (cat.isSpecialFavorites) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = if (isFocused) IptvDesignTokens.FocusFg else IptvDesignTokens.TextSecondary,
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                    } else if (cat.isLocked) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = if (isFocused) IptvDesignTokens.FocusFg else IptvDesignTokens.TextTertiary,
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                    }

                    Text(
                        text = cat.name,
                        color = fg,
                        fontSize = 11.sp,
                        fontWeight = if (isFocused || isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = cat.count.toString(),
                        color = if (isFocused) IptvDesignTokens.FocusFg.copy(alpha = 0.7f) else IptvDesignTokens.TextTertiary,
                        fontSize = 10.sp,
                    )
                }
            }

            item(key = "__settings__") {
                Spacer(Modifier.height(6.dp))
                var isFocused by remember { mutableStateOf(false) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IptvDesignTokens.Tv.CategoryRowHeight)
                        .clip(RoundedCornerShape(IptvDesignTokens.Tv.CategoryRadius))
                        .background(if (isFocused) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface1)
                        .onFocusChanged { isFocused = it.isFocused }
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft) true else false
                        }
                        .focusable()
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = if (isFocused) IptvDesignTokens.FocusFg else IptvDesignTokens.TextSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Live TV Settings",
                        color = if (isFocused) IptvDesignTokens.FocusFg else IptvDesignTokens.TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun IptvGuideToolbar(
    state: IptvGuideUiState,
    nowFlow: StateFlow<Long>,
    showCategoryBackPill: Boolean,
    firstFocusRequester: FocusRequester,
    onMoveUpToHero: () -> Unit,
    onMoveDownToGrid: () -> Unit,
    onBackToCategories: () -> Unit,
    onOpenSearch: () -> Unit,
    onCycleFilter: () -> Unit,
    onJumpToNow: () -> Unit,
    onShiftDay: (Int) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val now by nowFlow.collectAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(28.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionUp -> {
                        onMoveUpToHero()
                        true
                    }
                    Key.DirectionDown -> {
                        onMoveDownToGrid()
                        true
                    }
                    else -> false
                }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showCategoryBackPill) {
            val cat = state.selectedCategory
            IptvTvToolbarPill(
                label = "${cat?.name ?: "All Channels"} · ${state.visibleChannels.size}",
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                focusRequester = firstFocusRequester,
                onClick = onBackToCategories,
            )
        }
        Spacer(Modifier.weight(1f))
        IptvTvToolbarIcon(
            icon = Icons.Rounded.Search,
            focusRequester = if (!showCategoryBackPill) firstFocusRequester else null,
            onClick = onOpenSearch,
        )
        IptvTvToolbarPill(
            label = state.filterChip.label,
            icon = Icons.Rounded.FilterList,
            onClick = onCycleFilter,
        )
        IptvTvToolbarPill(
            label = "Jump to Now",
            icon = Icons.Rounded.AccessTime,
            onClick = onJumpToNow,
        )
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(IptvDesignTokens.Surface1)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IptvTvToolbarIcon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, onClick = { onShiftDay(-1) })
            Text(
                text = IptvGuideTimeline.formatDayLabel(now, state.dayOffset),
                color = IptvDesignTokens.TextPrimary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            IptvTvToolbarIcon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, onClick = { onShiftDay(1) })
        }
        IptvTvToolbarIcon(Icons.Rounded.Settings, onClick = onOpenSettings)
    }
}

@Composable
private fun IptvEpgGrid(
    state: IptvGuideUiState,
    programsFlow: StateFlow<Map<String, List<IptvProgram>>>,
    nowFlow: StateFlow<Long>,
    listState: LazyListState,
    horizontalScroll: androidx.compose.foundation.ScrollState,
    targetFocusIndex: Int,
    targetItemFocusRequester: FocusRequester,
    onVisibleRangeChanged: (Int, Int) -> Unit,
    onFocusEnteredGrid: (Int) -> Unit,
    onUpFromFirstRow: () -> Unit,
    onLeftFromFirstColumn: () -> Unit,
    onHeroFocus: (IptvChannel, IptvProgram?) -> Unit,
    onWatchLive: (IptvChannel, IptvProgram?) -> Unit,
    onStartOver: (IptvChannel, IptvProgram) -> Unit,
    modifier: Modifier = Modifier,
) {
    val programsMap by programsFlow.collectAsState()
    val now by nowFlow.collectAsState()
    val density = LocalDensity.current

    // Report visible rows lazily so SQLite only loads EPG around the viewport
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

    val windowMinutes = ((state.windowEndMs - state.windowStartMs) / 60_000L).toInt().coerceAtLeast(60)
    val slotCount = windowMinutes / IptvDesignTokens.Tv.MinutesPerSlot
    val slotWidthDp = (IptvDesignTokens.Tv.MinutesPerSlot * IptvDesignTokens.Tv.DpPerMinute).dp
    val trackWidthDp = (windowMinutes * IptvDesignTokens.Tv.DpPerMinute).dp
    val nowOffsetMinutes = ((now - state.windowStartMs) / 60_000f)
    val showNowLine = now in state.windowStartMs..state.windowEndMs
    val nowLineXDp = (nowOffsetMinutes * IptvDesignTokens.Tv.DpPerMinute).dp

    if (state.visibleChannels.isEmpty()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text(
                text = if (state.selectedCategory?.isLocked == true) {
                    "This category is locked. Select it to enter your PIN."
                } else {
                    "No channels match this category or filter."
                },
                color = IptvDesignTokens.TextTertiary,
                fontSize = 13.sp,
            )
        }
        return
    }

    Column(modifier = modifier) {
        // Time Ruler Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(IptvDesignTokens.Tv.ChannelColumnWidth + 8.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(horizontalScroll),
            ) {
                Row(modifier = Modifier.width(trackWidthDp)) {
                    for (slot in 0 until slotCount) {
                        val slotMs = state.windowStartMs + slot * IptvGuideTimeline.HALF_HOUR_MS
                        Row(
                            modifier = Modifier.width(slotWidthDp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .height(7.dp)
                                    .background(Color.White.copy(alpha = 0.25f)),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = IptvGuideTimeline.formatClockHm(slotMs),
                                color = IptvDesignTokens.TextTertiary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                if (showNowLine) {
                    Box(
                        modifier = Modifier
                            .offset(x = (nowLineXDp - 18.dp).coerceAtLeast(0.dp))
                            .clip(CircleShape)
                            .background(IptvDesignTokens.LiveRed)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = IptvGuideTimeline.formatClockHm(now),
                            color = Color.White,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(IptvDesignTokens.Tv.RowGap),
                contentPadding = PaddingValues(bottom = 28.dp),
            ) {
                itemsIndexed(
                    items = state.visibleChannels,
                    key = { _, ch -> "${ch.accountId}|${ch.channelKey}" },
                    contentType = { _, _ -> "epg_row" },
                ) { rowIdx, channel ->
                    val progs = programsMap["${channel.accountId}|${channel.channelKey}"].orEmpty()
                    IptvEpgChannelRow(
                        channel = channel,
                        programs = progs,
                        windowStartMs = state.windowStartMs,
                        windowEndMs = state.windowEndMs,
                        nowMs = now,
                        trackWidthDp = trackWidthDp,
                        showLogos = state.settings.showChannelLogos,
                        horizontalScroll = horizontalScroll,
                        isFirstRow = rowIdx == 0,
                        rowFocusRequester = if (rowIdx == targetFocusIndex) targetItemFocusRequester else null,
                        onFocusEnteredGrid = { onFocusEnteredGrid(rowIdx) },
                        onUpFromFirstRow = onUpFromFirstRow,
                        onLeftFromFirstColumn = onLeftFromFirstColumn,
                        onHeroFocus = onHeroFocus,
                        onWatchLive = onWatchLive,
                        onStartOver = onStartOver,
                    )
                }
            }

            if (showNowLine) {
                val scrollDp = with(density) { horizontalScroll.value.toDp() }
                val lineX = IptvDesignTokens.Tv.ChannelColumnWidth + 8.dp + nowLineXDp - scrollDp
                if (lineX > IptvDesignTokens.Tv.ChannelColumnWidth + 4.dp) {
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

@Composable
private fun IptvEpgChannelRow(
    channel: IptvChannel,
    programs: List<IptvProgram>,
    windowStartMs: Long,
    windowEndMs: Long,
    nowMs: Long,
    trackWidthDp: Dp,
    showLogos: Boolean,
    horizontalScroll: androidx.compose.foundation.ScrollState,
    isFirstRow: Boolean,
    rowFocusRequester: FocusRequester?,
    onFocusEnteredGrid: () -> Unit,
    onUpFromFirstRow: () -> Unit,
    onLeftFromFirstColumn: () -> Unit,
    onHeroFocus: (IptvChannel, IptvProgram?) -> Unit,
    onWatchLive: (IptvChannel, IptvProgram?) -> Unit,
    onStartOver: (IptvChannel, IptvProgram) -> Unit,
) {
    val liveProgram = remember(programs, nowMs) { programs.firstOrNull { it.isLiveAt(nowMs) } }
    var channelFocused by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IptvDesignTokens.Tv.RowHeight)
            .onPreviewKeyEvent { ev ->
                if (isFirstRow && ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp) {
                    onUpFromFirstRow()
                    true
                } else {
                    false
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Sticky Channel Cell
        Row(
            modifier = Modifier
                .width(IptvDesignTokens.Tv.ChannelColumnWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(IptvDesignTokens.Tv.CellRadius))
                .background(if (channelFocused) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface1)
                .then(
                    if (channelFocused) {
                        Modifier.border(1.5.dp, Color.White, RoundedCornerShape(IptvDesignTokens.Tv.CellRadius))
                    } else {
                        Modifier
                    },
                )
                .then(if (rowFocusRequester != null) Modifier.focusRequester(rowFocusRequester) else Modifier)
                .onFocusChanged {
                    channelFocused = it.isFocused
                    if (it.isFocused) {
                        onFocusEnteredGrid()
                        onHeroFocus(channel, liveProgram ?: programs.firstOrNull())
                    }
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft) {
                        onLeftFromFirstColumn()
                        true
                    } else {
                        false
                    }
                }
                .focusable()
                .clickable { onWatchLive(channel, liveProgram) }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = channel.number.toString(),
                color = if (channelFocused) IptvDesignTokens.FocusFg.copy(alpha = 0.65f) else IptvDesignTokens.TextTertiary,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.width(24.dp),
            )
            IptvChannelLogoTile(
                channelKey = channel.channelKey,
                channelName = channel.name,
                logoUrl = channel.logoUrl,
                showLogo = showLogos,
                tileSize = 28.dp,
                cornerRadius = 6.dp,
                decodeSizePx = 72,
                fallbackFontSize = 8.sp,
            )
            Spacer(Modifier.width(7.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = channel.name,
                    color = if (channelFocused) IptvDesignTokens.FocusFg else IptvDesignTokens.TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (channel.hasArchive) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = null,
                            tint = if (channelFocused) IptvDesignTokens.FocusFg.copy(alpha = 0.6f) else IptvDesignTokens.TextTertiary,
                            modifier = Modifier.size(9.dp),
                        )
                        Text(
                            text = "${channel.archiveDays.coerceAtLeast(1)}d",
                            color = if (channelFocused) IptvDesignTokens.FocusFg.copy(alpha = 0.6f) else IptvDesignTokens.TextTertiary,
                            fontSize = 8.sp,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.width(8.dp))

        // Programme Track
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .horizontalScroll(horizontalScroll),
        ) {
            Box(
                modifier = Modifier
                    .width(trackWidthDp)
                    .fillMaxHeight(),
            ) {
                if (programs.isEmpty()) {
                    IptvProgramCell(
                        title = channel.name,
                        subtitle = "No programme information",
                        isLive = true,
                        isPast = false,
                        progress = 0f,
                        widthDp = 240.dp,
                        offsetXDp = 0.dp,
                        onFocused = {
                            onFocusEnteredGrid()
                            onHeroFocus(channel, null)
                        },
                        onClick = { onWatchLive(channel, null) },
                    )
                } else {
                    for (prog in programs) {
                        val clampedStart = maxOf(prog.startUtcMs, windowStartMs)
                        val clampedEnd = minOf(prog.endUtcMs, windowEndMs)
                        if (clampedEnd <= clampedStart) continue
                        val startMin = (clampedStart - windowStartMs) / 60_000f
                        val durMin = (clampedEnd - clampedStart) / 60_000f
                        val cellX = (startMin * IptvDesignTokens.Tv.DpPerMinute).dp
                        val cellW = (durMin * IptvDesignTokens.Tv.DpPerMinute).dp - IptvDesignTokens.Tv.CellGap
                        if (cellW < 14.dp) continue

                        val startedBefore = prog.startUtcMs < windowStartMs
                        val displayTitle = if (startedBefore) "‹ ${prog.title}" else prog.title
                        val startHm = IptvGuideTimeline.formatClockHm(prog.startUtcMs)
                        val endHm = IptvGuideTimeline.formatClockHm(prog.endUtcMs)
                        val subtitle = if (startedBefore) "Started $startHm – $endHm" else "$startHm – $endHm"
                        val isLive = prog.isLiveAt(nowMs)
                        val isPast = prog.isPastAt(nowMs)

                        IptvProgramCell(
                            title = displayTitle,
                            subtitle = subtitle,
                            isLive = isLive,
                            isPast = isPast,
                            progress = if (isLive) prog.progressAt(nowMs) else 0f,
                            widthDp = cellW,
                            offsetXDp = cellX,
                            onFocused = {
                                onFocusEnteredGrid()
                                onHeroFocus(channel, prog)
                            },
                            onClick = {
                                when {
                                    isPast && channel.hasArchive -> onStartOver(channel, prog)
                                    else -> onWatchLive(channel, prog)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IptvProgramCell(
    title: String,
    subtitle: String,
    isLive: Boolean,
    isPast: Boolean,
    progress: Float,
    widthDp: Dp,
    offsetXDp: Dp,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> IptvDesignTokens.FocusBg
        isLive -> IptvDesignTokens.Surface2
        isPast -> IptvDesignTokens.SurfacePast
        else -> IptvDesignTokens.Surface1
    }
    val titleColor = when {
        focused -> IptvDesignTokens.FocusFg
        isPast -> IptvDesignTokens.TextTertiary
        else -> IptvDesignTokens.TextPrimary
    }
    val subColor = when {
        focused -> IptvDesignTokens.FocusFg.copy(alpha = 0.65f)
        else -> IptvDesignTokens.TextTertiary
    }

    Box(
        modifier = Modifier
            .offset(x = offsetXDp)
            .width(widthDp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(IptvDesignTokens.Tv.CellRadius))
            .background(bg)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .focusable()
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 9.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = title,
                color = titleColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = subColor,
                fontSize = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isLive && progress > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(progress)
                    .height(2.dp)
                    .background(if (focused) IptvDesignTokens.FocusFg else Color.White.copy(alpha = 0.7f)),
            )
        }
    }
}

@Composable
internal fun IptvTvPillButton(
    label: String,
    icon: ImageVector? = null,
    emphasized: Boolean = false,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> IptvDesignTokens.FocusBg
        emphasized -> Color.White.copy(alpha = 0.88f)
        else -> IptvDesignTokens.Surface2
    }
    val fg = if (focused || emphasized) IptvDesignTokens.FocusFg else Color.White

    Row(
        modifier = Modifier
            .height(30.dp)
            .graphicsLayer {
                val s = if (focused) 1.05f else 1f
                scaleX = s
                scaleY = s
            }
            .clip(CircleShape)
            .background(bg)
            .then(
                if (focused) Modifier.border(2.dp, Color.White, CircleShape) else Modifier,
            )
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
        }
        Text(text = label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun IptvTvCircleIconButton(
    icon: ImageVector,
    tint: Color = Color.White,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(30.dp)
            .graphicsLayer {
                val s = if (focused) 1.08f else 1f
                scaleX = s
                scaleY = s
            }
            .clip(CircleShape)
            .background(if (focused) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface2)
            .then(if (focused) Modifier.border(2.dp, Color.White, CircleShape) else Modifier)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (focused) IptvDesignTokens.FocusFg else tint,
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
private fun IptvTvToolbarPill(
    label: String,
    icon: ImageVector? = null,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .height(26.dp)
            .clip(CircleShape)
            .background(if (focused) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface1)
            .then(if (focused) Modifier.border(1.5.dp, Color.White, CircleShape) else Modifier)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val fg = if (focused) IptvDesignTokens.FocusFg else IptvDesignTokens.TextPrimary
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, tint = fg, modifier = Modifier.size(12.dp))
        }
        Text(text = label, color = fg, fontSize = 10.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun IptvTvToolbarIcon(
    icon: ImageVector,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(if (focused) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface1)
            .then(if (focused) Modifier.border(1.5.dp, Color.White, CircleShape) else Modifier)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (focused) IptvDesignTokens.FocusFg else IptvDesignTokens.TextPrimary,
            modifier = Modifier.size(13.dp),
        )
    }
}

/**
 * TV-remote-native Group Search modal using a compact single-row D-pad keyboard
 * and filtered IPTV category list (avoids inline BasicTextField focus traps).
 */
@Composable
private fun IptvTvGroupSearchDialog(
    categories: List<IptvSidebarCategory>,
    initialQuery: String,
    onQueryChange: (String) -> Unit,
    onSelectCategory: (IptvSidebarCategory) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember(initialQuery) { mutableStateOf(initialQuery) }
    var numericMode by remember { mutableStateOf(false) }
    val firstKeyFocusRequester = remember { FocusRequester() }

    val filtered = remember(categories, query) {
        val q = query.trim()
        if (q.isEmpty()) categories else categories.filter { it.name.contains(q, ignoreCase = true) }
    }

    BackHandler(onBack = onDismiss)

    LaunchedEffect(Unit) {
        repeat(4) {
            withFrameNanos { }
            if (runCatching { firstKeyFocusRequester.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.78f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.74f)
                .fillMaxHeight(0.80f)
                .clip(RoundedCornerShape(18.dp))
                .background(IptvDesignTokens.MenuPanelBg)
                .border(0.75.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(18.dp))
                .padding(20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = IptvDesignTokens.TextSecondary, modifier = Modifier.size(18.dp))
                Text(
                    text = query.ifEmpty { "Search IPTV groups…" },
                    color = if (query.isEmpty()) IptvDesignTokens.TextTertiary else Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${filtered.size} / ${categories.size}",
                    color = IptvDesignTokens.TextTertiary,
                    fontSize = 11.sp,
                )
                IptvTvPillButton("Clear") {
                    query = ""
                    onQueryChange("")
                }
                IptvTvPillButton("Done", emphasized = true, onClick = onDismiss)
            }

            Spacer(Modifier.height(10.dp))

            val keys = if (numericMode) {
                listOf("ABC", "SPACE") + ('0'..'9').map { it.toString() }
            } else {
                listOf("123", "SPACE") + ('a'..'z').map { it.toString() }
            }
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(keys) { key ->
                    var focused by remember { mutableStateOf(false) }
                    Box(
                        modifier = Modifier
                            .height(28.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (focused) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface1)
                            .then(if (key == "a" || (numericMode && key == "0")) Modifier.focusRequester(firstKeyFocusRequester) else Modifier)
                            .onFocusChanged { focused = it.isFocused }
                            .focusable()
                            .clickable {
                                when (key) {
                                    "123" -> numericMode = true
                                    "ABC" -> numericMode = false
                                    "SPACE" -> {
                                        query = "$query "
                                        onQueryChange(query)
                                    }
                                    else -> {
                                        query += key
                                        onQueryChange(query)
                                    }
                                }
                            }
                            .padding(horizontal = if (key.length > 1) 9.dp else 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = key,
                            color = if (focused) IptvDesignTokens.FocusFg else Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                item {
                    var focused by remember { mutableStateOf(false) }
                    Box(
                        modifier = Modifier
                            .height(28.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (focused) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface2)
                            .onFocusChanged { focused = it.isFocused }
                            .focusable()
                            .clickable {
                                if (query.isNotEmpty()) {
                                    query = query.dropLast(1)
                                    onQueryChange(query)
                                }
                            }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Backspace,
                            contentDescription = "Backspace",
                            tint = if (focused) IptvDesignTokens.FocusFg else Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Box(modifier = Modifier.fillMaxWidth().height(0.5.dp).background(IptvDesignTokens.BorderSubtle))
            Spacer(Modifier.height(8.dp))

            if (filtered.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("No groups matching \"$query\".", color = IptvDesignTokens.TextTertiary, fontSize = 12.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    items(filtered, key = { it.id }) { cat ->
                        var focused by remember { mutableStateOf(false) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (focused) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface1)
                                .onFocusChanged { focused = it.isFocused }
                                .focusable()
                                .clickable { onSelectCategory(cat) }
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = cat.name,
                                color = if (focused) IptvDesignTokens.FocusFg else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${cat.count} channels",
                                color = if (focused) IptvDesignTokens.FocusFg.copy(alpha = 0.7f) else IptvDesignTokens.TextTertiary,
                                fontSize = 10.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IptvPinUnlockDialog(
    categoryName: String,
    onDismiss: () -> Unit,
    onSubmitPin: (String, onWrong: () -> Unit) -> Unit,
) {
    var digits by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val firstDigitFocusRequester = remember { FocusRequester() }

    BackHandler(onBack = onDismiss)

    LaunchedEffect(Unit) {
        repeat(4) {
            withFrameNanos { }
            if (runCatching { firstDigitFocusRequester.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.76f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(300.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(IptvDesignTokens.MenuPanelBg)
                .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(16.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.Lock, contentDescription = null, tint = IptvDesignTokens.LiveRed, modifier = Modifier.size(24.dp))
            Spacer(Modifier.height(8.dp))
            Text("Unlock $categoryName", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (wrong) "Incorrect PIN — try again" else "Enter 4-digit parental PIN",
                color = if (wrong) IptvDesignTokens.DestructiveRed else IptvDesignTokens.TextSecondary,
                fontSize = 11.sp,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "•".repeat(digits.length) + "○".repeat((4 - digits.length).coerceAtLeast(0)),
                color = Color.White,
                fontSize = 22.sp,
                letterSpacing = 8.sp,
            )
            Spacer(Modifier.height(14.dp))
            val pad = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("C", "0", "✕"))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                pad.forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { key ->
                            IptvTvPillButton(
                                label = key,
                                focusRequester = if (key == "1") firstDigitFocusRequester else null,
                            ) {
                                wrong = false
                                when (key) {
                                    "C" -> digits = ""
                                    "✕" -> onDismiss()
                                    else -> if (digits.length < 4) {
                                        val next = digits + key
                                        digits = next
                                        if (next.length == 4) {
                                            onSubmitPin(next) {
                                                wrong = true
                                                digits = ""
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
