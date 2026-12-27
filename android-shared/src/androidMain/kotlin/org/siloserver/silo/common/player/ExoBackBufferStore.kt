package org.siloserver.silo.common.player

import android.app.ActivityManager
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val Context.exoBackBufferDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "silo_exo_back_buffer",
)

/**
 * Isolated DataStore for user-configurable ExoPlayer rewind back-buffer size
 * (0 = Auto adaptive, or 16–512 MiB manually, safely clamped to device ART heap).
 */
class ExoBackBufferStore(private val context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private object Keys {
        val BACK_BUFFER_MB = intPreferencesKey("back_buffer_mb")
    }

    val backBufferMb: Flow<Int> = appContext.exoBackBufferDataStore.data.map { prefs ->
        normalizeBackBufferMb(prefs[Keys.BACK_BUFFER_MB] ?: AUTO_BACK_BUFFER_MB).also {
            cachedMb = it
        }
    }

    init {
        // Warm process-wide volatile cache asynchronously so SiloLoadControl reads the
        // saved preference immediately without blocking the main thread.
        scope.launch {
            runCatching { cachedMb = backBufferMb.first() }
        }
    }

    suspend fun currentBackBufferMb(): Int = backBufferMb.first()

    suspend fun setBackBufferMb(mb: Int) {
        val normalized = normalizeBackBufferMb(mb)
        cachedMb = normalized
        appContext.exoBackBufferDataStore.edit { it[Keys.BACK_BUFFER_MB] = normalized }
    }

    fun deviceSafeMaxBackBufferMb(): Int = computeDeviceSafeMaxBackBufferMb(appContext)

    companion object {
        const val AUTO_BACK_BUFFER_MB = 0
        const val MIN_MANUAL_BACK_BUFFER_MB = 16
        const val MAX_MANUAL_BACK_BUFFER_MB = 512

        @Volatile
        private var cachedMb: Int = AUTO_BACK_BUFFER_MB

        fun cachedBackBufferMb(): Int = cachedMb

        internal fun normalizeBackBufferMb(raw: Int): Int =
            if (raw <= 0) AUTO_BACK_BUFFER_MB else raw.coerceIn(MIN_MANUAL_BACK_BUFFER_MB, MAX_MANUAL_BACK_BUFFER_MB)

        /**
         * Estimates the maximum back-buffer MiB ExoPlayer's `DefaultAllocator` can safely
         * retain on this device's ART heap without starving forward buffering or triggering OOM.
         */
        fun computeDeviceSafeMaxBackBufferMb(context: Context): Int {
            val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val isLowRam = am?.isLowRamDevice == true
            val totalRamBytes = runCatching {
                val info = ActivityManager.MemoryInfo()
                am?.getMemoryInfo(info)
                info.totalMem
            }.getOrDefault(0L)
            val runtimeMaxBytes = Runtime.getRuntime().maxMemory()
            val memoryClassMb = am?.largeMemoryClass ?: am?.memoryClass ?: 0
            val heapLimitBytes = if (runtimeMaxBytes in 1L until Long.MAX_VALUE) {
                runtimeMaxBytes
            } else {
                memoryClassMb.toLong().coerceAtLeast(0L) * 1024L * 1024L
            }
            return (
                computeSafeManualBackBufferBytes(
                    requestedMb = MAX_MANUAL_BACK_BUFFER_MB,
                    heapLimitBytes = heapLimitBytes,
                    totalRamBytes = totalRamBytes,
                    forwardTargetBytes = 32 * 1024 * 1024,
                    isLowRamDevice = isLowRam,
                ) / (1024 * 1024)
            )
        }
    }
}
