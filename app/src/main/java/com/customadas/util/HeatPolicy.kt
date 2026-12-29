package com.customadas.util

import com.customadas.util.ThermalMonitor.Level

/**
 * ADAS Mobile: kebijakan panas untuk HP (flavor phone). Murni & tanpa alokasi (diuji JVM).
 *
 * HP tidak bisa diandalkan membaca /sys/class/thermal (izin tergantung vendor), jadi levelnya diambil dari yang
 * terparah di antara: thermal headroom Android (1,0 = throttling berat), status termal sistem, dan suhu baterai.
 * Ambang headroom = anjuran Android (0,85 / 0,95 / 1,0). Ambang suhu baterai = perkiraan awal, belum diuji di HP nyata.
 */
object HeatPolicy {
    const val BATT_WARM_C = 40f
    const val BATT_HOT_C = 43f
    const val BATT_CRITICAL_C = 46f
    const val BATT_HYSTERESIS_C = 1f

    /** Level hanya turun bila sinyal sudah lebih rendah selama ini (tanpa kedip naik-turun). */
    const val COOL_DOWN_MS = 30_000L

    /** @param status PowerManager.THERMAL_STATUS_* (0 = tidak ada / tidak diketahui); NaN = tidak diketahui. */
    fun classify(headroom: Float, status: Int, batteryC: Float): Level {
        val h = when {
            headroom.isNaN() -> Level.NORMAL
            headroom >= 1f -> Level.CRITICAL
            headroom >= 0.95f -> Level.HOT
            headroom >= 0.85f -> Level.WARM
            else -> Level.NORMAL
        }
        val s = when {
            status >= 3 -> Level.CRITICAL   // SEVERE ke atas
            status == 2 -> Level.HOT        // MODERATE
            status == 1 -> Level.WARM       // LIGHT
            else -> Level.NORMAL
        }
        val b = when {
            batteryC.isNaN() -> Level.NORMAL
            batteryC >= BATT_CRITICAL_C -> Level.CRITICAL
            batteryC >= BATT_HOT_C -> Level.HOT
            batteryC >= BATT_WARM_C -> Level.WARM
            else -> Level.NORMAL
        }
        return maxOf(h, s, b)
    }

    /**
     * YOLO tiap N frame kamera (~15 fps). Di HP deteksi TIDAK pernah dimatikan: saat CRITICAL tetap ±3×/detik supaya
     * peringatan tabrakan tidak hilang diam-diam. Hemat panas menurunkan laju sejak NORMAL (±7×/detik).
     *
     * [hazard] = ada objek di jalur sendiri yang mendekat: beberapa detik itu YOLO dipercepat supaya "REM!" tidak
     * menunggu jatah hemat panas.
     */
    fun yoloEvery(level: Level, phone: Boolean, saver: Boolean, hazard: Boolean = false): Int = when {
        !phone -> level.yoloEvery
        hazard -> when (level) { Level.NORMAL, Level.WARM -> 1; Level.HOT -> 2; else -> 3 }
        level == Level.NORMAL -> if (saver) 2 else 1
        level == Level.WARM -> if (saver) 3 else 2
        level == Level.HOT -> 4
        else -> 5
    }

    fun renderFps(level: Level, phone: Boolean, saver: Boolean): Int =
        if (phone && saver) minOf(level.renderFps, 15) else level.renderFps

    /** Layar HP digelapkan bila tampilan sudah ada di layar mobil dan HP tidak disentuh selama [DARK_AFTER_MS]. */
    const val DARK_AFTER_MS = 20_000L
    fun darkScreen(phone: Boolean, saver: Boolean, carVisible: Boolean, busy: Boolean, idleMs: Long): Boolean =
        phone && saver && carVisible && !busy && idleMs >= DARK_AFTER_MS

    /**
     * Rentang fps kamera: batas atas terkecil yang masih ≥ [want] (kamera 30 fps padahal hanya 15 yang dipakai = panas
     * percuma); bila sama, batas bawah tertinggi. -1 = tidak ada yang cocok. [lo]/[hi] sejajar.
     */
    fun pickFpsRange(lo: IntArray, hi: IntArray, want: Int): Int {
        var best = -1
        for (i in hi.indices) {
            if (hi[i] < want) continue
            if (best < 0 || hi[i] < hi[best] || (hi[i] == hi[best] && lo[i] > lo[best])) best = i
        }
        return best
    }
}
