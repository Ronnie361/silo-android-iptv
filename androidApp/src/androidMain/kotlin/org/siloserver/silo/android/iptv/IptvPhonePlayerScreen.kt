@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package org.siloserver.silo.android.iptv

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.BrightnessLow
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import org.siloserver.silo.iptv.IptvChannel
import org.siloserver.silo.iptv.IptvGuideTimeline
import org.siloserver.silo.iptv.player.IptvPlaybackPhase
import org.siloserver.silo.iptv.player.IptvPlayerController
import org.siloserver.silo.iptv.player.IptvSleepTimerMode
import org.siloserver.silo.iptv.ui.IptvDesignTokens
import org.siloserver.silo.iptv.ui.IptvStatsHud

private enum class PhonePlayerSheet { NONE, CHANNELS, MENU }

/**
 * Full-screen touch Live TV player for Phone & Tablet.
 */
@Composable
fun IptvPhonePlayerScreen(
    controller: IptvPlayerController,
    isFavorite: Boolean,
    showStatsByDefault: Boolean,
    onToggleFavorite: (IptvChannel) -> Unit,
    onClose: () -> Unit,
) {
    val state by controller.state.collectAsState()
    var controlsVisible by remember { mutableStateOf(true) }
    var activeSheet by remember { mutableStateOf(PhonePlayerSheet.NONE) }
    var showStats by remember { mutableStateOf(showStatsByDefault) }
    var lastTapMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(controlsVisible, lastTapMs, state.isPlaying, activeSheet) {
        if (controlsVisible && state.isPlaying && activeSheet == PhonePlayerSheet.NONE) {
            delay(5_000L)
            controlsVisible = false
        }
    }

    val context = LocalContext.current
    val view = LocalView.current
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    var gestureHudKind by remember { mutableStateOf<String?>(null) } // "volume" | "brightness"
    var gestureHudLevel by remember { mutableFloatStateOf(0.5f) }
    var gestureDragActive by remember { mutableStateOf(false) }
    var currentBrightness by remember {
        mutableFloatStateOf(
            runCatching {
                val raw = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                (raw / 255f).coerceIn(0.05f, 1f)
            }.getOrDefault(0.5f),
        )
    }

    LaunchedEffect(gestureDragActive) {
        if (!gestureDragActive && gestureHudKind != null) {
            delay(750L)
            gestureHudKind = null
        }
    }

    DisposableEffect(view) {
        val window = view.context.findActivityWindow()
        val originalBrightness = window?.attributes?.screenBrightness
            ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        if (originalBrightness > 0f) {
            currentBrightness = originalBrightness.coerceIn(0.02f, 1f)
        }
        val controllerCompat = window?.let { WindowCompat.getInsetsController(it, view) }
        controllerCompat?.apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            window?.let { w ->
                val attrs = w.attributes
                attrs.screenBrightness = originalBrightness
                w.attributes = attrs
            }
            controllerCompat?.show(WindowInsetsCompat.Type.systemBars())
            controller.stopAndRelease()
        }
    }

    BackHandler {
        when {
            activeSheet != PhonePlayerSheet.NONE -> activeSheet = PhonePlayerSheet.NONE
            showStats -> showStats = false
            else -> onClose()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        if (activeSheet != PhonePlayerSheet.NONE) {
                            activeSheet = PhonePlayerSheet.NONE
                        } else {
                            controlsVisible = !controlsVisible
                            lastTapMs = System.currentTimeMillis()
                        }
                    },
                    onDoubleTap = { offset ->
                        if (activeSheet == PhonePlayerSheet.NONE) {
                            when {
                                offset.x < size.width * 0.32f -> {
                                    controller.seekRelative(-10_000L)
                                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                }
                                offset.x > size.width * 0.68f -> {
                                    controller.seekRelative(10_000L)
                                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                }
                                else -> controller.togglePlayPause()
                            }
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                var dragMode: String? = null
                var totalDy = 0f
                var startVol = 0
                var lastVol = 0
                var startBright = 0.5f
                detectVerticalDragGestures(
                    onDragStart = { start ->
                        if (activeSheet != PhonePlayerSheet.NONE) {
                            dragMode = null
                            return@detectVerticalDragGestures
                        }
                        totalDy = 0f
                        dragMode = when {
                            start.x < size.width * 0.35f -> {
                                startBright = currentBrightness
                                "brightness"
                            }
                            start.x > size.width * 0.65f -> {
                                startVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                lastVol = startVol
                                "volume"
                            }
                            else -> null
                        }
                    },
                    onDragEnd = {
                        dragMode = null
                        gestureDragActive = false
                    },
                    onDragCancel = {
                        dragMode = null
                        gestureDragActive = false
                    },
                    onVerticalDrag = { change, dragAmount ->
                        val mode = dragMode ?: return@detectVerticalDragGestures
                        change.consume()
                        totalDy += dragAmount
                        val fullRangePx = minOf(size.height * 0.6f, 280.dp.toPx()).coerceAtLeast(1f)
                        when (mode) {
                            "brightness" -> {
                                val next = (startBright - totalDy / fullRangePx).coerceIn(0.02f, 1f)
                                currentBrightness = next
                                view.context.findActivityWindow()?.let { w ->
                                    val attrs = w.attributes
                                    attrs.screenBrightness = next
                                    w.attributes = attrs
                                }
                                gestureHudKind = "brightness"
                                gestureHudLevel = next
                                gestureDragActive = true
                            }
                            "volume" -> {
                                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                val target = (startVol + (-totalDy / fullRangePx * maxVol).roundToInt())
                                    .coerceIn(0, maxVol)
                                if (target != lastVol) {
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                                    lastVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                gestureHudKind = "volume"
                                gestureHudLevel = lastVol.toFloat() / maxVol
                                gestureDragActive = true
                            }
                        }
                    },
                )
            },
    ) {
        key(state.playerGeneration) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        keepScreenOn = true
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        player = controller.player
                    }
                },
                update = { view ->
                    if (view.player !== controller.player) view.player = controller.player
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Brightness / Volume gesture HUD pill
        AnimatedVisibility(
            visible = gestureHudKind != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 24.dp),
        ) {
            val isBright = gestureHudKind == "brightness"
            val icon = if (isBright) {
                when {
                    gestureHudLevel < 0.34f -> Icons.Rounded.BrightnessLow
                    gestureHudLevel < 0.67f -> Icons.Rounded.BrightnessMedium
                    else -> Icons.Rounded.BrightnessHigh
                }
            } else {
                when {
                    gestureHudLevel <= 0f -> Icons.AutoMirrored.Rounded.VolumeOff
                    gestureHudLevel < 0.5f -> Icons.AutoMirrored.Rounded.VolumeDown
                    else -> Icons.AutoMirrored.Rounded.VolumeUp
                }
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(IptvDesignTokens.HudPanelBg)
                    .border(1.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                Box(
                    modifier = Modifier
                        .width(136.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.25f)),
                ) {
                    Box(
                        modifier = Modifier
                            .width(136.dp * gestureHudLevel.coerceIn(0f, 1f))
                            .height(4.dp)
                            .background(Color.White),
                    )
                }
                Text(
                    text = "${(gestureHudLevel * 100).roundToInt()}%",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.width(34.dp),
                )
            }
        }

        val isBufferingPhase = state.phase == IptvPlaybackPhase.CONNECTING ||
            state.phase == IptvPlaybackPhase.BUFFERING ||
            state.phase == IptvPlaybackPhase.RECONNECTING
        val isErrorPhase = state.phase == IptvPlaybackPhase.ERROR
        val overlayShowing = controlsVisible && activeSheet == PhonePlayerSheet.NONE
        val phaseMessage = when (state.phase) {
            IptvPlaybackPhase.CONNECTING -> if (state.isVodMode) "Loading ${state.vodTitle ?: "video"}…" else "Tuning ${state.channel?.name ?: "channel"}…"
            IptvPlaybackPhase.BUFFERING -> "Buffering…"
            IptvPlaybackPhase.RECONNECTING -> state.errorMessage ?: "Reconnecting…"
            IptvPlaybackPhase.ERROR -> state.errorMessage ?: "Playback error"
            else -> ""
        }

        // Standalone Buffering / Error overlay — hidden when controls are visible during
        // buffering so it NEVER overlaps the center play/pause transport row.
        if (isErrorPhase || (isBufferingPhase && !overlayShowing)) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(14.dp))
                    .background(IptvDesignTokens.HudPanelBg)
                    .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (isBufferingPhase) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.2.dp,
                            color = Color.White,
                        )
                    }
                    Text(phaseMessage, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                if (isErrorPhase) {
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = { controller.retryNow() }) {
                        Text("Retry")
                    }
                }
            }
        }

        // Touch controls overlay
        AnimatedVisibility(
            visible = overlayShowing,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(IptvDesignTokens.PlayerScrimBrush)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(16.dp),
            ) {
                // Top bar: Close + Channel Info + Favourite + Stats/Menu
                Row(
                    modifier = Modifier.align(Alignment.TopStart).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (state.isVodMode) {
                                state.vodTitle ?: "IPTV VOD"
                            } else {
                                "CH ${state.channel?.number ?: "–"} · ${state.channel?.name ?: ""}"
                            },
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.isVodMode) {
                            state.vodSubtitle?.takeIf { it.isNotBlank() }?.let { sub ->
                                Text(
                                    text = sub,
                                    color = IptvDesignTokens.TextSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            state.currentProgram?.let { prog ->
                                Text(
                                    text = "${prog.title} · ${IptvGuideTimeline.formatClockHm(prog.startUtcMs)}–${IptvGuideTimeline.formatClockHm(prog.endUtcMs)}",
                                    color = IptvDesignTokens.TextSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (!state.isVodMode) {
                        state.channel?.let { ch ->
                            IconButton(onClick = { onToggleFavorite(ch) }) {
                                Icon(
                                    imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                    contentDescription = "Favourite",
                                    tint = if (isFavorite) IptvDesignTokens.WarningYellow else Color.White,
                                )
                            }
                        }
                        IconButton(onClick = { activeSheet = PhonePlayerSheet.CHANNELS }) {
                            Icon(Icons.Rounded.GridView, contentDescription = "Channels", tint = Color.White)
                        }
                    }
                    IconButton(onClick = { activeSheet = PhonePlayerSheet.MENU }) {
                        Icon(Icons.Rounded.Tune, contentDescription = "Playback menu", tint = Color.White)
                    }
                }

                // Center Transport & Channel Zapping (hidden on Error so Error/Retry card owns center)
                if (!isErrorPhase) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!state.isVodMode) {
                                IconButton(onClick = { controller.zapPrevious(); lastTapMs = System.currentTimeMillis() }) {
                                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Previous channel", tint = Color.White, modifier = Modifier.size(30.dp))
                                }
                            }
                            IconButton(onClick = { controller.seekRelative(-10_000L); lastTapMs = System.currentTimeMillis() }) {
                                Icon(Icons.Rounded.Replay10, contentDescription = "Rewind 10s", tint = Color.White, modifier = Modifier.size(32.dp))
                            }
                            Box(
                                modifier = Modifier
                                    .size(54.dp)
                                    .clip(CircleShape)
                                    .background(Color.White)
                                    .clickable { controller.togglePlayPause(); lastTapMs = System.currentTimeMillis() },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isBufferingPhase) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(26.dp),
                                        strokeWidth = 2.6.dp,
                                        color = IptvDesignTokens.FocusFg,
                                    )
                                } else {
                                    Icon(
                                        imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = "Play/Pause",
                                        tint = IptvDesignTokens.FocusFg,
                                        modifier = Modifier.size(30.dp),
                                    )
                                }
                            }
                            val forwardEnabled = !state.isLiveMode || !state.isAtLiveEdge
                            IconButton(
                                enabled = forwardEnabled,
                                onClick = { controller.seekRelative(30_000L); lastTapMs = System.currentTimeMillis() },
                                modifier = Modifier.alpha(if (forwardEnabled) 1f else 0.35f),
                            ) {
                                Icon(Icons.Rounded.Forward30, contentDescription = "Forward 30s", tint = Color.White, modifier = Modifier.size(32.dp))
                            }
                            if (!state.isVodMode) {
                                IconButton(onClick = { controller.zapNext(); lastTapMs = System.currentTimeMillis() }) {
                                    Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Next channel", tint = Color.White, modifier = Modifier.size(30.dp))
                                }
                            } else if (state.hasNextVodEpisode) {
                                IconButton(onClick = { controller.playNextVodEpisode(); lastTapMs = System.currentTimeMillis() }) {
                                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next episode", tint = Color.White, modifier = Modifier.size(30.dp))
                                }
                            }
                        }
                        if (isBufferingPhase) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(IptvDesignTokens.HudPanelBg)
                                    .border(0.5.dp, IptvDesignTokens.BorderSubtle, CircleShape)
                                    .padding(horizontal = 14.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = phaseMessage,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                // Bottom live / VOD bar
                Column(modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
                    if (state.isVodMode) {
                        val durMs = state.catchUpDurationMs.coerceAtLeast(0L)
                        val posMs = state.catchUpPositionMs.coerceIn(0L, durMs.coerceAtLeast(1L))
                        if (durMs > 0L) {
                            Slider(
                                value = (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f),
                                onValueChange = { frac ->
                                    controller.seekTo((frac * durMs).toLong())
                                    lastTapMs = System.currentTimeMillis()
                                },
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = Color.White,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                                ),
                                modifier = Modifier.fillMaxWidth().height(28.dp),
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "${formatVodDurationMs(posMs)} / ${if (durMs > 0L) formatVodDurationMs(durMs) else "--:--"}",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            state.stats.formatBadge?.let {
                                Text(it, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            state.stats.fpsBadge?.let {
                                Text(it, color = IptvDesignTokens.TextSecondary, fontSize = 11.sp)
                            }
                            Spacer(Modifier.weight(1f))
                            if (state.hasNextVodEpisode) {
                                Text(
                                    text = "Next Episode ›",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(IptvDesignTokens.Surface2)
                                        .clickable { controller.playNextVodEpisode(); lastTapMs = System.currentTimeMillis() }
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val atEdge = state.isLiveMode && state.isAtLiveEdge
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (atEdge) IptvDesignTokens.LiveRed else IptvDesignTokens.Surface2)
                                    .clickable { controller.goLive(); lastTapMs = System.currentTimeMillis() }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(if (atEdge) Color.White else IptvDesignTokens.LiveRed))
                                Text(if (atEdge) "LIVE" else "Go Live", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            state.stats.formatBadge?.let {
                                Text(it, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            state.stats.fpsBadge?.let {
                                Text(it, color = IptvDesignTokens.TextSecondary, fontSize = 11.sp)
                            }
                            Spacer(Modifier.weight(1f))
                            state.nextProgram?.let { upNext ->
                                Text(
                                    text = "Up Next: ${upNext.title}",
                                    color = IptvDesignTokens.TextSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Toggleable Playback Stats HUD
        if (showStats && activeSheet == PhonePlayerSheet.NONE) {
            IptvStatsHud(
                stats = state.stats,
                isLive = state.isLiveMode,
                onClose = { showStats = false },
                panelWidth = 310.dp,
                compactWidth = 240.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 56.dp, end = 12.dp),
            )
        }

        // Mini-Guide / Playback Menu overlay sheet
        if (activeSheet != PhonePlayerSheet.NONE) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .background(IptvDesignTokens.MenuPanelBg)
                    .border(0.5.dp, IptvDesignTokens.BorderSubtle, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .navigationBarsPadding()
                    .padding(16.dp),
            ) {
                when (activeSheet) {
                    PhonePlayerSheet.CHANNELS -> {
                        Column {
                            Text("Channels", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(10.dp))
                            LazyColumn(modifier = Modifier.height(280.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(state.categoryChannels, key = { "${it.accountId}|${it.channelKey}" }) { ch ->
                                    val active = ch.channelKey == state.channel?.channelKey && ch.accountId == state.channel?.accountId
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (active) IptvDesignTokens.Surface2 else Color.Transparent)
                                            .clickable {
                                                controller.openLive(ch, state.categoryChannels)
                                                activeSheet = PhonePlayerSheet.NONE
                                            }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("${ch.number}", color = IptvDesignTokens.TextTertiary, fontSize = 12.sp, modifier = Modifier.width(34.dp))
                                        Text(ch.name, color = Color.White, fontSize = 14.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f))
                                        if (active) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }

                    PhonePlayerSheet.MENU -> {
                        LazyColumn(modifier = Modifier.height(300.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            item {
                                Text("Playback Menu", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(IptvDesignTokens.Surface1)
                                        .clickable {
                                            showStats = !showStats
                                            activeSheet = PhonePlayerSheet.NONE
                                        }
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("Playback Stats HUD", color = Color.White, fontSize = 14.sp)
                                    Text(if (showStats) "ON" else "OFF", color = IptvDesignTokens.ActiveBadgeGreen, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            if (state.audioTracks.isNotEmpty()) {
                                item { Text("AUDIO", color = IptvDesignTokens.TextTertiary, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
                                items(state.audioTracks, key = { it.id }) { tr ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { controller.selectAudioTrack(tr); activeSheet = PhonePlayerSheet.NONE }
                                            .padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(tr.label, color = Color.White, fontSize = 14.sp)
                                        if (tr.isSelected) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                            if (state.subtitleTracks.isNotEmpty()) {
                                item { Text("SUBTITLES", color = IptvDesignTokens.TextTertiary, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
                                item {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { controller.selectSubtitleTrack(null); activeSheet = PhonePlayerSheet.NONE }
                                            .padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text("Off", color = Color.White, fontSize = 14.sp)
                                        if (state.subtitleTracks.none { it.isSelected }) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    }
                                }
                                items(state.subtitleTracks, key = { it.id }) { sub ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { controller.selectSubtitleTrack(sub); activeSheet = PhonePlayerSheet.NONE }
                                            .padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(sub.label, color = Color.White, fontSize = 14.sp)
                                        if (sub.isSelected) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                            item { Text("SLEEP TIMER", color = IptvDesignTokens.TextTertiary, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
                            items(IptvSleepTimerMode.entries) { mode ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { controller.setSleepTimer(mode); activeSheet = PhonePlayerSheet.NONE }
                                        .padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(mode.label, color = Color.White, fontSize = 14.sp)
                                    if (state.sleepTimerMode == mode) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }

                    PhonePlayerSheet.NONE -> {}
                }
            }
        }
    }
}

private tailrec fun Context.findActivityWindow(): android.view.Window? = when (this) {
    is Activity -> window
    is ContextWrapper -> baseContext.findActivityWindow()
    else -> null
}
