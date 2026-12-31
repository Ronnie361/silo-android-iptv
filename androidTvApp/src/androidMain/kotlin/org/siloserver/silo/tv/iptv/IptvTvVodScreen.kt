package org.siloserver.silo.tv.iptv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.size.Size
import org.siloserver.silo.iptv.IptvVodEpisode
import org.siloserver.silo.iptv.IptvVodKind
import org.siloserver.silo.iptv.IptvVodMovieDetails
import org.siloserver.silo.iptv.IptvVodResumeProgress
import org.siloserver.silo.iptv.IptvVodSeriesDetails
import org.siloserver.silo.iptv.ui.IptvDesignTokens
import org.siloserver.silo.iptv.viewmodel.IptvVodViewModel
import java.util.Locale

enum class IptvTvContentSection(val label: String) {
    LIVE("Live TV"),
    MOVIES("Movies"),
    SERIES("Series"),
}

@Composable
fun IptvTvSectionSwitcherBar(
    activeSection: IptvTvContentSection,
    onSelect: (IptvTvContentSection) -> Unit,
    onMoveUpToTopMenu: () -> Unit,
    modifier: Modifier = Modifier,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp) {
                    onMoveUpToTopMenu()
                    true
                } else {
                    false
                }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IptvTvContentSection.entries.forEach { sec ->
            val selected = sec == activeSection
            var focused by remember { mutableStateOf(false) }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(
                        when {
                            focused -> Color.White
                            selected -> Color.White.copy(alpha = 0.22f)
                            else -> IptvDesignTokens.Surface1
                        },
                    )
                    .border(
                        width = if (focused) 1.5.dp else 0.5.dp,
                        color = if (focused) Color.White else IptvDesignTokens.BorderSubtle,
                        shape = CircleShape,
                    )
                    .onFocusChanged { focused = it.isFocused }
                    .clickable { onSelect(sec) }
                    .focusable()
                    .padding(horizontal = 16.dp, vertical = 7.dp),
            ) {
                Text(
                    text = sec.label,
                    color = if (focused) IptvDesignTokens.FocusFg else Color.White,
                    fontSize = 12.sp,
                    fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.Medium,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        trailingContent?.invoke()
    }
}

@Composable
fun IptvTvVodScreen(
    vodViewModel: IptvVodViewModel,
    activeSection: IptvTvContentSection,
    contentTopInset: Dp,
    focusRequest: Int = 0,
    onInitialContentFocus: () -> Unit = {},
    onSelectSection: (IptvTvContentSection) -> Unit,
    onOpenSettings: () -> Unit,
    onRequestTopMenuFocus: () -> Unit,
    onPlayMovie: (IptvVodMovieDetails, Boolean) -> Unit,
    onPlayEpisode: (IptvVodSeriesDetails, IptvVodEpisode, Boolean) -> Unit,
) {
    val state by vodViewModel.uiState.collectAsState()
    val expectedKind = if (activeSection == IptvTvContentSection.SERIES) IptvVodKind.SERIES else IptvVodKind.MOVIE

    LaunchedEffect(expectedKind) {
        vodViewModel.setKind(expectedKind)
    }

    var focusedTitle by remember(expectedKind) { mutableStateOf<String?>(null) }
    var focusedRating by remember(expectedKind) { mutableStateOf<String?>(null) }
    var showSearchDialog by remember { mutableStateOf(false) }

    val firstCategoryFocusRequester = remember { FocusRequester() }
    val firstPosterFocusRequester = remember { FocusRequester() }

    LaunchedEffect(focusRequest, expectedKind) {
        repeat(6) {
            withFrameNanos { }
            if (runCatching { firstCategoryFocusRequester.requestFocus() }.isSuccess) {
                onInitialContentFocus()
                return@LaunchedEffect
            }
        }
    }

    BackHandler(enabled = state.selectedMovieDetails != null || state.selectedSeriesDetails != null || showSearchDialog) {
        when {
            showSearchDialog -> showSearchDialog = false
            state.selectedMovieDetails != null || state.selectedSeriesDetails != null -> vodViewModel.dismissDetails()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(IptvDesignTokens.BgBottom),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    top = contentTopInset,
                    start = IptvDesignTokens.Tv.PageMargin,
                    end = IptvDesignTokens.Tv.PageMargin,
                ),
        ) {
            IptvTvSectionSwitcherBar(
                activeSection = activeSection,
                onSelect = onSelectSection,
                onMoveUpToTopMenu = onRequestTopMenuFocus,
                trailingContent = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (state.searchQuery.isNotBlank()) {
                            IptvTvPillButton(
                                label = "\"${state.searchQuery}\" ×",
                                onClick = { vodViewModel.updateSearchQuery("") },
                            )
                        }
                        IptvTvPillButton(
                            label = "Search",
                            icon = Icons.Rounded.Search,
                            onClick = { showSearchDialog = true },
                        )
                        IptvTvPillButton(
                            label = if (state.isSyncing) "Syncing…" else "Refresh",
                            icon = Icons.Rounded.Refresh,
                            onClick = { if (!state.isSyncing) vodViewModel.refreshVodCatalogNow() },
                        )
                        IptvTvPillButton(
                            label = "Settings",
                            icon = Icons.Rounded.Settings,
                            onClick = onOpenSettings,
                        )
                    }
                },
            )

            Spacer(Modifier.height(10.dp))

            // Compact focused title bar
            Row(
                modifier = Modifier.fillMaxWidth().height(26.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = focusedTitle ?: if (expectedKind == IptvVodKind.SERIES) "Browse IPTV Series" else "Browse IPTV Movies",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                focusedRating?.let { r ->
                    Text("★ $r", color = IptvDesignTokens.WarningYellow, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                if (state.isSyncing && state.syncMessage != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp, color = Color.White)
                        Text(state.syncMessage!!, color = IptvDesignTokens.TextSecondary, fontSize = 11.sp)
                    }
                } else if (!state.syncError.isNullOrBlank()) {
                    Text(
                        text = state.syncError!!,
                        color = IptvDesignTokens.DestructiveRed,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            // Main Split: Left Categories Sidebar + Right Poster Grid
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                // Left Category Sidebar
                LazyColumn(
                    modifier = Modifier
                        .width(210.dp)
                        .fillMaxHeight(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item(key = "__all__") {
                        TvVodCategoryRow(
                            name = "All Categories",
                            selected = state.selectedCategoryId == null,
                            focusRequester = firstCategoryFocusRequester,
                            onSelect = { vodViewModel.selectCategory(null) },
                            onMoveRightToGrid = { runCatching { firstPosterFocusRequester.requestFocus() } },
                        )
                    }
                    items(state.categories, key = { "${it.accountId}|${it.categoryId}" }) { cat ->
                        TvVodCategoryRow(
                            name = cat.name,
                            selected = state.selectedCategoryId == cat.categoryId,
                            onSelect = { vodViewModel.selectCategory(cat.categoryId) },
                            onMoveRightToGrid = { runCatching { firstPosterFocusRequester.requestFocus() } },
                        )
                    }
                }

                // Right Poster Grid
                val isEmpty = if (expectedKind == IptvVodKind.SERIES) state.series.isEmpty() else state.movies.isEmpty()
                if (isEmpty && !state.isSyncing && !state.isQuerying) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = if (state.searchQuery.isNotBlank()) {
                                    "No results for \"${state.searchQuery}\""
                                } else if (expectedKind == IptvVodKind.SERIES) {
                                    "No IPTV series cached yet"
                                } else {
                                    "No IPTV movies cached yet"
                                },
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            IptvTvPillButton(
                                label = "Refresh VOD Catalog",
                                emphasized = true,
                                onClick = { vodViewModel.refreshVodCatalogNow() },
                            )
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(5),
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentPadding = PaddingValues(bottom = 28.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (expectedKind == IptvVodKind.MOVIE) {
                            itemsIndexed(state.movies, key = { _, m -> "${m.accountId}|${m.itemKey}" }) { idx, movie ->
                                val prog = state.progressByKey["${movie.accountId}|${movie.itemKey}"]
                                TvVodPosterCard(
                                    title = movie.name,
                                    posterUrl = movie.posterUrl,
                                    rating = movie.rating,
                                    progress = prog,
                                    focusRequester = if (idx == 0) firstPosterFocusRequester else null,
                                    onFocused = {
                                        focusedTitle = movie.name
                                        focusedRating = movie.rating
                                    },
                                    onClick = { vodViewModel.openMovieDetails(movie) },
                                )
                            }
                        } else {
                            itemsIndexed(state.series, key = { _, s -> "${s.accountId}|${s.itemKey}" }) { idx, series ->
                                TvVodPosterCard(
                                    title = series.name,
                                    posterUrl = series.posterUrl,
                                    rating = series.rating,
                                    progress = null,
                                    focusRequester = if (idx == 0) firstPosterFocusRequester else null,
                                    onFocused = {
                                        focusedTitle = series.name
                                        focusedRating = series.rating
                                    },
                                    onClick = { vodViewModel.openSeriesDetails(series) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // Movie Detail Overlay
        state.selectedMovieDetails?.let { details ->
            val prog = state.progressByKey["${details.movie.accountId}|${details.movie.itemKey}"]
            TvVodMovieDetailOverlay(
                details = details,
                isLoading = state.loadingMovieDetails,
                progress = prog,
                onPlay = { resume ->
                    vodViewModel.dismissDetails()
                    onPlayMovie(details, resume)
                },
                onDismiss = vodViewModel::dismissDetails,
            )
        }

        // Series Detail Overlay
        state.selectedSeriesDetails?.let { details ->
            TvVodSeriesDetailOverlay(
                details = details,
                isLoading = state.loadingSeriesDetails,
                error = state.detailError,
                progressByKey = state.progressByKey,
                onPlayEpisode = { ep, resume ->
                    vodViewModel.dismissDetails()
                    onPlayEpisode(details, ep, resume)
                },
                onDismiss = vodViewModel::dismissDetails,
            )
        }

        if (showSearchDialog) {
            TvVodSearchDialog(
                initialQuery = state.searchQuery,
                placeholder = if (expectedKind == IptvVodKind.SERIES) "Search series title…" else "Search movie title…",
                onApply = { q ->
                    vodViewModel.updateSearchQuery(q)
                    showSearchDialog = false
                },
                onDismiss = { showSearchDialog = false },
            )
        }
    }
}

@Composable
private fun TvVodCategoryRow(
    name: String,
    selected: Boolean,
    focusRequester: FocusRequester? = null,
    onSelect: () -> Unit,
    onMoveRightToGrid: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .background(
                when {
                    focused -> Color.White
                    selected -> Color.White.copy(alpha = 0.16f)
                    else -> Color.Transparent
                },
            )
            .let { m -> if (focusRequester != null) m.focusRequester(focusRequester) else m }
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionRight) {
                    onMoveRightToGrid()
                    true
                } else {
                    false
                }
            }
            .clickable(onClick = onSelect)
            .focusable()
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(
            text = name,
            color = if (focused) IptvDesignTokens.FocusFg else Color.White,
            fontSize = 12.sp,
            fontWeight = if (focused || selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TvVodPosterCard(
    title: String,
    posterUrl: String?,
    rating: String?,
    progress: IptvVodResumeProgress?,
    focusRequester: FocusRequester? = null,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .let { m -> if (focusRequester != null) m.focusRequester(focusRequester) else m }
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
            .focusable(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(IptvDesignTokens.Surface1)
                .border(
                    width = if (focused) 2.5.dp else 0.5.dp,
                    color = if (focused) Color.White else IptvDesignTokens.BorderSubtle,
                    shape = RoundedCornerShape(10.dp),
                ),
        ) {
            if (!posterUrl.isNullOrBlank()) {
                AsyncImage(
                    model = remember(posterUrl) {
                        ImageRequest.Builder(context)
                            .data(posterUrl)
                            .size(Size(240, 360))
                            .allowRgb565(true)
                            .crossfade(false)
                            .build()
                    },
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Movie, contentDescription = null, tint = IptvDesignTokens.TextTertiary, modifier = Modifier.size(28.dp))
                }
            }

            if (!rating.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(Icons.Rounded.Star, contentDescription = null, tint = IptvDesignTokens.WarningYellow, modifier = Modifier.size(9.dp))
                    Text(rating.take(4), color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (progress != null && progress.fraction > 0.01f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.White.copy(alpha = 0.25f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progress.fraction)
                            .background(Color.White),
                    )
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = title,
            color = if (focused) Color.White else IptvDesignTokens.TextSecondary,
            fontSize = 11.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TvVodMovieDetailOverlay(
    details: IptvVodMovieDetails,
    isLoading: Boolean,
    progress: IptvVodResumeProgress?,
    onPlay: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(details.movie.itemKey) {
        repeat(6) {
            withFrameNanos { }
            if (runCatching { playFocus.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.86f))
            .padding(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth(0.85f)
                .clip(RoundedCornerShape(18.dp))
                .background(IptvDesignTokens.MenuPanelBg)
                .border(1.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(18.dp))
                .padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .width(170.dp)
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(IptvDesignTokens.Surface1),
            ) {
                details.movie.posterUrl?.let { url ->
                    AsyncImage(
                        model = remember(url) {
                            ImageRequest.Builder(context)
                                .data(url)
                                .size(Size(320, 480))
                                .allowRgb565(true)
                                .crossfade(false)
                                .build()
                        },
                        contentDescription = details.movie.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(details.movie.name, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                val meta = listOfNotNull(
                    details.releaseDate?.take(4),
                    details.duration,
                    details.rating?.let { "★ $it" },
                    details.containerExtension.uppercase(),
                ).joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(meta, color = IptvDesignTokens.TextSecondary, fontSize = 13.sp)
                }
                details.genre?.let {
                    Text(it, color = IptvDesignTokens.TextTertiary, fontSize = 12.sp)
                }
                if (isLoading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White)
                        Text("Loading details…", color = IptvDesignTokens.TextTertiary, fontSize = 12.sp)
                    }
                }
                details.plot?.let {
                    Text(it, color = IptvDesignTokens.TextSecondary, fontSize = 13.sp, lineHeight = 19.sp, maxLines = 5, overflow = TextOverflow.Ellipsis)
                }
                details.cast?.let {
                    Text("Cast: $it", color = IptvDesignTokens.TextTertiary, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }

                Spacer(Modifier.height(6.dp))
                val hasResume = progress != null && progress.positionMs >= 10_000L
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IptvTvPillButton(
                        label = if (hasResume) "Resume (${formatTvVodTime(progress.positionMs)})" else "Play Movie",
                        icon = Icons.Rounded.PlayArrow,
                        emphasized = true,
                        focusRequester = playFocus,
                        onClick = { onPlay(hasResume) },
                    )
                    if (hasResume) {
                        IptvTvPillButton(
                            label = "Start Over",
                            icon = Icons.Rounded.Replay,
                            onClick = { onPlay(false) },
                        )
                    }
                    IptvTvPillButton(
                        label = "Back",
                        icon = Icons.Rounded.Close,
                        onClick = onDismiss,
                    )
                }
            }
        }
    }
}

@Composable
private fun TvVodSeriesDetailOverlay(
    details: IptvVodSeriesDetails,
    isLoading: Boolean,
    error: String?,
    progressByKey: Map<String, IptvVodResumeProgress>,
    onPlayEpisode: (IptvVodEpisode, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val seasons = remember(details.episodesBySeason) { details.episodesBySeason.keys.sorted() }
    var selectedSeason by remember(details.series.itemKey, seasons) {
        mutableIntStateOf(seasons.firstOrNull() ?: 1)
    }
    val episodes = details.episodesBySeason[selectedSeason].orEmpty()
    val firstEpFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }

    LaunchedEffect(isLoading, episodes.size) {
        repeat(6) {
            withFrameNanos { }
            val target = if (episodes.isNotEmpty()) firstEpFocus else backFocus
            if (runCatching { target.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.88f))
            .padding(36.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .fillMaxHeight(0.9f)
                .clip(RoundedCornerShape(18.dp))
                .background(IptvDesignTokens.MenuPanelBg)
                .border(1.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(18.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(details.series.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    val meta = listOfNotNull(
                        details.releaseDate?.take(4),
                        details.genre,
                        details.rating?.let { "★ $it" },
                    ).joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(meta, color = IptvDesignTokens.TextSecondary, fontSize = 12.sp)
                    }
                }
                IptvTvPillButton(label = "Back", icon = Icons.Rounded.Close, focusRequester = backFocus, onClick = onDismiss)
            }

            details.plot?.let {
                Text(it, color = IptvDesignTokens.TextSecondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }

            if (isLoading) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                        Text("Loading seasons & episodes…", color = IptvDesignTokens.TextSecondary, fontSize = 13.sp)
                    }
                }
            } else if (!error.isNullOrBlank()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(error, color = IptvDesignTokens.DestructiveRed, fontSize = 13.sp)
                }
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(seasons, key = { it }) { season ->
                        val active = season == selectedSeason
                        var focused by remember { mutableStateOf(false) }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    when {
                                        focused -> Color.White
                                        active -> Color.White.copy(alpha = 0.22f)
                                        else -> IptvDesignTokens.Surface1
                                    },
                                )
                                .onFocusChanged { focused = it.isFocused }
                                .clickable { selectedSeason = season }
                                .focusable()
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "Season $season",
                                color = if (focused) IptvDesignTokens.FocusFg else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(episodes, key = { _, ep -> ep.id }) { idx, ep ->
                        val contentKey = "xt_ep:${ep.id}"
                        val prog = progressByKey["${details.series.accountId}|$contentKey"]
                        val hasResume = prog != null && prog.positionMs >= 10_000L
                        var focused by remember { mutableStateOf(false) }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (focused) Color.White else IptvDesignTokens.Surface1)
                                .let { m -> if (idx == 0) m.focusRequester(firstEpFocus) else m }
                                .onFocusChanged { focused = it.isFocused }
                                .clickable { onPlayEpisode(ep, hasResume) }
                                .focusable()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "E${ep.episodeNumber} · ${ep.title}",
                                        color = if (focused) IptvDesignTokens.FocusFg else Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val sub = listOfNotNull(
                                        ep.duration,
                                        if (hasResume) "Resume ${formatTvVodTime(prog.positionMs)}" else null,
                                    ).joinToString(" · ")
                                    if (sub.isNotBlank()) {
                                        Text(
                                            text = sub,
                                            color = if (focused) IptvDesignTokens.FocusFg.copy(alpha = 0.7f) else IptvDesignTokens.TextTertiary,
                                            fontSize = 11.sp,
                                        )
                                    }
                                }
                                Icon(
                                    Icons.Rounded.PlayArrow,
                                    contentDescription = "Play",
                                    tint = if (focused) IptvDesignTokens.FocusFg else Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            if (prog != null && prog.fraction > 0.01f) {
                                Spacer(Modifier.height(5.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .clip(CircleShape)
                                        .background(if (focused) Color.Black.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.2f)),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .fillMaxWidth(prog.fraction)
                                            .background(if (focused) IptvDesignTokens.FocusFg else Color.White),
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

@Composable
private fun TvVodSearchDialog(
    initialQuery: String,
    placeholder: String,
    onApply: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf(initialQuery) }
    val inputFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        repeat(5) {
            withFrameNanos { }
            if (runCatching { inputFocus.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .width(460.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(IptvDesignTokens.MenuPanelBg)
                .border(1.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(16.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Search IPTV VOD", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(IptvDesignTokens.Surface1)
                    .border(1.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (query.isEmpty()) {
                    Text(placeholder, color = IptvDesignTokens.TextTertiary, fontSize = 14.sp)
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                    cursorBrush = SolidColor(Color.White),
                    modifier = Modifier.fillMaxWidth().focusRequester(inputFocus),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IptvTvPillButton("Search", emphasized = true) { onApply(query) }
                IptvTvPillButton("Clear") { onApply("") }
                IptvTvPillButton("Cancel") { onDismiss() }
            }
        }
    }
}

internal fun formatTvVodTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}
