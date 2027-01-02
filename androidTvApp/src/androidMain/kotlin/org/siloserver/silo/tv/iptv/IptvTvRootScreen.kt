package org.siloserver.silo.tv.iptv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.siloserver.silo.iptv.IptvVodEpisode
import org.siloserver.silo.iptv.IptvVodSeriesDetails
import org.siloserver.silo.iptv.player.IptvPlayerController
import org.siloserver.silo.iptv.sync.IptvSyncWorker
import org.siloserver.silo.iptv.viewmodel.IptvGuideViewModel
import org.siloserver.silo.iptv.viewmodel.IptvVodViewModel

private enum class IptvTvSurface { GUIDE, SEARCH, SETTINGS, PLAYER }

/**
 * Root composable mounted by the `Live TV` tab inside `TvMainShell`.
 */
@Composable
fun IptvTvRootScreen(
    contentTopInset: Dp,
    focusRequest: Int = 0,
    onInitialContentFocus: () -> Unit = {},
    onRequestTopMenuFocus: () -> Unit,
    onFullScreenPlayerChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val viewModel: IptvGuideViewModel = koinViewModel()
    val vodViewModel: IptvVodViewModel = koinViewModel()
    val playerController: IptvPlayerController = koinInject()
    val state by viewModel.uiState.collectAsState()
    var surface by remember { mutableStateOf(IptvTvSurface.GUIDE) }
    var activeSection by remember { mutableStateOf(IptvTvContentSection.LIVE) }
    var guideReturnNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        IptvSyncWorker.schedule(context)
    }

    LaunchedEffect(state.settings.vodEnabled) {
        if (!state.settings.vodEnabled && activeSection != IptvTvContentSection.LIVE) {
            activeSection = IptvTvContentSection.LIVE
        }
    }

    LaunchedEffect(surface) {
        onFullScreenPlayerChanged(surface != IptvTvSurface.GUIDE)
    }

    fun returnToGuide() {
        surface = IptvTvSurface.GUIDE
        guideReturnNonce++
    }

    fun launchEpisode(seriesDetails: IptvVodSeriesDetails, episode: IptvVodEpisode, resume: Boolean) {
        scope.launch {
            val req = vodViewModel.resolveEpisodeStream(seriesDetails.series, episode)
            if (req == null) {
                viewModel.showBanner("Could not resolve episode stream")
                return@launch
            }
            val contentKey = "xt_ep:${episode.id}"
            val startMs = if (resume) vodViewModel.getResumePositionMs(seriesDetails.series.accountId, contentKey) else 0L
            val seasonEps = seriesDetails.episodesBySeason[episode.seasonNumber].orEmpty()
            val curIdx = seasonEps.indexOfFirst { it.id == episode.id }
            val nextEp = if (curIdx >= 0 && curIdx + 1 < seasonEps.size) seasonEps[curIdx + 1] else null

            playerController.openVod(
                accountId = seriesDetails.series.accountId,
                contentKey = contentKey,
                title = seriesDetails.series.name,
                subtitle = "S${episode.seasonNumber} E${episode.episodeNumber} · ${episode.title}",
                request = req,
                startPositionMs = startMs,
                onNextEpisode = nextEp?.let { next -> { launchEpisode(seriesDetails, next, resume = false) } },
            )
            surface = IptvTvSurface.PLAYER
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (surface) {
            IptvTvSurface.GUIDE -> {
                if (!state.hasAccounts) {
                    IptvTvEmptyOnboardingScreen(
                        contentTopInset = contentTopInset,
                        viewModel = viewModel,
                        vodViewModel = vodViewModel,
                        focusRequest = focusRequest + guideReturnNonce,
                        onInitialContentFocus = onInitialContentFocus,
                        onRequestTopMenuFocus = onRequestTopMenuFocus,
                    )
                } else if (state.settings.vodEnabled && activeSection != IptvTvContentSection.LIVE) {
                    IptvTvVodScreen(
                        vodViewModel = vodViewModel,
                        activeSection = activeSection,
                        contentTopInset = contentTopInset,
                        focusRequest = focusRequest + guideReturnNonce,
                        onInitialContentFocus = onInitialContentFocus,
                        onSelectSection = { activeSection = it },
                        onOpenSettings = { surface = IptvTvSurface.SETTINGS },
                        onRequestTopMenuFocus = onRequestTopMenuFocus,
                        onPlayMovie = { details, resume ->
                            scope.launch {
                                val req = vodViewModel.resolveMovieStream(details)
                                if (req == null) {
                                    viewModel.showBanner("Could not resolve movie stream")
                                    return@launch
                                }
                                val startMs = if (resume) {
                                    vodViewModel.getResumePositionMs(details.movie.accountId, details.movie.itemKey)
                                } else {
                                    0L
                                }
                                playerController.openVod(
                                    accountId = details.movie.accountId,
                                    contentKey = details.movie.itemKey,
                                    title = details.movie.name,
                                    subtitle = listOfNotNull(details.releaseDate?.take(4), details.genre).joinToString(" · ").takeIf { it.isNotBlank() },
                                    request = req,
                                    startPositionMs = startMs,
                                )
                                surface = IptvTvSurface.PLAYER
                            }
                        },
                        onPlayEpisode = ::launchEpisode,
                    )
                } else {
                    IptvTvGuideScreen(
                        state = state,
                        heroFlow = viewModel.heroState,
                        modeFlow = viewModel.guideMode,
                        nowFlow = viewModel.nowMs,
                        programsFlow = viewModel.programsByChannelKey,
                        bannerFlow = viewModel.bannerMessage,
                        contentTopInset = contentTopInset,
                        focusRequest = focusRequest + guideReturnNonce,
                        onInitialContentFocus = onInitialContentFocus,
                        onSelectCategory = viewModel::selectCategory,
                        onPreviewCategory = viewModel::selectCategoryDebounced,
                        onUnlockCategory = viewModel::unlockCategoryWithPin,
                        onSetMode = viewModel::setMode,
                        onHeroFocus = { ch, prog -> viewModel.onHeroFocused(ch, prog) },
                        onVisibleRangeChanged = viewModel::onVisibleRangeChanged,
                        onWatchLive = { ch, prog ->
                            val progs = viewModel.programsByChannelKey.value["${ch.accountId}|${ch.channelKey}"].orEmpty()
                            val now = viewModel.nowMs.value
                            val live = prog?.takeIf { it.isLiveAt(now) }
                                ?: progs.firstOrNull { it.isLiveAt(now) }
                            val next = progs.firstOrNull { it.startUtcMs >= (live?.endUtcMs ?: now) }
                            playerController.openLive(ch, state.visibleChannels, live, next)
                            surface = IptvTvSurface.PLAYER
                        },
                        onStartOver = { ch, prog ->
                            playerController.openCatchUp(ch, prog, state.visibleChannels)
                            surface = IptvTvSurface.PLAYER
                        },
                        onToggleFavorite = viewModel::toggleFavorite,
                        onToggleReminder = viewModel::toggleReminder,
                        onCycleFilter = viewModel::cycleFilterChip,
                        onShiftDay = viewModel::shiftDay,
                        onJumpToNow = viewModel::jumpToNow,
                        onOpenSearch = { surface = IptvTvSurface.SEARCH },
                        onOpenSettings = { surface = IptvTvSurface.SETTINGS },
                        onRequestTopMenuFocus = onRequestTopMenuFocus,
                        sectionSwitcher = if (state.settings.vodEnabled) {
                            { onMoveUp ->
                                IptvTvSectionSwitcherBar(
                                    activeSection = activeSection,
                                    onSelect = { activeSection = it },
                                    onMoveUpToTopMenu = onMoveUp,
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
            }

            IptvTvSurface.SEARCH -> {
                val query by viewModel.searchQuery.collectAsState()
                val result by viewModel.searchResult.collectAsState()
                IptvTvSearchScreen(
                    query = query,
                    result = result,
                    contentTopInset = 24.dp,
                    onQueryChange = viewModel::updateSearchQuery,
                    onWatchChannel = { ch ->
                        playerController.openLive(ch, state.visibleChannels.ifEmpty { listOf(ch) })
                        surface = IptvTvSurface.PLAYER
                    },
                    onOpenProgram = { ch, prog ->
                        val now = viewModel.nowMs.value
                        if (prog.isPastAt(now) && ch.hasArchive && state.settings.catchUpEnabled) {
                            playerController.openCatchUp(ch, prog, state.visibleChannels.ifEmpty { listOf(ch) })
                        } else {
                            playerController.openLive(ch, state.visibleChannels.ifEmpty { listOf(ch) }, prog)
                        }
                        surface = IptvTvSurface.PLAYER
                    },
                    onBack = ::returnToGuide,
                )
            }

            IptvTvSurface.SETTINGS -> {
                IptvTvSettingsScreen(
                    state = state,
                    viewModel = viewModel,
                    vodViewModel = vodViewModel,
                    contentTopInset = 24.dp,
                    onBack = ::returnToGuide,
                )
            }

            IptvTvSurface.PLAYER -> {
                val activeCh = playerController.state.collectAsState().value.channel
                val isFav = activeCh != null &&
                    state.channelPrefs["${activeCh.accountId}|${activeCh.channelKey}"]?.isFavorite == true
                IptvTvPlayerScreen(
                    controller = playerController,
                    isFavorite = isFav,
                    showStatsByDefault = state.settings.showStatsHudByDefault,
                    onToggleFavorite = viewModel::toggleFavorite,
                    onClose = ::returnToGuide,
                )
            }
        }
    }
}
