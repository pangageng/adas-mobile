package com.customadas.camera

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NightShutterTest {
    private val long = 66_000_000L
    private val short = 33_000_000L
    private fun NightShutter.go(t: Long, exp: Long = long, kmh: Float = 50f, on: Boolean = true, hot: Boolean = false, dark: Boolean = false) =
        update(on, exp, kmh, hot, dark, t)

    private fun activated() = NightShutter().apply { go(0); assertTrue(go(2_000)) }

    @Test fun onlyWhenMovingWithLongExposure() {
        val n = NightShutter()
        for (t in 0L..20_000L step 1000) {
            assertFalse(n.go(t, kmh = 5f)); assertFalse(n.go(t, exp = 8_000_000L)); assertFalse(n.go(t, exp = 0L))
        }
        assertFalse(n.go(21_000)); assertTrue(n.go(23_000))
    }

    @Test fun staysOnAtNightExposureAndTurnsOffWhenStoppedOrBright() {
        val n = activated()
        for (t in 3_000L..60_000L step 1000) assertTrue(n.go(t, exp = short))
        assertTrue(n.go(61_000, exp = short, kmh = 0f)); assertFalse(n.go(71_000, exp = short, kmh = 0f))
        val m = activated()
        assertTrue(m.go(3_000, exp = 5_000_000L)); assertFalse(m.go(13_000, exp = 5_000_000L))
    }

    @Test fun hotOrDisabledTurnsOffAtOnce() {
        assertFalse(activated().go(3_000, hot = true))
        assertFalse(activated().go(3_000, on = false))
    }

    @Test fun tooDarkFallsBackWithoutFlapping() {
        val n = activated()
        assertFalse(n.go(3_000, exp = short, dark = true))
        for (t in 4_000L..62_000L step 1000) assertFalse(n.go(t))
        n.go(63_000); assertTrue(n.go(65_000))
    }
}
