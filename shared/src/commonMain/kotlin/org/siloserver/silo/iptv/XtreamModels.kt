package org.siloserver.silo.iptv

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Lossy decoders for Xtream Codes JSON payloads.
 *
 * Real Xtream panels frequently disagree on JSON types (returning `"12"`, `12`,
 * `12.0`, `true`, or `null` for the exact same field). Decoding through
 * [JsonElement] keeps only the fields Live TV uses and skips malformed entries
 * instead of failing an entire 20,000-channel lineup.
 */
object XtreamJsonParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    data class AccountInfo(
        val auth: Int?,
        val status: String?,
        val expiresAtEpochMs: Long?,
        val isTrial: Boolean,
        val activeConnections: Int?,
        val maxConnections: Int?,
        val serverTimeZone: String?,
        val serverTimestampMs: Long?,
    ) {
        val isAuthenticated: Boolean
            get() = auth != 0 && (status == null || status.equals("active", ignoreCase = true))
    }

    data class RawCategory(
        val id: String,
        val name: String,
    )

    data class RawStream(
        val streamId: Int,
        val number: Int,
        val name: String,
        val iconUrl: String?,
        val epgChannelId: String?,
        val categoryId: String?,
        val hasArchive: Boolean,
        val archiveDays: Int,
        val isAdult: Boolean,
    )

    data class RawEpgListing(
        val title: String,
        val description: String?,
        val startUtcMs: Long,
        val endUtcMs: Long,
        val hasArchive: Boolean,
    )

    data class RawVodStream(
        val streamId: Int,
        val name: String,
        val categoryId: String?,
        val containerExtension: String,
        val iconUrl: String?,
        val rating: String?,
        val addedEpochMs: Long?,
        val isAdult: Boolean,
    )

    data class RawVodDetail(
        val plot: String?,
        val genre: String?,
        val releaseDate: String?,
        val duration: String?,
        val durationSecs: Int?,
        val cast: String?,
        val director: String?,
        val backdropUrl: String?,
        val rating: String?,
        val containerExtension: String?,
    )

    data class RawSeries(
        val seriesId: Int,
        val name: String,
        val categoryId: String?,
        val coverUrl: String?,
        val backdropUrl: String?,
        val plot: String?,
        val genre: String?,
        val releaseDate: String?,
        val rating: String?,
        val lastModifiedMs: Long?,
        val isAdult: Boolean,
    )

    data class RawSeriesEpisode(
        val id: String,
        val seasonNumber: Int,
        val episodeNumber: Int,
        val title: String,
        val containerExtension: String,
        val plot: String?,
        val duration: String?,
        val durationSecs: Int?,
        val stillUrl: String?,
    )

    data class RawSeriesDetail(
        val plot: String?,
        val genre: String?,
        val releaseDate: String?,
        val cast: String?,
        val director: String?,
        val backdropUrl: String?,
        val rating: String?,
        val episodesBySeason: Map<Int, List<RawSeriesEpisode>>,
    )

    fun parseAccountInfo(body: String): AccountInfo {
        val root = json.parseToJsonElement(body) as? JsonObject
            ?: throw IllegalArgumentException("Expected JSON object from player_api.php")
        val user = root["user_info"] as? JsonObject
            ?: throw IllegalArgumentException("Missing user_info in player_api.php response")
        val server = root["server_info"] as? JsonObject

        val expSeconds = user.lossyLong("exp_date")?.takeIf { it > 0L }
        val tsSeconds = server?.lossyLong("timestamp_now")?.takeIf { it > 0L }

        return AccountInfo(
            auth = user.lossyInt("auth"),
            status = user.lossyString("status"),
            expiresAtEpochMs = expSeconds?.times(1000L),
            isTrial = (user.lossyInt("is_trial") ?: 0) != 0,
            activeConnections = user.lossyInt("active_cons"),
            maxConnections = user.lossyInt("max_connections"),
            serverTimeZone = server?.lossyString("timezone")?.takeIf { it.isNotBlank() },
            serverTimestampMs = tsSeconds?.times(1000L),
        )
    }

    fun parseLiveCategories(body: String): List<RawCategory> {
        val array = json.parseToJsonElement(body) as? JsonArray ?: return emptyList()
        return buildList(array.size) {
            for (el in array) {
                val obj = el as? JsonObject ?: continue
                val id = obj.lossyString("category_id")?.takeIf { it.isNotBlank() } ?: continue
                val name = obj.lossyString("category_name")?.trim().orEmpty()
                add(RawCategory(id = id, name = name.ifEmpty { "Category $id" }))
            }
        }
    }

    fun parseLiveStreams(body: String): List<RawStream> {
        val array = json.parseToJsonElement(body) as? JsonArray ?: return emptyList()
        return buildList(array.size) {
            for ((idx, el) in array.withIndex()) {
                val obj = el as? JsonObject ?: continue
                val streamId = obj.lossyInt("stream_id") ?: continue
                val number = obj.lossyInt("num") ?: (idx + 1)
                val name = obj.lossyString("name")?.trim().orEmpty()
                if (name.isEmpty()) continue
                add(
                    RawStream(
                        streamId = streamId,
                        number = number,
                        name = name,
                        iconUrl = obj.lossyString("stream_icon")?.trim()?.takeIf { it.isNotEmpty() },
                        epgChannelId = obj.lossyString("epg_channel_id")?.trim()?.takeIf { it.isNotEmpty() },
                        categoryId = obj.lossyString("category_id")?.trim()?.takeIf { it.isNotEmpty() },
                        hasArchive = (obj.lossyInt("tv_archive") ?: 0) == 1,
                        archiveDays = (obj.lossyInt("tv_archive_duration") ?: 0).coerceAtLeast(0),
                        isAdult = (obj.lossyInt("is_adult") ?: 0) == 1,
                    ),
                )
            }
        }
    }

    fun parseEpgListings(body: String): List<RawEpgListing> {
        val root = json.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        val array = root["epg_listings"] as? JsonArray ?: return emptyList()
        return buildList(array.size) {
            for (el in array) {
                val obj = el as? JsonObject ?: continue
                val rawTitle = obj.lossyString("title") ?: continue
                val title = decodeMaybeBase64(rawTitle).trim()
                if (title.isEmpty()) continue
                val rawDesc = obj.lossyString("description")
                val desc = rawDesc?.let { decodeMaybeBase64(it).trim() }?.takeIf { it.isNotEmpty() }
                val startSec = obj.lossyLong("start_timestamp") ?: continue
                val endSec = obj.lossyLong("stop_timestamp") ?: continue
                if (endSec <= startSec) continue
                val hasArchive = (obj.lossyInt("has_archive") ?: 0) == 1
                add(
                    RawEpgListing(
                        title = title,
                        description = desc,
                        startUtcMs = startSec * 1000L,
                        endUtcMs = endSec * 1000L,
                        hasArchive = hasArchive,
                    ),
                )
            }
        }
    }

    fun parseVodStreams(body: String): List<RawVodStream> {
        val array = json.parseToJsonElement(body) as? JsonArray ?: return emptyList()
        return buildList(array.size) {
            for (el in array) {
                val obj = el as? JsonObject ?: continue
                val streamId = obj.lossyInt("stream_id") ?: continue
                val name = obj.lossyString("name")?.trim().orEmpty()
                if (name.isEmpty()) continue
                val ext = obj.lossyString("container_extension")?.trim()?.takeIf { it.isNotEmpty() } ?: "mp4"
                val addedSec = obj.lossyLong("added")?.takeIf { it > 0L }
                add(
                    RawVodStream(
                        streamId = streamId,
                        name = name,
                        categoryId = obj.lossyString("category_id")?.trim()?.takeIf { it.isNotEmpty() },
                        containerExtension = ext,
                        iconUrl = obj.lossyString("stream_icon")?.trim()?.takeIf { it.isNotEmpty() },
                        rating = obj.lossyString("rating")?.trim()?.takeIf { it.isNotEmpty() && it != "0" },
                        addedEpochMs = addedSec?.times(1000L),
                        isAdult = (obj.lossyInt("is_adult") ?: 0) == 1,
                    ),
                )
            }
        }
    }

    fun parseVodInfo(body: String): RawVodDetail {
        val root = json.parseToJsonElement(body) as? JsonObject
            ?: return RawVodDetail(null, null, null, null, null, null, null, null, null, null)
        val info = root["info"] as? JsonObject
        val movieData = root["movie_data"] as? JsonObject
        return RawVodDetail(
            plot = info?.lossyString("plot")?.trim()?.takeIf { it.isNotEmpty() }
                ?: info?.lossyString("description")?.trim()?.takeIf { it.isNotEmpty() },
            genre = info?.lossyString("genre")?.trim()?.takeIf { it.isNotEmpty() },
            releaseDate = info?.lossyString("releasedate")?.trim()?.takeIf { it.isNotEmpty() }
                ?: info?.lossyString("release_date")?.trim()?.takeIf { it.isNotEmpty() },
            duration = info?.lossyString("duration")?.trim()?.takeIf { it.isNotEmpty() },
            durationSecs = info?.lossyInt("duration_secs")?.takeIf { it > 0 },
            cast = info?.lossyString("cast")?.trim()?.takeIf { it.isNotEmpty() }
                ?: info?.lossyString("actors")?.trim()?.takeIf { it.isNotEmpty() },
            director = info?.lossyString("director")?.trim()?.takeIf { it.isNotEmpty() },
            backdropUrl = info?.firstBackdropUrl()
                ?: info?.lossyString("movie_image")?.trim()?.takeIf { it.isNotEmpty() },
            rating = info?.lossyString("rating")?.trim()?.takeIf { it.isNotEmpty() && it != "0" },
            containerExtension = movieData?.lossyString("container_extension")?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    fun parseSeriesList(body: String): List<RawSeries> {
        val array = json.parseToJsonElement(body) as? JsonArray ?: return emptyList()
        return buildList(array.size) {
            for (el in array) {
                val obj = el as? JsonObject ?: continue
                val seriesId = obj.lossyInt("series_id") ?: continue
                val name = obj.lossyString("name")?.trim().orEmpty()
                if (name.isEmpty()) continue
                val modSec = obj.lossyLong("last_modified")?.takeIf { it > 0L }
                add(
                    RawSeries(
                        seriesId = seriesId,
                        name = name,
                        categoryId = obj.lossyString("category_id")?.trim()?.takeIf { it.isNotEmpty() },
                        coverUrl = obj.lossyString("cover")?.trim()?.takeIf { it.isNotEmpty() },
                        backdropUrl = obj.firstBackdropUrl(),
                        plot = obj.lossyString("plot")?.trim()?.takeIf { it.isNotEmpty() },
                        genre = obj.lossyString("genre")?.trim()?.takeIf { it.isNotEmpty() },
                        releaseDate = obj.lossyString("releaseDate")?.trim()?.takeIf { it.isNotEmpty() }
                            ?: obj.lossyString("release_date")?.trim()?.takeIf { it.isNotEmpty() },
                        rating = obj.lossyString("rating")?.trim()?.takeIf { it.isNotEmpty() && it != "0" },
                        lastModifiedMs = modSec?.times(1000L),
                        isAdult = (obj.lossyInt("is_adult") ?: 0) == 1,
                    ),
                )
            }
        }
    }

    fun parseSeriesInfo(body: String): RawSeriesDetail {
        val root = json.parseToJsonElement(body) as? JsonObject
            ?: return RawSeriesDetail(null, null, null, null, null, null, null, emptyMap())
        val info = root["info"] as? JsonObject
        val episodesMap = linkedMapOf<Int, List<RawSeriesEpisode>>()
        val episodesNode = root["episodes"]

        fun parseEpisodeArray(seasonHint: Int, arr: JsonArray) {
            val list = buildList {
                for ((idx, el) in arr.withIndex()) {
                    val ep = el as? JsonObject ?: continue
                    val id = ep.lossyString("id")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    val seasonNum = ep.lossyInt("season") ?: seasonHint
                    val epNum = ep.lossyInt("episode_num") ?: (idx + 1)
                    val title = ep.lossyString("title")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: "Episode $epNum"
                    val ext = ep.lossyString("container_extension")?.trim()?.takeIf { it.isNotEmpty() } ?: "mp4"
                    val epInfo = ep["info"] as? JsonObject
                    add(
                        RawSeriesEpisode(
                            id = id,
                            seasonNumber = seasonNum,
                            episodeNumber = epNum,
                            title = title,
                            containerExtension = ext,
                            plot = epInfo?.lossyString("plot")?.trim()?.takeIf { it.isNotEmpty() },
                            duration = epInfo?.lossyString("duration")?.trim()?.takeIf { it.isNotEmpty() },
                            durationSecs = epInfo?.lossyInt("duration_secs")?.takeIf { it > 0 },
                            stillUrl = epInfo?.lossyString("movie_image")?.trim()?.takeIf { it.isNotEmpty() },
                        ),
                    )
                }
            }.sortedBy { it.episodeNumber }
            if (list.isNotEmpty()) {
                val key = list.first().seasonNumber
                val merged = (episodesMap[key].orEmpty() + list).distinctBy { it.id }.sortedBy { it.episodeNumber }
                episodesMap[key] = merged
            }
        }

        when (episodesNode) {
            is JsonObject -> {
                for ((seasonKey, value) in episodesNode) {
                    val arr = value as? JsonArray ?: continue
                    parseEpisodeArray(seasonKey.toIntOrNull() ?: 1, arr)
                }
            }
            is JsonArray -> {
                // Some panels return episodes as a nested array of season arrays
                episodesNode.forEachIndexed { idx, el ->
                    if (el is JsonArray) parseEpisodeArray(idx + 1, el)
                }
            }
            else -> Unit
        }

        return RawSeriesDetail(
            plot = info?.lossyString("plot")?.trim()?.takeIf { it.isNotEmpty() },
            genre = info?.lossyString("genre")?.trim()?.takeIf { it.isNotEmpty() },
            releaseDate = info?.lossyString("releaseDate")?.trim()?.takeIf { it.isNotEmpty() }
                ?: info?.lossyString("release_date")?.trim()?.takeIf { it.isNotEmpty() },
            cast = info?.lossyString("cast")?.trim()?.takeIf { it.isNotEmpty() },
            director = info?.lossyString("director")?.trim()?.takeIf { it.isNotEmpty() },
            backdropUrl = info?.firstBackdropUrl()
                ?: info?.lossyString("cover")?.trim()?.takeIf { it.isNotEmpty() },
            rating = info?.lossyString("rating")?.trim()?.takeIf { it.isNotEmpty() && it != "0" },
            episodesBySeason = episodesMap.toSortedMap(),
        )
    }

    private fun JsonObject.firstBackdropUrl(): String? {
        val el = this["backdrop_path"] ?: return null
        return when (el) {
            is JsonArray -> el.firstNotNullOfOrNull { item ->
                (item as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            }
            is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            else -> null
        }
    }

    internal fun decodeMaybeBase64(value: String): String {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            val decoded = decodeBase64Bytes(trimmed) ?: return trimmed
            val text = String(decoded, Charsets.UTF_8)
            // Guard against valid base64 coincidences on plain ASCII words containing control chars.
            if (text.any { it.code < 0x20 && it != '\n' && it != '\r' && it != '\t' }) trimmed else text
        }.getOrDefault(trimmed)
    }

    /**
     * API-24-safe RFC 4648 Base64 decoder (avoids `java.util.Base64`, which requires API 26).
     * Returns null if [input] contains non-Base64 characters or invalid length.
     */
    private fun decodeBase64Bytes(input: String): ByteArray? {
        val len = input.length
        if (len == 0 || len % 4 == 1) return null
        val out = ByteArray((len * 3) / 4 + 2)
        var outIdx = 0
        var acc = 0
        var bits = 0
        for (i in 0 until len) {
            val c = input[i]
            if (c == '=') break
            val v = when (c) {
                in 'A'..'Z' -> c.code - 'A'.code
                in 'a'..'z' -> c.code - 'a'.code + 26
                in '0'..'9' -> c.code - '0'.code + 52
                '+', '-' -> 62
                '/', '_' -> 63
                else -> return null
            }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[outIdx++] = ((acc shr bits) and 0xFF).toByte()
            }
        }
        return out.copyOf(outIdx)
    }

    private fun JsonObject.lossyString(key: String): String? {
        val el: JsonElement = this[key] ?: return null
        if (el is JsonNull) return null
        val prim = el as? JsonPrimitive ?: return null
        return prim.contentOrNull
    }

    private fun JsonObject.lossyInt(key: String): Int? =
        lossyLong(key)?.toInt()

    private fun JsonObject.lossyLong(key: String): Long? {
        val raw = lossyString(key)?.trim() ?: return null
        if (raw.isEmpty()) return null
        if (raw.equals("true", ignoreCase = true)) return 1L
        if (raw.equals("false", ignoreCase = true)) return 0L
        raw.toLongOrNull()?.let { return it }
        return raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
    }
}
