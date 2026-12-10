package com.customadas.adas

/**
 * Keputusan peringatan keluar lajur (LDW) dari posisi lateral garis (ADAS Mobile). Kotlin murni.
 *
 * Jarak roda ke garis = |X garis − offset kamera| − setengah lebar mobil. Di bawah [margin] (tergantung
 * sensitivitas) pada kecepatan ≥ minimum → peringatan sisi itu. Peringatan ditahan [HOLD_MS] agar tidak
 * berkedip; sisi yang baru saja lepas tidak memicu lagi sebelum roda kembali ke dalam lajur ([REARM_M]),
 * sehingga pindah lajur yang disengaja hanya berbunyi sekali.
 *
 * Sinyal belok tidak terbaca dari HP, jadi pindah lajur tetap diperingatkan sekali; itu disengaja
 * (sama seperti LDW pabrikan tanpa lampu sein).
 */
class LaneDeparture {

    private var state = 0
    private var holdUntilMs = 0L
    private var armedL = true
    private var armedR = true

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
        val margin = when (sensitivity) { 0 -> 0.0f; 2 -> 0.30f; else -> 0.15f }
        val dl = if (leftX.isNaN()) Float.NaN else (cameraOffsetM - leftX) - half   // jarak roda kiri ke garis kiri
        val dr = if (rightX.isNaN()) Float.NaN else (rightX - cameraOffsetM) - half
        if (!dl.isNaN() && dl > REARM_M) armedL = true
        if (!dr.isNaN() && dr > REARM_M) armedR = true

        var now = 0
        if (speedKmh >= minSpeedKmh) {
            if (!dl.isNaN() && dl < margin && armedL) { now = 1; armedL = false }
            else if (!dr.isNaN() && dr < margin && armedR) { now = 2; armedR = false }
        }
        if (now != 0) {
            state = now
            holdUntilMs = nowMs + HOLD_MS
        } else if (nowMs >= holdUntilMs) {
            state = 0
        }
        return state
    }

    fun reset() {
        state = 0; holdUntilMs = 0L; armedL = true; armedR = true
    }

    companion object {
        const val HOLD_MS = 1500L
        const val REARM_M = 0.35f
        const val FLOOR_KMH = 15f
    }
}
