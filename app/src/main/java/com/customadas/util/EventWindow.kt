package com.customadas.util

/** Durasi rekam kejadian sebelum/sesudah pemicu yang bisa dipilih + perkiraan ukurannya (murni, diuji JVM). */
object EventWindow {
    val OPTIONS_S = intArrayOf(5, 10, 20, 30, 60, 120, 180, 300)
    const val FPS = 4
    /** Pra-buffer sampai sekian detik disimpan di memori (±10 MB); lebih lama → file, agar RAM tidak terpakai ratusan MB. */
    const val MEMORY_MAX_S = 30
    /** Rata-rata JPEG 1280×720 q70 (perkiraan). */
    const val FRAME_BYTES = 75_000L
    /** Batas total semua kejadian; yang tertua dihapus lebih dulu. */
    const val MAX_TOTAL_BYTES = 4_000_000_000L

    /** Indeks pilihan terdekat untuk nilai tersimpan apa pun. */
    fun indexOf(seconds: Int): Int = OPTIONS_S.indices.minByOrNull { Math.abs(OPTIONS_S[it] - seconds) } ?: 0
    fun snap(seconds: Int): Int = OPTIONS_S[indexOf(seconds)]

    fun label(seconds: Int): String =
        if (seconds < 60) tr("$seconds s", "$seconds detik") else tr("${seconds / 60} min", "${seconds / 60} menit")

    fun eventMb(preS: Int, postS: Int): Int = ((preS + postS) * FPS * FRAME_BYTES / 1_000_000L).toInt()

    /** Batas total rekaman sesudah pemicu pertama bila pemicu baru terus memperpanjang. */
    fun postMaxS(postS: Int): Int = maxOf(30, postS * 2)
}
