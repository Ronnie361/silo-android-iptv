package org.siloserver.silo.android.iptv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import org.siloserver.silo.iptv.IptvVodCategory
import org.siloserver.silo.iptv.IptvVodEpisode
import org.siloserver.silo.iptv.IptvVodKind
import org.siloserver.silo.iptv.IptvVodMovie
import org.siloserver.silo.iptv.IptvVodMovieDetails
import org.siloserver.silo.iptv.IptvVodResumeProgress
import org.siloserver.silo.iptv.IptvVodSeries
import org.siloserver.silo.iptv.IptvVodSeriesDetails
import org.siloserver.silo.iptv.ui.IptvDesignTokens
import org.siloserver.silo.iptv.viewmodel.IptvVodViewModel
import java.util.Locale

enum class IptvContentSection(val label: String) {
    LIVE("Live TV"),
    MOVIES("Movies"),
    SERIES("Series"),
}

@Composable
fun IptvPhoneSectionSwitcher(
    activeSection: IptvContentSection,
    onSelect: (IptvContentSection) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(IptvDesignTokens.Surface1)
            .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IptvContentSection.entries.forEach { section ->
            val selected = section == activeSection
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (selected) Color.White else Color.Transparent)
                    .clickable { onSelect(section) }
                    .padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = section.label,
                    color = if (selected) IptvDesignTokens.FocusFg else IptvDesignTokens.TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IptvPhoneVodScreen(
    vodViewModel: IptvVodViewModel,
    activeSection: IptvContentSection,
    bottomPadding: Dp,
    onSelectSection: (IptvContentSection) -> Unit,
    onOpenSettings: () -> Unit,
    onPlayMovie: (IptvVodMovieDetails, Boolean) -> Unit,
    onPlayEpisode: (IptvVodSeriesDetails, IptvVodEpisode, Boolean) -> Unit,
) {
    val state by vodViewModel.uiState.collectAsState()
    var showCategorySheet by remember { mutableStateOf(false) }

    val expectedKind = if (activeSection == IptvContentSection.SERIES) IptvVodKind.SERIES else IptvVodKind.MOVIE
    LaunchedEffect(expectedKind) {
        vodViewModel.setKind(expectedKind)
    }

    val selectedCategoryName = remember(state.categories, state.selectedCategoryId) {
        if (state.selectedCategoryId == null) {
            "All Categories"
        } else {
            state.categories.firstOrNull { it.categoryId == state.selectedCategoryId }?.name ?: "All Categories"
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
            Icon(
                imageVector = if (expectedKind == IptvVodKind.SERIES) Icons.Rounded.Tv else Icons.Rounded.Movie,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (expectedKind == IptvVodKind.SERIES) "IPTV Series" else "IPTV Movies",
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { vodViewModel.refreshVodCatalogNow() }, enabled = !state.isSyncing) {
                if (state.isSyncing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                } else {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh VOD catalog", tint = Color.White)
                }
            }
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, contentDescription = "Live TV Settings", tint = Color.White)
            }
        }

        IptvPhoneSectionSwitcher(
            activeSection = activeSection,
            onSelect = onSelectSection,
        )

        Spacer(Modifier.height(6.dp))

        // Search + Category dropdown row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = vodViewModel::updateSearchQuery,
                placeholder = {
                    Text(
                        if (expectedKind == IptvVodKind.SERIES) "Search series…" else "Search movies…",
                        color = IptvDesignTokens.TextTertiary,
                        fontSize = 13.sp,
                    )
                },
                leadingIcon = {
                    Icon(Icons.Rounded.Search, contentDescription = null, tint = IptvDesignTokens.TextSecondary, modifier = Modifier.size(18.dp))
                },
                trailingIcon = {
                    if (state.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { vodViewModel.updateSearchQuery("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear", tint = IptvDesignTokens.TextSecondary, modifier = Modifier.size(18.dp))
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
                    focusedContainerColor = IptvDesignTokens.Surface1,
                    unfocusedContainerColor = IptvDesignTokens.Surface1,
                ),
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(Modifier.height(8.dp))

        // Category dropdown chip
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
                    .clip(RoundedCornerShape(10.dp))
                    .background(IptvDesignTokens.Surface1)
                    .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(10.dp))
                    .clickable { showCategorySheet = true }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = IptvDesignTokens.TextSecondary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = selectedCategoryName,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = IptvDesignTokens.TextSecondary, modifier = Modifier.size(18.dp))
            }
            val itemCount = if (expectedKind == IptvVodKind.SERIES) state.series.size else state.movies.size
            Text(
                text = if (itemCount >= 400) "400+" else itemCount.toString(),
                color = IptvDesignTokens.TextTertiary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        if (state.isSyncing && state.syncMessage != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(IptvDesignTokens.Surface1)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                Text(state.syncMessage!!, color = Color.White, fontSize = 12.sp)
            }
        } else if (!state.syncError.isNullOrBlank()) {
            Text(
                text = state.syncError!!,
                color = IptvDesignTokens.DestructiveRed,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        Spacer(Modifier.height(8.dp))

        // Poster Grid
        val isEmpty = if (expectedKind == IptvVodKind.SERIES) state.series.isEmpty() else state.movies.isEmpty()
        if (isEmpty && !state.isSyncing && !state.isQuerying) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (state.searchQuery.isNotBlank()) {
                            "No matches for \"${state.searchQuery}\""
                        } else if (expectedKind == IptvVodKind.SERIES) {
                            "No IPTV series loaded yet"
                        } else {
                            "No IPTV movies loaded yet"
                        },
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Tap Refresh to sync Movies & Series from your IPTV provider.",
                        color = IptvDesignTokens.TextSecondary,
                        fontSize = 13.sp,
                    )
                    OutlinedButton(onClick = { vodViewModel.refreshVodCatalogNow() }) {
                        Text("Refresh VOD Catalog", color = Color.White)
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 108.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 4.dp,
                    bottom = bottomPadding + 24.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (expectedKind == IptvVodKind.MOVIE) {
                    items(state.movies, key = { "${it.accountId}|${it.itemKey}" }) { movie ->
                        val prog = state.progressByKey["${movie.accountId}|${movie.itemKey}"]
                        PhoneVodPosterCard(
                            title = movie.name,
                            posterUrl = movie.posterUrl,
                            rating = movie.rating,
                            progress = prog,
                            onClick = { vodViewModel.openMovieDetails(movie) },
                        )
                    }
                } else {
                    items(state.series, key = { "${it.accountId}|${it.itemKey}" }) { series ->
                        PhoneVodPosterCard(
                            title = series.name,
                            posterUrl = series.posterUrl,
                            rating = series.rating,
                            progress = null,
                            onClick = { vodViewModel.openSeriesDetails(series) },
                        )
                    }
                }
            }
        }
    }

    if (showCategorySheet) {
        PhoneVodCategoryPickerSheet(
            categories = state.categories,
            selectedCategoryId = state.selectedCategoryId,
            onSelect = { id ->
                vodViewModel.selectCategory(id)
                showCategorySheet = false
            },
            onDismiss = { showCategorySheet = false },
        )
    }

    state.selectedMovieDetails?.let { details ->
        val prog = state.progressByKey["${details.movie.accountId}|${details.movie.itemKey}"]
        PhoneVodMovieDetailSheet(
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

    state.selectedSeriesDetails?.let { details ->
        PhoneVodSeriesDetailSheet(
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
}

@Composable
private fun PhoneVodPosterCard(
    title: String,
    posterUrl: String?,
    rating: String?,
    progress: IptvVodResumeProgress?,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(IptvDesignTokens.Surface1)
                .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(10.dp)),
        ) {
            if (!posterUrl.isNullOrBlank()) {
                AsyncImage(
                    model = remember(posterUrl) {
                        ImageRequest.Builder(context)
                            .data(posterUrl)
                            .size(Size(240, 360))
                            .crossfade(false)
                            .build()
                    },
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = IptvDesignTokens.TextTertiary,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }

            if (!rating.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(Icons.Rounded.Star, contentDescription = null, tint = IptvDesignTokens.WarningYellow, modifier = Modifier.size(10.dp))
                    Text(rating.take(4), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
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
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 15.sp,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhoneVodCategoryPickerSheet(
    categories: List<IptvVodCategory>,
    selectedCategoryId: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var filter by remember { mutableStateOf("") }
    val filtered = remember(categories, filter) {
        val q = filter.trim()
        if (q.isEmpty()) categories else categories.filter { it.name.contains(q, ignoreCase = true) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = IptvDesignTokens.BgBottom,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text("Choose Category", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = filter,
                onValueChange = { filter = it },
                placeholder = { Text("Filter categories…", color = IptvDesignTokens.TextTertiary) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = IptvDesignTokens.TextSecondary) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color.White.copy(alpha = 0.5f),
                    unfocusedBorderColor = IptvDesignTokens.BorderSubtle,
                    focusedContainerColor = IptvDesignTokens.Surface1,
                    unfocusedContainerColor = IptvDesignTokens.Surface1,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            LazyColumn(
                modifier = Modifier.fillMaxWidth().height(360.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (filter.isBlank()) {
                    item(key = "__all__") {
                        CategoryPickRow(
                            name = "All Categories",
                            selected = selectedCategoryId == null,
                            onClick = { onSelect(null) },
                        )
                    }
                }
                items(filtered, key = { "${it.accountId}|${it.categoryId}" }) { cat ->
                    CategoryPickRow(
                        name = cat.name,
                        selected = selectedCategoryId == cat.categoryId,
                        onClick = { onSelect(cat.categoryId) },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun CategoryPickRow(
    name: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color.White.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = name,
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhoneVodMovieDetailSheet(
    details: IptvVodMovieDetails,
    isLoading: Boolean,
    progress: IptvVodResumeProgress?,
    onPlay: (resume: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = IptvDesignTokens.BgBottom,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .width(96.dp)
                        .aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(IptvDesignTokens.Surface1),
                ) {
                    details.movie.posterUrl?.let { url ->
                        AsyncImage(
                            model = ImageRequest.Builder(context).data(url).size(Size(240, 360)).build(),
                            contentDescription = details.movie.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(details.movie.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    val meta = listOfNotNull(
                        details.releaseDate?.take(4),
                        details.duration,
                        details.rating?.let { "★ $it" },
                        details.containerExtension.uppercase(),
                    ).joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(meta, color = IptvDesignTokens.TextSecondary, fontSize = 12.sp)
                    }
                    details.genre?.let {
                        Text(it, color = IptvDesignTokens.TextTertiary, fontSize = 12.sp, maxLines = 2)
                    }
                    if (isLoading) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White)
                            Text("Loading details…", color = IptvDesignTokens.TextTertiary, fontSize = 12.sp)
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                val hasResume = progress != null && progress.positionMs >= 10_000L
                Button(
                    onClick = { onPlay(hasResume) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = IptvDesignTokens.FocusFg),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (hasResume) "Resume (${formatVodDurationMs(progress.positionMs)})" else "Play Movie",
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (hasResume) {
                    OutlinedButton(onClick = { onPlay(false) }) {
                        Icon(Icons.Rounded.Replay, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Restart", color = Color.White)
                    }
                }
            }

            details.plot?.let {
                Text(it, color = IptvDesignTokens.TextSecondary, fontSize = 13.sp, lineHeight = 19.sp)
            }
            details.director?.let {
                Text("Director: $it", color = IptvDesignTokens.TextTertiary, fontSize = 12.sp)
            }
            details.cast?.let {
                Text("Cast: $it", color = IptvDesignTokens.TextTertiary, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhoneVodSeriesDetailSheet(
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = IptvDesignTokens.BgBottom,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(details.series.name, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            val meta = listOfNotNull(
                details.releaseDate?.take(4),
                details.genre,
                details.rating?.let { "★ $it" },
            ).joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(meta, color = IptvDesignTokens.TextSecondary, fontSize = 12.sp)
            }
            details.plot?.let {
                Text(it, color = IptvDesignTokens.TextSecondary, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }

            if (isLoading) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.White)
                    Spacer(Modifier.width(10.dp))
                    Text("Loading seasons & episodes…", color = IptvDesignTokens.TextSecondary, fontSize = 13.sp)
                }
            } else if (!error.isNullOrBlank()) {
                Text(error, color = IptvDesignTokens.DestructiveRed, fontSize = 13.sp)
            } else if (seasons.isEmpty()) {
                Text("No episodes available for this series.", color = IptvDesignTokens.TextTertiary, fontSize = 13.sp)
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(seasons, key = { it }) { season ->
                        val active = season == selectedSeason
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) Color.White else IptvDesignTokens.Surface1)
                                .clickable { selectedSeason = season }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = "Season $season",
                                color = if (active) IptvDesignTokens.FocusFg else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.fillMaxWidth().height(320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(episodes, key = { it.id }) { ep ->
                        val contentKey = "xt_ep:${ep.id}"
                        val prog = progressByKey["${details.series.accountId}|$contentKey"]
                        val hasResume = prog != null && prog.positionMs >= 10_000L
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(IptvDesignTokens.Surface1)
                                .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(12.dp))
                                .clickable { onPlayEpisode(ep, hasResume) }
                                .padding(12.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "E${ep.episodeNumber} · ${ep.title}",
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val sub = listOfNotNull(
                                        ep.duration,
                                        if (hasResume) "Resume ${formatVodDurationMs(prog.positionMs)}" else null,
                                    ).joinToString(" · ")
                                    if (sub.isNotBlank()) {
                                        Text(sub, color = IptvDesignTokens.TextTertiary, fontSize = 12.sp)
                                    }
                                }
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(22.dp))
                            }
                            if (prog != null && prog.fraction > 0.01f) {
                                Spacer(Modifier.height(6.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.2f)),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .fillMaxWidth(prog.fraction)
                                            .background(Color.White),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

internal fun formatVodDurationMs(ms: Long): String {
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
