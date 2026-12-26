package org.siloserver.silo.mpv

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class SiloMpvPlayerTest {

    @Test
    fun `formatMpvHttpHeaders splits User-Agent, Referer, and custom auth headers`() {
        val (ua, ref, fields) = SiloMpvPlayer.formatMpvHttpHeaders(
            linkedMapOf(
                "User-Agent" to "Silo/1.0",
                "Referer" to "https://example.org/watch",
                "Authorization" to "Bearer secret-jwt",
                "X-Silo-Profile-Token" to "prof-123",
            ),
        )
        assertEquals("Silo/1.0", ua)
        assertEquals("https://example.org/watch", ref)
        assertEquals("Authorization: Bearer secret-jwt,X-Silo-Profile-Token: prof-123", fields)
    }

    @Test
    fun `parseMpvTrackListJson maps video, audio, and subtitle tracks into Media3 Tracks`() {
        val json = """
            [
              {"id":1,"type":"video","codec":"hevc","selected":true,"demux-w":1920,"demux-h":1080,"demux-fps":23.976},
              {"id":1,"type":"audio","codec":"eac3","lang":"eng","title":"English 5.1","selected":true,"demux-channel-count":6,"demux-samplerate":48000},
              {"id":2,"type":"audio","codec":"aac","lang":"jpn","title":"Japanese","selected":false,"demux-channel-count":2,"demux-samplerate":48000},
              {"id":1,"type":"sub","codec":"ass","lang":"eng","title":"English Signs","selected":true,"external":true}
            ]
        """.trimIndent()

        val parsed = SiloMpvPlayer.parseMpvTrackListJson(json)
        assertEquals(4, parsed.size)

        val tracks = SiloMpvPlayer.buildMedia3TracksFromMpv(parsed)
        assertEquals(4, tracks.groups.size)

        val videoGroup = tracks.groups[0]
        assertEquals(C.TRACK_TYPE_VIDEO, videoGroup.type)
        assertEquals(MimeTypes.VIDEO_H265, videoGroup.getTrackFormat(0).sampleMimeType)
        assertEquals(1920, videoGroup.getTrackFormat(0).width)
        assertTrue(videoGroup.isTrackSelected(0))

        val audio1 = tracks.groups[1]
        assertEquals(C.TRACK_TYPE_AUDIO, audio1.type)
        assertEquals("mpv:a:1", audio1.getTrackFormat(0).id)
        assertEquals("1", SiloMpvPlayer.extractMpvTrackId(audio1.getTrackFormat(0).id))
        assertEquals(6, audio1.getTrackFormat(0).channelCount)
        assertTrue(audio1.isTrackSelected(0))

        val audio2 = tracks.groups[2]
        assertEquals("2", SiloMpvPlayer.extractMpvTrackId(audio2.getTrackFormat(0).id))
        assertFalse(audio2.isTrackSelected(0))

        val sub1 = tracks.groups[3]
        assertEquals(C.TRACK_TYPE_TEXT, sub1.type)
        assertEquals(MimeTypes.TEXT_SSA, sub1.getTrackFormat(0).sampleMimeType)
        assertEquals("1", SiloMpvPlayer.extractMpvTrackId(sub1.getTrackFormat(0).id))
        assertTrue(sub1.isTrackSelected(0))
    }

    @Test
    fun `extractMpvTrackId ignores non-mpv format IDs`() {
        assertNull(SiloMpvPlayer.extractMpvTrackId(null))
        assertNull(SiloMpvPlayer.extractMpvTrackId("track-1"))
        assertEquals("42", SiloMpvPlayer.extractMpvTrackId("mpv:s:42"))
    }

    @Test
    fun `MpvSettings enums resolve defaults safely`() {
        assertEquals(MpvHwDecMode.AUTO_SAFE, MpvHwDecMode.fromName("unknown"))
        assertEquals(MpvHwDecMode.AUTO_DIRECT, MpvHwDecMode.fromName("AUTO_DIRECT"))
        assertEquals(MpvDeinterlaceMode.AUTO, MpvDeinterlaceMode.fromName(null))
        assertEquals(MpvDeinterlaceMode.ON, MpvDeinterlaceMode.fromName("on"))
    }
}
