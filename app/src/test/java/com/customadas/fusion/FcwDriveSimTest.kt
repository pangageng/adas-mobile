package com.customadas.fusion

import com.customadas.util.Calibration
import com.customadas.yolo.Detection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Simulasi berkendara untuk WAKTU peringatan tabrakan: YOLO terlambat & bergetar, GPS 1 Hz terlambat 0,5 s, deteksi
 * sesekali hilang. Menjaga dua hal sekaligus: "REM!" datang cukup awal, dan berhenti / mengikuti biasa tidak memicunya.
 * (Build 35: rem mendadak = 0,2 s sebelum tabrakan dan 11 dari 40 terlewat; kini ± 0,67 s, tidak ada yang terlewat.)
 */
class FcwDriveSimTest {
    class Res(val cautionT: Float, val criticalT: Float, val cautionTtc: Float, val critTtc: Float, val nC: Int, val nK: Int)

    /** gap(t), closing(t) dari simulasi; YOLO tiap [every] frame 15 fps dengan latensi [latMs]. */
    fun run(seed: Long, durS: Float, every: Int, latMs: Int, ego0: Float, gap0: Float, lead0: Float, brakeAt: Float, brakeA: Float, clsW: Float = 1.75f, cls: Int = 1, stopA: Float = 0f): Res {
        val cal = Calibration(cameraHeightM = 1.25f, hfovDeg = 70f)
        val f = cal.focalPx
        val fu = PerceptionFusion().apply { configure(cal) }
        val rnd = Random(seed)
        var gap = gap0; var lead = lead0 / 3.6f; var ego = ego0 / 3.6f
        val dt = 1f / 15
        var dets: List<Detection> = emptyList(); var detNs = 0L
        var pend: List<Detection>? = null; var pendNs = 0L; var pendAt = 0f
        val egoHist = ArrayList<Float>(); var gps = ego0; var cT = Float.NaN; var kT = Float.NaN; var cTtc = Float.NaN; var kTtc = Float.NaN
        var nC = 0; var nK = 0; var prev = 0
        val ph = rnd.nextFloat() * 6f
        var corr = 0f
        var i = 0; var t = 0f
        while (t < durS && gap > 0.3f) {
            t = i * dt
            if (t >= brakeAt) lead = maxOf(0f, lead - brakeA * dt)
            // berhenti normal: perlambatan tetap stopA, berhenti 3 m di belakang mobil diam
            if (stopA > 0f) ego = if (gap <= 3f) 0f else minOf(ego0 / 3.6f, kotlin.math.sqrt(2f * stopA * (gap - 3f)))
            gap += (lead - ego) * dt
            if (gap <= 0.3f) { val hit = t - brakeAt; cTtc = if (cT.isNaN()) 0f else hit - cT; kTtc = if (kT.isNaN()) 0f else hit - kT; break }
            // GPS: 1 Hz, terlambat 0,5 s
            egoHist.add(ego * 3.6f); if (i % 15 == 0) gps = egoHist[maxOf(0, egoHist.size - 8)]
            val now = 1_000_000_000L + (t * 1e9).toLong()
            if (pend != null && t >= pendAt) { dets = pend; detNs = pendNs; pend = null }
            if (i % (if (fu.hazard) 1 else every) == 0 && pend == null) {
                corr = 0.8f * corr + 0.6f * rnd.nextGaussian().toFloat()
                val bounce = 4f * kotlin.math.sin(2 * Math.PI.toFloat() * 1.7f * t + ph) + 2f * rnd.nextGaussian().toFloat()
                val w = f * clsW / gap * (1 + 0.015f * corr) + 2.5f * rnd.nextGaussian().toFloat()
                val yb = 360f + f * 1.25f / gap + bounce
                val h = w * 0.8f
                pend = if (rnd.nextFloat() < 0.07f) emptyList() else listOf(Detection(cls, "car", 0.7f,
                    com.customadas.yolo.BBox((640 - w / 2) / 1280, (yb - h) / 720, (640 + w / 2) / 1280, yb / 720)))
                pendNs = now; pendAt = t + latMs / 1000f
            }
            val s = step(fu, dets, gps, now, detNs)
            if (s >= 1 && cT.isNaN() && t >= brakeAt) { cT = t - brakeAt; }
            if (s >= 2 && kT.isNaN() && t >= brakeAt) { kT = t - brakeAt; }
            if (s >= 1 && prev == 0) nC++
            if (s >= 2 && prev < 2) nK++
            prev = s
            i++
        }
        return Res(cT, kT, cTtc, kTtc, nC, nK)
    }
    fun step(fu: PerceptionFusion, d: List<Detection>, ego: Float, now: Long, detNs: Long) = fu.fuse(null, d, ego, now, detNs).fcwAlertState

    private fun runs(n: Int, f: (Long) -> Res) = (1..n).map { f(it.toLong()) }
    /** Median sisa waktu (s) sebelum tabrakan saat "REM!" pertama; terlewat = 0. */
    private fun median(r: List<Res>) = r.map { if (it.critTtc.isNaN()) 0f else it.critTtc }.sorted()[r.size / 2]

    @Test fun brakeWarning_comesInTime() {
        // GPU (90 ms, ±7×/s) dan CPU (250 ms, ±4×/s)
        for ((every, lat, minBrake) in listOf(Triple(2, 90, 0.55f), Triple(4, 250, 0.4f))) {
            val brake = runs(40) { run(it, 20f, every, lat, 60f, 25f, 60f, 4f, 5f) }
            val still = runs(40) { run(it, 20f, every, lat, 50f, 90f, 0f, 0f, 0f) }
            val motor = runs(40) { run(it, 20f, every, lat, 40f, 50f, 15f, 0f, 0f, 0.75f, 4) }
            for (r in listOf(brake, still, motor)) assertEquals("REM! terlewat", 0, r.count { it.criticalT.isNaN() })
            assertTrue("mobil depan rem mendadak: ${median(brake)} s", median(brake) >= minBrake)
            assertTrue("mobil diam di depan: ${median(still)} s", median(still) >= 1.2f)
            assertTrue("motor pelan: ${median(motor)} s", median(motor) >= 1.2f)
        }
    }

    @Test fun normalDriving_neverSaysBrake() {
        for (a in listOf(1.5f, 2f)) {
            val r = runs(40) { run(it, 25f, 2, 90, 50f, 90f, 0f, 0f, 0f, stopA = a) }
            assertEquals("berhenti biasa $a m/s²", 0, r.sumOf { it.nK })
        }
        for (r in listOf(
            runs(10) { run(it, 120f, 2, 90, 35f, 10f, 35f, 0f, 0f) },
            runs(10) { run(it, 120f, 2, 90, 60f, 20f, 60f, 0f, 0f) },
            runs(10) { run(it, 120f, 2, 90, 35f, 7f, 35f, 0f, 0f, 0.75f, 4) }
        )) assertEquals("mengikuti dengan jarak tetap", 0, r.sumOf { it.nC + it.nK })
    }
}
