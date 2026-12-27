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
import org.siloserver.silo.common.player.TvModeDetector
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream
import kotlin.math.abs

data class MpvTrackInfo(
    val id: Int,
    val type: String,
    val title: String?,
    val lang: String?,
    val codec: String?,
    val selected: Boolean,
    val external: Boolean,
    val externalFilename: String? = null,
    val demuxId: Int? = null,
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
    val isHearingImpaired: Boolean = false,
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
 * Dedicated single-threaded FIFO queue for all `MPVLib` native calls (Findroid pattern).
 *
 * Prevents:
 * - Main-thread ANRs when libmpv's core is busy decoding/networking.
 * - Cross-thread races between `attachSurface`, `detachSurface`, `loadfile`, and `destroy`.
 * - AB-BA deadlocks between UI calls and `EventObserver` callbacks.
 */
internal class MpvCallQueue(name: String = "silo-mpv-calls") {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, name).apply { isDaemon = true }
    }

    @Volatile private var closed = false
    @Volatile private var stuck = false

    fun post(label: String, block: () -> Unit) {
        if (closed) return
        try {
            executor.execute { runSafely(label, block) }
        } catch (_: RejectedExecutionException) {
            // Queue closed during teardown.
        }
    }

    fun <T> read(label: String, timeoutMs: Long = READ_TIMEOUT_MS, block: () -> T?): T? {
        if (closed) return null
        val wasStuck = stuck
        val future = try {
            executor.submit<T?> { runSafely(label, block) }
        } catch (_: RejectedExecutionException) {
            return null
        }
        return try {
            future.get(if (wasStuck) 0L else timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            if (!wasStuck) Log.w(TAG, "$label timed out after ${timeoutMs}ms")
            stuck = true
            null
        } catch (e: Exception) {
            Log.w(TAG, "$label failed", e)
            null
        }
    }

    fun runBounded(timeoutMs: Long, label: String = "drain", block: () -> Unit): Boolean =
        read(label, timeoutMs) {
            block()
            true
        } == true

    fun close(last: () -> Unit) {
        if (closed) return
        closed = true
        try {
            executor.execute { runSafely("close", last) }
        } catch (_: RejectedExecutionException) {
            // Already shut down.
        }
        executor.shutdown()
    }

    private fun <T> runSafely(label: String, block: () -> T?): T? =
        try {
            block()
        } catch (t: Throwable) {
            Log.w(TAG, "MPV call '$label' failed", t)
            null
        } finally {
            stuck = false
        }

    companion object {
        private const val TAG = "MpvCallQueue"
        const val READ_TIMEOUT_MS = 1_000L
    }
}

/**
 * Media3 [Player] implementation backed by `dev.jdtech.mpv.MPVLib`.
 *
 * Key stability guarantees:
 * - All native `MPVLib` calls run serially on [mpvQueue] (Findroid's `MpvCallQueue` pattern).
 * - On [stop], the native `MPVLib` instance is cleanly destroyed so opening a 2nd/3rd video
 *   always starts with a pristine EGL/VO/decoder state (avoids Android `vo=gpu` 2nd-surface
 *   re-attachment SIGSEGV and frees 100% of native memory while idle).
 * - [needsLoad] prevents `setMediaItem()` + `prepare()` from issuing duplicate `loadfile`
 *   commands back-to-back.
 * - Uses `MPV_FORMAT_INT64` (1 Hz) observers + bounded native demuxer cache + FFmpeg HTTP
 *   auto-reconnect + automatic Silo JWT refresh on mid-stream VOD errors.
 */
@UnstableApi
class SiloMpvPlayer(
    private val context: Context,
    private val settingsProvider: () -> MpvSettings,
    private val httpHeadersResolver: (Uri) -> Map<String, String> = { emptyMap() },
    private val onAuthRefreshNeeded: (() -> Boolean)? = null,
    private val sidecarFetcher: ((Uri) -> ByteArray?)? = null,
    private val isLiveOptimized: Boolean = false,
    private val handleAudioFocus: Boolean = true,
    private val seekBackIncrementMs: Long = 10_000L,
    private val seekForwardIncrementMs: Long = 30_000L,
) : BasePlayer(), MPVLib.EventObserver {

    private val appContext = context.applicationContext
    private val mainLooper = Looper.getMainLooper()
    private val mainHandler = Handler(mainLooper)
    private val listeners = CopyOnWriteArraySet<Player.Listener>()
    private val audioFormatIdToMpvId = ConcurrentHashMap<String, String>()
    private val textFormatIdToMpvId = ConcurrentHashMap<String, String>()
    private val sidecarPathToConfig = ConcurrentHashMap<String, MediaItem.SubtitleConfiguration>()
    private val mpvQueue = MpvCallQueue()
    private val authRefreshExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "silo-mpv-auth").apply { isDaemon = true }
    }
    private val sidecarExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "silo-mpv-subs").apply { isDaemon = true }
    }
    private val sidecarCacheDir = File(appContext.cacheDir, "mpv-subs")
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
    private var needsLoad: Boolean = false
    private var activeLoadGeneration: Long = 0L
    private var fileLoadedForGen: Long = -1L
    private var pendingSidecarFetchesForGen: Int = 0
    private val mountedSidecarUris = mutableSetOf<String>()
    private val queuedSidecarsForMount = mutableListOf<Pair<MediaItem.SubtitleConfiguration, String>>()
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
    @Volatile private var attachedSurface: Surface? = null
    // Accessed strictly on mpvQueue
    private var surfaceAttachedToMpv = false
    private var mpvAttachedSurface: Surface? = null
    private var resolvedActiveVo: String = "gpu"
    @Volatile private var lastAudioDelaySec: Double = 0.0
    @Volatile private var lastSubtitleDelaySec: Double = 0.0

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            val surface = holder.surface
            attachedSurface = surface
            attachNativeSurfaceAsync(surface)
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            surfaceSizeValue = Size(width, height)
            if (width > 0 && height > 0) {
                mpvQueue.post("surfaceChanged") {
                    mpvRef.get()?.setPropertyString("android-surface-size", "${width}x${height}")
                }
            }
            notifyListeners { it.onSurfaceSizeChanged(width, height) }
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            attachedSurface = null
            detachNativeSurfaceBounded()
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

    /**
     * Ensures a fresh native `MPVLib` instance exists on [mpvQueue].
     * Called strictly on the [mpvQueue] thread.
     */
    private fun ensureMpvOnQueue(): MPVLib? {
        if (released.get()) return null
        mpvRef.get()?.let { return it }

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

        val configDir = File(appContext.filesDir, "mpv")
        val cacheDir = File(appContext.cacheDir, "mpv")
        setupMpvDirectories(configDir, cacheDir, settings.customMpvConf)

        val instance = runCatching { MPVLib.create(appContext) }.getOrNull()
        if (instance == null) {
            Log.e(TAG, "MPVLib.create() returned null — native libmpv failed to load")
            return null
        }

        // Suppress verbose ("v") JNI log callbacks that flood event_thread on release builds.
        runCatching { instance.requestLogMessages("warn") }

        val isTv = TvModeDetector.isTv(appContext)
        val customOptions = parseCustomMpvConf(settings.customMpvConf)
        val customVoOverride = extractCustomVoOverride(settings.customMpvConf)
        val pipeline = resolveVideoPipeline(
            settings = settings,
            isTv = isTv,
            customVoOverride = customVoOverride,
        )
        resolvedActiveVo = pipeline.vo

        instance.setOptionString("config", "yes")
        instance.setOptionString("config-dir", configDir.path)
        instance.setOptionString("gpu-shader-cache-dir", cacheDir.path)
        instance.setOptionString("icc-cache-dir", cacheDir.path)
        instance.setOptionString("profile", "fast")
        // Stay on vo=null until attachSurfaceOnQueue() attaches a valid Android Surface.
        instance.setOptionString("vo", "null")
        if (pipeline.vo != "mediacodec_embed") {
            instance.setOptionString("gpu-context", "android")
            instance.setOptionString("opengl-es", "yes")
            if (pipeline.gpuDumbMode) {
                instance.setOptionString("gpu-dumb-mode", "yes")
            }
        }
        instance.setOptionString("force-window", "no")
        instance.setOptionString("hwdec", pipeline.hwdec)
        instance.setOptionString("hwdec-codecs", pipeline.hwdecCodecs)
        instance.setOptionString("ao", "audiotrack,opensles")
        instance.setOptionString(
            "deinterlace",
            if (pipeline.vo == "mediacodec_embed") "no" else settings.deinterlaceMode.mpvValue,
        )

        // Network resilience — recover from proxy idle drops / Wi-Fi blips instead of silent EOF.
        instance.setOptionString("tls-verify", "no")
        instance.setOptionString("ytdl", "no")
        instance.setOptionString("network-timeout", "30")
        instance.setOptionString(
            "stream-lavf-o",
            if (isLiveOptimized) {
                "reconnect=1,reconnect_streamed=1,reconnect_delay_max=5"
            } else {
                "reconnect=1,reconnect_delay_max=5"
            },
        )

        // Bounded native cache safe for phones & 32-bit TV boxes.
        instance.setOptionString("cache", "yes")
        instance.setOptionString("cache-pause-initial", "yes")
        instance.setOptionString("cache-pause-wait", if (isLiveOptimized) "1" else "2")
        instance.setOptionString("demuxer-max-bytes", "${forwardMb}MiB")
        instance.setOptionString("demuxer-max-back-bytes", "${backMb}MiB")
        instance.setOptionString("demuxer-readahead-secs", if (isLiveOptimized) "15" else "30")
        instance.setOptionString("hr-seek", "yes")
        instance.setOptionString("hr-seek-framedrop", "yes")
        instance.setOptionString("keep-open", "no")
        instance.setOptionString("save-position-on-quit", "no")
        instance.setOptionString("sub-auto", "no")
        instance.setOptionString("sub-scale-with-window", "yes")
        instance.setOptionString("sub-use-margins", "no")
        instance.setOptionString("sub-font-size", "46")
        instance.setOptionString("sub-ass-override", "no")
        if (settings.audioPassthrough) {
            instance.setOptionString("audio-spdif", "ac3,eac3,dts-hd,truehd")
        }

        // Apply user-authored custom mpv.conf options AFTER built-in defaults so explicit
        // overrides (e.g. demuxer-max-bytes, sub-font-size, deband, tone-mapping) take effect.
        for ((key, value) in customOptions) {
            val rc = runCatching { instance.setOptionString(key, value) }.getOrDefault(-1)
            if (rc < 0) {
                Log.w(TAG, "Custom mpv.conf option rejected ($rc): $key=$value")
            }
        }

        instance.init()
        instance.addObserver(this)

        // Observe 1 Hz integer seconds (never 60 Hz double) to prevent JNI event overflow.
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

        if (lastAudioDelaySec != 0.0) {
            instance.setPropertyDouble("audio-delay", lastAudioDelaySec)
        }
        if (lastSubtitleDelaySec != 0.0) {
            instance.setPropertyDouble("sub-delay", lastSubtitleDelaySec)
        }

        mpvRef.set(instance)
        surfaceAttachedToMpv = false
        mpvAttachedSurface = null

        // If a valid Android Surface is already mounted (e.g. Live TV zap or PlayerView created
        // before prepare()), attach it immediately on this same queue thread before loadfile.
        val surf = attachedSurface
        if (surf != null && surf.isValid) {
            attachSurfaceOnQueue(instance, surf)
        }

        Log.i(
            TAG,
            "MPV created fresh (vo=${pipeline.vo}, hwdec=${pipeline.hwdec}, gpuDumb=${pipeline.gpuDumbMode}, tv=$isTv, deinterlace=${settings.deinterlaceMode.mpvValue}, back=${backMb}MiB, fwd=${forwardMb}MiB, totalRam=${totalRamMb}MiB, live=$isLiveOptimized)",
        )
        return instance
    }

    private fun setupMpvDirectories(configDir: File, cacheDir: File, customMpvConf: String) {
        runCatching {
            if (!configDir.exists()) configDir.mkdirs()
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val mpvConf = File(configDir, "mpv.conf")
            if (customMpvConf.isBlank()) {
                if (mpvConf.exists()) mpvConf.delete()
            } else {
                mpvConf.writeText(customMpvConf)
            }
            val fontsConf = File(configDir, "fonts.conf")
            if (!fontsConf.exists()) {
                val fcCache = File(appContext.cacheDir, "fontconfig")
                if (!fcCache.exists()) fcCache.mkdirs()
                fontsConf.writeText(
                    """
                    <fontconfig>
                        <dir>/system/fonts/</dir>
                        <dir>/product/fonts/</dir>
                        <cachedir>${fcCache.path}</cachedir>
                        <alias>
                            <family>serif</family>
                            <prefer><family>Noto Serif</family></prefer>
                        </alias>
                        <alias>
                            <family>sans-serif</family>
                            <prefer>
                                <family>Roboto</family>
                                <family>Noto Sans</family>
                            </prefer>
                        </alias>
                        <alias>
                            <family>monospace</family>
                            <prefer><family>Droid Sans Mono</family></prefer>
                        </alias>
                    </fontconfig>
                    """.trimIndent(),
                )
            }
        }
    }

    /**
     * Tears down and destroys the active native `MPVLib` instance cleanly.
     * Called strictly on the [mpvQueue] thread.
     */
    private fun destroyMpvOnQueue() {
        val instance = mpvRef.getAndSet(null) ?: return
        runCatching { instance.removeObserver(this) }
        // Stop decoding while the surface is still valid, then detach surface, then destroy.
        runCatching { instance.command(arrayOf("stop")) }
        if (surfaceAttachedToMpv) {
            runCatching {
                instance.setOptionString("vo", "null")
                instance.setOptionString("force-window", "no")
                instance.detachSurface()
            }
            surfaceAttachedToMpv = false
            mpvAttachedSurface = null
        }
        runCatching { instance.destroy() }
    }

    private fun attachSurfaceOnQueue(instance: MPVLib, surface: Surface) {
        if (!surface.isValid || released.get()) return
        if (surfaceAttachedToMpv && mpvAttachedSurface === surface) return
        if (surfaceAttachedToMpv) {
            runCatching {
                instance.setOptionString("vo", "null")
                instance.setOptionString("force-window", "no")
                instance.detachSurface()
            }
            surfaceAttachedToMpv = false
            mpvAttachedSurface = null
        }
        runCatching {
            instance.attachSurface(surface)
            val sz = surfaceSizeValue
            if (sz.width > 0 && sz.height > 0) {
                instance.setPropertyString("android-surface-size", "${sz.width}x${sz.height}")
            }
            instance.setOptionString("force-window", "yes")
            instance.setOptionString("vo", resolvedActiveVo)
            surfaceAttachedToMpv = true
            mpvAttachedSurface = surface
        }.onFailure {
            Log.e(TAG, "Failed to attach surface to MPV", it)
            surfaceAttachedToMpv = false
            mpvAttachedSurface = null
        }
    }

    private fun attachNativeSurfaceAsync(surface: Surface) {
        if (released.get() || !surface.isValid) return
        mpvQueue.post("attachSurface") {
            val instance = mpvRef.get() ?: return@post
            if (attachedSurface === surface && surface.isValid) {
                attachSurfaceOnQueue(instance, surface)
            }
        }
    }

    private fun detachNativeSurfaceBounded() {
        if (released.get()) return
        // Always drain mpvQueue (bounded to 2s) even if mpvRef just became null during an
        // in-flight stopAndDestroy so Android never destroys ANativeWindow while mpv still uses it.
        mpvQueue.runBounded(SURFACE_DETACH_TIMEOUT_MS, "detachSurface") {
            val instance = mpvRef.get()
            if (instance != null && surfaceAttachedToMpv) {
                runCatching {
                    instance.setOptionString("vo", "null")
                    instance.setOptionString("force-window", "no")
                    instance.detachSurface()
                }
            }
            surfaceAttachedToMpv = false
            mpvAttachedSurface = null
        }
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
        val sec = delayMs / 1000.0
        lastAudioDelaySec = sec
        mpvQueue.post("audio-delay") {
            mpvRef.get()?.setPropertyDouble("audio-delay", sec)
        }
    }

    fun setSubtitleDelayMs(offsetMs: Int) {
        val sec = offsetMs / 1000.0
        lastSubtitleDelaySec = sec
        mpvQueue.post("sub-delay") {
            mpvRef.get()?.setPropertyDouble("sub-delay", sec)
        }
    }

    fun readTelemetry(): MpvTelemetrySnapshot {
        if (released.get() || mpvRef.get() == null) return MpvTelemetrySnapshot()
        return mpvQueue.read("readTelemetry", timeoutMs = 400L) {
            val m = mpvRef.get() ?: return@read null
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
    }

    // -------------------------------------------------------------------------
    // MPVLib.EventObserver callbacks (invoked on mpv's native event thread).
    // NEVER call back into MPVLib synchronously from here — always postMain!
    // -------------------------------------------------------------------------

    override fun event(eventId: Int) {
        if (released.get()) return
        val gen = activeLoadGeneration
        postMain {
            if (gen != activeLoadGeneration || mpvRef.get() == null) return@postMain
            when (eventId) {
                MPVLib.MpvEvent.MPV_EVENT_START_FILE -> {
                    playerErrorValue = null
                    isLoadingValue = true
                    updatePlaybackState(Player.STATE_BUFFERING)
                    notifyListeners { it.onIsLoadingChanged(true) }
                }
                MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
                    fileLoadedForGen = gen
                    if (C.TRACK_TYPE_TEXT in trackSelectionParamsValue.disabledTrackTypes) {
                        mpvQueue.post("sid=no") { mpvRef.get()?.setPropertyString("sid", "no") }
                    }
                    flushReadySidecarsOnMain(gen)
                    if (pendingSidecarFetchesForGen == 0) {
                        refreshTracksAsync(gen)
                    }
                    isLoadingValue = false
                    updatePlaybackState(Player.STATE_READY)
                    notifyListeners {
                        it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)
                        it.onIsLoadingChanged(false)
                        it.onRenderedFirstFrame()
                    }
                }
                MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG -> {
                    mpvQueue.post("videoReconfig") {
                        val m = mpvRef.get() ?: return@post
                        val w = m.getPropertyInt("video-params/dw") ?: 0
                        val h = m.getPropertyInt("video-params/dh") ?: 0
                        if (w > 0 && h > 0) {
                            postMain {
                                if (gen == activeLoadGeneration) {
                                    updateVideoSize(w, h)
                                    notifyListeners { it.onRenderedFirstFrame() }
                                }
                            }
                        }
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
            if (generationAtEnd != activeLoadGeneration || mpvRef.get() == null) return@postMain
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
                        Log.i(TAG, "MPV mid-stream error (code $error) at ${resumeMs}ms — refreshing auth & reloading")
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
                    val gen = activeLoadGeneration
                    val curH = videoSizeValue.height
                    if (curH > 0) {
                        postMain { if (gen == activeLoadGeneration) updateVideoSize(value.toInt(), curH) }
                    }
                }
            }
            "video-params/dh" -> {
                if (value > 0L) {
                    val gen = activeLoadGeneration
                    val curW = videoSizeValue.width
                    if (curW > 0) {
                        postMain { if (gen == activeLoadGeneration) updateVideoSize(curW, value.toInt()) }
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
        val gen = activeLoadGeneration
        postMain {
            if (gen != activeLoadGeneration) return@postMain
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
            "aid", "sid" -> {
                val gen = activeLoadGeneration
                postMain {
                    if (gen == activeLoadGeneration && fileLoadedForGen == gen && pendingSidecarFetchesForGen == 0) {
                        refreshTracksAsync(gen)
                    }
                }
            }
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

    private fun refreshTracksAsync(expectedGeneration: Long) {
        val sidecars = mediaItems.getOrNull(currentItemIndex)?.localConfiguration?.subtitleConfigurations.orEmpty()
        val pathMapSnapshot = HashMap(sidecarPathToConfig)
        mpvQueue.post("refreshTracks") {
            val m = mpvRef.get() ?: return@post
            val parsed = readTracksFromMpv(m)
            val mapped = buildMedia3TracksWithMaps(parsed, sidecars, pathMapSnapshot)
            postMain {
                if (expectedGeneration != activeLoadGeneration) return@postMain
                audioFormatIdToMpvId.clear()
                audioFormatIdToMpvId.putAll(mapped.audioIdMap)
                textFormatIdToMpvId.clear()
                textFormatIdToMpvId.putAll(mapped.textIdMap)
                currentTracksValue = mapped.tracks
                notifyListeners { it.onTracksChanged(mapped.tracks) }
            }
        }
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
                    externalFilename = m.getPropertyString("track-list/$i/external-filename")?.takeIf { it.isNotBlank() },
                    // mpv exposes the container track ID (Matroska TrackNumber / MP4 track_ID / TS PID) as `src-id`.
                    demuxId = m.getPropertyInt("track-list/$i/src-id")?.takeIf { it > 0 },
                    isDefault = m.getPropertyBoolean("track-list/$i/default") == true,
                    isForced = m.getPropertyBoolean("track-list/$i/forced") == true,
                    isHearingImpaired = m.getPropertyBoolean("track-list/$i/hearing-impaired") == true,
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

    /**
     * Pre-fetches sidecar subtitles asynchronously on [sidecarExecutor] with Silo auth headers
     * into local cache files so `mpvQueue` is NEVER blocked waiting on slow server subtitle
     * extraction, and sidecars are already on disk when `MPV_EVENT_FILE_LOADED` fires.
     */
    private fun startSidecarFetchesOnMain(
        gen: Long,
        subs: List<MediaItem.SubtitleConfiguration>,
    ) {
        val toFetch = subs.filter { sub ->
            val u = sub.uri.toString()
            u.isNotBlank() && u !in mountedSidecarUris
        }
        if (toFetch.isEmpty()) {
            if (fileLoadedForGen == gen && pendingSidecarFetchesForGen == 0) {
                refreshTracksAsync(gen)
            }
            return
        }

        pendingSidecarFetchesForGen += toFetch.size
        toFetch.forEachIndexed { idx, sub ->
            val uriStr = sub.uri.toString()
            mountedSidecarUris.add(uriStr)
            sidecarExecutor.execute {
                val localPath = resolveSidecarToLocalPath(sub, gen, idx)
                postMain {
                    if (gen != activeLoadGeneration) {
                        if (localPath != null && localPath.startsWith(sidecarCacheDir.absolutePath)) {
                            runCatching { File(localPath).delete() }
                        }
                        return@postMain
                    }
                    pendingSidecarFetchesForGen = (pendingSidecarFetchesForGen - 1).coerceAtLeast(0)
                    if (localPath != null) {
                        sidecarPathToConfig[localPath] = sub
                        sidecarPathToConfig[uriStr] = sub
                        queuedSidecarsForMount.add(sub to localPath)
                    } else {
                        mountedSidecarUris.remove(uriStr)
                    }
                    if (fileLoadedForGen == gen) {
                        flushReadySidecarsOnMain(gen)
                        if (pendingSidecarFetchesForGen == 0) {
                            refreshTracksAsync(gen)
                        }
                    }
                }
            }
        }
    }

    private fun flushReadySidecarsOnMain(gen: Long) {
        if (queuedSidecarsForMount.isEmpty()) return
        val batch = queuedSidecarsForMount.toList()
        queuedSidecarsForMount.clear()
        val commands = batch.map { (sub, path) ->
            val title = sub.label.orEmpty()
            val lang = sub.language.orEmpty()
            val mode = if (sub.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0) "select" else "auto"
            arrayOf("sub-add", path, mode, title, lang)
        }
        mpvQueue.post("sub-add") {
            val m = mpvRef.get() ?: return@post
            if (gen != activeLoadGeneration) return@post
            for (cmd in commands) {
                m.command(cmd)
            }
        }
    }

    private fun resolveSidecarToLocalPath(
        sub: MediaItem.SubtitleConfiguration,
        gen: Long,
        index: Int,
    ): String? {
        val uri = sub.uri
        val scheme = uri.scheme?.lowercase()
        if (scheme == "file") {
            return uri.path?.takeIf { File(it).isFile }
        }
        if (scheme != "http" && scheme != "https") {
            return uri.toString().takeIf { it.isNotBlank() }
        }
        val ext = subtitleExtensionFor(sub.mimeType, uri.toString())
        runCatching { if (!sidecarCacheDir.exists()) sidecarCacheDir.mkdirs() }
        val outFile = File(sidecarCacheDir, "sub_${gen}_${index}_${System.nanoTime()}.$ext")

        // Prefer Silo's own authenticated OkHttp/DataSource fetcher when provided (handles
        // custom TLS, local routes, auth refresh, and cold server extraction timeouts).
        sidecarFetcher?.let { fetcher ->
            val bytes = runCatching { fetcher(uri) }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                return runCatching {
                    outFile.writeBytes(bytes)
                    outFile.absolutePath
                }.getOrNull()
            }
        }

        for (attempt in 0..1) {
            if (released.get() || gen != activeLoadGeneration) return null
            var conn: HttpURLConnection? = null
            try {
                val headers = runCatching { httpHeadersResolver(uri) }.getOrDefault(emptyMap())
                conn = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = SIDECAR_CONNECT_TIMEOUT_MS
                    readTimeout = SIDECAR_READ_TIMEOUT_MS
                    setRequestProperty("Accept-Encoding", "gzip")
                    for ((k, v) in headers) {
                        setRequestProperty(k, v)
                    }
                }
                val code = conn.responseCode
                if (code in 200..299) {
                    val raw = conn.inputStream
                    val stream = if (conn.contentEncoding.equals("gzip", ignoreCase = true)) {
                        GZIPInputStream(raw)
                    } else {
                        raw
                    }
                    stream.use { input ->
                        FileOutputStream(outFile).use { output ->
                            input.copyTo(output, bufferSize = 16 * 1024)
                        }
                    }
                    if (outFile.length() > 0L) {
                        return outFile.absolutePath
                    }
                    runCatching { outFile.delete() }
                    Log.w(TAG, "Empty sidecar subtitle response from ${uri.host} (attempt ${attempt + 1})")
                } else {
                    Log.w(TAG, "Sidecar subtitle HTTP $code from ${uri.host} (attempt ${attempt + 1})")
                    if ((code == 401 || code == 403) && attempt == 0) {
                        runCatching { onAuthRefreshNeeded?.invoke() }
                    } else if (code in 400..499 && code != 408 && code != 429) {
                        return null
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Sidecar subtitle fetch failed (attempt ${attempt + 1}): ${e.message}")
                runCatching { outFile.delete() }
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    private fun clearSidecarCacheAsync() {
        sidecarExecutor.execute {
            runCatching {
                sidecarCacheDir.listFiles()?.forEach { it.delete() }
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

        needsLoad = false
        activeLoadGeneration++
        val loadGen = activeLoadGeneration
        fileLoadedForGen = -1L
        pendingSidecarFetchesForGen = 0
        mountedSidecarUris.clear()
        queuedSidecarsForMount.clear()
        sidecarPathToConfig.clear()
        if (!isRecoveryReload) {
            authRecoveryAttemptsForItem = 0
            clearSidecarCacheAsync()
        }
        pausedForCacheValue = false
        playerErrorValue = null
        positionMsValue = startPositionMs.coerceAtLeast(0L)
        bufferedPositionMsValue = positionMsValue
        durationMsValue = item.mediaMetadata.durationMs?.takeIf { it > 0L } ?: C.TIME_UNSET
        currentTracksValue = Tracks.EMPTY
        audioFormatIdToMpvId.clear()
        textFormatIdToMpvId.clear()
        isLoadingValue = true
        updatePlaybackState(Player.STATE_BUFFERING)

        val playNow = playWhenReadyValue
        val speedNow = playbackParamsValue.speed.toDouble()
        val volPct = (volumeValue.coerceIn(0f, 1f) * 100.0)
        mpvPausedValue = !playNow

        // Kick off sidecar subtitle pre-fetch IMMEDIATELY in parallel with video loadfile!
        val sidecars = item.localConfiguration?.subtitleConfigurations.orEmpty()
        if (sidecars.isNotEmpty()) {
            startSidecarFetchesOnMain(loadGen, sidecars)
        }

        mpvQueue.post("loadfile") {
            val headers = runCatching { httpHeadersResolver(uri) }.getOrDefault(emptyMap())
            val (userAgent, referer, headerFields) = formatMpvHttpHeaders(headers)
            val m = ensureMpvOnQueue() ?: return@post
            val settings = settingsProvider()
            m.setOptionString("hwdec", settings.hwdecMode.mpvValue)
            m.setOptionString("deinterlace", settings.deinterlaceMode.mpvValue)
            m.setOptionString("user-agent", userAgent ?: "Silo-Android-MPV/1.0")
            m.setOptionString("referrer", referer ?: "")
            m.setOptionString("http-header-fields", headerFields)
            if (startPositionMs > 0L && !isLiveOptimized) {
                m.setOptionString("start", "+${startPositionMs / 1000.0}")
            } else {
                m.setOptionString("start", "none")
            }
            m.setPropertyDouble("volume", volPct)
            m.setPropertyDouble("speed", speedNow)
            m.setPropertyBoolean("pause", !playNow)
            m.command(arrayOf("loadfile", url, "replace"))
        }

        if (playNow) requestAudioFocusIfNeeded()
        if (!isRecoveryReload) {
            notifyListeners {
                it.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                it.onMediaMetadataChanged(item.mediaMetadata)
                it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
            }
        }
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
        mpvQueue.post("volume") { mpvRef.get()?.setPropertyDouble("volume", pct) }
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
        val prevItem = this.mediaItems.getOrNull(currentItemIndex)
        val prevCount = this.mediaItems.size
        val nextItem = mediaItems.getOrNull(startIndex.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0)))

        // Seamless in-place sidecar subtitle refresh: when Silo calls refreshMountedVideoMedia
        // on the EXACT same playing video URI solely to attach new sidecar subtitles, add them
        // via `sub-add` without reloading/rebuffering the video stream!
        val prevUri = prevItem?.localConfiguration?.uri
        val nextUri = nextItem?.localConfiguration?.uri
        val prevSubUris = prevItem?.localConfiguration?.subtitleConfigurations?.map { it.uri.toString() }.orEmpty()
        val nextSubs = nextItem?.localConfiguration?.subtitleConfigurations.orEmpty()
        val nextSubUris = nextSubs.map { it.uri.toString() }
        val isInPlaceSidecarRefresh = isPrepared &&
            mpvRef.get() != null &&
            prevCount == 1 &&
            mediaItems.size == 1 &&
            prevUri != null &&
            prevUri == nextUri &&
            (playbackStateValue == Player.STATE_READY || playbackStateValue == Player.STATE_BUFFERING) &&
            (startPositionMs == C.TIME_UNSET || abs(startPositionMs - positionMsValue) <= 5_000L) &&
            nextSubUris != prevSubUris

        this.mediaItems.clear()
        this.mediaItems.addAll(mediaItems)
        currentItemIndex = startIndex.coerceIn(0, (mediaItems.size - 1).coerceAtLeast(0))
        playerErrorValue = null

        if (isInPlaceSidecarRefresh && nextItem != null) {
            pendingStartPositionMs = C.TIME_UNSET
            needsLoad = false
            notifyListeners {
                it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
                it.onMediaItemTransition(nextItem, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                it.onMediaMetadataChanged(nextItem.mediaMetadata)
            }
            startSidecarFetchesOnMain(activeLoadGeneration, nextSubs)
            return
        }

        pendingStartPositionMs = startPositionMs
        needsLoad = this.mediaItems.isNotEmpty()
        notifyListeners {
            it.onTimelineChanged(currentTimeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        }
        // Only auto-load if already prepared AND actively playing/ready; if caller immediately
        // calls prepare() right after setMediaItem(), needsLoad == false avoids double loadfile!
        if (isPrepared && needsLoad) {
            val start = if (pendingStartPositionMs == C.TIME_UNSET) 0L else pendingStartPositionMs
            pendingStartPositionMs = C.TIME_UNSET
            loadCurrentMediaItem(start)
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
        if (mediaItems.isNotEmpty() && (needsLoad || mpvRef.get() == null)) {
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
            mpvQueue.post("pause=$playWhenReady") { mpvRef.get()?.setPropertyBoolean("pause", !playWhenReady) }
            return
        }
        val prevPlaying = isCurrentlyPlayingInternal()
        playWhenReadyValue = playWhenReady
        mpvPausedValue = !playWhenReady
        if (playWhenReady) requestAudioFocusIfNeeded()
        mpvQueue.post("pause=$playWhenReady") { mpvRef.get()?.setPropertyBoolean("pause", !playWhenReady) }
        val nowPlaying = isCurrentlyPlayingInternal()
        notifyListeners {
            it.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            if (prevPlaying != nowPlaying) it.onIsPlayingChanged(nowPlaying)
        }
    }

    override fun getPlayWhenReady(): Boolean = playWhenReadyValue

    override fun setRepeatMode(repeatMode: Int) {
        repeatModeValue = repeatMode
        mpvQueue.post("loop-file") {
            mpvRef.get()?.setPropertyString("loop-file", if (repeatMode == Player.REPEAT_MODE_ONE) "inf" else "no")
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
                mpvQueue.post("seek0") { mpvRef.get()?.command(arrayOf("seek", "0", "absolute")) }
            }
            return
        }
        val targetMs = positionMs.coerceAtLeast(0L)
        positionMsValue = targetMs
        mpvQueue.post("seek") {
            mpvRef.get()?.command(arrayOf("seek", (targetMs / 1000.0).toString(), "absolute"))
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
        mpvQueue.post("speed") {
            mpvRef.get()?.setPropertyDouble("speed", playbackParameters.speed.toDouble())
        }
        notifyListeners { it.onPlaybackParametersChanged(playbackParameters) }
    }

    override fun getPlaybackParameters(): PlaybackParameters = playbackParamsValue

    override fun stop() {
        activeLoadGeneration++
        fileLoadedForGen = -1L
        pendingSidecarFetchesForGen = 0
        mountedSidecarUris.clear()
        queuedSidecarsForMount.clear()
        sidecarPathToConfig.clear()
        isPrepared = false
        needsLoad = false
        isLoadingValue = false
        pausedForCacheValue = false
        videoSizeValue = VideoSize.UNKNOWN
        currentTracksValue = Tracks.EMPTY
        audioFormatIdToMpvId.clear()
        textFormatIdToMpvId.clear()
        abandonAudioFocus()
        // Destroy the native MPV instance on stop so the next playback session gets a
        // 100% clean EGL/VO/decoder state (fixes 2nd-file Android EGL surface crashes
        // and releases all native memory when idle).
        mpvQueue.post("stopAndDestroy") { destroyMpvOnQueue() }
        updatePlaybackState(Player.STATE_IDLE)
        notifyListeners { it.onIsLoadingChanged(false) }
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        abandonAudioFocus()
        attachedSurfaceHolder?.removeCallback(surfaceCallback)
        attachedSurfaceHolder = null
        attachedSurfaceView = null
        attachedSurface = null
        mpvQueue.close { destroyMpvOnQueue() }
        authRefreshExecutor.shutdownNow()
        sidecarExecutor.shutdownNow()
        runCatching { sidecarCacheDir.listFiles()?.forEach { it.delete() } }
        sidecarPathToConfig.clear()
        audioFormatIdToMpvId.clear()
        textFormatIdToMpvId.clear()
        mainHandler.removeCallbacksAndMessages(null)
        listeners.clear()
    }

    override fun getCurrentTracks(): Tracks = currentTracksValue

    override fun getTrackSelectionParameters(): TrackSelectionParameters = trackSelectionParamsValue

    override fun setTrackSelectionParameters(parameters: TrackSelectionParameters) {
        trackSelectionParamsValue = parameters

        val textDisabled = C.TRACK_TYPE_TEXT in parameters.disabledTrackTypes
        val textMpvId = if (textDisabled) {
            "no"
        } else {
            val textOverride = parameters.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_TEXT }
            textOverride?.let { ov ->
                val fmtId = ov.mediaTrackGroup.getFormat(ov.trackIndices.firstOrNull() ?: 0).id
                fmtId?.let { textFormatIdToMpvId[it] } ?: extractMpvTrackId(fmtId)
            }
        }

        val audioDisabled = C.TRACK_TYPE_AUDIO in parameters.disabledTrackTypes
        val audioMpvId = if (audioDisabled) {
            "no"
        } else {
            val audioOverride = parameters.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_AUDIO }
            audioOverride?.let { ov ->
                val fmtId = ov.mediaTrackGroup.getFormat(ov.trackIndices.firstOrNull() ?: 0).id
                fmtId?.let { audioFormatIdToMpvId[it] } ?: extractMpvTrackId(fmtId)
            }
        }

        if (textMpvId != null || audioMpvId != null) {
            val gen = activeLoadGeneration
            mpvQueue.post("selectTracks") {
                val m = mpvRef.get() ?: return@post
                textMpvId?.let { m.setPropertyString("sid", it) }
                audioMpvId?.let { m.setPropertyString("aid", it) }
                postMain { refreshTracksAsync(gen) }
            }
        }

        notifyListeners { it.onTrackSelectionParametersChanged(parameters) }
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
        attachedSurface = null
        detachNativeSurfaceBounded()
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
        attachedSurface = surface
        if (surface == null) {
            detachNativeSurfaceBounded()
        } else {
            attachNativeSurfaceAsync(surface)
        }
    }

    override fun setVideoSurfaceHolder(surfaceHolder: SurfaceHolder?) {
        if (surfaceHolder === attachedSurfaceHolder) return
        attachedSurfaceHolder?.removeCallback(surfaceCallback)
        attachedSurfaceHolder = surfaceHolder
        if (surfaceHolder == null) {
            attachedSurface = null
            detachNativeSurfaceBounded()
            return
        }
        surfaceHolder.addCallback(surfaceCallback)
        val surface = surfaceHolder.surface
        val rect = surfaceHolder.surfaceFrame
        if (rect.width() > 0 && rect.height() > 0) {
            surfaceSizeValue = Size(rect.width(), rect.height())
        }
        if (surface != null && surface.isValid) {
            attachedSurface = surface
            attachNativeSurfaceAsync(surface)
        } else {
            attachedSurface = null
            detachNativeSurfaceBounded()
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
        private const val SURFACE_DETACH_TIMEOUT_MS = 2_000L
        private const val SIDECAR_CONNECT_TIMEOUT_MS = 15_000
        private const val SIDECAR_READ_TIMEOUT_MS = 30_000

        internal fun subtitleExtensionFor(mimeType: String?, uriStr: String): String {
            when (mimeType?.lowercase()) {
                MimeTypes.TEXT_SSA -> return "ass"
                MimeTypes.TEXT_VTT -> return "vtt"
                MimeTypes.APPLICATION_SUBRIP -> return "srt"
                MimeTypes.APPLICATION_PGS -> return "sup"
                MimeTypes.APPLICATION_VOBSUB -> return "sub"
                MimeTypes.APPLICATION_TTML -> return "ttml"
            }
            val cleanPath = uriStr.substringBefore('?').substringBefore('#').lowercase()
            return when {
                cleanPath.endsWith(".ass") -> "ass"
                cleanPath.endsWith(".ssa") -> "ssa"
                cleanPath.endsWith(".vtt") || cleanPath.endsWith(".webvtt") -> "vtt"
                cleanPath.endsWith(".sup") -> "sup"
                cleanPath.endsWith(".sub") -> "sub"
                else -> "srt"
            }
        }

        /** `dev.jdtech.mpv:libmpv` targets Android 8.0+ (API 26); fall back to ExoPlayer on API 24-25. */
        fun isSupportedOnDevice(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

        private val PROTECTED_MPV_CONF_KEYS = setOf(
            "wid",
            "config",
            "config-dir",
            "vo",
            "force-window",
            "gpu-context",
        )

        private val ALLOWED_ANDROID_VOS = setOf("gpu", "gpu-next", "mediacodec_embed")

        internal data class MpvVideoPipeline(
            val vo: String,
            val hwdec: String,
            val gpuDumbMode: Boolean,
            val hwdecCodecs: String,
        )

        /**
         * Resolves Android-safe `vo` + `hwdec` + `gpu-dumb-mode` settings.
         *
         * On Android TV set-top boxes (Amlogic/Rockchip/MediaTek/Mali), `hwdec=mediacodec-copy`
         * and multi-pass GPU FBO shaders frequently produce a green screen with audio still playing
         * because vendor MediaCodec copy buffers use tiled/stride-padded YUV formats.
         * In `AUTO` mode on TV, we default to zero-copy `hwdec=mediacodec` + `vo=gpu` +
         * `gpu-dumb-mode=yes` (preserving full libass subtitle rendering), while also offering
         * direct `vo=mediacodec_embed` (identical zero-copy Surface path to ExoPlayer).
         */
        internal fun resolveVideoPipeline(
            settings: MpvSettings,
            isTv: Boolean,
            customVoOverride: String? = null,
        ): MpvVideoPipeline {
            val effectiveVo = customVoOverride?.takeIf { it in ALLOWED_ANDROID_VOS } ?: when (settings.videoOutput) {
                MpvVideoOutput.AUTO -> "gpu"
                MpvVideoOutput.GPU_COMPAT -> "gpu"
                MpvVideoOutput.GPU -> "gpu"
                MpvVideoOutput.GPU_NEXT -> "gpu-next"
                MpvVideoOutput.MEDIACODEC_EMBED -> "mediacodec_embed"
            }
            val effectiveGpuDumbMode = when {
                effectiveVo != "gpu" -> false
                settings.videoOutput == MpvVideoOutput.GPU_COMPAT -> true
                settings.videoOutput == MpvVideoOutput.AUTO && isTv -> true
                else -> false
            }
            val effectiveHwdec = when {
                effectiveVo == "mediacodec_embed" -> "mediacodec"
                settings.hwdecMode == MpvHwDecMode.AUTO_SAFE && isTv -> "mediacodec"
                else -> settings.hwdecMode.mpvValue
            }
            val effectiveHwdecCodecs = if (effectiveVo == "mediacodec_embed") {
                "all"
            } else {
                "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1"
            }
            return MpvVideoPipeline(
                vo = effectiveVo,
                hwdec = effectiveHwdec,
                gpuDumbMode = effectiveGpuDumbMode,
                hwdecCodecs = effectiveHwdecCodecs,
            )
        }

        /**
         * Extracts an explicit top-level `vo=...` directive from user `mpv.conf` if it names
         * a supported Android video output (`gpu`, `gpu-next`, `mediacodec_embed`).
         */
        internal fun extractCustomVoOverride(raw: String): String? {
            if (raw.isBlank()) return null
            var inProfileSection = false
            var found: String? = null
            for (rawLine in raw.lineSequence()) {
                val stripped = stripInlineComment(rawLine).trim()
                if (stripped.isEmpty()) continue
                if (stripped.startsWith("[") && stripped.endsWith("]")) {
                    val section = stripped.substring(1, stripped.length - 1).trim()
                    inProfileSection = !section.equals("default", ignoreCase = true)
                    continue
                }
                if (inProfileSection) continue
                val eq = stripped.indexOf('=')
                if (eq <= 0) continue
                val key = stripped.substring(0, eq).trim().removePrefix("--").lowercase()
                if (key == "vo") {
                    val value = stripped.substring(eq + 1).trim().trim('"').lowercase()
                    if (value in ALLOWED_ANDROID_VOS) {
                        found = value
                    }
                }
            }
            return found
        }

        /**
         * Parses top-level `key=value` directives from a user-authored `mpv.conf`.
         * Ignores blank lines, `#` comments, `[profile]` sections (loaded natively by mpv
         * from `config-dir/mpv.conf`), and Android surface-plumbing options that would break EGL.
         */
        internal fun parseCustomMpvConf(raw: String): List<Pair<String, String>> {
            if (raw.isBlank()) return emptyList()
            val result = mutableListOf<Pair<String, String>>()
            var inProfileSection = false
            for (rawLine in raw.lineSequence()) {
                val stripped = stripInlineComment(rawLine).trim()
                if (stripped.isEmpty()) continue
                if (stripped.startsWith("[") && stripped.endsWith("]")) {
                    val section = stripped.substring(1, stripped.length - 1).trim()
                    inProfileSection = !section.equals("default", ignoreCase = true)
                    continue
                }
                if (inProfileSection) continue
                val eq = stripped.indexOf('=')
                val (key, value) = if (eq > 0) {
                    stripped.substring(0, eq).trim() to stripped.substring(eq + 1).trim().trim('"')
                } else if (stripped.startsWith("no-") && stripped.length > 3) {
                    stripped.substring(3).trim() to "no"
                } else {
                    stripped to "yes"
                }
                val cleanKey = key.removePrefix("--").lowercase()
                if (cleanKey.isEmpty() || cleanKey in PROTECTED_MPV_CONF_KEYS) continue
                result.add(cleanKey to value)
            }
            return result
        }

        private fun stripInlineComment(line: String): String {
            var inSingle = false
            var inDouble = false
            for (i in line.indices) {
                when (val ch = line[i]) {
                    '\'' -> if (!inDouble) inSingle = !inSingle
                    '"' -> if (!inSingle) inDouble = !inDouble
                    '#' -> if (!inSingle && !inDouble) return line.substring(0, i)
                }
            }
            return line
        }

        internal fun computeSafeCacheBudgetMb(
            requestedBackMb: Int,
            totalRamMb: Int,
            isLowRamDevice: Boolean,
            isLiveOptimized: Boolean,
        ): Pair<Int, Int> {
            val maxBack = when {
                isLowRamDevice || (totalRamMb in 1..2500) -> 32
                totalRamMb in 2501..4500 -> 96
                totalRamMb in 4501..7000 -> 192
                else -> MpvSettingsStore.MAX_BACK_BUFFER_MB
            }
            val backMb = requestedBackMb.coerceIn(MpvSettingsStore.MIN_BACK_BUFFER_MB, maxBack)
            val forwardMb = when {
                isLiveOptimized && (isLowRamDevice || totalRamMb in 1..2500) -> 20
                isLiveOptimized -> 32
                isLowRamDevice || (totalRamMb in 1..2500) -> 24
                totalRamMb in 2501..4500 -> 48
                totalRamMb in 4501..7000 -> 64
                else -> 96
            }
            return backMb to forwardMb
        }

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

        internal data class MappedMpvTracks(
            val tracks: Tracks,
            val audioIdMap: Map<String, String>,
            val textIdMap: Map<String, String>,
        )

        internal fun buildMedia3TracksFromMpv(
            tracks: List<MpvTrackInfo>,
            sidecars: List<MediaItem.SubtitleConfiguration> = emptyList(),
            sidecarPathMap: Map<String, MediaItem.SubtitleConfiguration> = emptyMap(),
        ): Tracks = buildMedia3TracksWithMaps(tracks, sidecars, sidecarPathMap).tracks

        internal fun buildMedia3TracksWithIdMap(
            tracks: List<MpvTrackInfo>,
            sidecars: List<MediaItem.SubtitleConfiguration> = emptyList(),
            sidecarPathMap: Map<String, MediaItem.SubtitleConfiguration> = emptyMap(),
        ): Pair<Tracks, Map<String, String>> {
            val mapped = buildMedia3TracksWithMaps(tracks, sidecars, sidecarPathMap)
            val combined = linkedMapOf<String, String>()
            combined.putAll(mapped.audioIdMap)
            combined.putAll(mapped.textIdMap)
            return mapped.tracks to combined
        }

        internal fun buildMedia3TracksWithMaps(
            tracks: List<MpvTrackInfo>,
            sidecars: List<MediaItem.SubtitleConfiguration> = emptyList(),
            sidecarPathMap: Map<String, MediaItem.SubtitleConfiguration> = emptyMap(),
        ): MappedMpvTracks {
            if (tracks.isEmpty()) return MappedMpvTracks(Tracks.EMPTY, emptyMap(), emptyMap())
            val groups = mutableListOf<Tracks.Group>()
            val audioIdMap = linkedMapOf<String, String>()
            val textIdMap = linkedMapOf<String, String>()
            var externalSubIdx = 0
            for (t in tracks) {
                val (prefix, mimeType) = when (t.type) {
                    "video" -> "v" to mpvCodecToVideoMime(t.codec)
                    "audio" -> "a" to mpvCodecToAudioMime(t.codec)
                    "sub" -> "s" to mpvCodecToTextMime(t.codec)
                    else -> continue
                }
                val matchedSidecar = if (t.type == "sub" && t.external) {
                    val byPath = t.externalFilename?.let { fn ->
                        sidecarPathMap[fn] ?: sidecars.firstOrNull { it.uri?.toString() == fn }
                    }
                    (byPath ?: sidecars.getOrNull(externalSubIdx)).also {
                        externalSubIdx++
                    }
                } else {
                    null
                }
                // Preserve exact container track ID (`demux-id`, matching Matroska TrackNumber /
                // MP4 track_ID / Media3 Format.id) for embedded tracks so Silo's
                // SubtitleIdentity.Embedded(containerTrackId=...) resolves and switches in-place.
                val formatId = when {
                    matchedSidecar?.id?.isNotBlank() == true -> matchedSidecar.id!!
                    !t.external && t.demuxId != null && t.demuxId > 0 -> t.demuxId.toString()
                    else -> "mpv:$prefix:${t.id}"
                }
                when (t.type) {
                    "audio" -> audioIdMap[formatId] = t.id.toString()
                    "sub" -> textIdMap[formatId] = t.id.toString()
                }

                var selectionFlags = matchedSidecar?.selectionFlags ?: 0
                if (t.isForced) selectionFlags = selectionFlags or C.SELECTION_FLAG_FORCED
                if (t.isDefault) selectionFlags = selectionFlags or C.SELECTION_FLAG_DEFAULT
                var roleFlags = matchedSidecar?.roleFlags ?: 0
                if (t.isHearingImpaired) roleFlags = roleFlags or C.ROLE_FLAG_CAPTION

                val fmt = Format.Builder()
                    .setId(formatId)
                    .setSampleMimeType(matchedSidecar?.mimeType ?: mimeType)
                    .setCodecs(t.codec)
                    .setLabel(matchedSidecar?.label ?: t.title ?: t.lang)
                    .setLanguage(matchedSidecar?.language ?: t.lang)
                    .setSelectionFlags(selectionFlags)
                    .setRoleFlags(roleFlags)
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
            return MappedMpvTracks(Tracks(groups), audioIdMap, textIdMap)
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
