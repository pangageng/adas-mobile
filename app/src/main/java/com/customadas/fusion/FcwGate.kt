package com.customadas.fusion

/**
 * ADAS Mobile: peringatan tabrakan bertingkat. Level mentah dari TTC/jarak harus BERTAHAN dulu sebelum tampil,
 * supaya satu estimasi jarak yang meleset (guncangan, motor menyalip dekat, bbox berkedip) tidak langsung "REM!".
 *  - waspada (1): mentah ≥ 1 selama [CAUTION_CONFIRM_MS].
 *  - kritis (2): mentah 2 selama [CRITICAL_CONFIRM_MS] ([CRITICAL_CONFIRM_SHAKY_MS] saat jalan rusak / HP
 *    terguncang); sebelum itu ditampilkan sebagai waspada.
 * Turun level langsung. Murni (diuji JVM).
 */
class FcwGate {
    private var cautionSinceMs = -1L
    private var criticalSinceMs = -1L

    fun reset() { cautionSinceMs = -1L; criticalSinceMs = -1L }

    fun update(raw: Int, nowMs: Long, shaky: Boolean): Int {
        cautionSinceMs = if (raw >= 1) (if (cautionSinceMs < 0) nowMs else cautionSinceMs) else -1L
        criticalSinceMs = if (raw >= 2) (if (criticalSinceMs < 0) nowMs else criticalSinceMs) else -1L
        val critNeed = if (shaky) CRITICAL_CONFIRM_SHAKY_MS else CRITICAL_CONFIRM_MS
        return when {
            criticalSinceMs >= 0 && nowMs - criticalSinceMs >= critNeed -> 2
            cautionSinceMs >= 0 && nowMs - cautionSinceMs >= CAUTION_CONFIRM_MS -> 1
            else -> 0
        }
    }

    companion object {
        const val CAUTION_CONFIRM_MS = 500L
        const val CRITICAL_CONFIRM_MS = 300L
        const val CRITICAL_CONFIRM_SHAKY_MS = 700L
    }
}
