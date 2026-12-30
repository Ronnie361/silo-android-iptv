package org.siloserver.silo.iptv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class XtreamEndpointTest {
    @Test
    fun credentialsNormalizeOriginAndRejectInvalidInputs() {
        val creds = XtreamCredentials.parse("  line.provider.tv:8080/ignored?x=1  ", "alice", "s3cr3t+pw")
        assertNotNull(creds)
        assertEquals("http://line.provider.tv:8080", creds.serverOrigin)
        assertEquals("alice", creds.username)
        assertEquals("s3cr3t+pw", creds.password)

        assertNull(XtreamCredentials.parse("", "alice", "pass"))
        assertNull(XtreamCredentials.parse("ftp://bad.host", "alice", "pass"))
        assertNull(XtreamCredentials.parse("https://good.host", "", "pass"))
        assertNull(XtreamCredentials.parse("https://good.host", "alice", ""))
    }

    @Test
    fun liveEndpointsNeverHitVodAndOptInVodEndpointsBuildCleanUrls() {
        val creds = XtreamCredentials.parse("https://provider.example:8443", "user", "pass+1")!!
        val liveEndpoints: List<XtreamEndpoint> = listOf(
            XtreamEndpoint.AccountInfo,
            XtreamEndpoint.LiveCategories,
            XtreamEndpoint.LiveStreams(null),
            XtreamEndpoint.LiveStreams("42"),
            XtreamEndpoint.ShortEpg(101, 5),
            XtreamEndpoint.SimpleDataTable(101),
            XtreamEndpoint.Xmltv,
            XtreamEndpoint.LiveStream(101, IptvStreamFormat.MPEG_TS),
            XtreamEndpoint.LiveStream(101, IptvStreamFormat.HLS),
            XtreamEndpoint.Timeshift(101, 1_700_000_000_000L, 60, "UTC", IptvStreamFormat.MPEG_TS),
        )

        val vodFragments = listOf("get_vod", "get_series", "/movie/", "/series/")
        for (ep in liveEndpoints) {
            assertFalse(ep.isVodOrSeries)
            val url = ep.buildUrl(creds)
            for (frag in vodFragments) {
                assertFalse(url.contains(frag, ignoreCase = true), "Unexpected VOD fragment '$frag' in live URL $url")
            }
            if (!ep.isStream) {
                assertTrue(url.contains("pass%2B1"), "Expected encoded + in query URL: $url")
            }
            assertFalse(ep.logName.contains("user"))
            assertFalse(ep.logName.contains("pass"))
        }

        val vodEndpoints: List<XtreamEndpoint> = listOf(
            XtreamEndpoint.VodCategories,
            XtreamEndpoint.VodStreams(null),
            XtreamEndpoint.VodInfo(501),
            XtreamEndpoint.SeriesCategories,
            XtreamEndpoint.SeriesList("12"),
            XtreamEndpoint.SeriesInfo(77),
            XtreamEndpoint.VodStream(501, "mkv"),
            XtreamEndpoint.SeriesEpisodeStream("9001", "mp4"),
        )
        for (ep in vodEndpoints) {
            assertTrue(ep.isVodOrSeries)
            val url = ep.buildUrl(creds)
            assertFalse(ep.logName.contains("user"))
            assertFalse(ep.logName.contains("pass"))
            if (!ep.isStream) {
                assertTrue(url.contains("pass%2B1"))
            }
        }
        assertEquals(
            "https://provider.example:8443/movie/user/pass%2B1/501.mkv",
            XtreamEndpoint.VodStream(501, ".MKV").buildUrl(creds),
        )
        assertEquals(
            "https://provider.example:8443/series/user/pass%2B1/9001.mp4",
            XtreamEndpoint.SeriesEpisodeStream("9001", "mp4").buildUrl(creds),
        )
    }

    @Test
    fun timeshiftUrlUsesServerTimezone() {
        val creds = XtreamCredentials.parse("http://tv.local:8080", "u", "p")!!
        // 2026-12-26T07:00:00Z = 1798268400000L
        val utcMs = IptvGuideTimeline.parseXmltvTimestamp("20261226070000 +0000")!!
        val url = XtreamEndpoint.Timeshift(
            streamId = 101,
            startUtcMs = utcMs,
            durationMinutes = 90,
            serverTimeZoneId = "UTC",
            format = IptvStreamFormat.MPEG_TS,
        ).buildUrl(creds)

        assertEquals("http://tv.local:8080/timeshift/u/p/90/2026-12-26:07-00/101.ts", url)
    }
}
