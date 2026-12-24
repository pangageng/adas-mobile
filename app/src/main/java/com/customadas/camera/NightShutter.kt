package com.customadas.camera

/**
 * ADAS Mobile: kapan kamera HP memakai mode malam (30 fps → waktu buka maks ±33 ms, bukan ±66 ms).
 *
 * HP biasanya diminta 15 fps (hemat panas). Di tempat gelap auto-exposure lalu memakai seluruh ±66 ms, dan pada 60 km/h
 * orang di tepi jalan 15 m di depan tergeser ±15 px (≈ setengah lebarnya). Mode malam menukar cahaya dengan ketajaman,
 * jadi hanya dipakai saat mobil berjalan DAN waktu buka memang panjang; tidak saat HP panas. Bila gambar malah
 * terlalu gelap ([DarkView]) kembali ke waktu buka panjang selama [DARK_BACKOFF_MS].
 * Murni (diuji JVM); satu thread.
 */
class NightShutter {
    var active = false
        private set
    private var sinceMs = -1L
    private var blockedUntilMs = Long.MIN_VALUE

    fun reset() { active = false; sinceMs = -1L; blockedUntilMs = Long.MIN_VALUE }

    /** [exposureNs] = waktu buka terakhir dari kamera; ≤ 0 = tidak dilaporkan → mode malam tidak dipakai. */
    fun update(enabled: Boolean, exposureNs: Long, speedKmh: Float, hot: Boolean, tooDark: Boolean, nowMs: Long): Boolean {
        if (!enabled || hot || exposureNs <= 0L) { active = false; sinceMs = -1L; return false }
        if (active && tooDark) {
            active = false; sinceMs = -1L; blockedUntilMs = nowMs + DARK_BACKOFF_MS
            return false
        }
        val change = if (active) speedKmh < OFF_KMH || exposureNs < BRIGHT_NS
        else !tooDark && nowMs >= blockedUntilMs && speedKmh >= ON_KMH && exposureNs > LONG_NS
        if (!change) sinceMs = -1L
        else {
            if (sinceMs < 0L) sinceMs = nowMs
            if (nowMs - sinceMs >= (if (active) OFF_HOLD_MS else ON_HOLD_MS)) { active = !active; sinceMs = -1L }
        }
        return active
    }

    companion object {
        const val ON_KMH = 20f
        const val OFF_KMH = 10f
        /** Lebih panjang dari yang mungkin pada 30 fps. */
        const val LONG_NS = 35_000_000L
        const val BRIGHT_NS = 15_000_000L
        const val ON_HOLD_MS = 2_000L
        const val OFF_HOLD_MS = 10_000L
        const val DARK_BACKOFF_MS = 60_000L
    }
}
