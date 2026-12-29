package com.customadas.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class LaneSmootherTest {
    private val ys = FloatArray(13) { 2f + it * 2.5f }
    private fun line(x: Float, slope: Float = 0f, yMax: Float = 25f) =
        FloatArray(16) { if (it % 2 == 0) x + slope * (4f + (it / 2) * (yMax - 4f) / 7f) else 4f + (it / 2) * (yMax - 4f) / 7f }
    private val none = FloatArray(0)
    private val dt = 0.05f

    @Test fun noisyDetections_doNotShakeTheLine() {
        val s = LaneSmoother(ys); val r = Random(1)
        repeat(40) { s.update(line(-1.75f), line(1.75f), dt) }
        var last = s.left.x[8]; var maxStep = 0f
        repeat(400) {
            // garis bergetar ±0,1 m dan jangkauan deteksi maju-mundur
            s.update(line(-1.75f + 0.1f * r.nextGaussian().toFloat(), 0.01f, 15f + 15f * r.nextFloat()), line(1.75f), dt)
            maxStep = maxOf(maxStep, abs(s.left.x[8] - last)); last = s.left.x[8]
        }
        assertTrue("langkah terbesar $maxStep m", maxStep < 0.09f)
    }

    @Test fun beyondDetectedRange_lineContinuesStraight() {
        val s = LaneSmoother(ys)
        s.update(line(-1.75f, 0.05f, 12f), none, dt)
        for (i in ys.indices) assertEquals(-1.75f + 0.05f * ys[i], s.left.x[i], 1e-3f)
    }

    @Test fun shortGap_keepsLine_longGapFadesOut() {
        val s = LaneSmoother(ys)
        repeat(40) { s.update(line(-1.75f), none, dt) }
        repeat(8) { s.update(none, none, dt) }                 // 0,4 s hilang
        assertTrue(s.left.alpha > 0.9f)
        repeat(40) { s.update(none, none, dt) }
        assertEquals(0f, s.left.alpha, 0f)
        assertEquals(0f, s.right.alpha, 0f)
    }

    @Test fun laneChange_fadesInsteadOfSliding_singleOutlierIgnored() {
        val s = LaneSmoother(ys)
        repeat(40) { s.update(line(-0.6f), none, dt) }
        s.update(line(-3.4f), none, dt)
        assertEquals(-0.6f, s.left.x[2], 0.02f)
        assertTrue(s.left.alpha > 0.9f)
        repeat(60) {
            s.update(line(-3.4f), none, dt)
            assertTrue(abs(s.left.x[2] + 0.6f) < 0.05f || abs(s.left.x[2] + 3.4f) < 0.05f)   // tidak pernah di antaranya
        }
        assertEquals(-3.4f, s.left.x[2], 0.02f)
        assertTrue(s.left.alpha > 0.9f)
    }
}
