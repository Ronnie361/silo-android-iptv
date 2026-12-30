package org.siloserver.silo.iptv.repository

import android.util.JsonReader
import android.util.JsonToken
import org.siloserver.silo.iptv.IptvAdultDetector
import org.siloserver.silo.iptv.db.IptvVodMovieEntity
import org.siloserver.silo.iptv.db.IptvVodSeriesEntity
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackInputStream
import java.util.zip.GZIPInputStream

/**
 * Constant-memory streaming parser for huge Xtream Codes VOD (`get_vod_streams`)
 * and Series (`get_series`) JSON arrays.
 *
 * Real IPTV providers frequently return 50–120 MB JSON payloads containing
 * 80,000–150,000 movies and 20,000+ series. Loading those into a String +
 * kotlinx.serialization DOM (`JsonElement`) easily exceeds Android's heap limit
 * and triggers `OutOfMemoryError`.
 *
 * This parser streams directly from a disk temp file through [JsonReader]
 * (auto-gunzipping if the provider sent raw gzip bytes) and flushes small
 * batches directly to Room, keeping peak heap usage under ~3 MB regardless of
 * catalog size.
 */
object XtreamVodStreamParser {
    data class ParseSummary(
        val totalParsed: Int,
    )

    suspend fun parseVodMovies(
        inputStream: InputStream,
        accountId: String,
        adultCategoryIds: Set<String>,
        batchSize: Int = 500,
        onBatch: suspend (List<IptvVodMovieEntity>, totalSoFar: Int) -> Unit,
    ): ParseSummary {
        val reader = openJsonReader(inputStream)
        var count = 0
        val batch = ArrayList<IptvVodMovieEntity>(batchSize)

        reader.use { jr ->
            val first = peekSafe(jr)
            if (first != JsonToken.BEGIN_ARRAY) {
                return ParseSummary(0)
            }
            jr.beginArray()
            while (jr.hasNext()) {
                val tok = peekSafe(jr)
                if (tok != JsonToken.BEGIN_OBJECT) {
                    jr.skipValue()
                    continue
                }
                val entity = readVodMovieObject(jr, accountId, adultCategoryIds, sortOrder = count)
                if (entity != null) {
                    batch.add(entity)
                    count++
                    if (batch.size >= batchSize) {
                        onBatch(batch.toList(), count)
                        batch.clear()
                    }
                }
            }
            jr.endArray()
        }
        if (batch.isNotEmpty()) {
            onBatch(batch.toList(), count)
            batch.clear()
        }
        return ParseSummary(count)
    }

    suspend fun parseSeries(
        inputStream: InputStream,
        accountId: String,
        adultCategoryIds: Set<String>,
        batchSize: Int = 500,
        onBatch: suspend (List<IptvVodSeriesEntity>, totalSoFar: Int) -> Unit,
    ): ParseSummary {
        val reader = openJsonReader(inputStream)
        var count = 0
        val batch = ArrayList<IptvVodSeriesEntity>(batchSize)

        reader.use { jr ->
            val first = peekSafe(jr)
            if (first != JsonToken.BEGIN_ARRAY) {
                return ParseSummary(0)
            }
            jr.beginArray()
            while (jr.hasNext()) {
                val tok = peekSafe(jr)
                if (tok != JsonToken.BEGIN_OBJECT) {
                    jr.skipValue()
                    continue
                }
                val entity = readSeriesObject(jr, accountId, adultCategoryIds, sortOrder = count)
                if (entity != null) {
                    batch.add(entity)
                    count++
                    if (batch.size >= batchSize) {
                        onBatch(batch.toList(), count)
                        batch.clear()
                    }
                }
            }
            jr.endArray()
        }
        if (batch.isNotEmpty()) {
            onBatch(batch.toList(), count)
            batch.clear()
        }
        return ParseSummary(count)
    }

    private fun readVodMovieObject(
        jr: JsonReader,
        accountId: String,
        adultCategoryIds: Set<String>,
        sortOrder: Int,
    ): IptvVodMovieEntity? {
        var streamId: Int? = null
        var name: String? = null
        var categoryId: String? = null
        var containerExtension: String? = null
        var posterUrl: String? = null
        var rating: String? = null
        var addedEpochSec: Long? = null
        var isAdultFlag = false

        jr.beginObject()
        while (jr.hasNext()) {
            when (jr.nextName()) {
                "stream_id" -> streamId = readLossyInt(jr)
                "name" -> name = readLossyString(jr)?.trim()
                "category_id" -> categoryId = readLossyString(jr)?.trim()?.takeIf { it.isNotEmpty() }
                "container_extension" -> containerExtension = readLossyString(jr)?.trim()?.takeIf { it.isNotEmpty() }
                "stream_icon" -> posterUrl = readLossyString(jr)?.trim()?.takeIf { it.isNotEmpty() }
                "rating" -> rating = readLossyString(jr)?.trim()?.takeIf { it.isNotEmpty() && it != "0" }
                "added" -> addedEpochSec = readLossyLong(jr)?.takeIf { it > 0L }
                "is_adult" -> isAdultFlag = (readLossyInt(jr) ?: 0) == 1
                else -> jr.skipValue()
            }
        }
        jr.endObject()

        val id = streamId ?: return null
        val cleanName = name?.takeIf { it.isNotEmpty() } ?: return null
        val catId = categoryId ?: "uncategorized"
        return IptvVodMovieEntity(
            accountId = accountId,
            itemKey = "xt_vod:$id",
            streamId = id,
            name = cleanName,
            categoryId = catId,
            containerExtension = containerExtension ?: "mp4",
            streamUrl = null,
            posterUrl = posterUrl,
            rating = rating,
            addedEpochMs = addedEpochSec?.times(1000L),
            isAdult = isAdultFlag || catId in adultCategoryIds || IptvAdultDetector.isLikelyAdult(cleanName),
            sortOrder = sortOrder,
        )
    }

    private fun readSeriesObject(
        jr: JsonReader,
        accountId: String,
        adultCategoryIds: Set<String>,
        sortOrder: Int,
    ): IptvVodSeriesEntity? {
        var seriesId: Int? = null
        var name: String? = null
        var categoryId: String? = null
        var coverUrl: String? = null
        var backdropUrl: String? = null
        var plot: String? = null
        var genre: String? = null
        var releaseDate: String? = null
        var rating: String? = null
        var lastModifiedSec: Long? = null
        var isAdultFlag = false

        jr.beginObject()
        while (jr.hasNext()) {
            when (jr.nextName()) {
                "series_id" -> seriesId = readLossyInt(jr)
                "name" -> name = readLossyString(jr)?.trim()
                "category_id" -> categoryId = readLossyString(jr)?.trim()?.takeIf { it.isNotEmpty() }
                "cover" -> coverUrl = readLossyString(jr)?.trim()?.takeIf { it.isNotEmpty() }
                "backdrop_path" -> backdropUrl = readFirstBackdrop(jr)
                "plot" -> plot = readLossyString(jr)?.trim()?.takeIf { it.isNotEmpty() }
                "genre" -> genre = readLossyString(jr)?.trim()?.takeIf { it.isNotEmpty() }
                "releaseDate", "release_date" -> {
                    val v = readLossyString(jr)?.trim()?.takeIf { it.isNotEmpty() }
                    if (v != null && releaseDate == null) releaseDate = v
                }
                "rating" -> rating = readLossyString(jr)?.trim()?.takeIf { it.isNotEmpty() && it != "0" }
                "last_modified" -> lastModifiedSec = readLossyLong(jr)?.takeIf { it > 0L }
                "is_adult" -> isAdultFlag = (readLossyInt(jr) ?: 0) == 1
                else -> jr.skipValue()
            }
        }
        jr.endObject()

        val id = seriesId ?: return null
        val cleanName = name?.takeIf { it.isNotEmpty() } ?: return null
        val catId = categoryId ?: "uncategorized"
        return IptvVodSeriesEntity(
            accountId = accountId,
            itemKey = "xt_ser:$id",
            seriesId = id,
            name = cleanName,
            categoryId = catId,
            posterUrl = coverUrl,
            backdropUrl = backdropUrl,
            plot = plot,
            genre = genre,
            releaseDate = releaseDate,
            rating = rating,
            lastModifiedMs = lastModifiedSec?.times(1000L),
            isAdult = isAdultFlag || catId in adultCategoryIds || IptvAdultDetector.isLikelyAdult(cleanName),
            sortOrder = sortOrder,
        )
    }

    private fun openJsonReader(inputStream: InputStream): JsonReader {
        val pb = PushbackInputStream(BufferedInputStream(inputStream, 32 * 1024), 4)
        val magic = ByteArray(2)
        val readMagic = pb.read(magic)
        val isGzip = readMagic == 2 && magic[0] == 0x1F.toByte() && magic[1] == 0x8B.toByte()
        if (readMagic > 0) pb.unread(magic, 0, readMagic)
        val gunzipped = if (isGzip) GZIPInputStream(pb, 32 * 1024) else pb

        // Strip optional UTF-8 BOM even when wrapped inside gzip
        val bomStream = PushbackInputStream(BufferedInputStream(gunzipped, 32 * 1024), 4)
        val bom = ByteArray(3)
        val readBom = bomStream.read(bom)
        val hasUtf8Bom = readBom == 3 &&
            bom[0] == 0xEF.toByte() &&
            bom[1] == 0xBB.toByte() &&
            bom[2] == 0xBF.toByte()
        if (readBom > 0 && !hasUtf8Bom) {
            bomStream.unread(bom, 0, readBom)
        }
        val br = BufferedReader(InputStreamReader(bomStream, Charsets.UTF_8), 32 * 1024)
        return JsonReader(br).apply { isLenient = true }
    }

    private fun peekSafe(jr: JsonReader): JsonToken? =
        runCatching { jr.peek() }.getOrNull()

    private fun readLossyString(jr: JsonReader): String? = when (peekSafe(jr)) {
        JsonToken.STRING -> jr.nextString()
        JsonToken.NUMBER -> jr.nextString()
        JsonToken.BOOLEAN -> jr.nextBoolean().toString()
        JsonToken.NULL -> {
            jr.nextNull()
            null
        }
        else -> {
            jr.skipValue()
            null
        }
    }

    private fun readLossyInt(jr: JsonReader): Int? = readLossyLong(jr)?.toInt()

    private fun readLossyLong(jr: JsonReader): Long? {
        val raw = readLossyString(jr)?.trim() ?: return null
        if (raw.isEmpty()) return null
        if (raw.equals("true", ignoreCase = true)) return 1L
        if (raw.equals("false", ignoreCase = true)) return 0L
        raw.toLongOrNull()?.let { return it }
        return raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
    }

    private fun readFirstBackdrop(jr: JsonReader): String? = when (peekSafe(jr)) {
        JsonToken.STRING -> jr.nextString().trim().takeIf { it.isNotEmpty() }
        JsonToken.BEGIN_ARRAY -> {
            var first: String? = null
            jr.beginArray()
            while (jr.hasNext()) {
                val item = readLossyString(jr)?.trim()?.takeIf { it.isNotEmpty() }
                if (first == null && item != null) first = item
            }
            jr.endArray()
            first
        }
        JsonToken.NULL -> {
            jr.nextNull()
            null
        }
        else -> {
            jr.skipValue()
            null
        }
    }
}
