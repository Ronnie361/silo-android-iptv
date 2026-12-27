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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.siloserver.silo.iptv.player.IptvPlayerController
import org.siloserver.silo.iptv.sync.IptvSyncWorker
import org.siloserver.silo.iptv.viewmodel.IptvGuideViewModel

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
    onContentUpFallbackChanged: ((((Boolean) -> Boolean)?) -> Unit)? = null,
    onFullScreenPlayerChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val viewModel: IptvGuideViewModel = koinViewModel()
    val playerController: IptvPlayerController = koinInject()
    val state by viewModel.uiState.collectAsState()
    var surface by remember { mutableStateOf(IptvTvSurface.GUIDE) }
    var guideReturnNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        IptvSyncWorker.schedule(context)
    }

    LaunchedEffect(surface) {
        onFullScreenPlayerChanged(surface == IptvTvSurface.PLAYER)
    }

    fun returnToGuide() {
        surface = IptvTvSurface.GUIDE
        guideReturnNonce++
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (surface) {
            IptvTvSurface.GUIDE -> {
                if (!state.hasAccounts) {
                    IptvTvEmptyOnboardingScreen(
                        contentTopInset = contentTopInset,
                        viewModel = viewModel,
                        focusRequest = focusRequest + guideReturnNonce,
                        onInitialContentFocus = onInitialContentFocus,
                        onRequestTopMenuFocus = onRequestTopMenuFocus,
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
                        onContentUpFallbackChanged = onContentUpFallbackChanged,
                        onSelectCategory = viewModel::selectCategory,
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
                    )
                }
            }

            IptvTvSurface.SEARCH -> {
                val query by viewModel.searchQuery.collectAsState()
                val result by viewModel.searchResult.collectAsState()
                IptvTvSearchScreen(
                    query = query,
                    result = result,
                    contentTopInset = contentTopInset,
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
                    contentTopInset = contentTopInset,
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
