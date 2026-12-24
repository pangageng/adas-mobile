package com.customadas.yolo

/**
 * ADAS Mobile: GPU delegate dicoba di semua HP, bukan hanya yang ada di CompatibilityList TFLite (daftar 2.14 berhenti
 * di Adreno 740; mis. Adreno 735 POCO F6 tidak ada → dulu diam-diam CPU 4 inti = panas). Dua pengaman:
 *  - [relativeError]: keluaran GPU dibandingkan dengan CPU pada gambar uji yang sama sebelum dipakai;
 *  - [mayTry]/[begin]/[done]: bila driver membuat proses mati saat percobaan [MAX_TRIES]×, build ini memakai CPU.
 * Murni (penyimpanan disuntikkan; diuji JVM).
 */
class GpuGuard(private val build: Int, private val load: (String) -> Int, private val save: (String, Int) -> Unit) {
    private val key get() = "gpu_tries_$build"

    fun mayTry(): Boolean = load(key) < MAX_TRIES

    /** Dipanggil SEBELUM menyentuh GPU; [save] harus sinkron (commit). */
    fun begin() = save(key, load(key) + 1)

    /** Percobaan selesai tanpa proses mati (berhasil atau ditolak dengan rapi). */
    fun done() = save(key, 0)

    companion object {
        const val MAX_TRIES = 2
        /** Model INT8 di GPU dihitung float16 → sedikit beda dari CPU itu wajar. */
        const val MAX_REL_ERROR = 0.15f

        /** Σ|a−b| / Σ|ref|; keluaran nol / NaN / acak → besar atau NaN. */
        fun relativeError(ref: FloatArray, got: FloatArray): Float {
            if (ref.size != got.size || ref.isEmpty()) return Float.NaN
            var d = 0.0
            var s = 0.0
            for (i in ref.indices) { d += kotlin.math.abs(ref[i] - got[i]); s += kotlin.math.abs(ref[i]) }
            return if (s <= 0.0) Float.NaN else (d / s).toFloat()
        }

        fun accept(err: Float): Boolean = err <= MAX_REL_ERROR   // NaN → false
    }
}
