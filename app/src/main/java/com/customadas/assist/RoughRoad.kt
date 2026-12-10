package com.customadas.assist

/**
 * ADAS Mobile: deteksi jalan rusak dari guncangan HP di dudukan (accelerometer + gyroscope).
 * Satu guncangan = |‖a‖ − g| ≥ [SHOCK_ACC] m/s² atau ‖ω‖ ≥ [SHOCK_GYRO] rad/s, jeda minimal [REFRACTORY_MS]
 * (satu lubang = satu guncangan, bukan puluhan sampel).
 *  - [shaky]: ≥ 2 guncangan dalam 2 s → gambar kamera bergetar, jarak kurang bisa dipercaya (dipakai [com.customadas.fusion.FcwGate]).
 *  - [update]: ≥ [ROUGH_SHOCKS] guncangan dalam [ROUGH_WINDOW_MS] pada ≥ [MIN_KMH] → umumkan "jalan rusak",
 *    sekali tiap [COOLDOWN_MS].
 * Sampel dari thread sensor, kueri dari thread utama → synchronized. Tanpa alokasi per sampel. Murni (diuji JVM).
 */
class RoughRoad {
    private val times = LongArray(CAP)
    private var head = 0
    private var count = 0
    private var lastShockMs = Long.MIN_VALUE / 2
    private var lastAnnounceMs = Long.MIN_VALUE / 2

    @Synchronized fun onSample(accDev: Float, gyroMag: Float, nowMs: Long) {
        if (accDev < SHOCK_ACC && gyroMag < SHOCK_GYRO) return
        if (nowMs - lastShockMs < REFRACTORY_MS) return
        lastShockMs = nowMs
        times[head] = nowMs
        head = (head + 1) % CAP
        if (count < CAP) count++
    }

    @Synchronized fun shocksWithin(windowMs: Long, nowMs: Long): Int {
        var n = 0
        for (i in 0 until count) if (nowMs - times[(head - 1 - i + CAP) % CAP] <= windowMs) n++ else break
        return n
    }

    fun shaky(nowMs: Long): Boolean = shocksWithin(SHAKY_WINDOW_MS, nowMs) >= 2

    /** @return true bila "jalan rusak" harus diumumkan sekarang. */
    fun update(speedKmh: Float, nowMs: Long): Boolean {
        if (speedKmh < MIN_KMH || nowMs - lastAnnounceMs < COOLDOWN_MS) return false
        if (shocksWithin(ROUGH_WINDOW_MS, nowMs) < ROUGH_SHOCKS) return false
        lastAnnounceMs = nowMs
        return true
    }

    companion object {
        const val SHOCK_ACC = 3.5f
        const val SHOCK_GYRO = 1.2f
        const val REFRACTORY_MS = 150L
        const val SHAKY_WINDOW_MS = 2000L
        const val ROUGH_WINDOW_MS = 5000L
        const val ROUGH_SHOCKS = 4
        const val MIN_KMH = 15f
        const val COOLDOWN_MS = 60_000L
        private const val CAP = 32
    }
}
