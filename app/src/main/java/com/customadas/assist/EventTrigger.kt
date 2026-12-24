package com.customadas.assist

/**
 * Pemicu rekam kejadian (v1.2, murni & diuji): FCW masuk kritis, atau rem mendadak
 * (perlambatan rata-rata ≥ [BRAKE_MS2] selama jendela ≥ [WINDOW_MIN_MS], mulai ≥ [BRAKE_MIN_KMH]).
 * Sampel kecepatan disimpan di ring tetap (tanpa alokasi per tick).
 */
class EventTrigger {
    enum class Reason(val tag: String) { FCW("fcw"), BRAKE("rem"), CRASH("benturan"), MANUAL("manual") }

    private val ts = LongArray(N)
    private val vs = FloatArray(N)
    private var head = 0
    private var size = 0
    private var prevFcw = 0
    private var lastBrakeMs = Long.MIN_VALUE / 2

    fun reset() { size = 0; head = 0; prevFcw = 0; lastBrakeMs = Long.MIN_VALUE / 2 }

    /** @param speedFresh false = kecepatan tidak segar (GPS hilang) → sampel diabaikan & riwayat dikosongkan. */
    fun update(speedKmh: Float, speedFresh: Boolean, fcwState: Int, nowMs: Long): Reason? {
        val fcwRose = fcwState >= 2 && prevFcw < 2
        prevFcw = fcwState
        if (fcwRose) return Reason.FCW
        if (!speedFresh || speedKmh.isNaN()) { size = 0; return null }
        ts[head] = nowMs; vs[head] = speedKmh
        head = (head + 1) % N; if (size < N) size++
        // sampel tertua yang masih di jendela [WINDOW_MIN_MS, WINDOW_MAX_MS]
        for (k in size - 1 downTo 1) {
            val i = (head - 1 - k + 2 * N) % N
            val age = nowMs - ts[i]
            if (age > WINDOW_MAX_MS) continue
            if (age < WINDOW_MIN_MS) break
            val v0 = vs[i]
            if (v0 < BRAKE_MIN_KMH) break
            val decel = (v0 - speedKmh) / 3.6f / (age / 1000f)
            if (decel >= BRAKE_MS2 && nowMs - lastBrakeMs >= DEBOUNCE_MS) { lastBrakeMs = nowMs; return Reason.BRAKE }
            break
        }
        return null
    }

    companion object {
        const val BRAKE_MS2 = 3.5f
        const val BRAKE_MIN_KMH = 20f
        const val WINDOW_MIN_MS = 1000L
        const val WINDOW_MAX_MS = 1500L
        const val DEBOUNCE_MS = 5000L
        private const val N = 32          // 10 Hz × 3 s
    }
}

/** Retensi folder kejadian (murni): nama berawalan tanggal → urut = kronologis. */
object EventRetention {
    fun toDelete(names: List<String>, keep: Int): List<String> {
        if (keep <= 0 || names.size <= keep) return emptyList()
        return names.sorted().take(names.size - keep)
    }

    /** Seperti di atas, ditambah batas jumlah frame semua kejadian; kejadian terbaru tidak pernah dihapus. */
    fun toDelete(names: List<String>, keep: Int, maxFrames: Int, framesOf: (String) -> Int): List<String> {
        val byCount = toDelete(names, keep)
        val rest = names.sortedDescending().dropLast(byCount.size)
        var sum = 0
        for ((i, n) in rest.withIndex()) {
            sum += framesOf(n)
            if (sum > maxFrames && i > 0) return byCount + rest.drop(i)
        }
        return byCount
    }
}
