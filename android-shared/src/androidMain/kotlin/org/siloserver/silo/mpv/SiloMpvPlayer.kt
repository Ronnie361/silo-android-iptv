package org.siloserver.silo.mpv

import android.app.ActivityManager
import android.content.Context
import android.media.AudioAttributes as AndroidAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.BasePlayer
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import dev.jdtech.mpv.MPVLib
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToLong

data class MpvTrackInfo(
    val id: Int,
    val type: String,
    val title: String?,
    val lang: String?,
    val codec: String?,
    val selected: Boolean,
    val external: Boolean,
    val audioChannels: Int = Format.NO_VALUE,
    val sampleRate: Int = Format.NO_VALUE,
    val width: Int = Format.NO_VALUE,
    val height: Int = Format.NO_VALUE,
    val fps: Float = Format.NO_VALUE.toFloat(),
)

data class MpvTelemetrySnapshot(
    val videoCodec: String? = null,
    val hwdec: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Float = 0f,
    val videoBitrateBps: Double? = null,
    val audioCodec: String? = null,
    val audioChannels: Int = 0,
    val audioSampleRate: Int = 0,
    val audioBitrateBps: Double? = null,
    val forwardCacheSec: Double = 0.0,
    val droppedFrames: Int = 0,
)

/**
 * Media3 [Player] implementation backed by `dev.jdtech.mpv.MPVLib`.
 *
 * Threading & stability rules (matches Findroid / mpv-android best practices):
 * - Never hold a Kotlin monitor lock across blocking `MPVLib` calls (libmpv is
 *   internally thread-safe; holding an outer lock while the native event thread
 *   calls back causes AB-BA deadlocks / ANRs).
 * - Never call back into `MPVLib` synchronously from `MPVLib.EventObserver`
 *   callbacks; always dispatch to [mainHandler].
 * - Observe `time-pos`, `duration`, and `demuxer-cache-time` as `MPV_FORMAT_INT64`
 *   (1 Hz) rather than `MPV_FORMAT_DOUBLE` (60+ Hz) to avoid event-queue overflow.
 * - Enable FFmpeg HTTP reconnect (`stream-lavf-o`) and bound native cache memory
 *   to total device RAM so streams survive proxy idle drops and never OOM.
 */
@UnstableApi
class SiloMpvPlayer(
    private val context: Context,
    private val settingsProvider: () -> MpvSettings,
    private val httpHeadersResolver: (Uri) -> Map<String, String> = { emptyMap() },
    private val onAuthRefreshNeeded: (() -> Boolean)? = null,
    private val isLiveOptimized: Boolean = false,
    private val handleAudioFocus: Boolean = true,
    private val seekBackIncrementMs: Long = 10_000L,
    private val seekForwardIncrementMs: Long = 30_000L,
) : BasePlayer(), MPVLib.EventObserver {

    private val appContext = context.applicationContext
    private val mainLooper = Looper.getMainLooper()
    private val mainHandler = Handler(mainLooper)
    private val listeners = CopyOnWriteArraySet<Player.Listener>()
    private val formatIdToMpvTrackId = ConcurrentHashMap<String, String>()
    private val authRefreshExecutor = Executors.newSingleThreadExecutor()
    private val released = AtomicBoolean(false)
    private val mpvRef = AtomicReference<MPVLib?>(null)

    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var resumeOnFocusGain = false

    // Accessed strictly on mainLooper
    private val mediaItems = mutableListOf<MediaItem>()
    private var currentItemIndex: Int = 0
    private var pendingStartPositionMs: Long = C.TIME_UNSET
    private var isPrepared: Boolean = false
    private var sidecarsMountedForItem: Boolean = false
    private var activeLoadGeneration: Long = 0L
    private var authRecoveryAttemptsForItem: Int = 0

    @Volatile private var playbackStateValue: Int = Player.STATE_IDLE
    @Volatile private var playWhenReadyValue: Boolean = false
    @Volatile private var mpvPausedValue: Boolean = true
    @Volatile private var pausedForCacheValue: Boolean = false
    @Volatile private var playbackSuppressionReasonValue: Int = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    @Volatile private var isLoadingValue: Boolean = false
    @Volatile private var isSeekableValue: Boolean = false
    @Volatile private var positionMsValue: Long = 0L
    @Volatile private var durationMsValue: Long = C.TIME_UNSET
    @Volatile private var bufferedPositionMsValue: Long = 0L
    @Volatile private var videoSizeValue: VideoSize = VideoSize.UNKNOWN
    @Volatile private var surfaceSizeValue: Size = Size.UNKNOWN
    @Volatile private var playbackParamsValue: PlaybackParameters = PlaybackParameters.DEFAULT
    @Volatile private var currentTracksValue: Tracks = Tracks.EMPTY
    @Volatile private var trackSelectionParamsValue: TrackSelectionParameters =
        TrackSelectionParameters.Builder().build()
    @Volatile private var playerErrorValue: PlaybackException? = null
    @Volatile private var audioAttributesValue: AudioAttributes = AudioAttributes.DEFAULT
    @Volatile private var volumeValue: Float = 1f
    @Volatile private var preMuteVolume: Float = 1f
    @Volatile private var repeatModeValue: Int = Player.REPEAT_MODE_OFF
    @Volatile private var shuffleModeValue: Boolean = false
    @Volatile private var playlistMetadataValue: MediaMetadata = MediaMetadata.EMPTY

    private var attachedSurfaceView: SurfaceView? = null
    private var attachedSurfaceHolder: SurfaceHolder? = null
    private var attachedSurface: Surface? = null
    private var surfaceAttachedToMpv = false

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            attachNativeSurface(holder.surface)
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            surfaceSizeValue = Size(width, height)
            if (width > 0 && height > 0) {
                withMpv { it.setPropertyString("android-surface-size", "${width}x${height}") }
            }
            notifyListeners { it.onSurfaceSizeChanged(width, height) }
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            detachNativeSurface()
        }
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        mainHandler.post {
            if (released.get()) return@post
            when (focusChange) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasAudioFocus = true
                    setMpvVolumeInternal(volumeValue)
                    if (resumeOnFocusGain) {
                        resumeOnFocusGain = false
                        setPlayWhenReady(true)
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    hasAudioFocus = false
                    resumeOnFocusGain = false
                    setPlayWhenReady(false)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    hasAudioFocus = false
                    resumeOnFocusGain = playWhenReadyValue
                    setPlayWhenReady(false)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    setMpvVolumeInternal(volumeValue * 0.25f)
                }
            }
        }
    }

    init {
        initMpv()
    }

    private fun initMpv() {
        val settings = settingsProvider()
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = am?.isLowRamDevice == true
        val totalRamMb = runCatching {
            val info = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(info)
            (info.totalMem / (1024L * 1024L)).toInt()
        }.getOrDefault(0)

        val (backMb, forwardMb) = computeSafeCacheBudgetMb(
            requestedBackMb = settings.backBufferMb,
            totalRamMb = totalRamMb,
            isLowRamDevice = isLowRam,
            isLiveOptimized = isLiveOptimized,
        )

        val instance = runCatching { MPVLib.create(appContext) }.getOrNull()
        if (instance == null) {
            Log.e(TAG, "MPVLib.create() returned null — native libmpv failed to load")
            return
        }

        // Core video/audio output — stay on vo=null until a valid Android Surface attaches.
        instance.setOptionString("profile", "fast")
        instance.setOptionString("vo", "null")
        instance.setOptionString("gpu-context", "android")
        instance.setOptionString("opengl-es", "yes")
        instance.setOptionString("force-window", "no")
        instance.setOptionString("hwdec", settings.hwdecMode.mpvValue)
        instance.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
        instance.setOptionString("ao", "audiotrack,opensles")
        instance.setOptionString("deinterlace", settings.deinterlaceMode.mpvValue)

        // Network resilience — prevent silent mid-stream EOF on proxy idle timeout / Wi-Fi blips.
        instance.setOptionString("tls-verify", "no")
        instance.setOptionString("ytdl", "no")
        instance.setOptionString("network-timeout", "30")
        instance.setOptionString(
            "stream-lavf-o",
            "reconnect=1,reconnect_streamed=1,reconnect_delay_max=5",
        )

        // Bounded native cache (safe for 32-bit TV boxes & phones while keeping instant RAM rewind).
        instance.setOptionString("cache", "yes")
        instance.setOptionString("cache-pause-initial", "yes")
        instance.setOptionString("cache-pause-wait", if (isLiveOptimized) "1" else "2")
        instance.setOptionString("demuxer-max-bytes", "${forwardMb}MiB")
        instance.setOptionString("demuxer-max-back-bytes", "${backMb}MiB")
        instance.setOptionString("demuxer-readahead-secs", if (isLiveOptimized) "15" else "30")
        instance.setOptionString("hr-seek", "yes")
        instance.setOptionString("hr-seek-framedrop", "yes")
        instance.setOptionString("keep-open", "no")
        instance.setOptionString("sub-auto", "no")
        instance.setOptionString("sub-font-size", "46")
        instance.setOptionString("sub-ass-override", "no")
        if (settings.audioPassthrough) {
            instance.setOptionString("audio-spdif", "ac3,eac3,dts-hd,truehd")
        }

        instance.init()
        instance.addObserver(this)

        // Observe integer seconds (1 Hz) instead of double (60 Hz) to prevent JNI event floods.
        instance.observeProperty("time-pos", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("duration", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("demuxer-cache-time", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        instance.observeProperty("pause", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        instance.observeProperty("seekable", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
        instance.observeProperty("video-params/dw", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("video-params/dh", MPVLib.MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("aid", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        instance.observeProperty("sid", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        instance.observeProperty("speed", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)

        mpvRef.set(instance)
        Log.i(
            TAG,
            "MPV initialized (hwdec=${settings.hwdecMode.mpvValue}, deinterlace=${settings.deinterlaceMode.mpvValue}, back=${backMb}MiB, fwd=${forwardMb}MiB, totalRam=${totalRamMb}MiB, live=$isLiveOptimized)",
        )
    }

    private inline fun <T> withMpv(block: (MPVLib) -> T): T? {
        if (released.get()) return null
        val instance = mpvRef.get() ?: return null
        if (released.get()) return null
        return runCatching { block(instance) }.getOrNull()
    }

    private fun postMain(block: () -> Unit) {
        if (Looper.myLooper() == mainLooper) {
            if (!released.get()) block()
        } else {
            mainHandler.post {
                if (!released.get()) block()
            }
        }
    }

    private inline fun notifyListeners(crossinline action: (Player.Listener) -> Unit) {
        postMain {
            for (l in listeners) {
                action(l)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Live audio/subtitle sync & telemetry helpers
    // -------------------------------------------------------------------------

    fun setAudioDelayMs(delayMs: Int) {
        withMpv { it.setPropertyDouble("audio-delay", delayMs / 1000.0) }
    }

    fun setSubtitleDelayMs(offsetMs: Int) {
        withMpv { it.setPropertyDouble("sub-delay", offsetMs / 1000.0) }
    }

    fun readTelemetry(): MpvTelemetrySnapshot = withMpv { m ->
        MpvTelemetrySnapshot(
            videoCodec = m.getPropertyString("video-codec")?.takeIf { it.isNotBlank() },
            hwdec = m.getPropertyString("hwdec-current")?.takeIf { it.isNotBlank() && it != "no" },
            width = m.getPropertyInt("video-params/dw") ?: videoSizeValue.width,
            height = m.getPropertyInt("video-params/dh") ?: videoSizeValue.height,
            fps = (m.getPropertyDouble("estimated-vf-fps") ?: m.getPropertyDouble("container-fps") ?: 0.0).toFloat(),
            videoBitrateBps = m.getPropertyDouble("video-bitrate")?.takeIf { it > 0.0 },
            audioCodec = m.getPropertyString("audio-codec-name")?.takeIf { it.isNotBlank() },
            audioChannels = m.getPropertyInt("audio-params/channel-count") ?: 0,
            audioSampleRate = m.getPropertyInt("audio-params/samplerate") ?: 0,
            audioBitrateBps = m.getPropertyDouble("audio-bitrate")?.takeIf { it > 0.0 },
            forwardCacheSec = (m.getPropertyDouble("demuxer-cache-duration") ?: 0.0).coerceAtLeast(0.0),
            droppedFrames = m.getPropertyInt("frame-drop-count") ?: 0,
        )
    } ?: MpvTelemetrySnapshot()

    // -------------------------------------------------------------------------
    // MPVLib.EventObserver callbacks (invoked on mpv's native event thread).
    // NEVER call back into MPVLib synchronously from here — always postMain!
    // -------------------------------------------------------------------------

    override fun event(eventId: Int) {
        if (released.get()) return
        postMain {
            when (eventId) {
                MPVLib.MpvEvent.MPV_EVENT_START_FILE -> {
                    sidecarsMountedForItem = false
                    playerErrorValue = null
                    isLoadingValue = true
                    updatePlaybackState(Player.STATE_BUFFERING)
                    notifyListeners { it.onIsLoadingChanged(true) }
                }
                MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
                    mountPendingSidecarSubtitles()
                    refreshTracksFromMpv()
                    isLoadingValue = false
                    updatePlaybackState(Player.STATE_READY)
                    notifyListeners {
                        it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
                        it.onIsLoadingChanged(false)
                        it.onRenderedFirstFrame()
                    }
                }
                MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG -> {
                    val w = withMpv { it.getPropertyInt("video-params/dw") } ?: 0
                    val h = withMpv { it.getPropertyInt("video-params/dh") } ?: 0
                    if (w > 0 && h > 0) {
                        updateVideoSize(w, h)
                        notifyListeners { it.onRenderedFirstFrame() }
                    }
                }
                MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                    if (playbackStateValue == Player.STATE_BUFFERING && !pausedForCacheValue) {
                        updatePlaybackState(Player.STATE_READY)
                    }
                    notifyListeners { it.onRenderedFirstFrame() }
                }
            }
        }
    }

    override fun eventEndFile(reason: Int, error: Int) {
        if (released.get()) return
        val generationAtEnd = activeLoadGeneration
        postMain {
            // Ignore stale STOP/EOF events from an item we already replaced via loadfile.
            if (generationAtEnd != activeLoadGeneration) return@postMain
            when (reason) {
                MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_EOF -> {
                    if (currentItemIndex + 1 < mediaItems.size) {
                        currentItemIndex++
                        loadCurrentMediaItem(0L)
                    } else {
                        isLoadingValue = false
                        updatePlaybackState(Player.STATE_ENDED)
                        notifyListeners { it.onIsLoadingChanged(false) }
                    }
                }
                MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR -> {
                    val resumeMs = positionMsValue
                    if (!isLiveOptimized && resumeMs > 0L && authRecoveryAttemptsForItem < 1) {
                        authRecoveryAttemptsForItem++
                        val expectedGen = activeLoadGeneration
                        Log.i(TAG, "MPV mid-stream error (code $error) at ${resumeMs}ms — attempting auth refresh & silent reload")
                        authRefreshExecutor.execute {
                            runCatching { onAuthRefreshNeeded?.invoke() }
                            postMain {
                                if (expectedGen == activeLoadGeneration && mediaItems.isNotEmpty()) {
                                    loadCurrentMediaItem(resumeMs, isRecoveryReload = true)
                                }
                            }
                        }
                        return@postMain
                    }
                    isLoadingValue = false
                    val ex = PlaybackException(
                        "MPV playback error (code $error)",
                        null,
                        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    )
                    playerErrorValue = ex
                    updatePlaybackState(Player.STATE_IDLE)
                    notifyListeners {
                        it.onIsLoadingChanged(false)
                        it.onPlayerError(ex)
                        it.onPlayerErrorChanged(ex)
                    }
                }
            }
        }
    }

    override fun eventProperty(property: String) = Unit

    override fun eventProperty(property: String, value: Long) {
        if (released.get()) return
        when (property) {
            "time-pos" -> {
                if (value >= 0L) {
                    positionMsValue = value * 1_000L
                }
            }
            "duration" -> {
                val newDur = if (value > 0L) value * 1_000L else C.TIME_UNSET
                if (newDur != durationMsValue) {
                    durationMsValue = newDur
                    notifyListeners {
                        it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
                    }
                }
            }
            "demuxer-cache-time" -> {
                if (value >= 0L) {
                    bufferedPositionMsValue = value * 1_000L
                }
            }
            "video-params/dw" -> {
                if (value > 0L) {
                    postMain {
                        val h = videoSizeValue.height.takeIf { it > 0 }
                            ?: (withMpv { it.getPropertyInt("video-params/dh") } ?: 0)
                        if (h > 0) updateVideoSize(value.toInt(), h)
                    }
                }
            }
            "video-params/dh" -> {
                if (value > 0L) {
                    postMain {
                        val w = videoSizeValue.width.takeIf { it > 0 }
                            ?: (withMpv { it.getPropertyInt("video-params/dw") } ?: 0)
                        if (w > 0) updateVideoSize(w, value.toInt())
                    }
                }
            }
        }
    }

    override fun eventProperty(property: String, value: Double) {
        if (released.get()) return
        when (property) {
            "speed" -> {
                if (value.isFinite() && value > 0.0) {
                    val next = PlaybackParameters(value.toFloat())
                    if (next != playbackParamsValue) {
                        playbackParamsValue = next
                        notifyListeners { it.onPlaybackParametersChanged(next) }
                    }
                }
            }
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        if (released.get()) return
        postMain {
            when (property) {
                "paused-for-cache" -> {
                    pausedForCacheValue = value
                    isLoadingValue = value
                    if (value && playbackStateValue == Player.STATE_READY) {
                        updatePlaybackState(Player.STATE_BUFFERING)
                    } else if (!value && playbackStateValue == Player.STATE_BUFFERING) {
                        updatePlaybackState(Player.STATE_READY)
                    }
                    notifyListeners { it.onIsLoadingChanged(value) }
                }
                "pause" -> {
                    val prevPlaying = isCurrentlyPlayingInternal()
                    mpvPausedValue = value
                    val nowPlaying = isCurrentlyPlayingInternal()
                    if (prevPlaying != nowPlaying) {
                        notifyListeners { it.onIsPlayingChanged(nowPlaying) }
                    }
                }
                "seekable" -> {
                    if (isSeekableValue != value) {
                        isSeekableValue = value
                        notifyListeners {
                            it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
                        }
                    }
                }
            }
        }
    }

    override fun eventProperty(property: String, value: String) {
        if (released.get()) return
        when (property) {
            "aid", "sid" -> postMain { refreshTracksFromMpv() }
        }
    }

    private fun isCurrentlyPlayingInternal(): Boolean =
        playbackStateValue == Player.STATE_READY && playWhenReadyValue && !mpvPausedValue && !pausedForCacheValue

    private fun updatePlaybackState(nextState: Int) {
        val prevState = playbackStateValue
        val prevPlaying = isCurrentlyPlayingInternal()
        playbackStateValue = nextState
        val nowPlaying = isCurrentlyPlayingInternal()
        if (prevState != nextState) {
            notifyListeners { it.onPlaybackStateChanged(nextState) }
        }
        if (prevPlaying != nowPlaying) {
            notifyListeners { it.onIsPlayingChanged(nowPlaying) }
        }
    }

    private fun updateVideoSize(width: Int, height: Int) {
        val next = VideoSize(width, height)
        if (next != videoSizeValue) {
            videoSizeValue = next
            notifyListeners { it.onVideoSizeChanged(next) }
        }
    }

    private fun refreshTracksFromMpv() {
        val parsed = withMpv { readTracksFromMpv(it) } ?: return
        val sidecars = mediaItems.getOrNull(currentItemIndex)?.localConfiguration?.subtitleConfigurations.orEmpty()
        val (built, idMap) = buildMedia3TracksWithIdMap(parsed, sidecars)
        formatIdToMpvTrackId.clear()
        formatIdToMpvTrackId.putAll(idMap)
        currentTracksValue = built
        notifyListeners { it.onTracksChanged(built) }
    }

    private fun readTracksFromMpv(m: MPVLib): List<MpvTrackInfo> {
        val count = (m.getPropertyInt("track-list/count") ?: 0).coerceIn(0, 64)
        if (count == 0) return emptyList()
        val result = ArrayList<MpvTrackInfo>(count)
        for (i in 0 until count) {
            val id = m.getPropertyInt("track-list/$i/id") ?: continue
            val type = m.getPropertyString("track-list/$i/type") ?: continue
            result.add(
                MpvTrackInfo(
                    id = id,
                    type = type,
                    title = m.getPropertyString("track-list/$i/title")?.takeIf { it.isNotBlank() },
                    lang = m.getPropertyString("track-list/$i/lang")?.takeIf { it.isNotBlank() },
                    codec = m.getPropertyString("track-list/$i/codec")?.takeIf { it.isNotBlank() },
                    selected = m.getPropertyBoolean("track-list/$i/selected") == true,
                    external = m.getPropertyBoolean("track-list/$i/external") == true,
                    audioChannels = m.getPropertyInt("track-list/$i/demux-channel-count") ?: Format.NO_VALUE,
                    sampleRate = m.getPropertyInt("track-list/$i/demux-samplerate") ?: Format.NO_VALUE,
                    width = m.getPropertyInt("track-list/$i/demux-w") ?: Format.NO_VALUE,
                    height = m.getPropertyInt("track-list/$i/demux-h") ?: Format.NO_VALUE,
                    fps = m.getPropertyDouble("track-list/$i/demux-fps")?.toFloat() ?: Format.NO_VALUE.toFloat(),
                ),
            )
        }
        return result
    }

    private fun mountPendingSidecarSubtitles() {
        if (sidecarsMountedForItem) return
        val item = mediaItems.getOrNull(currentItemIndex) ?: return
        val subs = item.localConfiguration?.subtitleConfigurations.orEmpty()
        if (subs.isEmpty()) return
        sidecarsMountedForItem = true
        for (sub in subs) {
            val uriStr = sub.uri.toString()
            if (uriStr.isBlank()) continue
            val title = sub.label.orEmpty()
            val lang = sub.language.orEmpty()
            val mode = if (sub.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0) "select" else "auto"
            withMpv {
                it.command(arrayOf("sub-add", uriStr, mode, title, lang))
            }
        }
    }

    private fun loadCurrentMediaItem(
        startPositionMs: Long,
        isRecoveryReload: Boolean = false,
    ) {
        val item = mediaItems.getOrNull(currentItemIndex) ?: return
        val uri = item.localConfiguration?.uri ?: return
        val url = uri.toString()

        activeLoadGeneration++
        if (!isRecoveryReload) {
            authRecoveryAttemptsForItem = 0
        }
        sidecarsMountedForItem = false
        pausedForCacheValue = false
        playerErrorValue = null
        positionMsValue = startPositionMs.coerceAtLeast(0L)
        bufferedPositionMsValue = positionMsValue
        durationMsValue = item.mediaMetadata.durationMs?.takeIf { it > 0L } ?: C.TIME_UNSET
        currentTracksValue = Tracks.EMPTY
        formatIdToMpvTrackId.clear()
        isLoadingValue = true
        updatePlaybackState(Player.STATE_BUFFERING)

        val headers = runCatching { httpHeadersResolver(uri) }.getOrDefault(emptyMap())
        val (userAgent, referer, headerFields) = formatMpvHttpHeaders(headers)

        withMpv { m ->
            val settings = settingsProvider()
            m.setPropertyString("hwdec", settings.hwdecMode.mpvValue)
            m.setPropertyString("deinterlace", settings.deinterlaceMode.mpvValue)
            m.setPropertyString("user-agent", userAgent ?: "Silo-Android-MPV/1.0")
            m.setPropertyString("referrer", referer ?: "")
            m.setPropertyString("http-header-fields", headerFields)
            if (surfaceAttachedToMpv) {
                m.setPropertyString("vo", "gpu")
                m.setPropertyString("vid", "auto")
            } else {
                m.setPropertyString("vo", "null")
                m.setPropertyString("vid", "no")
            }
            if (startPositionMs > 0L && !isLiveOptimized) {
                m.setPropertyString("start", "+${startPositionMs / 1000.0}")
            } else {
                m.setPropertyString("start", "none")
            }
            mpvPausedValue = !playWhenReadyValue
            m.setPropertyBoolean("pause", !playWhenReadyValue)
            m.setPropertyDouble("speed", playbackParamsValue.speed.toDouble())
            m.command(arrayOf("loadfile", url, "replace"))
        }

        if (playWhenReadyValue) requestAudioFocusIfNeeded()
        if (!isRecoveryReload) {
            notifyListeners {
                it.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                it.onMediaMetadataChanged(item.mediaMetadata)
                it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
            }
        }
    }

    private fun attachNativeSurface(surface: Surface) {
        if (released.get() || !surface.isValid) return
        val instance = mpvRef.get() ?: return
        if (attachedSurface === surface && surfaceAttachedToMpv) return
        attachedSurface = surface
        runCatching {
            instance.attachSurface(surface)
            val sz = surfaceSizeValue
            if (sz.width > 0 && sz.height > 0) {
                instance.setPropertyString("android-surface-size", "${sz.width}x${sz.height}")
            }
            instance.setPropertyString("force-window", "yes")
            instance.setPropertyString("vo", "gpu")
            instance.setPropertyString("vid", "auto")
            surfaceAttachedToMpv = true
        }.onFailure {
            Log.e(TAG, "Failed to attach surface to MPV", it)
            surfaceAttachedToMpv = false
        }
    }

    private fun detachNativeSurface() {
        val instance = mpvRef.get()
        if (instance != null && surfaceAttachedToMpv && !released.get()) {
            runCatching {
                instance.setPropertyString("vo", "null")
                instance.setPropertyString("vid", "no")
                instance.setPropertyString("force-window", "no")
                instance.detachSurface()
            }
        }
        surfaceAttachedToMpv = false
        attachedSurface = null
    }

    private fun requestAudioFocusIfNeeded(): Boolean {
        if (!handleAudioFocus) return true
        if (hasAudioFocus) return true
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AndroidAudioAttributes.Builder()
                .setUsage(AndroidAudioAttributes.USAGE_MEDIA)
                .setContentType(AndroidAudioAttributes.CONTENT_TYPE_MOVIE)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
            audioFocusRequest = req
            audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        hasAudioFocus = granted
        return granted
    }

    private fun abandonAudioFocus() {
        if (!handleAudioFocus || !hasAudioFocus) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusListener)
        }
        hasAudioFocus = false
    }

    private fun setMpvVolumeInternal(volume: Float) {
        val pct = (volume.coerceIn(0f, 1f) * 100.0)
        withMpv { it.setPropertyDouble("volume", pct) }
    }

    // -------------------------------------------------------------------------
    // Media3 BasePlayer / Player implementation
    // -------------------------------------------------------------------------

    override fun getApplicationLooper(): Looper = mainLooper

    override fun addListener(listener: Player.Listener) {
        listeners.add(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
    }

    override fun getAvailableCommands(): Player.Commands = Player.Commands.Builder()
        .addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_PREPARE,
            Player.COMMAND_STOP,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_SET_SHUFFLE_MODE,
            Player.COMMAND_SET_REPEAT_MODE,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_CHANGE_MEDIA_ITEMS,
            Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            Player.COMMAND_SET_AUDIO_ATTRIBUTES,
            Player.COMMAND_GET_VOLUME,
            Player.COMMAND_SET_VOLUME,
            Player.COMMAND_SET_VIDEO_SURFACE,
            Player.COMMAND_GET_TEXT,
            Player.COMMAND_GET_TRACKS,
            Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS,
            Player.COMMAND_RELEASE,
        )
        .build()

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
        setMediaItems(
            mediaItems,
            if (resetPosition) 0 else currentItemIndex.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0)),
            if (resetPosition) C.TIME_UNSET else positionMsValue,
        )
    }

    override fun setMediaItems(
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ) {
        this.mediaItems.clear()
        this.mediaItems.addAll(mediaItems)
        currentItemIndex = startIndex.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0))
        pendingStartPositionMs = startPositionMs
        playerErrorValue = null
        notifyListeners {
            it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        }
        if (isPrepared && this.mediaItems.isNotEmpty()) {
            loadCurrentMediaItem(if (startPositionMs == C.TIME_UNSET) 0L else startPositionMs)
        }
    }

    override fun addMediaItems(index: Int, mediaItems: MutableList<MediaItem>) {
        val safeIdx = index.coerceIn(0, this.mediaItems.size)
        this.mediaItems.addAll(safeIdx, mediaItems)
        notifyListeners {
            it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        }
    }

    override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) {
        if (fromIndex < 0 || toIndex > mediaItems.size || fromIndex >= toIndex) return
        val slice = mediaItems.subList(fromIndex, toIndex).toList()
        mediaItems.subList(fromIndex, toIndex).clear()
        val target = newIndex.coerceIn(0, mediaItems.size)
        mediaItems.addAll(target, slice)
        notifyListeners {
            it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        }
    }

    override fun replaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: MutableList<MediaItem>,
    ) {
        val safeFrom = fromIndex.coerceIn(0, this.mediaItems.size)
        val safeTo = toIndex.coerceIn(safeFrom, this.mediaItems.size)
        this.mediaItems.subList(safeFrom, safeTo).clear()
        this.mediaItems.addAll(safeFrom, mediaItems)
        notifyListeners {
            it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        }
    }

    override fun removeMediaItems(fromIndex: Int, toIndex: Int) {
        val safeFrom = fromIndex.coerceIn(0, mediaItems.size)
        val safeTo = toIndex.coerceIn(safeFrom, mediaItems.size)
        if (safeFrom < safeTo) {
            mediaItems.subList(safeFrom, safeTo).clear()
            if (mediaItems.isEmpty()) {
                stop()
            } else {
                currentItemIndex = currentItemIndex.coerceIn(0, mediaItems.lastIndex)
            }
            notifyListeners {
                it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
            }
        }
    }

    override fun prepare() {
        isPrepared = true
        if (mediaItems.isNotEmpty()) {
            val start = if (pendingStartPositionMs == C.TIME_UNSET) 0L else pendingStartPositionMs
            pendingStartPositionMs = C.TIME_UNSET
            loadCurrentMediaItem(start)
        }
    }

    override fun getPlaybackState(): Int = playbackStateValue

    override fun getPlaybackSuppressionReason(): Int = playbackSuppressionReasonValue

    override fun getPlayerError(): PlaybackException? = playerErrorValue

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReadyValue == playWhenReady) {
            mpvPausedValue = !playWhenReady
            withMpv { it.setPropertyBoolean("pause", !playWhenReady) }
            return
        }
        val prevPlaying = isCurrentlyPlayingInternal()
        playWhenReadyValue = playWhenReady
        mpvPausedValue = !playWhenReady
        if (playWhenReady) requestAudioFocusIfNeeded()
        withMpv { it.setPropertyBoolean("pause", !playWhenReady) }
        val nowPlaying = isCurrentlyPlayingInternal()
        notifyListeners {
            it.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            if (prevPlaying != nowPlaying) it.onIsPlayingChanged(nowPlaying)
        }
    }

    override fun getPlayWhenReady(): Boolean = playWhenReadyValue

    override fun setRepeatMode(repeatMode: Int) {
        repeatModeValue = repeatMode
        withMpv {
            it.setPropertyString("loop-file", if (repeatMode == Player.REPEAT_MODE_ONE) "inf" else "no")
        }
        notifyListeners { it.onRepeatModeChanged(repeatMode) }
    }

    override fun getRepeatMode(): Int = repeatModeValue

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        shuffleModeValue = shuffleModeEnabled
        notifyListeners { it.onShuffleModeEnabledChanged(shuffleModeEnabled) }
    }

    override fun getShuffleModeEnabled(): Boolean = shuffleModeValue

    override fun isLoading(): Boolean = isLoadingValue

    override fun seekTo(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
        isRepeatingCurrentItem: Boolean,
    ) {
        if (mediaItems.isEmpty()) return
        val clampedIdx = mediaItemIndex.coerceIn(0, mediaItems.lastIndex)
        val oldPos = positionMsValue
        if (clampedIdx != currentItemIndex) {
            currentItemIndex = clampedIdx
            loadCurrentMediaItem(if (positionMs == C.TIME_UNSET) 0L else positionMs)
            return
        }
        if (positionMs == C.TIME_UNSET) {
            if (isLiveOptimized) {
                loadCurrentMediaItem(0L)
            } else {
                positionMsValue = 0L
                withMpv { it.command(arrayOf("seek", "0", "absolute")) }
            }
            return
        }
        val targetMs = positionMs.coerceAtLeast(0L)
        positionMsValue = targetMs
        withMpv {
            it.command(arrayOf("seek", (targetMs / 1000.0).toString(), "absolute"))
        }
        val oldPi = Player.PositionInfo(
            null, currentItemIndex, mediaItems.getOrNull(currentItemIndex), null, currentItemIndex,
            oldPos, oldPos, C.INDEX_UNSET, C.INDEX_UNSET,
        )
        val newPi = Player.PositionInfo(
            null, currentItemIndex, mediaItems.getOrNull(currentItemIndex), null, currentItemIndex,
            targetMs, targetMs, C.INDEX_UNSET, C.INDEX_UNSET,
        )
        notifyListeners {
            it.onPositionDiscontinuity(oldPi, newPi, Player.DISCONTINUITY_REASON_SEEK)
        }
    }

    override fun getSeekBackIncrement(): Long = seekBackIncrementMs

    override fun getSeekForwardIncrement(): Long = seekForwardIncrementMs

    override fun getMaxSeekToPreviousPosition(): Long = 3_000L

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        playbackParamsValue = playbackParameters
        withMpv { it.setPropertyDouble("speed", playbackParameters.speed.toDouble()) }
        notifyListeners { it.onPlaybackParametersChanged(playbackParameters) }
    }

    override fun getPlaybackParameters(): PlaybackParameters = playbackParamsValue

    override fun stop() {
        activeLoadGeneration++
        isPrepared = false
        isLoadingValue = false
        pausedForCacheValue = false
        withMpv { it.command(arrayOf("stop")) }
        abandonAudioFocus()
        updatePlaybackState(Player.STATE_IDLE)
        notifyListeners { it.onIsLoadingChanged(false) }
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        abandonAudioFocus()
        attachedSurfaceHolder?.removeCallback(surfaceCallback)
        attachedSurfaceHolder = null
        attachedSurfaceView = null
        val instance = mpvRef.getAndSet(null)
        if (instance != null) {
            runCatching {
                instance.removeObserver(this)
                if (surfaceAttachedToMpv) {
                    instance.setPropertyString("vo", "null")
                    instance.setPropertyString("vid", "no")
                    instance.setPropertyString("force-window", "no")
                    instance.detachSurface()
                }
                instance.command(arrayOf("stop"))
                instance.destroy()
            }
        }
        surfaceAttachedToMpv = false
        attachedSurface = null
        authRefreshExecutor.shutdownNow()
        formatIdToMpvTrackId.clear()
        mainHandler.removeCallbacksAndMessages(null)
        listeners.clear()
    }

    override fun getCurrentTracks(): Tracks = currentTracksValue

    override fun getTrackSelectionParameters(): TrackSelectionParameters = trackSelectionParamsValue

    override fun setTrackSelectionParameters(parameters: TrackSelectionParameters) {
        trackSelectionParamsValue = parameters

        val textDisabled = C.TRACK_TYPE_TEXT in parameters.disabledTrackTypes
        if (textDisabled) {
            withMpv { it.setPropertyString("sid", "no") }
        } else {
            val textOverride = parameters.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_TEXT }
            if (textOverride != null) {
                val trackIdx = textOverride.trackIndices.firstOrNull() ?: 0
                val fmtId = textOverride.mediaTrackGroup.getFormat(trackIdx).id
                val mpvId = fmtId?.let { formatIdToMpvTrackId[it] } ?: extractMpvTrackId(fmtId)
                mpvId?.let { id ->
                    withMpv { it.setPropertyString("sid", id) }
                }
            }
        }

        val audioDisabled = C.TRACK_TYPE_AUDIO in parameters.disabledTrackTypes
        if (audioDisabled) {
            withMpv { it.setPropertyString("aid", "no") }
        } else {
            val audioOverride = parameters.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_AUDIO }
            if (audioOverride != null) {
                val trackIdx = audioOverride.trackIndices.firstOrNull() ?: 0
                val fmtId = audioOverride.mediaTrackGroup.getFormat(trackIdx).id
                val mpvId = fmtId?.let { formatIdToMpvTrackId[it] } ?: extractMpvTrackId(fmtId)
                mpvId?.let { id ->
                    withMpv { it.setPropertyString("aid", id) }
                }
            }
        }

        notifyListeners { it.onTrackSelectionParametersChanged(parameters) }
        postMain { refreshTracksFromMpv() }
    }

    override fun getMediaMetadata(): MediaMetadata =
        mediaItems.getOrNull(currentItemIndex)?.mediaMetadata ?: MediaMetadata.EMPTY

    override fun getPlaylistMetadata(): MediaMetadata = playlistMetadataValue

    override fun setPlaylistMetadata(mediaMetadata: MediaMetadata) {
        playlistMetadataValue = mediaMetadata
        notifyListeners { it.onPlaylistMetadataChanged(mediaMetadata) }
    }

    override fun getCurrentTimeline(): Timeline = MpvTimeline(
        items = mediaItems.toList(),
        currentIndex = currentItemIndex,
        durationMs = durationMsValue,
        isSeekable = isSeekableValue,
        isLive = isLiveOptimized && durationMsValue == C.TIME_UNSET,
    )

    override fun getCurrentPeriodIndex(): Int = currentItemIndex.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0))

    override fun getCurrentMediaItemIndex(): Int = currentItemIndex.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0))

    override fun getDuration(): Long = durationMsValue

    override fun getCurrentPosition(): Long = positionMsValue.coerceAtLeast(0L)

    override fun getBufferedPosition(): Long = bufferedPositionMsValue.coerceAtLeast(positionMsValue)

    override fun getTotalBufferedDuration(): Long =
        (bufferedPositionMsValue - positionMsValue).coerceAtLeast(0L)

    override fun isPlayingAd(): Boolean = false

    override fun getCurrentAdGroupIndex(): Int = C.INDEX_UNSET

    override fun getCurrentAdIndexInAdGroup(): Int = C.INDEX_UNSET

    override fun getContentPosition(): Long = currentPosition

    override fun getContentBufferedPosition(): Long = bufferedPosition

    override fun getAudioAttributes(): AudioAttributes = audioAttributesValue

    override fun setAudioAttributes(audioAttributes: AudioAttributes, handleAudioFocus: Boolean) {
        audioAttributesValue = audioAttributes
        notifyListeners { it.onAudioAttributesChanged(audioAttributes) }
    }

    override fun setVolume(volume: Float) {
        volumeValue = volume.coerceIn(0f, 1f)
        setMpvVolumeInternal(volumeValue)
        notifyListeners { it.onVolumeChanged(volumeValue) }
    }

    override fun getVolume(): Float = volumeValue

    override fun mute() {
        if (volumeValue > 0f) preMuteVolume = volumeValue
        setVolume(0f)
    }

    override fun unmute() {
        setVolume(preMuteVolume.coerceAtLeast(0.5f))
    }

    override fun clearVideoSurface() {
        attachedSurfaceHolder?.removeCallback(surfaceCallback)
        attachedSurfaceHolder = null
        attachedSurfaceView = null
        detachNativeSurface()
    }

    override fun clearVideoSurface(surface: Surface?) {
        if (surface == null || surface === attachedSurface) {
            clearVideoSurface()
        }
    }

    override fun setVideoSurface(surface: Surface?) {
        attachedSurfaceHolder?.removeCallback(surfaceCallback)
        attachedSurfaceHolder = null
        attachedSurfaceView = null
        if (surface == null) {
            detachNativeSurface()
        } else {
            attachNativeSurface(surface)
        }
    }

    override fun setVideoSurfaceHolder(surfaceHolder: SurfaceHolder?) {
        if (surfaceHolder === attachedSurfaceHolder) return
        attachedSurfaceHolder?.removeCallback(surfaceCallback)
        attachedSurfaceHolder = surfaceHolder
        if (surfaceHolder == null) {
            detachNativeSurface()
            return
        }
        surfaceHolder.addCallback(surfaceCallback)
        val surface = surfaceHolder.surface
        if (surface != null && surface.isValid) {
            attachNativeSurface(surface)
            val rect = surfaceHolder.surfaceFrame
            if (rect.width() > 0 && rect.height() > 0) {
                surfaceSizeValue = Size(rect.width(), rect.height())
                withMpv { it.setPropertyString("android-surface-size", "${rect.width()}x${rect.height()}") }
            }
        }
    }

    override fun clearVideoSurfaceHolder(surfaceHolder: SurfaceHolder?) {
        if (surfaceHolder == null || surfaceHolder === attachedSurfaceHolder) {
            setVideoSurfaceHolder(null)
        }
    }

    override fun setVideoSurfaceView(surfaceView: SurfaceView?) {
        attachedSurfaceView = surfaceView
        setVideoSurfaceHolder(surfaceView?.holder)
    }

    override fun clearVideoSurfaceView(surfaceView: SurfaceView?) {
        if (surfaceView == null || surfaceView === attachedSurfaceView) {
            setVideoSurfaceView(null)
        }
    }

    override fun setVideoTextureView(textureView: TextureView?) = Unit

    override fun clearVideoTextureView(textureView: TextureView?) = Unit

    override fun getVideoSize(): VideoSize = videoSizeValue

    override fun getSurfaceSize(): Size = surfaceSizeValue

    override fun getCurrentCues(): CueGroup = CueGroup.EMPTY_TIME_ZERO

    override fun getDeviceInfo(): DeviceInfo = DeviceInfo.UNKNOWN

    override fun getDeviceVolume(): Int = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

    override fun isDeviceMuted(): Boolean = audioManager.isStreamMute(AudioManager.STREAM_MUSIC)

    @Deprecated("Deprecated in Media3")
    override fun setDeviceVolume(volume: Int) = setDeviceVolume(volume, 0)

    override fun setDeviceVolume(volume: Int, flags: Int) {
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volume, flags)
    }

    @Deprecated("Deprecated in Media3")
    override fun increaseDeviceVolume() = increaseDeviceVolume(0)

    override fun increaseDeviceVolume(flags: Int) {
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, flags)
    }

    @Deprecated("Deprecated in Media3")
    override fun decreaseDeviceVolume() = decreaseDeviceVolume(0)

    override fun decreaseDeviceVolume(flags: Int) {
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, flags)
    }

    @Deprecated("Deprecated in Media3")
    override fun setDeviceMuted(muted: Boolean) = setDeviceMuted(muted, 0)

    override fun setDeviceMuted(muted: Boolean, flags: Int) {
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
            flags,
        )
    }

    companion object {
        private const val TAG = "SiloMpvPlayer"

        /** `dev.jdtech.mpv:libmpv` targets Android 8.0+ (API 26); fall back to ExoPlayer on API 24-25. */
        fun isSupportedOnDevice(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

        /**
         * Bounds native libmpv demuxer cache (`demuxer-max-back-bytes`, `demuxer-max-bytes`)
         * to safe ceilings for the device's physical RAM so large VOD streams never trigger
         * native OOM / LMK kills on phones or 32-bit Android TV boxes.
         */
        internal fun computeSafeCacheBudgetMb(
            requestedBackMb: Int,
            totalRamMb: Int,
            isLowRamDevice: Boolean,
            isLiveOptimized: Boolean,
        ): Pair<Int, Int> {
            val maxBack = when {
                isLowRamDevice || (totalRamMb in 1..2500) -> 16
                totalRamMb in 2501..4500 -> 32
                else -> 48
            }
            val backMb = requestedBackMb.coerceIn(16, maxBack)
            val forwardMb = when {
                isLiveOptimized && (isLowRamDevice || totalRamMb in 1..2500) -> 20
                isLiveOptimized -> 32
                isLowRamDevice || (totalRamMb in 1..2500) -> 24
                totalRamMb in 2501..4500 -> 48
                else -> 64
            }
            return backMb to forwardMb
        }

        /**
         * Splits a header map into `(userAgent, referer, commaSeparatedOtherHeaders)`
         * suitable for mpv's `user-agent`, `referrer`, and `http-header-fields` options.
         */
        internal fun formatMpvHttpHeaders(headers: Map<String, String>): Triple<String?, String?, String> {
            var userAgent: String? = null
            var referer: String? = null
            val others = mutableListOf<String>()
            for ((rawKey, rawVal) in headers) {
                val key = rawKey.replace("\r", "").replace("\n", "").trim()
                val value = rawVal.replace("\r", "").replace("\n", "").trim()
                if (key.isEmpty() || value.isEmpty()) continue
                when {
                    key.equals("User-Agent", ignoreCase = true) -> userAgent = value
                    key.equals("Referer", ignoreCase = true) -> referer = value
                    else -> others.add("$key: $value")
                }
            }
            return Triple(userAgent, referer, others.joinToString(","))
        }

        internal fun buildMedia3TracksFromMpv(
            tracks: List<MpvTrackInfo>,
            sidecars: List<MediaItem.SubtitleConfiguration> = emptyList(),
        ): Tracks = buildMedia3TracksWithIdMap(tracks, sidecars).first

        internal fun buildMedia3TracksWithIdMap(
            tracks: List<MpvTrackInfo>,
            sidecars: List<MediaItem.SubtitleConfiguration> = emptyList(),
        ): Pair<Tracks, Map<String, String>> {
            if (tracks.isEmpty()) return Tracks.EMPTY to emptyMap()
            val groups = mutableListOf<Tracks.Group>()
            val idMap = linkedMapOf<String, String>()
            var externalSubIdx = 0
            for (t in tracks) {
                val (prefix, mimeType) = when (t.type) {
                    "video" -> "v" to mpvCodecToVideoMime(t.codec)
                    "audio" -> "a" to mpvCodecToAudioMime(t.codec)
                    "sub" -> "s" to mpvCodecToTextMime(t.codec)
                    else -> continue
                }
                val matchedSidecar = if (t.type == "sub" && t.external) {
                    sidecars.getOrNull(externalSubIdx++)
                } else {
                    null
                }
                val formatId = matchedSidecar?.id?.takeIf { it.isNotBlank() } ?: "mpv:$prefix:${t.id}"
                idMap[formatId] = t.id.toString()

                val fmt = Format.Builder()
                    .setId(formatId)
                    .setSampleMimeType(matchedSidecar?.mimeType ?: mimeType)
                    .setCodecs(t.codec)
                    .setLabel(matchedSidecar?.label ?: t.title ?: t.lang)
                    .setLanguage(matchedSidecar?.language ?: t.lang)
                    .apply {
                        if (t.type == "audio") {
                            if (t.audioChannels > 0) setChannelCount(t.audioChannels)
                            if (t.sampleRate > 0) setSampleRate(t.sampleRate)
                        } else if (t.type == "video") {
                            if (t.width > 0) setWidth(t.width)
                            if (t.height > 0) setHeight(t.height)
                            if (t.fps > 0f) setFrameRate(t.fps)
                        }
                    }
                    .build()
                val tg = TrackGroup("mpv:$prefix:${t.id}", fmt)
                groups.add(
                    Tracks.Group(
                        tg,
                        /* adaptiveSupported = */ false,
                        intArrayOf(C.FORMAT_HANDLED),
                        booleanArrayOf(t.selected),
                    ),
                )
            }
            return Tracks(groups) to idMap
        }

        internal fun extractMpvTrackId(formatId: String?): String? {
            if (formatId.isNullOrBlank()) return null
            val parts = formatId.split(":")
            return if (parts.size == 3 && parts[0] == "mpv") parts[2] else null
        }

        private fun mpvCodecToVideoMime(codec: String?): String = when (codec?.lowercase()) {
            "h264", "avc" -> MimeTypes.VIDEO_H264
            "hevc", "h265" -> MimeTypes.VIDEO_H265
            "vp9" -> MimeTypes.VIDEO_VP9
            "av1" -> MimeTypes.VIDEO_AV1
            "mpeg2video" -> MimeTypes.VIDEO_MPEG2
            else -> MimeTypes.VIDEO_H264
        }

        private fun mpvCodecToAudioMime(codec: String?): String = when (codec?.lowercase()) {
            "aac" -> MimeTypes.AUDIO_AAC
            "ac3" -> MimeTypes.AUDIO_AC3
            "eac3" -> MimeTypes.AUDIO_E_AC3
            "dts", "dca" -> MimeTypes.AUDIO_DTS
            "truehd" -> MimeTypes.AUDIO_TRUEHD
            "opus" -> MimeTypes.AUDIO_OPUS
            "flac" -> MimeTypes.AUDIO_FLAC
            "mp3" -> MimeTypes.AUDIO_MPEG
            else -> MimeTypes.AUDIO_AAC
        }

        private fun mpvCodecToTextMime(codec: String?): String = when (codec?.lowercase()) {
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "subrip", "srt" -> MimeTypes.APPLICATION_SUBRIP
            "webvtt", "vtt" -> MimeTypes.TEXT_VTT
            "hdmv_pgs_subtitle", "pgs" -> MimeTypes.APPLICATION_PGS
            "dvd_subtitle", "vobsub" -> MimeTypes.APPLICATION_VOBSUB
            "dvb_subtitle" -> MimeTypes.APPLICATION_DVBSUBS
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }
}

@UnstableApi
private class MpvTimeline(
    private val items: List<MediaItem>,
    private val currentIndex: Int,
    private val durationMs: Long,
    private val isSeekable: Boolean,
    private val isLive: Boolean,
) : Timeline() {
    override fun getWindowCount(): Int = items.size
    override fun getPeriodCount(): Int = items.size

    override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window {
        val item = items[windowIndex]
        val durUs = if (windowIndex == currentIndex && durationMs != C.TIME_UNSET && durationMs > 0L) {
            durationMs * 1_000L
        } else {
            val metaDur = item.mediaMetadata.durationMs
            if (metaDur != null && metaDur > 0L) metaDur * 1_000L else C.TIME_UNSET
        }
        return window.set(
            /* uid = */ windowIndex,
            /* mediaItem = */ item,
            /* manifest = */ null,
            /* presentationStartTimeMs = */ C.TIME_UNSET,
            /* windowStartTimeMs = */ C.TIME_UNSET,
            /* elapsedRealtimeEpochOffsetMs = */ C.TIME_UNSET,
            /* isSeekable = */ isSeekable || !isLive,
            /* isDynamic = */ isLive,
            /* liveConfiguration = */ if (isLive) item.liveConfiguration else null,
            /* defaultPositionUs = */ 0L,
            /* durationUs = */ durUs,
            /* firstPeriodIndex = */ windowIndex,
            /* lastPeriodIndex = */ windowIndex,
            /* positionInFirstPeriodUs = */ 0L,
        )
    }

    override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
        val durUs = if (periodIndex == currentIndex && durationMs != C.TIME_UNSET && durationMs > 0L) {
            durationMs * 1_000L
        } else {
            C.TIME_UNSET
        }
        val uid = if (setIds) periodIndex else null
        return period.set(uid, uid, periodIndex, durUs, 0L)
    }

    override fun getIndexOfPeriod(uid: Any): Int = (uid as? Int)?.takeIf { it in items.indices } ?: C.INDEX_UNSET
    override fun getUidOfPeriod(periodIndex: Int): Any = periodIndex
}
