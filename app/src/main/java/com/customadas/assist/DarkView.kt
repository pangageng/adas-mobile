package com.customadas.assist

/**
 * ADAS Mobile: apakah gambar kamera terlalu gelap untuk mengenali objek (jalan tanpa cahaya, lensa tertutup)?
 * Tanpa ini layar 3D tampak seperti jalan kosong padahal kamera tidak melihat apa-apa.
 *
 * Ukuran = persentil-90 kecerahan (bagian paling terang, mis. sorot lampu mobil), bukan rata-rata: jalan malam dengan
 * lampu mobil rata-ratanya rendah tetapi masih terbaca. Uji PC (YOLOv8n-416, 100 foto COCO digelapkan): p90 ±78 → 49 %
 * objek terdeteksi, ±41 → 34 %, ±30 → 22 %, ±21 → 8 % (siang 58 %); foto malam asli p90 ≥ 68. Belum dikalibrasi di HP.
 * Murni, tanpa alokasi per frame, satu thread (diuji JVM).
 */
class DarkView {
    private val hist = IntArray(256)
    private var sinceMs = -1L

    var dark = false
        private set

    fun reset() { dark = false; sinceMs = -1L }

    fun update(frame: ByteArray, w: Int, h: Int, nowMs: Long): Boolean = update(p90(frame, w, h), nowMs)

    fun update(p90: Int, nowMs: Long): Boolean {
        val change = if (dark) p90 > CLEAR_P90 else p90 < DARK_P90
        if (!change) sinceMs = -1L
        else {
            if (sinceMs < 0L) sinceMs = nowMs
            if (nowMs - sinceMs >= HOLD_MS) { dark = !dark; sinceMs = -1L }
        }
        return dark
    }

    /** Persentil-90 bidang Y I420 [w]×[h], sampel grid 40×24. */
    fun p90(frame: ByteArray, w: Int, h: Int): Int {
        hist.fill(0)
        val sx = w / 40; val sy = h / 24
        var n = 0
        var y = sy / 2
        while (y < h) {
            var x = sx / 2
            while (x < w) { hist[frame[y * w + x].toInt() and 0xFF]++; n++; x += sx }
            y += sy
        }
        var left = n / 10
        for (v in 255 downTo 0) { left -= hist[v]; if (left < 0) return v }
        return 0
    }

    companion object {
        const val DARK_P90 = 35
        const val CLEAR_P90 = 45
        const val HOLD_MS = 3_000L
    }
}

/** Kapan "Kamera terlalu gelap" diucapkan: mobil berjalan, sekali per kejadian, maks tiap [COOLDOWN_MS]. */
class DarkViewAlerter {
    private var announced = false
    private var lastMs = Long.MIN_VALUE / 2

    fun update(dark: Boolean, speedKmh: Float, nowMs: Long): Boolean {
        if (!dark) { announced = false; return false }
        if (announced || speedKmh < MIN_KMH || nowMs - lastMs < COOLDOWN_MS) return false
        announced = true; lastMs = nowMs
        return true
    }

    companion object {
        const val MIN_KMH = 10f
        const val COOLDOWN_MS = 120_000L
    }
}
