package org.siloserver.silo.android.iptv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.siloserver.silo.android.ui.navigation.LocalBottomChromeInset
import org.siloserver.silo.iptv.IptvVodEpisode
import org.siloserver.silo.iptv.IptvVodSeriesDetails
import org.siloserver.silo.iptv.player.IptvPlayerController
import org.siloserver.silo.iptv.sync.IptvSyncWorker
import org.siloserver.silo.iptv.viewmodel.IptvGuideViewModel
import org.siloserver.silo.iptv.viewmodel.IptvVodViewModel

private enum class IptvPhoneSurface { GUIDE, SEARCH, SETTINGS, PLAYER }

@Composable
fun IptvPhoneRootScreen(
    onFullScreenPlayerChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val viewModel: IptvGuideViewModel = koinViewModel()
    val vodViewModel: IptvVodViewModel = koinViewModel()
    val playerController: IptvPlayerController = koinInject()
    val state by viewModel.uiState.collectAsState()
    val bottomInset = LocalBottomChromeInset.current
    var surface by remember { mutableStateOf(IptvPhoneSurface.GUIDE) }
    var activeSection by remember { mutableStateOf(IptvContentSection.LIVE) }

    LaunchedEffect(Unit) {
        IptvSyncWorker.schedule(context)
    }

    LaunchedEffect(state.settings.vodEnabled) {
        if (!state.settings.vodEnabled && activeSection != IptvContentSection.LIVE) {
            activeSection = IptvContentSection.LIVE
        }
    }

    LaunchedEffect(surface) {
        onFullScreenPlayerChanged(surface == IptvPhoneSurface.PLAYER)
    }

    DisposableEffect(Unit) {
        onDispose { onFullScreenPlayerChanged(false) }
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
            surface = IptvPhoneSurface.PLAYER
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (surface) {
            IptvPhoneSurface.GUIDE -> {
                if (!state.hasAccounts) {
                    IptvPhoneOnboardingScreen(
                        viewModel = viewModel,
                        bottomPadding = bottomInset,
                    )
                } else if (state.settings.vodEnabled && activeSection != IptvContentSection.LIVE) {
                    IptvPhoneVodScreen(
                        vodViewModel = vodViewModel,
                        activeSection = activeSection,
                        bottomPadding = bottomInset,
                        onSelectSection = { activeSection = it },
                        onOpenSettings = { surface = IptvPhoneSurface.SETTINGS },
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
                                surface = IptvPhoneSurface.PLAYER
                            }
                        },
                        onPlayEpisode = ::launchEpisode,
                    )
                } else {
                    IptvPhoneGuideScreen(
                        state = state,
                        programsFlow = viewModel.programsByChannelKey,
                        nowFlow = viewModel.nowMs,
                        bannerFlow = viewModel.bannerMessage,
                        bottomPadding = bottomInset,
                        onSelectCategory = viewModel::selectCategory,
                        onUnlockCategory = viewModel::unlockCategoryWithPin,
                        onSetFilter = viewModel::setFilterChip,
                        onShiftDay = viewModel::shiftDay,
                        onJumpToNow = viewModel::jumpToNow,
                        onVisibleRangeChanged = viewModel::onVisibleRangeChanged,
                        onWatchLive = { ch, prog ->
                            val progs = viewModel.programsByChannelKey.value["${ch.accountId}|${ch.channelKey}"].orEmpty()
                            val now = viewModel.nowMs.value
                            val live = prog?.takeIf { it.isLiveAt(now) } ?: progs.firstOrNull { it.isLiveAt(now) }
                            val next = progs.firstOrNull { it.startUtcMs >= (live?.endUtcMs ?: now) }
                            playerController.openLive(ch, state.visibleChannels, live, next)
                            surface = IptvPhoneSurface.PLAYER
                        },
                        onStartOver = { ch, prog ->
                            playerController.openCatchUp(ch, prog, state.visibleChannels)
                            surface = IptvPhoneSurface.PLAYER
                        },
                        onToggleFavorite = viewModel::toggleFavorite,
                        onOpenSearch = { surface = IptvPhoneSurface.SEARCH },
                        onOpenSettings = { surface = IptvPhoneSurface.SETTINGS },
                        headerSwitcher = if (state.settings.vodEnabled) {
                            {
                                IptvPhoneSectionSwitcher(
                                    activeSection = activeSection,
                                    onSelect = { activeSection = it },
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
            }

            IptvPhoneSurface.SEARCH -> {
                val query by viewModel.searchQuery.collectAsState()
                val result by viewModel.searchResult.collectAsState()
                IptvPhoneSearchScreen(
                    query = query,
                    result = result,
                    bottomPadding = bottomInset,
                    onQueryChange = viewModel::updateSearchQuery,
                    onWatchChannel = { ch ->
                        playerController.openLive(ch, state.visibleChannels.ifEmpty { listOf(ch) })
                        surface = IptvPhoneSurface.PLAYER
                    },
                    onOpenProgram = { ch, prog ->
                        val now = viewModel.nowMs.value
                        if (prog.isPastAt(now) && ch.hasArchive && state.settings.catchUpEnabled) {
                            playerController.openCatchUp(ch, prog, state.visibleChannels.ifEmpty { listOf(ch) })
                        } else {
                            playerController.openLive(ch, state.visibleChannels.ifEmpty { listOf(ch) }, prog)
                        }
                        surface = IptvPhoneSurface.PLAYER
                    },
                    onBack = { surface = IptvPhoneSurface.GUIDE },
                )
            }

            IptvPhoneSurface.SETTINGS -> {
                IptvPhoneSettingsScreen(
                    state = state,
                    viewModel = viewModel,
                    vodViewModel = vodViewModel,
                    bottomPadding = bottomInset,
                    onBack = { surface = IptvPhoneSurface.GUIDE },
                )
            }

            IptvPhoneSurface.PLAYER -> {
                val activeCh = playerController.state.collectAsState().value.channel
                val isFav = activeCh != null &&
                    state.channelPrefs["${activeCh.accountId}|${activeCh.channelKey}"]?.isFavorite == true
                IptvPhonePlayerScreen(
                    controller = playerController,
                    isFavorite = isFav,
                    showStatsByDefault = state.settings.showStatsHudByDefault,
                    onToggleFavorite = viewModel::toggleFavorite,
                    onClose = { surface = IptvPhoneSurface.GUIDE },
                )
            }
        }
    }
}
