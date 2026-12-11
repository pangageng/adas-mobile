package com.customadas.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoughRoadTest {
    @Test
    fun smoothRoad_noAlert() {
        val r = RoughRoad()
        for (t in 0L until 10_000L step 20) r.onSample(0.8f, 0.2f, t)
        assertFalse(r.shaky(10_000))
        assertFalse(r.update(40f, 10_000))
    }

    @Test
    fun oneBump_isOneShock() {
        val r = RoughRoad()
        for (t in 0L until 100L step 20) r.onSample(6f, 0f, t)   // 5 sampel di satu lubang
        assertEquals(1, r.shocksWithin(1000, 100))
        assertFalse(r.shaky(100))
    }

    @Test
    fun repeatedPotholes_announceOnceWithCooldown() {
        val r = RoughRoad()
        for (i in 0 until 5) r.onSample(5f, 0f, i * 800L)
        assertTrue(r.shaky(3200))
        assertFalse(r.update(10f, 3300))                         // terlalu pelan
        assertTrue(r.update(30f, 3300))
        for (i in 0 until 5) r.onSample(0f, 2f, 4000L + i * 800L) // gyroscope juga terhitung
        assertFalse(r.update(30f, 7300))                          // cooldown 60 s
        for (i in 0 until 5) r.onSample(5f, 0f, 70_000L + i * 800L)
        assertTrue(r.update(30f, 73_300))
    }
}
