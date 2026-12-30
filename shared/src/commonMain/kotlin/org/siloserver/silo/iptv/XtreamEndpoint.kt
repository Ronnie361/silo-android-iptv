package org.siloserver.silo.iptv

import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Validated Xtream Codes server & login. Passwords are stored separately in
 * encrypted preferences and only combined in memory when building requests.
 */
@ConsistentCopyVisibility
data class XtreamCredentials private constructor(
    /** Normalized `scheme://host[:port]` with no trailing slash, path, query, or fragment. */
    val serverOrigin: String,
    val username: String,
    val password: String,
) {
    companion object {
        fun parse(server: String, username: String, password: String): XtreamCredentials? {
            val trimmed = server.trim()
            val u = username.trim()
            val p = password
            if (trimmed.isEmpty() || u.isEmpty() || p.isEmpty()) return null
            val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
            val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
            val portPart = if (uri.port in 1..65535) ":${uri.port}" else ""
            return XtreamCredentials(
                serverOrigin = "$scheme://$host$portPart",
                username = u,
                password = p,
            )
        }
    }
}

/**
 * Closed set of every request Silo IPTV may send to an Xtream Codes provider.
 *
 * - Live TV & Catch-up endpoints are always available.
 * - VOD (Movies) & Series endpoints are strictly opt-in and only invoked when
 *   the user explicitly enables "Show IPTV Movies & Series" in Live TV Settings.
 */
sealed class XtreamEndpoint {
    /** `player_api.php` without action: returns `user_info` and `server_info`. */
    data object AccountInfo : XtreamEndpoint()

    /** `player_api.php?...&action=get_live_categories` */
    data object LiveCategories : XtreamEndpoint()

    /** `player_api.php?...&action=get_live_streams[&category_id=...]` */
    data class LiveStreams(val categoryId: String? = null) : XtreamEndpoint()

    /** Per-channel short EPG fallback when XMLTV listings are missing. */
    data class ShortEpg(val streamId: Int, val limit: Int? = null) : XtreamEndpoint()

    /** Per-channel listings including catch-up archive entries. */
    data class SimpleDataTable(val streamId: Int) : XtreamEndpoint()

    /** Full XMLTV guide (`xmltv.php`). */
    data object Xmltv : XtreamEndpoint()

    /** Live channel stream URL (`/live/{user}/{pass}/{streamId}.{ts|m3u8}`). */
    data class LiveStream(
        val streamId: Int,
        val format: IptvStreamFormat = IptvStreamFormat.MPEG_TS,
    ) : XtreamEndpoint()

    /** Catch-up / timeshift recording (`/timeshift/{user}/{pass}/{dur}/{YYYY-MM-DD:HH-MM}/{streamId}.{ext}`). */
    data class Timeshift(
        val streamId: Int,
        val startUtcMs: Long,
        val durationMinutes: Int,
        val serverTimeZoneId: String? = null,
        val format: IptvStreamFormat = IptvStreamFormat.MPEG_TS,
    ) : XtreamEndpoint()

    // --- Opt-in IPTV VOD & Series endpoints ---

    /** `player_api.php?...&action=get_vod_categories` */
    data object VodCategories : XtreamEndpoint()

    /** `player_api.php?...&action=get_vod_streams[&category_id=...]` */
    data class VodStreams(val categoryId: String? = null) : XtreamEndpoint()

    /** `player_api.php?...&action=get_vod_info&vod_id=...` */
    data class VodInfo(val vodId: Int) : XtreamEndpoint()

    /** `player_api.php?...&action=get_series_categories` */
    data object SeriesCategories : XtreamEndpoint()

    /** `player_api.php?...&action=get_series[&category_id=...]` */
    data class SeriesList(val categoryId: String? = null) : XtreamEndpoint()

    /** `player_api.php?...&action=get_series_info&series_id=...` */
    data class SeriesInfo(val seriesId: Int) : XtreamEndpoint()

    /** VOD movie playback URL (`/movie/{user}/{pass}/{streamId}.{ext}`). */
    data class VodStream(
        val streamId: Int,
        val containerExtension: String = "mp4",
    ) : XtreamEndpoint()

    /** Series episode playback URL (`/series/{user}/{pass}/{episodeId}.{ext}`). */
    data class SeriesEpisodeStream(
        val episodeId: String,
        val containerExtension: String = "mp4",
    ) : XtreamEndpoint()

    /** Safe endpoint label for logs and the 24h request counter (never contains credentials). */
    val logName: String
        get() = when (this) {
            AccountInfo -> "player_api"
            LiveCategories -> "get_live_categories"
            is LiveStreams -> if (categoryId == null) "get_live_streams" else "get_live_streams(category)"
            is ShortEpg -> "get_short_epg"
            is SimpleDataTable -> "get_simple_data_table"
            Xmltv -> "xmltv.php"
            is LiveStream -> "live.${format.extension}"
            is Timeshift -> "timeshift.${format.extension}"
            VodCategories -> "get_vod_categories"
            is VodStreams -> if (categoryId == null) "get_vod_streams" else "get_vod_streams(category)"
            is VodInfo -> "get_vod_info"
            SeriesCategories -> "get_series_categories"
            is SeriesList -> if (categoryId == null) "get_series" else "get_series(category)"
            is SeriesInfo -> "get_series_info"
            is VodStream -> "movie.${sanitizeExt(containerExtension)}"
            is SeriesEpisodeStream -> "series.${sanitizeExt(containerExtension)}"
        }

    val isStream: Boolean
        get() = this is LiveStream || this is Timeshift || this is VodStream || this is SeriesEpisodeStream

    val isVodOrSeries: Boolean
        get() = this is VodCategories ||
            this is VodStreams ||
            this is VodInfo ||
            this is SeriesCategories ||
            this is SeriesList ||
            this is SeriesInfo ||
            this is VodStream ||
            this is SeriesEpisodeStream

    fun buildUrl(credentials: XtreamCredentials): String {
        val base = credentials.serverOrigin
        val qUser = encodeQuery(credentials.username)
        val qPass = encodeQuery(credentials.password)
        val pUser = encodePathSegment(credentials.username)
        val pPass = encodePathSegment(credentials.password)

        return when (this) {
            AccountInfo -> "$base/player_api.php?username=$qUser&password=$qPass"
            LiveCategories -> "$base/player_api.php?username=$qUser&password=$qPass&action=get_live_categories"
            is LiveStreams -> buildString {
                append("$base/player_api.php?username=$qUser&password=$qPass&action=get_live_streams")
                if (!categoryId.isNullOrBlank()) {
                    append("&category_id=").append(encodeQuery(categoryId))
                }
            }
            is ShortEpg -> buildString {
                append("$base/player_api.php?username=$qUser&password=$qPass&action=get_short_epg&stream_id=$streamId")
                if (limit != null && limit > 0) {
                    append("&limit=$limit")
                }
            }
            is SimpleDataTable ->
                "$base/player_api.php?username=$qUser&password=$qPass&action=get_simple_data_table&stream_id=$streamId"
            Xmltv -> "$base/xmltv.php?username=$qUser&password=$qPass"
            is LiveStream -> "$base/live/$pUser/$pPass/$streamId.${format.extension}"
            is Timeshift -> {
                val dur = durationMinutes.coerceAtLeast(1)
                val stamp = formatTimeshiftStamp(startUtcMs, serverTimeZoneId)
                "$base/timeshift/$pUser/$pPass/$dur/$stamp/$streamId.${format.extension}"
            }
            VodCategories -> "$base/player_api.php?username=$qUser&password=$qPass&action=get_vod_categories"
            is VodStreams -> buildString {
                append("$base/player_api.php?username=$qUser&password=$qPass&action=get_vod_streams")
                if (!categoryId.isNullOrBlank()) {
                    append("&category_id=").append(encodeQuery(categoryId))
                }
            }
            is VodInfo ->
                "$base/player_api.php?username=$qUser&password=$qPass&action=get_vod_info&vod_id=$vodId"
            SeriesCategories -> "$base/player_api.php?username=$qUser&password=$qPass&action=get_series_categories"
            is SeriesList -> buildString {
                append("$base/player_api.php?username=$qUser&password=$qPass&action=get_series")
                if (!categoryId.isNullOrBlank()) {
                    append("&category_id=").append(encodeQuery(categoryId))
                }
            }
            is SeriesInfo ->
                "$base/player_api.php?username=$qUser&password=$qPass&action=get_series_info&series_id=$seriesId"
            is VodStream ->
                "$base/movie/$pUser/$pPass/$streamId.${sanitizeExt(containerExtension)}"
            is SeriesEpisodeStream ->
                "$base/series/$pUser/$pPass/${encodePathSegment(episodeId.trim())}.${sanitizeExt(containerExtension)}"
        }
    }

    companion object {
        val allowedActions: Set<String> = setOf(
            "get_live_categories",
            "get_live_streams",
            "get_short_epg",
            "get_simple_data_table",
            "get_vod_categories",
            "get_vod_streams",
            "get_vod_info",
            "get_series_categories",
            "get_series",
            "get_series_info",
        )

        private fun sanitizeExt(raw: String?): String {
            val clean = raw?.trim()?.trimStart('.')?.lowercase().orEmpty()
            return if (clean.matches(Regex("[a-z0-9]{2,6}"))) clean else "mp4"
        }

        fun formatTimeshiftStamp(startUtcMs: Long, serverTimeZoneId: String?): String {
            val tz = serverTimeZoneId
                ?.takeIf { it.isNotBlank() }
                ?.let { TimeZone.getTimeZone(it) }
                ?: TimeZone.getTimeZone("UTC")
            val fmt = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply {
                timeZone = tz
            }
            return fmt.format(Date(startUtcMs))
        }

        private fun encodeQuery(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        private fun encodePathSegment(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}
