package com.customadas.assist

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** Koordinat uji: HP landscape, sumbu X perangkat ke atas (gravitasi), Z = arah maju/mundur mobil. */
class CrashTriggerTest {
    private val c = CrashTrigger()
    private var t = 0L

    private fun feed(ms: Int, x: (Float) -> Float = { 0f }, z: (Float) -> Float = { 0f }) {
        for (i in 0 until ms / 20) { val s = i * 0.02f; c.onSample(9.81f + x(s), 0f, z(s), t); t += 20 }
    }

    @Test fun rearEndWhileStoppedFiresOnce() {
        feed(5000)
        assertFalse(c.consume())
        feed(120, z = { 25f * sin(PI * it / 0.12).toFloat() })   // ±1,9 m/s
        feed(1000)
        assertTrue(c.consume())
        assertFalse(c.consume())
    }

    @Test fun fullBrakingDoesNotFire() {
        feed(5000)
        feed(3000, z = { -9f })
        feed(1000)
        assertFalse(c.consume())
    }

    @Test fun potholeAndVibrationDoNotFire() {
        feed(5000)
        feed(100, x = { 30f }, z = { 6f })                        // lubang: tegak
        feed(1000)
        feed(3000, z = { 18f * sin(2 * PI * 12 * it).toFloat() }) // dudukan bergetar mendatar 12 Hz
        assertFalse(c.consume())
    }

    @Test fun needsSettledGravityAndRestartsAfterGap() {
        feed(500)
        feed(120, z = { 40f })
        assertFalse(c.consume())
        feed(5000)
        t += 2000
        feed(120, z = { 40f })
        assertFalse(c.consume())
    }

    @Test fun cooldownThenFiresAgain() {
        feed(5000); feed(120, z = { 25f }); feed(500)
        assertTrue(c.consume())
        feed(120, z = { 25f }); feed(500)
        assertFalse(c.consume())
        feed(10_000); feed(120, z = { 25f }); feed(100)
        assertTrue(c.consume())
    }
}
