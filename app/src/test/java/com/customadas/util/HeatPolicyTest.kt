package com.customadas.util

import com.customadas.util.ThermalMonitor.Level
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeatPolicyTest {
    private val nan = Float.NaN

    @Test fun classify_takesWorstSignal() {
        assertEquals(Level.NORMAL, HeatPolicy.classify(nan, 0, nan))
        assertEquals(Level.NORMAL, HeatPolicy.classify(0.7f, 0, 36f))
        assertEquals(Level.WARM, HeatPolicy.classify(0.86f, 0, 36f))
        assertEquals(Level.HOT, HeatPolicy.classify(0.5f, 0, 43f))
        assertEquals(Level.HOT, HeatPolicy.classify(nan, 2, 36f))
        assertEquals(Level.CRITICAL, HeatPolicy.classify(1.02f, 0, 30f))
        assertEquals(Level.CRITICAL, HeatPolicy.classify(nan, 3, nan))
    }

    @Test fun phone_neverTurnsDetectionOff_headUnitUnchanged() {
        for (l in Level.values()) for (s in listOf(true, false)) {
            assertTrue(HeatPolicy.yoloEvery(l, true, s) in 1..5)
            assertEquals(l.yoloEvery, HeatPolicy.yoloEvery(l, false, s))
            assertEquals(l.renderFps, HeatPolicy.renderFps(l, false, s))
        }
        assertEquals(2, HeatPolicy.yoloEvery(Level.NORMAL, true, true))
        assertEquals(1, HeatPolicy.yoloEvery(Level.NORMAL, true, false))
        // ada bahaya di depan → deteksi lebih sering, sepanas apa pun
        for (l in Level.values()) assertTrue(HeatPolicy.yoloEvery(l, true, true, hazard = true) < HeatPolicy.yoloEvery(l, true, true))
        assertEquals(15, HeatPolicy.renderFps(Level.NORMAL, true, true))
        assertEquals(10, HeatPolicy.renderFps(Level.CRITICAL, true, true))
    }

    @Test fun darkScreen_onlyWithCarAndIdle() {
        assertTrue(HeatPolicy.darkScreen(true, true, true, false, 20_000))
        assertFalse(HeatPolicy.darkScreen(true, true, true, false, 19_000))
        assertFalse(HeatPolicy.darkScreen(true, true, false, false, 60_000))
        assertFalse(HeatPolicy.darkScreen(true, true, true, true, 60_000))
        assertFalse(HeatPolicy.darkScreen(true, false, true, false, 60_000))
        assertFalse(HeatPolicy.darkScreen(false, true, true, false, 60_000))
    }

    @Test fun fpsRange_picksLowestUpperThatFits() {
        // [15,15] [7,30] [30,30] [15,30] [7,15]
        assertEquals(0, HeatPolicy.pickFpsRange(intArrayOf(15, 7, 30, 15, 7), intArrayOf(15, 30, 30, 30, 15), 15))
        assertEquals(1, HeatPolicy.pickFpsRange(intArrayOf(10, 24, 30), intArrayOf(10, 24, 30), 15))
        assertEquals(-1, HeatPolicy.pickFpsRange(intArrayOf(5), intArrayOf(10), 15))
    }
}
