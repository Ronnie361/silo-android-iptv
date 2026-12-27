package org.siloserver.silo.mpv

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.mpvSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "silo_mpv_settings",
)

enum class MpvHwDecMode(val label: String, val mpvValue: String) {
    AUTO_SAFE("Auto (Safe)", "mediacodec-copy"),
    AUTO_DIRECT("Hardware Direct", "mediacodec"),
    SOFTWARE("Software (CPU)", "no");

    companion object {
        fun fromName(raw: String?): MpvHwDecMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: AUTO_SAFE
    }
}

enum class MpvVideoOutput(val label: String, val mpvVo: String) {
    AUTO("Auto (TV Safe / Phone GPU)", "gpu"),
    GPU_COMPAT("GPU Compat (No FBO)", "gpu"),
    MEDIACODEC_EMBED("MediaCodec Direct (Zero-Copy)", "mediacodec_embed"),
    GPU("GPU (OpenGL ES)", "gpu"),
    GPU_NEXT("GPU Next (libplacebo)", "gpu-next");

    companion object {
        fun fromName(raw: String?): MpvVideoOutput =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: AUTO
    }
}

enum class MpvDeinterlaceMode(val label: String, val mpvValue: String) {
    AUTO("Auto", "auto"),
    ON("Always On", "yes"),
    OFF("Off", "no");

    companion object {
        fun fromName(raw: String?): MpvDeinterlaceMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: AUTO
    }
}

data class MpvSettings(
    val vodUseMpv: Boolean = false,
    val iptvUseMpv: Boolean = false,
    val hwdecMode: MpvHwDecMode = MpvHwDecMode.AUTO_SAFE,
    val videoOutput: MpvVideoOutput = MpvVideoOutput.AUTO,
    val deinterlaceMode: MpvDeinterlaceMode = MpvDeinterlaceMode.AUTO,
    val backBufferMb: Int = 64,
    val audioPassthrough: Boolean = false,
    val customMpvConf: String = "",
)

/**
 * Isolated DataStore for optional built-in `libmpv` playback preferences
 * covering both Silo VOD and Live TV (IPTV).
 */
class MpvSettingsStore(private val context: Context) {
    private object Keys {
        val VOD_USE_MPV = booleanPreferencesKey("vod_use_mpv")
        val IPTV_USE_MPV = booleanPreferencesKey("iptv_use_mpv")
        val HWDEC_MODE = stringPreferencesKey("hwdec_mode")
        val VIDEO_OUTPUT = stringPreferencesKey("video_output")
        val DEINTERLACE_MODE = stringPreferencesKey("deinterlace_mode")
        val BACK_BUFFER_MB = intPreferencesKey("back_buffer_mb")
        val AUDIO_PASSTHROUGH = booleanPreferencesKey("audio_passthrough")
        val CUSTOM_MPV_CONF = stringPreferencesKey("custom_mpv_conf")
    }

    val settings: Flow<MpvSettings> = context.mpvSettingsDataStore.data.map { prefs ->
        MpvSettings(
            vodUseMpv = prefs[Keys.VOD_USE_MPV] ?: false,
            iptvUseMpv = prefs[Keys.IPTV_USE_MPV] ?: false,
            hwdecMode = MpvHwDecMode.fromName(prefs[Keys.HWDEC_MODE]),
            videoOutput = MpvVideoOutput.fromName(prefs[Keys.VIDEO_OUTPUT]),
            deinterlaceMode = MpvDeinterlaceMode.fromName(prefs[Keys.DEINTERLACE_MODE]),
            backBufferMb = (prefs[Keys.BACK_BUFFER_MB] ?: 64).coerceIn(MIN_BACK_BUFFER_MB, MAX_BACK_BUFFER_MB),
            audioPassthrough = prefs[Keys.AUDIO_PASSTHROUGH] ?: false,
            customMpvConf = prefs[Keys.CUSTOM_MPV_CONF] ?: "",
        )
    }

    suspend fun current(): MpvSettings = settings.first()

    suspend fun setVodUseMpv(enabled: Boolean) {
        context.mpvSettingsDataStore.edit { it[Keys.VOD_USE_MPV] = enabled }
    }

    suspend fun setIptvUseMpv(enabled: Boolean) {
        context.mpvSettingsDataStore.edit { it[Keys.IPTV_USE_MPV] = enabled }
    }

    suspend fun setHwdecMode(mode: MpvHwDecMode) {
        context.mpvSettingsDataStore.edit { it[Keys.HWDEC_MODE] = mode.name }
    }

    suspend fun setVideoOutput(output: MpvVideoOutput) {
        context.mpvSettingsDataStore.edit { it[Keys.VIDEO_OUTPUT] = output.name }
    }

    suspend fun setDeinterlaceMode(mode: MpvDeinterlaceMode) {
        context.mpvSettingsDataStore.edit { it[Keys.DEINTERLACE_MODE] = mode.name }
    }

    suspend fun setBackBufferMb(mb: Int) {
        context.mpvSettingsDataStore.edit {
            it[Keys.BACK_BUFFER_MB] = mb.coerceIn(MIN_BACK_BUFFER_MB, MAX_BACK_BUFFER_MB)
        }
    }

    suspend fun setAudioPassthrough(enabled: Boolean) {
        context.mpvSettingsDataStore.edit { it[Keys.AUDIO_PASSTHROUGH] = enabled }
    }

    suspend fun setCustomMpvConf(conf: String) {
        context.mpvSettingsDataStore.edit { it[Keys.CUSTOM_MPV_CONF] = conf }
    }

    companion object {
        const val MIN_BACK_BUFFER_MB = 16
        const val MAX_BACK_BUFFER_MB = 512
    }
}
