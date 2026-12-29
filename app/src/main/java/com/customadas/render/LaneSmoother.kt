package com.customadas.render

import kotlin.math.abs
import kotlin.math.exp

/**
 * ADAS Mobile: garis lajur yang tenang di tampilan 3D. Deteksi lajur datang ±12×/detik dan bergetar (guncangan HP,
 * marka putus, bayangan); dulu digambar mentah, sehingga garis melompat, menekuk di ujung jangkauan, dan hilang-timbul.
 *
 * Tiap sisi: posisi x pada baris [sampleY] mengikuti deteksi secara halus ([TAU_S]); deteksi hilang sebentar → garis
 * terakhir ditahan [HOLD_S] lalu memudar; deteksi tiba-tiba di tempat lain (> [JUMP_M], mis. pindah lajur) → garis lama
 * memudar dan garis baru muncul di tempatnya, bukan meluncur menyamping.
 * Murni & tanpa alokasi per frame (diuji JVM). Satu thread (GL).
 */
class LaneSmoother(private val sampleY: FloatArray) {

    class Side(n: Int) {
        val x = FloatArray(n)
        /** 0 = tidak ada, 1 = penuh. */
        var alpha = 0f
        internal val target = FloatArray(n)
        internal var lostS = 0f
        internal var jumpS = 0f
    }

    val left = Side(sampleY.size)
    val right = Side(sampleY.size)
    private var near = 0

    init { while (near < sampleY.size - 1 && sampleY[near] < NEAR_M) near++ }

    fun reset() { left.alpha = 0f; right.alpha = 0f }

    fun update(leftPts: FloatArray, rightPts: FloatArray, dt: Float) {
        step(left, leftPts, dt)
        step(right, rightPts, dt)
    }

    private fun step(s: Side, pts: FloatArray, dt: Float) {
        val seen = sample(pts, s.target)
        var show = seen
        if (seen) {
            s.lostS = 0f
            if (s.alpha <= MIN_ALPHA) {
                System.arraycopy(s.target, 0, s.x, 0, s.x.size)
                s.jumpS = 0f
            } else if (abs(s.target[near] - s.x[near]) > JUMP_M) {
                // satu-dua deteksi salah diabaikan; bila bertahan → pudarkan, lalu muncul di tempat baru
                s.jumpS += dt
                show = s.jumpS < JUMP_CONFIRM_S
            } else {
                s.jumpS = 0f
                val k = 1f - exp(-dt / TAU_S)
                for (i in s.x.indices) s.x[i] += (s.target[i] - s.x[i]) * k
            }
        } else {
            s.lostS += dt
            show = s.alpha > MIN_ALPHA && s.lostS < HOLD_S
        }
        val a = (if (show) 1f else 0f) - s.alpha
        s.alpha += a * (1f - exp(-dt / FADE_TAU_S))
        if (!show && s.alpha <= MIN_ALPHA) s.alpha = 0f
    }

    /**
     * x garis pada tiap [sampleY] dari titik (x,y meter) [pts]. Di luar jangkauan titik: diteruskan LURUS menurut arah
     * garis (dulu dibuat tegak lurus → garis tampak patah, dan patahannya maju-mundur mengikuti jangkauan deteksi).
     */
    private fun sample(pts: FloatArray, out: FloatArray): Boolean {
        val n = pts.size / 2
        if (n < 2) return false
        val y0 = pts[1]; val y1 = pts[2 * n - 1]
        val up = y1 > y0
        val yLo = if (up) y0 else y1
        val yHi = if (up) y1 else y0
        if (yHi - yLo < 1f) return false
        val first = if (up) 0 else n - 1
        val last = if (up) n - 1 else 0
        // arah untuk terusan = garis lurus seluruh rentang (dua titik terdekat terlalu bergetar)
        val slope = ((pts[2 * last] - pts[2 * first]) / (yHi - yLo)).coerceIn(-MAX_SLOPE, MAX_SLOPE)
        for (i in out.indices) {
            val y = sampleY[i]
            if (y <= yLo) { out[i] = pts[2 * first] + slope * (y - yLo); continue }
            if (y >= yHi) { out[i] = pts[2 * last] + slope * (y - yHi); continue }
            var v = pts[2 * last]
            for (k in 0 until n - 1) {
                val a = pts[2 * k + 1]; val b = pts[2 * k + 3]
                if (a != b && (y - a) * (y - b) <= 0f) { v = pts[2 * k] + (y - a) / (b - a) * (pts[2 * k + 2] - pts[2 * k]); break }
            }
            out[i] = v
        }
        return true
    }

    companion object {
        const val NEAR_M = 7f
        const val TAU_S = 0.25f
        const val HOLD_S = 0.8f
        const val FADE_TAU_S = 0.15f
        const val JUMP_M = 0.9f
        const val JUMP_CONFIRM_S = 0.25f
        const val MAX_SLOPE = 0.35f
        private const val MIN_ALPHA = 0.03f
    }
}
