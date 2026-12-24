package com.customadas.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkViewTest {
    private val w = 1280
    private val h = 720
    private fun frame(base: Int, beam: Int = base, beamRows: Int = 0): ByteArray {
        val f = ByteArray(w * h * 3 / 2) { 128.toByte() }
        for (y in 0 until h) for (x in 0 until w) f[y * w + x] = (if (y >= h - beamRows) beam else base).toByte()
        return f
    }

    @Test fun percentileReadsUnsignedLuma() {
        val d = DarkView()
        assertEquals(0, d.p90(frame(0), w, h))
        assertEquals(230, d.p90(frame(230), w, h))
        assertEquals(120, d.p90(frame(8, beam = 120, beamRows = h / 4), w, h))
    }

    @Test fun blackFrameWarnsAfterHold() {
        val d = DarkView(); val f = frame(6)
        assertFalse(d.update(f, w, h, 0))
        assertFalse(d.update(f, w, h, 2_000))
        assertTrue(d.update(f, w, h, 3_000))
    }

    @Test fun nightRoadLitByHeadlightsIsNotTooDark() {
        val d = DarkView(); val f = frame(10, beam = 90, beamRows = h / 4)   // rata-rata 30, sorot lampu terbaca
        for (t in 0..20) assertFalse(d.update(f, w, h, t * 1000L))
    }

    @Test fun hysteresisAndRecovery() {
        val d = DarkView()
        d.update(20, 0); assertTrue(d.update(20, 3_000))
        for (t in 4..20) assertTrue(d.update(40, t * 1000L))
        assertTrue(d.update(80, 21_000))
        assertFalse(d.update(80, 24_000))
        d.update(20, 25_000); d.update(20, 28_000); d.reset()
        assertFalse(d.dark)
    }

    @Test fun announcesOncePerEpisodeOnlyWhileDriving() {
        val a = DarkViewAlerter()
        assertFalse(a.update(true, 0f, 0))
        assertTrue(a.update(true, 30f, 1_000))
        assertFalse(a.update(true, 30f, 200_000))
        a.update(false, 30f, 201_000)
        assertTrue(a.update(true, 30f, 202_000))
        a.update(false, 30f, 203_000)
        assertFalse(a.update(true, 30f, 204_000))                 // jeda 2 menit
        assertTrue(a.update(true, 30f, 202_000 + DarkViewAlerter.COOLDOWN_MS))
    }
}
