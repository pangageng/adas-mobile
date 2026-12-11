package com.customadas.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneMountTest {

    @Test
    fun uprightLandscapeIsLevel() {
        assertEquals(0f, PhoneMount.pitchFromGravity(9.81f, 0f, 0f), 1e-4f)
    }

    @Test
    fun tiltedDownTenDegrees() {
        val t = Math.toRadians(10.0)
        val p = PhoneMount.pitchFromGravity((9.81 * Math.cos(t)).toFloat(), 0f, (9.81 * Math.sin(t)).toFloat())
        assertEquals(t.toFloat(), p, 1e-3f)
    }

    @Test
    fun portraitOrShakingIsRejected() {
        assertTrue(PhoneMount.pitchFromGravity(0f, 9.81f, 0f).isNaN())
        assertTrue(PhoneMount.pitchFromGravity(14f, 0f, 0f).isNaN())
    }

    @Test
    fun horizonRoundTripsWithCalibrationPitch() {
        val base = Calibration(hfovDeg = 70f)
        val pitch = Math.toRadians(6.0).toFloat()
        val hy = PhoneMount.horizonY(pitch, base)
        assertTrue(hy < 0.5f)   // menunduk → horizon di atas tengah
        assertEquals(pitch, base.copy(horizonY = hy).pitchRad, 1e-3f)
    }

    @Test
    fun hfovFromTypicalPhoneLens() {
        // sensor 6,4 mm, lensa 4,7 mm → ±68°
        assertEquals(68.5f, PhoneMount.hfovDeg(6.4f, 4.7f), 1f)
        assertTrue(PhoneMount.hfovDeg(0f, 4f).isNaN())
    }
}
