package org.siloserver.silo.mpv

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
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
    fun `buildMedia3TracksFromMpv maps video, audio, and subtitle tracks cleanly`() {
        val parsed = listOf(
            MpvTrackInfo(id = 1, type = "video", title = null, lang = null, codec = "hevc", selected = true, external = false, width = 1920, height = 1080, fps = 23.976f),
            MpvTrackInfo(id = 1, type = "audio", title = "English 5.1", lang = "eng", codec = "eac3", selected = true, external = false, audioChannels = 6, sampleRate = 48000),
            MpvTrackInfo(id = 2, type = "audio", title = "Japanese", lang = "jpn", codec = "aac", selected = false, external = false, audioChannels = 2, sampleRate = 48000),
            MpvTrackInfo(id = 1, type = "sub", title = "English Signs", lang = "eng", codec = "ass", selected = true, external = true),
        )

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
    fun `computeSafeCacheBudgetMb clamps native memory safely by device RAM`() {
        assertEquals(32 to 24, SiloMpvPlayer.computeSafeCacheBudgetMb(requestedBackMb = 128, totalRamMb = 2048, isLowRamDevice = false, isLiveOptimized = false))
        assertEquals(32 to 20, SiloMpvPlayer.computeSafeCacheBudgetMb(requestedBackMb = 64, totalRamMb = 1536, isLowRamDevice = true, isLiveOptimized = true))
        assertEquals(96 to 48, SiloMpvPlayer.computeSafeCacheBudgetMb(requestedBackMb = 128, totalRamMb = 4096, isLowRamDevice = false, isLiveOptimized = false))
        assertEquals(256 to 96, SiloMpvPlayer.computeSafeCacheBudgetMb(requestedBackMb = 256, totalRamMb = 8192, isLowRamDevice = false, isLiveOptimized = false))
    }

    @Test
    fun `parseCustomMpvConf parses directives, strips comments, and protects Android surface keys`() {
        val raw = """
            # User overrides
            demuxer-max-bytes=180MiB # inline comment
            sub-font-size = "54"
            deband
            no-sub-ass-override
            vo=null
            wid=0
            [hdr]
            tone-mapping=bt.2446a
        """.trimIndent()
        val parsed = SiloMpvPlayer.parseCustomMpvConf(raw)
        assertEquals(
            listOf(
                "demuxer-max-bytes" to "180MiB",
                "sub-font-size" to "54",
                "deband" to "yes",
                "sub-ass-override" to "no",
            ),
            parsed,
        )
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

    @Test
    fun `buildMedia3TracksWithIdMap preserves sidecar SubtitleConfiguration IDs and maps back to MPV sid`() {
        val sidecar = MediaItem.SubtitleConfiguration.Builder(Uri.EMPTY)
            .setId("silo-sub:ext:99")
            .setLabel("English (SDH)")
            .setLanguage("en")
            .setMimeType(MimeTypes.TEXT_VTT)
            .build()
        val parsed = listOf(
            MpvTrackInfo(id = 1, type = "sub", title = "Embedded", lang = "eng", codec = "srt", selected = false, external = false),
            MpvTrackInfo(id = 2, type = "sub", title = "ext", lang = "en", codec = "webvtt", selected = true, external = true),
        )
        val (tracks, idMap) = SiloMpvPlayer.buildMedia3TracksWithIdMap(parsed, listOf(sidecar))
        assertEquals("mpv:s:1", tracks.groups[0].getTrackFormat(0).id)
        assertEquals("silo-sub:ext:99", tracks.groups[1].getTrackFormat(0).id)
        assertEquals("English (SDH)", tracks.groups[1].getTrackFormat(0).label)
        assertEquals("2", idMap["silo-sub:ext:99"])
        assertEquals("1", idMap["mpv:s:1"])
    }

    @Test
    fun `MpvCallQueue runs calls serially in FIFO order and drains bounded`() {
        val queue = MpvCallQueue("test-mpv-queue")
        val log = mutableListOf<String>()
        queue.post("first") { log.add("first") }
        queue.post("second") { log.add("second") }
        val drained = queue.runBounded(1_000L, "drain") { log.add("third") }
        assertTrue(drained)
        assertEquals(listOf("first", "second", "third"), log)

        val closeCalled = java.util.concurrent.CountDownLatch(1)
        queue.close {
            log.add("closed")
            closeCalled.countDown()
        }
        assertTrue(closeCalled.await(1, java.util.concurrent.TimeUnit.SECONDS))
        queue.post("after-close") { log.add("after-close") }
        assertEquals(listOf("first", "second", "third", "closed"), log)
    }

    @Test
    fun `buildMedia3TracksWithIdMap matches sidecars by externalFilename and preserves forced and SDH flags`() {
        val subA = MediaItem.SubtitleConfiguration.Builder(Uri.EMPTY)
            .setId("silo-sub:a")
            .setLabel("English (Forced)")
            .setLanguage("en")
            .setMimeType(MimeTypes.TEXT_SSA)
            .setSelectionFlags(C.SELECTION_FLAG_FORCED)
            .build()
        val subB = MediaItem.SubtitleConfiguration.Builder(Uri.EMPTY)
            .setId("silo-sub:b")
            .setLabel("Spanish")
            .setLanguage("es")
            .setMimeType(MimeTypes.APPLICATION_SUBRIP)
            .build()
        val pathMap = mapOf(
            "/cache/sub_a.ass" to subA,
            "/cache/sub_b.srt" to subB,
        )
        // MPV loaded subB before subA (out-of-order async completion) + an embedded SDH track
        val parsed = listOf(
            MpvTrackInfo(id = 1, type = "sub", title = "English SDH", lang = "eng", codec = "srt", selected = false, external = false, isHearingImpaired = true),
            MpvTrackInfo(id = 2, type = "sub", title = "b", lang = "es", codec = "subrip", selected = false, external = true, externalFilename = "/cache/sub_b.srt"),
            MpvTrackInfo(id = 3, type = "sub", title = "a", lang = "en", codec = "ass", selected = true, external = true, externalFilename = "/cache/sub_a.ass"),
        )
        val (tracks, idMap) = SiloMpvPlayer.buildMedia3TracksWithIdMap(parsed, listOf(subA, subB), pathMap)
        assertEquals(C.ROLE_FLAG_CAPTION, tracks.groups[0].getTrackFormat(0).roleFlags and C.ROLE_FLAG_CAPTION)
        assertEquals("silo-sub:b", tracks.groups[1].getTrackFormat(0).id)
        assertEquals("2", idMap["silo-sub:b"])
        assertEquals("silo-sub:a", tracks.groups[2].getTrackFormat(0).id)
        assertEquals(C.SELECTION_FLAG_FORCED, tracks.groups[2].getTrackFormat(0).selectionFlags and C.SELECTION_FLAG_FORCED)
        assertEquals("3", idMap["silo-sub:a"])
    }

    @Test
    fun `subtitleExtensionFor resolves extensions by mimeType and path`() {
        assertEquals("ass", SiloMpvPlayer.subtitleExtensionFor(MimeTypes.TEXT_SSA, "https://silo.local/sub/1"))
        assertEquals("vtt", SiloMpvPlayer.subtitleExtensionFor(MimeTypes.TEXT_VTT, "https://silo.local/sub/2"))
        assertEquals("srt", SiloMpvPlayer.subtitleExtensionFor(null, "https://silo.local/sub/3.srt?token=abc"))
        assertEquals("sup", SiloMpvPlayer.subtitleExtensionFor(MimeTypes.APPLICATION_PGS, "https://silo.local/sub/4"))
    }

    @Test
    fun `buildMedia3TracksWithMaps exposes container demuxId for embedded tracks and maps back to MPV sid and aid`() {
        val parsed = listOf(
            MpvTrackInfo(id = 1, type = "video", title = null, lang = null, codec = "hevc", selected = true, external = false, demuxId = 1),
            MpvTrackInfo(id = 1, type = "audio", title = "English 5.1", lang = "eng", codec = "eac3", selected = true, external = false, demuxId = 2),
            MpvTrackInfo(id = 1, type = "sub", title = "English", lang = "eng", codec = "subrip", selected = true, external = false, demuxId = 3),
            MpvTrackInfo(id = 2, type = "sub", title = "Spanish", lang = "spa", codec = "subrip", selected = false, external = false, demuxId = 4),
        )
        val mapped = SiloMpvPlayer.buildMedia3TracksWithMaps(parsed)
        assertEquals("1", mapped.tracks.groups[0].getTrackFormat(0).id)
        assertEquals("2", mapped.tracks.groups[1].getTrackFormat(0).id)
        assertEquals("3", mapped.tracks.groups[2].getTrackFormat(0).id)
        assertEquals("4", mapped.tracks.groups[3].getTrackFormat(0).id)
        assertEquals("1", mapped.audioIdMap["2"])
        assertEquals("1", mapped.textIdMap["3"])
        assertEquals("2", mapped.textIdMap["4"])
    }

    @Test
    fun `resolveVideoPipeline defaults Android TV to zero-copy mediacodec with gpu-dumb-mode`() {
        val defaults = MpvSettings()
        val tvPipe = SiloMpvPlayer.resolveVideoPipeline(defaults, isTv = true)
        assertEquals("gpu", tvPipe.vo)
        assertEquals("mediacodec", tvPipe.hwdec)
        assertTrue(tvPipe.gpuDumbMode)

        val phonePipe = SiloMpvPlayer.resolveVideoPipeline(defaults, isTv = false)
        assertEquals("gpu", phonePipe.vo)
        assertEquals("mediacodec-copy", phonePipe.hwdec)
        assertFalse(phonePipe.gpuDumbMode)

        val embedPipe = SiloMpvPlayer.resolveVideoPipeline(
            defaults.copy(videoOutput = MpvVideoOutput.MEDIACODEC_EMBED, hwdecMode = MpvHwDecMode.SOFTWARE),
            isTv = true,
        )
        assertEquals("mediacodec_embed", embedPipe.vo)
        assertEquals("mediacodec", embedPipe.hwdec)
        assertFalse(embedPipe.gpuDumbMode)
        assertEquals("all", embedPipe.hwdecCodecs)

        val customPipe = SiloMpvPlayer.resolveVideoPipeline(
            defaults,
            isTv = true,
            customVoOverride = SiloMpvPlayer.extractCustomVoOverride("vo=mediacodec_embed\n# comment\n[other]\nvo=gpu-next"),
        )
        assertEquals("mediacodec_embed", customPipe.vo)
        assertEquals("mediacodec", customPipe.hwdec)
    }
}
