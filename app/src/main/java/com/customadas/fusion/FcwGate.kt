package com.customadas.fusion

/**
 * ADAS Mobile: peringatan tabrakan bertingkat. Level mentah dari TTC/jarak harus BERTAHAN dulu sebelum tampil,
 * supaya satu estimasi jarak yang meleset (guncangan, motor menyalip dekat, bbox berkedip) tidak langsung "REM!".
 *  - waspada (1): mentah ≥ 1 selama [CAUTION_CONFIRM_MS].
 *  - kritis (2): mentah 2 selama [CRITICAL_CONFIRM_MS] ([CRITICAL_CONFIRM_SHAKY_MS] saat jalan rusak / HP
 *    terguncang); sebelum itu ditampilkan sebagai waspada.
 * Level mentah yang turun sebentar (< [GAP_MS], jarak bergetar di sekitar ambang) tidak mengulang hitungan dari nol
 * dan tidak membuat peringatan berkedip. Murni (diuji JVM).
 */
class FcwGate {
    private val sinceMs = longArrayOf(-1L, -1L)     // [0] waspada, [1] kritis
    private val lastMs = longArrayOf(-1L, -1L)      // terakhir kali level mentah terpenuhi

    fun reset() { sinceMs.fill(-1L); lastMs.fill(-1L) }

    fun update(raw: Int, nowMs: Long, shaky: Boolean): Int {
        val critical = held(1, raw >= 2, nowMs)
        val caution = held(0, raw >= 1, nowMs)
        return when {
            critical >= (if (shaky) CRITICAL_CONFIRM_SHAKY_MS else CRITICAL_CONFIRM_MS) -> 2
            caution >= CAUTION_CONFIRM_MS -> 1
            else -> 0
        }
    }

    /** @return lama level bertahan (ms), dihitung sampai terakhir kali benar-benar terpenuhi; -1 = tidak aktif. */
    private fun held(i: Int, on: Boolean, nowMs: Long): Long {
        if (on) {
            if (sinceMs[i] < 0L) sinceMs[i] = nowMs
            lastMs[i] = nowMs
        } else if (sinceMs[i] >= 0L && nowMs - lastMs[i] >= GAP_MS) sinceMs[i] = -1L
        return if (sinceMs[i] < 0L) -1L else lastMs[i] - sinceMs[i]
    }

    companion object {
        const val CAUTION_CONFIRM_MS = 300L
        const val CRITICAL_CONFIRM_MS = 200L
        const val CRITICAL_CONFIRM_SHAKY_MS = 450L
        const val GAP_MS = 250L
    }
}
