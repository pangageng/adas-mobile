package com.customadas.adas

/**
 * Keputusan peringatan keluar lajur (LDW) dari posisi lateral garis (ADAS Mobile). Kotlin murni.
 *
 * Jarak roda ke garis = |X garis − offset kamera| − setengah lebar mobil. Di bawah [margin] (tergantung
 * sensitivitas) pada kecepatan ≥ minimum → peringatan sisi itu. Peringatan ditahan [HOLD_MS] agar tidak
 * berkedip; sisi yang baru saja lepas tidak memicu lagi sebelum roda kembali ke dalam lajur ([REARM_M]),
 * sehingga pindah lajur yang disengaja hanya berbunyi sekali.
 *
 * Agar tidak terlambat, mobil yang sedang MENDEKATI garis dinilai dari posisinya [LOOKAHEAD_S] ke depan (laju
 * menyamping diukur ≥ [SLOPE_MIN_MS] terakhir), tetapi hanya bila roda sudah ≤ [NEAR_M] dari garis.
 *
 * Sinyal belok tidak terbaca dari HP, jadi pindah lajur tetap diperingatkan sekali; itu disengaja
 * (sama seperti LDW pabrikan tanpa lampu sein).
 */
class LaneDeparture {

    private var state = 0
    private var holdUntilMs = 0L
    private var armedL = true
    private var armedR = true
    private var nearLSince = -1L
    private var nearRSince = -1L
    private val trendL = Trend()
    private val trendR = Trend()

    /** Laju perubahan jarak roda ke garis dari ±0,5 s terakhir (tanpa alokasi). */
    private class Trend {
        private val d = FloatArray(N)
        private val t = LongArray(N)
        private var n = 0
        fun reset() { n = 0 }
        /** @return m/s (negatif = mendekati garis), 0 bila data belum cukup. */
        fun add(v: Float, ms: Long): Float {
            if (v.isNaN()) { n = 0; return 0f }
            if (n > 0 && ms - t[(n - 1) % N] > 400L) n = 0
            d[n % N] = v; t[n % N] = ms; n++
            val old = if (n > N) n % N else 0
            val dt = ms - t[old]
            return if (dt < SLOPE_MIN_MS) 0f else ((v - d[old]) / (dt / 1000f)).coerceIn(-MAX_LATERAL_MS, MAX_LATERAL_MS)
        }
        companion object { const val N = 7 }
    }

    /**
     * @param leftX  posisi lateral garis kiri (m, NaN = tidak ada)
     * @param rightX posisi lateral garis kanan (m, NaN = tidak ada)
     * @param sensitivity 0 rendah · 1 sedang · 2 tinggi (AdasConfig.ldwSensitivity)
     * @return 0 normal · 1 kiri · 2 kanan
     */
    fun update(
        leftX: Float, rightX: Float, speedKmh: Float, minSpeedKmh: Float,
        vehicleWidthM: Float, cameraOffsetM: Float, sensitivity: Int, nowMs: Long
    ): Int {
        val half = vehicleWidthM / 2f
        // Rendah (bawaan) = roda sudah 10 cm melewati garis · Sedang = menyentuh garis · Tinggi = 15 cm sebelum garis
        val margin = when (sensitivity) { 0 -> -0.10f; 2 -> 0.15f; else -> 0.0f }
        val dl = if (leftX.isNaN()) Float.NaN else (cameraOffsetM - leftX) - half   // jarak roda kiri ke garis kiri
        val dr = if (rightX.isNaN()) Float.NaN else (rightX - cameraOffsetM) - half
        if (!dl.isNaN() && dl > REARM_M) armedL = true
        if (!dr.isNaN() && dr > REARM_M) armedR = true

        val pl = ahead(dl, trendL.add(dl, nowMs))
        val pr = ahead(dr, trendR.add(dr, nowMs))

        // Harus bertahan [PERSIST_MS] (bukan satu frame garis yang meloncat)
        val nearL = speedKmh >= minSpeedKmh && !dl.isNaN() && pl < margin
        val nearR = speedKmh >= minSpeedKmh && !dr.isNaN() && pr < margin
        nearLSince = if (nearL) (if (nearLSince < 0) nowMs else nearLSince) else -1L
        nearRSince = if (nearR) (if (nearRSince < 0) nowMs else nearRSince) else -1L
        var now = 0
        if (nearL && armedL && nowMs - nearLSince >= PERSIST_MS) { now = 1; armedL = false }
        else if (nearR && armedR && nowMs - nearRSince >= PERSIST_MS) { now = 2; armedR = false }
        if (now != 0) {
            state = now
            holdUntilMs = nowMs + HOLD_MS
        } else if (nowMs >= holdUntilMs) {
            state = 0
        }
        return state
    }

    private fun ahead(d: Float, rate: Float): Float =
        if (d <= NEAR_M && rate < -MIN_LATERAL_MS) d + rate * LOOKAHEAD_S else d

    fun reset() {
        trendL.reset(); trendR.reset()
        state = 0; holdUntilMs = 0L; armedL = true; armedR = true; nearLSince = -1L; nearRSince = -1L
    }

    companion object {
        const val HOLD_MS = 1500L
        const val REARM_M = 0.35f
        /** Detektor lajur sendiri: di bawah 50 km/h (kota, macet, gang) marka sering pudar/tertutup → diam. */
        const val FLOOR_KMH = 50f
        const val PERSIST_MS = 250L
        const val LOOKAHEAD_S = 0.6f
        const val NEAR_M = 0.35f
        const val SLOPE_MIN_MS = 350L
        const val MIN_LATERAL_MS = 0.1f
        const val MAX_LATERAL_MS = 1f
    }
}
