package org.siloserver.silo.common.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SiloLoadControlTest {
    @Test
    fun parallelRangesLeaveRoomForThePlayerBeforeTracksAreKnown() {
        fun fits(heap: Int, lowRam: Boolean = false) =
            PlaybackBufferPolicy.forConditions(PlaybackBufferDeviceProfile(heap, lowRam)).canBufferParallelRanges()

        assertFalse(fits(512, lowRam = true))
        assertFalse(fits(128))
        assertTrue(fits(192))
        assertTrue(fits(512))
    }

    @Test
    fun dolbyVisionUsesFixedHeapReserveWhenHeapLimitIsKnown() {
        val mib = 1024 * 1024
        val cases = listOf(
            // (heapLimitMb, baseBudgetMb, expectedBudgetMb)
            Triple(96L, 48, 24),    // Small non-low-RAM heap: keeps legacy halved budget
            Triple(128L, 64, 32),   // 128 MiB phone heap: keeps legacy 32 MiB without regressing to 16 MiB
            Triple(192L, 96, 48),   // Legacy Shield 192 MiB heap: keeps 48 MiB (#563 OOM fix)
            Triple(256L, 128, 112), // 256 MiB heap: leaves 144 MiB reserve
            Triple(384L, 192, 192), // Google TV Streamer 384 MiB heap: full cap, 192 MiB reserve
            Triple(512L, 192, 192), // Shield TV largeHeap 512 MiB: full cap, 320 MiB reserve
            Triple(512L, 140, 140), // Physical-RAM-capped 1.5 GiB box: never exceeds base budget
            Triple(96L, 24, 16),    // Low-RAM 96 MiB heap: hits floor
        )
        for ((heapMb, baseMb, expectedMb) in cases) {
            assertEquals(
                "heap=${heapMb}MiB base=${baseMb}MiB",
                expectedMb * mib,
                playbackBufferBudgetBytes(
                    baseBudgetBytes = baseMb * mib,
                    hasDolbyVision = true,
                    minimumBytes = SiloLoadControl.MIN_TARGET_BUFFER_BYTES,
                    heapLimitBytes = heapMb * mib.toLong(),
                ),
            )
        }
    }

    @Test
    fun `known audio cannot hide an unknown high bitrate video track`() {
        val selected =
            resolveBufferSizingBitrate(
                listOf(
                    BufferSizingTrackBitrates(384_000, 384_000, 100_000_000L),
                    BufferSizingTrackBitrates(-1, -1, 100_000_000L),
                ),
            ).bitrateBps

        assertEquals(100_384_000L, selected)
    }

    @Test
    fun `composed sizing derives depth from the budget and sizes bytes just under the ceiling`() {
        // A 40 Mbps stream on a 48 MiB budget cannot hold the 180s the policy
        // asks for; the budget-derived depth (~8.75s, once the overhead
        // margin is accounted for) is neither the request nor the 20s floor.
        // The resulting byte target is sized from that depth and lands at or
        // just under the budget — not the (distinct) fallback — which is
        // exactly what proves the depth actually determines the bytes,
        // rather than both overshooting and clamping to the same ceiling
        // regardless of which depth was used.
        val budgetBytes = 48 * 1024 * 1024
        val fallbackBytes = 30 * 1024 * 1024 // distinct from budgetBytes: catches a maximumBytes mix-up
        val result =
            computeBufferSizing(
                selectedBitrateBps = 40_000_000L,
                desiredDepthMs = PlaybackBufferPolicy.MAX_DEPTH_MS,
                minimumDepthMs = PlaybackBufferPolicy.MIN_DEPTH_MS,
                budgetBytes = budgetBytes,
                minimumBytes = SiloLoadControl.MIN_TARGET_BUFFER_BYTES,
                unknownBitrateFallbackBytes = fallbackBytes,
            )

        assertEquals("depth should be the honest budget-derived value", 8_753, result.depth.ms)
        assertTrue(
            "byte target ${result.target.bytes} should not exceed the budget $budgetBytes",
            result.target.bytes <= budgetBytes,
        )
        assertTrue(
            "byte target ${result.target.bytes} should land just under the budget, not clamp to it",
            result.target.bytes > budgetBytes - (budgetBytes / 50),
        )
    }

    @Test
    fun `composed sizing keeps the budget authoritative when it is below the nominal byte floor`() {
        // MIN_TARGET_BUFFER_BYTES and the policy's memory floor are both
        // 16 MiB today, so nothing on shipping hardware reaches this case.
        // A future change to either constant could separate them, and the
        // relation must then be restored by lowering the floor, not raising
        // the ceiling: a device allowed 8 MiB must get 8 MiB, not the 16 MiB
        // floor its heap cannot hold. Both a known and an unknown bitrate are
        // exercised, since the unknown path routes a caller-supplied fallback
        // that is itself larger than the budget here.
        val budgetBytes = 8 * 1024 * 1024

        for (bitrate in listOf(6_000_000L, null)) {
            val result =
                computeBufferSizing(
                    selectedBitrateBps = bitrate,
                    desiredDepthMs = PlaybackBufferPolicy.MAX_DEPTH_MS,
                    minimumDepthMs = PlaybackBufferPolicy.MIN_DEPTH_MS,
                    budgetBytes = budgetBytes,
                    minimumBytes = SiloLoadControl.MIN_TARGET_BUFFER_BYTES,
                    unknownBitrateFallbackBytes = 40 * 1024 * 1024,
                )

            assertTrue(
                "byte target ${result.target.bytes} exceeded the budget $budgetBytes at bitrate $bitrate",
                result.target.bytes <= budgetBytes,
            )
        }
    }

    // A 91 Mbps Dolby Vision remux with DTS-HD passthrough on a Shield: the
    // halved byte target stopped loading before the 2.25 MB AudioTrack was
    // full, so audio never started and the position never moved.
    @Test
    fun `a playing player whose position does not move is stalled after the grace period`() {
        val guard = StalledStartLoadGuard(stallMs = 1_000L)

        assertFalse(guard.isStalled(nowMs = 0L, isPlaying = true, playbackPositionUs = 0L))
        assertFalse(guard.isStalled(nowMs = 999L, isPlaying = true, playbackPositionUs = 0L))
        assertTrue(guard.isStalled(nowMs = 1_000L, isPlaying = true, playbackPositionUs = 0L))
    }

    @Test
    fun `back buffer scales safely with affordable depth for seamless rewind`() {
        // Ultra-high-bitrate remux on constrained box (< 20s depth): keep 100% for forward buffer.
        assertEquals(0, computeBackBufferDurationMs(8_753))
        assertEquals(0, computeBackBufferDurationMs(19_999))
        // Mid-depth stream (20..29s): quarter of depth for instant short rewinds.
        assertEquals(5_000, computeBackBufferDurationMs(20_000))
        // Standard movie/TV stream: third of depth capped at 60s (leaving >= 120s forward).
        assertEquals(10_000, computeBackBufferDurationMs(30_000))
        assertEquals(30_000, computeBackBufferDurationMs(90_000))
        assertEquals(60_000, computeBackBufferDurationMs(180_000))
    }

    @Test
    fun `manual ExoPlayer back-buffer allows up to 512 MiB on large-heap devices and clamps safely on small TV boxes`() {
        val mib = 1024 * 1024
        // Auto (0 MB) delegates to adaptive duration
        assertEquals(
            0,
            computeSafeManualBackBufferBytes(
                requestedMb = 0,
                heapLimitBytes = 1024L * mib,
                totalRamBytes = 8192L * mib,
                forwardTargetBytes = 96 * mib,
            ),
        )
        // High-RAM phone with 1 GiB largeHeap requesting 512 MiB -> gets full 512 MiB
        assertEquals(
            512 * mib,
            computeSafeManualBackBufferBytes(
                requestedMb = 512,
                heapLimitBytes = 1024L * mib,
                totalRamBytes = 8192L * mib,
                forwardTargetBytes = 128 * mib,
            ),
        )
        // 2 GiB Android TV box with 256 MiB heap requesting 512 MiB -> clamped safely below OOM
        val tvBoxBytes = computeSafeManualBackBufferBytes(
            requestedMb = 512,
            heapLimitBytes = 256L * mib,
            totalRamBytes = 2048L * mib,
            forwardTargetBytes = 64 * mib,
        )
        assertTrue("TV box back-buffer should clamp safely below heap headroom", tvBoxBytes in (64 * mib)..(130 * mib))

        // Duration conversion: 256 MiB at 10 Mbps (~11 Mbps w/ overhead) -> ~190s
        val durationMs = computeManualBackBufferDurationMs(256 * mib, 10_000_000L)
        assertTrue("256 MiB at 10 Mbps should yield > 180s instant rewind, was $durationMs", durationMs in 180_000..210_000)
    }
}
