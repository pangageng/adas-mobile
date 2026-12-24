package com.customadas.assist

import kotlin.math.sqrt

/**
 * ADAS Mobile: deteksi benturan dari accelerometer HP di dudukan, untuk pemicu rekam kejadian (termasuk saat mobil
 * berhenti lalu ditabrak, yang tidak terlihat oleh FCW maupun rem mendadak).
 *
 * Yang dinilai hanya komponen MENDATAR (tegak lurus gravitasi), karena lubang & polisi tidur terutama tegak. Benturan =
 * dalam jendela [WINDOW_MS]: puncak ≥ [PEAK_MS2] DAN perubahan kecepatan (integral vektor) ≥ [DELTA_V_MS].
 * Getaran bolak-balik saling meniadakan di integral; rem penuh (≤ ±9 m/s²) tidak mencapai puncaknya.
 * Ambang adalah perkiraan, belum dikalibrasi dengan rekaman benturan nyata.
 *
 * Sampel dari thread sensor, [consume] dari thread utama → synchronized. Tanpa alokasi per sampel. Murni (diuji JVM).
 */
class CrashTrigger {
    private val g = FloatArray(3)              // gravitasi (low-pass)
    private var samples = 0
    private var lastMs = 0L
    private val ts = LongArray(CAP)
    private val hx = FloatArray(CAP)           // percepatan mendatar per sampel
    private val hy = FloatArray(CAP)
    private val hz = FloatArray(CAP)
    private val dt = FloatArray(CAP)
    private var head = 0
    private var count = 0
    private var lastCrashMs = Long.MIN_VALUE / 2
    private var pending = false

    @Synchronized fun reset() { samples = 0; count = 0; head = 0; pending = false; lastCrashMs = Long.MIN_VALUE / 2 }

    /** Satu sampel accelerometer (m/s², termasuk gravitasi, koordinat perangkat). */
    @Synchronized fun onSample(ax: Float, ay: Float, az: Float, nowMs: Long) {
        if (samples > 0 && (nowMs < lastMs || nowMs - lastMs > GAP_MS)) { samples = 0; count = 0 }   // aliran sensor terputus
        val step = if (samples == 0) 0f else (nowMs - lastMs) / 1000f
        lastMs = nowMs
        if (samples >= SETTLE) judge(ax, ay, az, step, nowMs)
        val k = if (samples < SETTLE) 1f / (samples + 1) else LOWPASS
        g[0] += k * (ax - g[0]); g[1] += k * (ay - g[1]); g[2] += k * (az - g[2])
        samples++
    }

    private fun judge(ax: Float, ay: Float, az: Float, step: Float, nowMs: Long) {
        val g2 = g[0] * g[0] + g[1] * g[1] + g[2] * g[2]
        if (g2 < 1f) return
        val dx = ax - g[0]; val dy = ay - g[1]; val dz = az - g[2]
        val up = (dx * g[0] + dy * g[1] + dz * g[2]) / g2
        ts[head] = nowMs; dt[head] = step
        hx[head] = dx - up * g[0]; hy[head] = dy - up * g[1]; hz[head] = dz - up * g[2]
        head = (head + 1) % CAP
        if (count < CAP) count++

        var peak2 = 0f; var vx = 0f; var vy = 0f; var vz = 0f
        for (n in 0 until count) {
            val i = (head - 1 - n + CAP) % CAP
            if (nowMs - ts[i] > WINDOW_MS) break
            peak2 = maxOf(peak2, hx[i] * hx[i] + hy[i] * hy[i] + hz[i] * hz[i])
            vx += hx[i] * dt[i]; vy += hy[i] * dt[i]; vz += hz[i] * dt[i]
        }
        if (peak2 < PEAK_MS2 * PEAK_MS2 || sqrt(vx * vx + vy * vy + vz * vz) < DELTA_V_MS) return
        if (nowMs - lastCrashMs < COOLDOWN_MS) return
        lastCrashMs = nowMs
        pending = true
    }

    /** @return true sekali untuk tiap benturan. */
    @Synchronized fun consume(): Boolean { val p = pending; pending = false; return p }

    companion object {
        const val PEAK_MS2 = 12f
        const val DELTA_V_MS = 1.2f        // ±4,3 km/h
        const val WINDOW_MS = 200L
        const val COOLDOWN_MS = 5000L
        private const val SETTLE = 100     // ±2 s pada 50 Hz: arah gravitasi harus stabil dulu
        private const val LOWPASS = 0.01f
        private const val GAP_MS = 500L
        private const val CAP = 64
    }
}
