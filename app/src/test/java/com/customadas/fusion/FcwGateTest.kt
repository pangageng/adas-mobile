package com.customadas.fusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FcwGateTest {
    @Test
    fun singleSpike_doesNotBrake() {
        val g = FcwGate()
        assertEquals(0, g.update(2, 0, false))
        assertEquals(0, g.update(0, 100, false))     // satu frame salah → tidak ada apa-apa
    }

    @Test
    fun critical_needsPersistence_andSurvivesOneMissedFrame() {
        val g = FcwGate()
        assertEquals(0, g.update(2, 0, false))
        assertEquals(0, g.update(2, FcwGate.CRITICAL_CONFIRM_MS - 50, false))
        assertEquals(2, g.update(2, FcwGate.CRITICAL_CONFIRM_MS, false))
        assertEquals(0, g.update(0, FcwGate.CRITICAL_CONFIRM_MS + 1000, false))
    }

    @Test
    fun shortDip_doesNotRestartConfirmation() {
        val g = FcwGate()
        g.update(2, 0, false)
        g.update(0, 100, false)                      // satu deteksi terlewat
        g.update(2, 170, false)
        assertEquals(2, g.update(2, FcwGate.CRITICAL_CONFIRM_MS + 50, false))
    }

    @Test
    fun shakyRoad_needsLongerConfirm() {
        val g = FcwGate()
        g.update(2, 0, true)
        assertTrue(g.update(2, FcwGate.CRITICAL_CONFIRM_SHAKY_MS - 50, true) < 2)
        assertEquals(2, g.update(2, FcwGate.CRITICAL_CONFIRM_SHAKY_MS, true))
    }

    @Test
    fun caution_needsPersistence() {
        val g = FcwGate()
        assertEquals(0, g.update(1, 0, false))
        assertEquals(0, g.update(1, 200, false))
        assertEquals(1, g.update(1, 300, false))
    }
}
