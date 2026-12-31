@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package org.siloserver.silo.tv.iptv

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import androidx.compose.material3.CircularProgressIndicator
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import kotlinx.coroutines.delay
import org.siloserver.silo.iptv.IptvChannel
import org.siloserver.silo.iptv.IptvGuideTimeline
import org.siloserver.silo.iptv.player.IptvPlaybackPhase
import org.siloserver.silo.iptv.player.IptvPlayerController
import org.siloserver.silo.iptv.player.IptvSleepTimerMode
import org.siloserver.silo.iptv.ui.IptvDesignTokens
import org.siloserver.silo.iptv.ui.IptvStatsHud

private enum class PlayerOverlayPanel { NONE, MINI_GUIDE, AUDIO, PLAYBACK_MENU }

/**
 * Full-screen Android TV Live TV Player matching `silo-apple` screenshots
 * `03-player-live.png`, `04-player-behind-live.png`, `05-stats-hud.png`,
 * `19-player-audio-tracks.png`, and `20-player-playback-menu.png`.
 */
@Composable
fun IptvTvPlayerScreen(
    controller: IptvPlayerController,
    isFavorite: Boolean,
    showStatsByDefault: Boolean,
    onToggleFavorite: (IptvChannel) -> Unit,
    onClose: () -> Unit,
) {
    val state by controller.state.collectAsState()
    var controlsVisible by remember { mutableStateOf(true) }
    var activePanel by remember { mutableStateOf(PlayerOverlayPanel.NONE) }
    var showStatsHud by remember { mutableStateOf(showStatsByDefault) }
    var lastInteractionMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val rootFocusRequester = remember { FocusRequester() }
    val playPauseFocusRequester = remember { FocusRequester() }
    val retryFocusRequester = remember { FocusRequester() }
    val miniGuideFocusRequester = remember { FocusRequester() }
    val audioFirstFocusRequester = remember { FocusRequester() }
    val playbackMenuFirstFocusRequester = remember { FocusRequester() }
    val miniGuideListState = rememberLazyListState()

    // Auto-hide controls after 6s while playing with no open panel
    LaunchedEffect(controlsVisible, lastInteractionMs, state.isPlaying, activePanel) {
        if (controlsVisible && state.isPlaying && activePanel == PlayerOverlayPanel.NONE) {
            delay(6_000L)
            controlsVisible = false
        }
    }

    // Frame-safe focus routing across panels, controls, error dialog, and hidden HUD
    LaunchedEffect(controlsVisible, activePanel, state.phase) {
        suspend fun tryFocus(requester: FocusRequester) {
            repeat(6) {
                withFrameNanos { }
                if (runCatching { requester.requestFocus() }.isSuccess) return
            }
        }
        when {
            activePanel == PlayerOverlayPanel.MINI_GUIDE -> {
                val activeIdx = state.categoryChannels.indexOfFirst {
                    it.channelKey == state.channel?.channelKey && it.accountId == state.channel?.accountId
                }.coerceAtLeast(0)
                if (state.categoryChannels.isNotEmpty()) {
                    runCatching { miniGuideListState.scrollToItem(activeIdx) }
                }
                tryFocus(miniGuideFocusRequester)
            }
            activePanel == PlayerOverlayPanel.AUDIO -> tryFocus(audioFirstFocusRequester)
            activePanel == PlayerOverlayPanel.PLAYBACK_MENU -> tryFocus(playbackMenuFirstFocusRequester)
            state.phase == IptvPlaybackPhase.ERROR -> tryFocus(retryFocusRequester)
            controlsVisible -> tryFocus(playPauseFocusRequester)
            else -> tryFocus(rootFocusRequester)
        }
    }

    DisposableEffect(Unit) {
        onDispose { controller.stopAndRelease() }
    }

    BackHandler {
        when {
            activePanel != PlayerOverlayPanel.NONE -> activePanel = PlayerOverlayPanel.NONE
            showStatsHud -> showStatsHud = false
            controlsVisible -> controlsVisible = false
            else -> onClose()
        }
    }

    fun bumpActivity() {
        lastInteractionMs = System.currentTimeMillis()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                bumpActivity()
                when (ev.key) {
                    Key.Menu -> {
                        activePanel = if (activePanel == PlayerOverlayPanel.PLAYBACK_MENU) {
                            PlayerOverlayPanel.NONE
                        } else {
                            PlayerOverlayPanel.PLAYBACK_MENU
                        }
                        return@onPreviewKeyEvent true
                    }
                    Key.Guide, Key.Bookmark -> {
                        activePanel = if (activePanel == PlayerOverlayPanel.MINI_GUIDE) {
                            PlayerOverlayPanel.NONE
                        } else {
                            PlayerOverlayPanel.MINI_GUIDE
                        }
                        return@onPreviewKeyEvent true
                    }
                    Key.Info -> {
                        showStatsHud = !showStatsHud
                        return@onPreviewKeyEvent true
                    }
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
                        controller.togglePlayPause()
                        controlsVisible = true
                        return@onPreviewKeyEvent true
                    }
                    Key.MediaRewind -> {
                        controller.seekRelative(-10_000L)
                        controlsVisible = true
                        return@onPreviewKeyEvent true
                    }
                    Key.MediaFastForward -> {
                        controller.seekRelative(30_000L)
                        controlsVisible = true
                        return@onPreviewKeyEvent true
                    }
                }
                if (activePanel == PlayerOverlayPanel.NONE && !controlsVisible) {
                    when (ev.key) {
                        Key.DirectionUp, Key.ChannelUp -> {
                            if (!state.isVodMode) controller.zapNext()
                            controlsVisible = true
                            return@onPreviewKeyEvent true
                        }
                        Key.DirectionDown, Key.ChannelDown -> {
                            if (!state.isVodMode) controller.zapPrevious()
                            controlsVisible = true
                            return@onPreviewKeyEvent true
                        }
                        Key.DirectionLeft -> {
                            if (state.isVodMode || !state.isLiveMode || !state.isAtLiveEdge) {
                                controller.seekRelative(-10_000L)
                                controlsVisible = true
                            } else {
                                activePanel = PlayerOverlayPanel.MINI_GUIDE
                            }
                            return@onPreviewKeyEvent true
                        }
                        Key.DirectionRight -> {
                            if (state.isVodMode || !state.isLiveMode || !state.isAtLiveEdge) {
                                controller.seekRelative(30_000L)
                            }
                            controlsVisible = true
                            return@onPreviewKeyEvent true
                        }
                        Key.DirectionCenter, Key.Enter -> {
                            controlsVisible = true
                            return@onPreviewKeyEvent true
                        }
                    }
                } else if (activePanel == PlayerOverlayPanel.NONE && !state.isVodMode) {
                    when (ev.key) {
                        Key.ChannelUp -> {
                            controller.zapNext()
                            return@onPreviewKeyEvent true
                        }
                        Key.ChannelDown -> {
                            controller.zapPrevious()
                            return@onPreviewKeyEvent true
                        }
                    }
                }
                false
            },
    ) {
        // Video surface (non-focusable so Compose overlays & D-pad handler own remote focus)
        key(state.playerGeneration) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        keepScreenOn = true
                        isFocusable = false
                        isFocusableInTouchMode = false
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        player = controller.player
                    }
                },
                update = { view ->
                    if (view.player !== controller.player) {
                        view.player = controller.player
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Buffering / Reconnecting / Error indicator
        if (state.phase == IptvPlaybackPhase.CONNECTING ||
            state.phase == IptvPlaybackPhase.BUFFERING ||
            state.phase == IptvPlaybackPhase.RECONNECTING ||
            state.phase == IptvPlaybackPhase.ERROR
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp))
                    .background(IptvDesignTokens.HudPanelBg)
                    .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val label = when (state.phase) {
                        IptvPlaybackPhase.CONNECTING -> if (state.isVodMode) "Loading ${state.vodTitle ?: "video"}…" else "Tuning ${state.channel?.name ?: "channel"}…"
                        IptvPlaybackPhase.BUFFERING -> "Buffering…"
                        IptvPlaybackPhase.RECONNECTING -> state.errorMessage ?: "Reconnecting…"
                        IptvPlaybackPhase.ERROR -> state.errorMessage ?: "Unable to play stream"
                        else -> ""
                    }
                    val isBuffering = state.phase != IptvPlaybackPhase.ERROR
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color.White,
                            )
                        }
                        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (state.phase == IptvPlaybackPhase.ERROR) {
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IptvTvPillButton("Retry", emphasized = true, focusRequester = retryFocusRequester) { controller.retryNow() }
                            IptvTvPillButton("Close") { onClose() }
                        }
                    }
                }
            }
        }

        // Player Chrome Scrim & Controls (03-player-live.png / 04-player-behind-live.png)
        AnimatedVisibility(
            visible = controlsVisible && activePanel == PlayerOverlayPanel.NONE,
            enter = EnterTransition.None,
            exit = ExitTransition.None,
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(IptvDesignTokens.PlayerScrimBrush)
                    .padding(horizontal = 44.dp, vertical = 28.dp),
            ) {
                // Top-left Channel / VOD Badge + Top-right Clock & Hint
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.isVodMode) {
                        Column {
                            Text(
                                text = "IPTV VOD",
                                color = IptvDesignTokens.TextTertiary,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = state.vodTitle ?: "",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        val ch = state.channel
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(IptvDesignTokens.channelTint(ch?.channelKey ?: "ch")),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (!ch?.logoUrl.isNullOrBlank()) {
                                val context = LocalContext.current
                                val logoRequest = remember(ch?.logoUrl) {
                                    ImageRequest.Builder(context)
                                        .data(ch?.logoUrl)
                                        .size(72, 72)
                                        .allowRgb565(true)
                                        .crossfade(false)
                                        .build()
                                }
                                AsyncImage(
                                    model = logoRequest,
                                    contentDescription = ch?.name,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.size(28.dp),
                                )
                            } else {
                                Text(ch?.name?.take(3)?.uppercase() ?: "TV", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "CH ${ch?.number ?: "–"}",
                                color = IptvDesignTokens.TextTertiary,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = ch?.name ?: "",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    if (!showStatsHud) {
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = IptvGuideTimeline.formatClockHm(System.currentTimeMillis()),
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (state.isVodMode) "◀ ▶ Seek -10s / +30s" else "▲ ▼ Press Up/Down to change channel",
                                color = IptvDesignTokens.TextTertiary,
                                fontSize = 9.sp,
                            )
                        }
                    }
                }

                // Bottom Overlay: Programme / VOD info + Timeline Scrubber + Control pills
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth(),
                ) {
                    val prog = state.currentProgram
                    val ch = state.channel
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (state.isVodMode) {
                                    state.vodSubtitle ?: "IPTV On Demand"
                                } else {
                                    "${ch?.name ?: ""} · ${if (state.isLiveMode) "Live" else "Catch-up"}"
                                },
                                color = IptvDesignTokens.TextSecondary,
                                fontSize = 11.sp,
                            )
                            Row(
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = if (state.isVodMode) (state.vodTitle ?: "") else (prog?.title ?: ch?.name ?: ""),
                                    color = Color.White,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!state.isVodMode && prog != null) {
                                    Text(
                                        text = "${IptvGuideTimeline.formatClockHm(prog.startUtcMs)} – ${IptvGuideTimeline.formatClockHm(prog.endUtcMs)}",
                                        color = IptvDesignTokens.TextSecondary,
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(bottom = 2.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.height(5.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                state.stats.formatBadge?.let { StreamFormatChip(it) }
                                state.stats.fpsBadge?.let { StreamFormatChip(it) }
                                state.stats.audioBadge?.let { StreamFormatChip(it) }
                            }
                        }

                        if (!state.isVodMode) {
                            state.nextProgram?.let { upNext ->
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(IptvDesignTokens.Surface1)
                                        .border(0.5.dp, IptvDesignTokens.BorderSubtle, CircleShape)
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "UP NEXT ${IptvGuideTimeline.formatClockHm(upNext.startUtcMs)}",
                                            color = IptvDesignTokens.TextTertiary,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Text(
                                            text = upNext.title,
                                            color = Color.White,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Scrubber
                    val now = System.currentTimeMillis()
                    val liveEdgeFraction = when {
                        state.isVodMode -> 1f
                        prog != null && prog.durationMs > 0L -> ((now - prog.startUtcMs).toFloat() / prog.durationMs).coerceIn(0f, 1f)
                        else -> 1f
                    }
                    val playheadFraction = when {
                        !state.isLiveMode && state.catchUpDurationMs > 0L ->
                            (state.catchUpPositionMs.toFloat() / state.catchUpDurationMs).coerceIn(0f, 1f)
                        prog != null && prog.durationMs > 0L ->
                            ((state.playheadClockMs - prog.startUtcMs).toFloat() / prog.durationMs).coerceIn(0f, liveEdgeFraction)
                        else -> liveEdgeFraction
                    }
                    LiveProgrammeScrubber(
                        playheadFraction = playheadFraction,
                        liveEdgeFraction = liveEdgeFraction,
                        showLiveEdgeTick = state.isLiveMode,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(14.dp),
                    )

                    Spacer(Modifier.height(4.dp))

                    // Time readout row
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (state.isVodMode) {
                            val posMs = state.catchUpPositionMs.coerceAtLeast(0L)
                            val durMs = state.catchUpDurationMs.coerceAtLeast(0L)
                            Text(
                                text = formatTvVodTime(posMs),
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.weight(1f))
                            if (durMs > 0L) {
                                val rem = (durMs - posMs).coerceAtLeast(0L)
                                Text(
                                    text = "${formatTvVodTime(rem)} left · Total ${formatTvVodTime(durMs)}",
                                    color = IptvDesignTokens.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        } else {
                            Text(
                                text = IptvGuideTimeline.formatClockHms(state.playheadClockMs),
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (!state.isAtLiveEdge && state.behindLiveMs > 5_000L) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = IptvGuideTimeline.formatBehindLive(state.behindLiveMs),
                                    color = IptvDesignTokens.TextSecondary,
                                    fontSize = 11.sp,
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            if (prog != null) {
                                val left = (prog.endUtcMs - state.playheadClockMs).coerceAtLeast(0L)
                                Text(
                                    text = "${IptvGuideTimeline.formatDurationHuman(left)} left · Ends ${IptvGuideTimeline.formatClockHm(prog.endUtcMs)}",
                                    color = IptvDesignTokens.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Control buttons bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PlayerRoundButton(
                            icon = Icons.Rounded.Replay10,
                            onClick = { controller.seekRelative(-10_000L) },
                        )
                        PlayerRoundButton(
                            icon = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            focusRequester = playPauseFocusRequester,
                            onClick = { controller.togglePlayPause() },
                        )
                        PlayerRoundButton(
                            icon = Icons.Rounded.Forward30,
                            enabled = !state.isLiveMode || !state.isAtLiveEdge,
                            onClick = { controller.seekRelative(30_000L) },
                        )

                        if (!state.isVodMode) {
                            // LIVE (red filled) vs Go Live (outlined with red dot)
                            LiveEdgeButton(
                                isAtLiveEdge = state.isLiveMode && state.isAtLiveEdge,
                                onClick = { controller.goLive() },
                            )
                        } else if (state.hasNextVodEpisode) {
                            IptvTvPillButton(label = "Next Episode", icon = Icons.Rounded.SkipNext) {
                                controller.playNextVodEpisode()
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        if (!state.isVodMode) {
                            if (ch != null) {
                                PlayerRoundButton(
                                    icon = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                    tint = if (isFavorite) IptvDesignTokens.WarningYellow else Color.White,
                                    onClick = { onToggleFavorite(ch) },
                                )
                            }
                            PlayerRoundButton(
                                icon = Icons.Rounded.Undo,
                                enabled = state.previousChannel != null,
                                onClick = { controller.zapLastChannel() },
                            )
                            IptvTvPillButton(label = "Guide", icon = Icons.Rounded.GridView) {
                                activePanel = PlayerOverlayPanel.MINI_GUIDE
                            }
                        }
                        PlayerRoundButton(
                            icon = Icons.AutoMirrored.Rounded.VolumeUp,
                            onClick = { activePanel = PlayerOverlayPanel.AUDIO },
                        )
                        IptvTvPillButton(label = "Playback Menu", icon = Icons.Rounded.Tune) {
                            activePanel = PlayerOverlayPanel.PLAYBACK_MENU
                        }
                        PlayerRoundButton(
                            icon = Icons.Rounded.Close,
                            onClick = onClose,
                        )
                    }
                }
            }
        }

        // Top-right Playback Stats HUD (05-stats-hud.png)
        AnimatedVisibility(
            visible = showStatsHud && activePanel == PlayerOverlayPanel.NONE,
            enter = EnterTransition.None,
            exit = ExitTransition.None,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 24.dp, end = 28.dp),
        ) {
            IptvStatsHud(
                stats = state.stats,
                isLive = state.isLiveMode,
                onClose = { showStatsHud = false },
            )
        }

        // Slide-over Audio Track Picker (19-player-audio-tracks.png)
        AnimatedVisibility(
            visible = activePanel == PlayerOverlayPanel.AUDIO,
            enter = EnterTransition.None,
            exit = ExitTransition.None,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 28.dp, end = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .width(240.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(IptvDesignTokens.MenuPanelBg)
                    .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("AUDIO", color = IptvDesignTokens.TextTertiary, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Spacer(Modifier.height(4.dp))
                if (state.audioTracks.isEmpty()) {
                    MenuActionRow(
                        label = "Default track",
                        checked = true,
                        focusRequester = audioFirstFocusRequester,
                        onClick = { activePanel = PlayerOverlayPanel.NONE },
                    )
                } else {
                    state.audioTracks.forEachIndexed { idx, track ->
                        MenuActionRow(
                            label = track.label,
                            checked = track.isSelected,
                            focusRequester = if (idx == 0) audioFirstFocusRequester else null,
                            onClick = {
                                controller.selectAudioTrack(track)
                                activePanel = PlayerOverlayPanel.NONE
                            },
                        )
                    }
                }
            }
        }

        // Slide-over Playback Menu (20-player-playback-menu.png)
        AnimatedVisibility(
            visible = activePanel == PlayerOverlayPanel.PLAYBACK_MENU,
            enter = EnterTransition.None,
            exit = ExitTransition.None,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 28.dp, top = 24.dp, bottom = 24.dp),
        ) {
            LazyColumn(
                modifier = Modifier
                    .width(270.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(IptvDesignTokens.MenuPanelBg)
                    .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item {
                    Text("Playback Menu", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    MenuSectionCaption("AUDIO")
                }
                if (state.audioTracks.isEmpty()) {
                    item {
                        MenuActionRow(
                            label = "Default track",
                            checked = true,
                            focusRequester = playbackMenuFirstFocusRequester,
                            onClick = {},
                        )
                    }
                } else {
                    itemsIndexed(state.audioTracks, key = { _, it -> it.id }) { idx, tr ->
                        MenuActionRow(
                            label = tr.label,
                            checked = tr.isSelected,
                            focusRequester = if (idx == 0) playbackMenuFirstFocusRequester else null,
                        ) { controller.selectAudioTrack(tr) }
                    }
                }
                item {
                    Spacer(Modifier.height(8.dp))
                    MenuSectionCaption("SUBTITLES")
                    MenuActionRow("Off", checked = state.subtitleTracks.none { it.isSelected }) {
                        controller.selectSubtitleTrack(null)
                    }
                }
                items(state.subtitleTracks, key = { it.id }) { sub ->
                    MenuActionRow(sub.label, checked = sub.isSelected) { controller.selectSubtitleTrack(sub) }
                }
                item {
                    Spacer(Modifier.height(8.dp))
                    MenuSectionCaption("DISPLAY")
                    MenuActionRow(
                        label = "Playback stats",
                        trailing = if (showStatsHud) "ON" else "OFF",
                    ) {
                        showStatsHud = !showStatsHud
                        activePanel = PlayerOverlayPanel.NONE
                    }
                }
                state.channel?.let { ch ->
                    item {
                        Spacer(Modifier.height(8.dp))
                        MenuSectionCaption("CHANNEL")
                        MenuActionRow(if (isFavorite) "Remove from Favourites" else "Add to Favourites") {
                            onToggleFavorite(ch)
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(8.dp))
                    MenuSectionCaption("SLEEP TIMER")
                }
                items(IptvSleepTimerMode.entries) { mode ->
                    val endSuffix = if (mode == IptvSleepTimerMode.END_OF_PROGRAM && state.currentProgram != null) {
                        " (${IptvGuideTimeline.formatClockHm(state.currentProgram!!.endUtcMs)})"
                    } else {
                        ""
                    }
                    MenuActionRow(
                        label = "${mode.label}$endSuffix",
                        checked = state.sleepTimerMode == mode,
                    ) {
                        controller.setSleepTimer(mode)
                    }
                }
            }
        }

        // Slide-over Mini-Guide channel switcher
        AnimatedVisibility(
            visible = activePanel == PlayerOverlayPanel.MINI_GUIDE,
            enter = EnterTransition.None,
            exit = ExitTransition.None,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 28.dp, top = 24.dp, bottom = 24.dp),
        ) {
            Column(
                modifier = Modifier
                    .width(290.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(16.dp))
                    .background(IptvDesignTokens.MenuPanelBg)
                    .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
            ) {
                Text("Channels", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                val activeMiniIdx = state.categoryChannels.indexOfFirst {
                    it.channelKey == state.channel?.channelKey && it.accountId == state.channel?.accountId
                }.coerceAtLeast(0)
                LazyColumn(
                    state = miniGuideListState,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    itemsIndexed(state.categoryChannels, key = { _, it -> "${it.accountId}|${it.channelKey}" }) { idx, ch ->
                        val active = ch.channelKey == state.channel?.channelKey && ch.accountId == state.channel?.accountId
                        MenuActionRow(
                            label = "${ch.number}  ${ch.name}",
                            checked = active,
                            focusRequester = if (idx == activeMiniIdx) miniGuideFocusRequester else null,
                            onClick = {
                                controller.openLive(ch, state.categoryChannels)
                                activePanel = PlayerOverlayPanel.NONE
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamFormatChip(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(IptvDesignTokens.Surface2)
            .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(5.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text = text, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun LiveProgrammeScrubber(
    playheadFraction: Float,
    liveEdgeFraction: Float,
    showLiveEdgeTick: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val midY = size.height / 2f
        val w = size.width
        val liveX = (w * liveEdgeFraction.coerceIn(0f, 1f))
        val playX = (w * playheadFraction.coerceIn(0f, 1f))

        // Dotted upcoming portion (liveEdge..end)
        drawLine(
            color = Color.White.copy(alpha = 0.28f),
            start = Offset(liveX, midY),
            end = Offset(w, midY),
            strokeWidth = 3f,
            cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 7f)),
        )
        // Solid rewind/DVR track (0..liveEdge)
        drawLine(
            color = Color.White.copy(alpha = 0.45f),
            start = Offset(0f, midY),
            end = Offset(liveX, midY),
            strokeWidth = 3f,
            cap = StrokeCap.Round,
        )
        // Played bar (0..playhead)
        drawLine(
            color = Color.White,
            start = Offset(0f, midY),
            end = Offset(playX, midY),
            strokeWidth = 3.5f,
            cap = StrokeCap.Round,
        )
        // Red live-edge tick
        if (showLiveEdgeTick) {
            drawLine(
                color = IptvDesignTokens.LiveRed,
                start = Offset(liveX, midY - 6f),
                end = Offset(liveX, midY + 6f),
                strokeWidth = 2.5f,
                cap = StrokeCap.Round,
            )
        }
        // White playhead thumb
        drawCircle(
            color = Color.White,
            radius = 5.5f,
            center = Offset(playX, midY),
        )
    }
}

@Composable
private fun PlayerRoundButton(
    icon: ImageVector,
    tint: Color = Color.White,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(32.dp)
            .alpha(if (enabled) 1f else 0.35f)
            .clip(CircleShape)
            .background(if (focused) IptvDesignTokens.FocusBg else IptvDesignTokens.Surface2)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .focusable(enabled)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (focused) IptvDesignTokens.FocusFg else tint,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun LiveEdgeButton(
    isAtLiveEdge: Boolean,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> IptvDesignTokens.FocusBg
        isAtLiveEdge -> IptvDesignTokens.LiveRed
        else -> IptvDesignTokens.Surface1
    }
    val fg = if (focused) IptvDesignTokens.FocusFg else Color.White

    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(CircleShape)
            .background(bg)
            .then(
                if (!isAtLiveEdge && !focused) {
                    Modifier.border(0.75.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                } else {
                    Modifier
                },
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (isAtLiveEdge && !focused) Color.White else IptvDesignTokens.LiveRed),
        )
        Text(
            text = if (isAtLiveEdge) "LIVE" else "Go Live",
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun MenuSectionCaption(text: String) {
    Text(
        text = text,
        color = IptvDesignTokens.TextTertiary,
        fontSize = 9.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.2.sp,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun MenuActionRow(
    label: String,
    checked: Boolean = false,
    trailing: String? = null,
    focusRequester: FocusRequester? = null,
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
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (checked) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = fg, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = label,
            color = fg,
            fontSize = 11.sp,
            fontWeight = if (checked || focused) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Text(
                text = trailing,
                color = if (focused) IptvDesignTokens.FocusFg.copy(alpha = 0.7f) else IptvDesignTokens.TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
