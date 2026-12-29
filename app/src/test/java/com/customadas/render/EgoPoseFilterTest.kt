package com.customadas.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class EgoPoseFilterTest {
    private val dt = 0.05f

    /** Jalankan mobil dengan GPS 1 Hz (derau [noiseM], fix berumur ≥ 0,4 s); [yaw](t) derajat/s. */
    private fun drive(f: EgoPoseFilter, v: Float, sec: Int, noiseM: Double, gyro: Boolean, yaw: (Float) -> Float,
                      check: (t: Float, e: Double, n: Double, h: Float) -> Unit) {
        val r = Random(5)
        var e = 0.0; var n = 0.0; var h = 0f
        var fe = 0.0; var fn = 0.0; var fh = 0f; var fixT = 0f; var id = 1L
        val hist = ArrayList<DoubleArray>()
        for (i in 0 until (sec / dt).toInt()) {
            val t = i * dt
            hist.add(doubleArrayOf(e, n, h.toDouble()))
            if (i % 20 == 8 || i == 0) {
                val p = hist[maxOf(0, i - 8)]
                fe = p[0] + noiseM * r.nextGaussian(); fn = p[1] + noiseM * r.nextGaussian(); fh = p[2].toFloat(); fixT = t - 0.4f; id++
            }
            f.update(fe, fn, fh, v, id, t - fixT, if (gyro) yaw(t) else Float.NaN, dt)
            check(t, e, n, h)
            h += yaw(t) * dt
            e += sin(Math.toRadians(h.toDouble())) * v * dt; n += cos(Math.toRadians(h.toDouble())) * v * dt
        }
    }

    @Test fun straightRoad_noisyGps_movesSmoothly() {
        val f = EgoPoseFilter(); var pe = 0.0; var pn = 0.0; var maxSide = 0.0; var back = 0
        drive(f, 14f, 60, 3.0, true, { 0f }) { t, _, _, _ ->
            if (t > 5f) { maxSide = maxOf(maxSide, abs(f.e - pe)); if (f.n < pn) back++ }
            pe = f.e; pn = f.n
        }
        assertTrue("geser samping terbesar per frame $maxSide m", maxSide < 0.4)
        assertEquals("mundur", 0, back)
    }

    @Test fun turnWithGyro_followsHeadingClosely() {
        val f = EgoPoseFilter(); var maxH = 0f; var maxP = 0.0
        drive(f, 8f, 30, 0.0, true, { t -> if (t in 10f..13f) 30f else 0f }) { t, e, n, h ->
            if (t > 3f) { maxH = maxOf(maxH, abs(f.headingDeg - h)); maxP = maxOf(maxP, hypot(f.e - e, f.n - n)) }
        }
        assertTrue("galat arah $maxH", maxH < 6f)
        assertTrue("galat posisi $maxP", maxP < 4.0)
    }

    @Test fun parked_doesNotWander() {
        val f = EgoPoseFilter()
        drive(f, 0f, 5, 0.0, true, { 0f }) { _, _, _, _ -> }
        val e = f.e; val n = f.n; val h = f.headingDeg
        val r = Random(2)
        for (i in 0 until 2000) f.update(4 * r.nextDouble(), 4 * r.nextDouble(), 360f * r.nextFloat(), 0.4f, 100L + i, 0.3f, 1f, dt)
        assertEquals(e, f.e, 1e-6); assertEquals(n, f.n, 1e-6); assertEquals(h, f.headingDeg, 1e-3f)
    }

    @Test fun gpsLost_stopsAfterFewSeconds_andFarFixSnaps() {
        val f = EgoPoseFilter()
        f.update(0.0, 0.0, 0f, 20f, 1, 0f, Float.NaN, dt)
        for (i in 1..400) f.update(0.0, 0.0, 0f, 20f, 1, i * dt, Float.NaN, dt)
        assertTrue("meluncur ${f.n} m", f.n < 80)
        f.update(500.0, 0.0, 90f, 20f, 2, 0f, Float.NaN, dt)
        assertEquals(500.0, f.e, 1.0)
    }
}
