package org.siloserver.silo.common.images

import android.app.ActivityManager
import android.content.Context
import coil3.ImageLoader
import coil3.EventListener
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.decode.Decoder
import coil3.disk.DiskCache
import coil3.fetch.Fetcher
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.request.allowRgb565
import coil3.request.crossfade
import okio.Path.Companion.toOkioPath
import org.siloserver.silo.network.SiloOkHttp
import org.siloserver.silo.common.diagnostics.DiagnosticsImageHealth
import org.siloserver.silo.common.diagnostics.DiagnosticsImageSource
import org.siloserver.silo.common.diagnostics.DiagnosticsImageStage
import java.io.File

/**
 * The one Coil image loader configuration for both the phone and TV apps
 * (each Application's `SingletonImageLoader.Factory` delegates here so the
 * two can't drift):
 *
 * - A bounded on-disk artwork cache (96 MiB) so posters/backdrops survive
 *   between sessions without excessive flash wear on 8 GB TV boxes.
 * - An explicitly registered OkHttp fetcher on [SiloOkHttp.imageClient] so
 *   artwork shares the API clients' warm connection pool instead of a
 *   service-loader-built default client.
 * - Concurrent requests for the same URL share one download
 *   ([SharedDownloadFetcherFactory]).
 * - Memory cache matches Coil's standard-heap fraction (20% of
 *   [ActivityManager.getMemoryClass], or 15% on low-RAM devices), capped at
 *   32 MiB on 32-bit TV Lite builds, with RGB_565 enabled for opaque artwork
 *   to halve bitmap RAM pressure.
 *
 * API decoding resolves artwork against its supplying response origin before
 * it reaches Coil. This covers direct requests and media-session loading, and
 * keeps cache keys tied to that server when the active session changes.
 * The image client carries no Silo login or profile credentials.
 */
fun buildSiloImageLoader(context: PlatformContext, cacheDir: File): ImageLoader =
    ImageLoader.Builder(context)
        .crossfade(false)
        .allowRgb565(true)
        .eventListenerFactory { DiagnosticsImageEventListener() }
        .components {
            add(SharedDownloadFetcherFactory(OkHttpNetworkFetcherFactory(callFactory = { SiloOkHttp.imageClient })))
        }
        .memoryCache {
            MemoryCache.Builder()
                .maxSizeBytes(minOf(siloImageMemoryCacheBytes(context), MAX_IMAGE_MEMORY_CACHE_BYTES))
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve("image_cache").toOkioPath())
                .maxSizeBytes(DISK_IMAGE_CACHE_BYTES)
                .build()
        }
        .build()

private fun siloImageMemoryCacheBytes(context: PlatformContext): Long {
    val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    return computeSiloImageMemoryCacheBytes(
        memoryClassMb = activityManager?.memoryClass ?: 0,
        isLowRamDevice = activityManager?.isLowRamDevice == true,
    )
}

internal fun computeSiloImageMemoryCacheBytes(
    memoryClassMb: Int,
    isLowRamDevice: Boolean,
): Long {
    val baseMemoryClassMb = memoryClassMb.takeIf { it > 0 } ?: DEFAULT_IMAGE_MEMORY_CLASS_MB
    val percent = if (isLowRamDevice) LOW_RAM_IMAGE_CACHE_PERCENT else DEFAULT_IMAGE_CACHE_PERCENT
    return (baseMemoryClassMb.toLong() * 1024L * 1024L * percent).toLong()
}

private const val DEFAULT_IMAGE_MEMORY_CLASS_MB = 256
private const val DEFAULT_IMAGE_CACHE_PERCENT = 0.20
private const val LOW_RAM_IMAGE_CACHE_PERCENT = 0.15
private const val MAX_IMAGE_MEMORY_CACHE_BYTES = 32L * 1024 * 1024
private const val DISK_IMAGE_CACHE_BYTES = 96L * 1024 * 1024

private class DiagnosticsImageEventListener : EventListener() {
    private var stage = DiagnosticsImageStage.UNKNOWN

    override fun fetchStart(request: ImageRequest, fetcher: Fetcher, options: Options) {
        stage = DiagnosticsImageStage.FETCH
    }

    override fun decodeStart(request: ImageRequest, decoder: Decoder, options: Options) {
        stage = DiagnosticsImageStage.DECODE
    }

    override fun onSuccess(request: ImageRequest, result: SuccessResult) {
        val source = when (result.dataSource) {
            DataSource.MEMORY_CACHE, DataSource.MEMORY -> DiagnosticsImageSource.MEMORY
            DataSource.DISK -> DiagnosticsImageSource.DISK
            DataSource.NETWORK -> DiagnosticsImageSource.NETWORK
        }
        DiagnosticsImageHealth.success(source)
    }

    override fun onError(request: ImageRequest, result: ErrorResult) {
        DiagnosticsImageHealth.failure(stage, result.throwable)
    }
}
