package com.customadas.fusion

import org.junit.Assert.assertEquals
import org.junit.Test

class FcwGateTest {
    @Test
    fun singleSpike_doesNotBrake() {
        val g = FcwGate()
        assertEquals(0, g.update(2, 0, false))
        assertEquals(0, g.update(0, 100, false))     // satu frame salah → tidak ada apa-apa
    }

    @Test
    fun critical_needsPersistence_shownAsCautionMeanwhile() {
        val g = FcwGate()
        assertEquals(0, g.update(2, 0, false))
        assertEquals(0, g.update(2, 200, false))
        assertEquals(2, g.update(2, FcwGate.CRITICAL_CONFIRM_MS, false))
        assertEquals(0, g.update(0, 400, false))     // turun langsung
    }

    @Test
    fun shakyRoad_needsLongerConfirm() {
        val g = FcwGate()
        g.update(2, 0, true)
        assertEquals(1, g.update(2, 500, true))       // sudah waspada, belum "REM!"
        assertEquals(2, g.update(2, FcwGate.CRITICAL_CONFIRM_SHAKY_MS, true))
    }

    @Test
    fun caution_needsHalfSecond() {
        val g = FcwGate()
        assertEquals(0, g.update(1, 0, false))
        assertEquals(0, g.update(1, 400, false))
        assertEquals(1, g.update(1, 500, false))
    }
}
