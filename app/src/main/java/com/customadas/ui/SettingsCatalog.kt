package com.customadas.ui

import com.customadas.util.tr
import java.text.Normalizer
import java.util.Locale

/**
 * v1.4 (F6, pola Figma "Settings"): daftar grup Pengaturan + kata kunci pencarian. Murni (diuji JVM).
 * Urutan = urutan sidebar; indeks dipakai [SettingsScreen].
 */
object SettingsCatalog {
    const val ALERTS = 0
    const val ASSIST = 1
    const val DISPLAY = 2
    const val MAP_NAV = 3
    const val SPEED = 4
    const val RECORD = 5
    const val CALIB = 6
    const val SYSTEM = 7

    /** v1.8: judul dua bahasa; pencarian cocok dengan judul & kata kunci dari KEDUA bahasa. */
    data class Group(val titleEn: String, val titleId: String, val keywords: List<String>) {
        val title: String get() = tr(titleEn, titleId)
    }

    val GROUPS = listOf(
        Group("Warnings", "Peringatan", listOf("fcw", "ldw", "tabrakan", "lajur", "stop go", "bunyi", "nada", "suara", "sensitivitas",
            "kecepatan minimum", "latar belakang", "demo",
            "collision", "lane", "tone", "sound", "voice", "sensitivity", "minimum speed", "background")),
        Group("Assistant", "Asisten", listOf("batas kecepatan", "toleransi", "rambu", "mobil depan", "istirahat", "lelah", "perjalanan", "trip",
            "speed limit", "tolerance", "sign", "car ahead", "rest", "fatigue", "journey",
            "lampu lalu lintas", "lampu hijau", "lampu merah", "kamera kecepatan", "tilang", "gerbang tol", "tol", "mesin", "suhu", "aki",
            "traffic light", "green light", "red light", "speed camera", "toll gate", "toll", "engine", "temperature", "battery",
            "jalan rusak", "lubang", "guncangan", "rough road", "pothole", "bump")),
        Group("Display", "Tampilan", listOf("tema", "terang", "gelap", "siang", "malam", "otomatis", "lampu", "hujan", "cuaca", "open-meteo",
            "kabut", "mendung", "badai", "petir", "salju", "gerimis", "bahasa",
            "theme", "light", "dark", "day", "night", "auto", "headlights", "rain", "weather", "fog", "cloud", "storm",
            "thunder", "snow", "drizzle", "language", "english", "indonesia")),
        Group("Map & navigation", "Peta & navigasi", listOf("peta", "osm", "rute", "google maps", "waze", "notifikasi", "suara navigasi",
            "map", "route", "notification", "navigation voice", "directions")),
        Group("Speed (OBD)", "Kecepatan (OBD)", listOf("obd", "elm327", "bluetooth", "gps", "kecepatan", "speed",
            "rpm", "suhu mesin", "aki", "tegangan", "kode kerusakan", "dtc", "check engine", "coolant", "battery", "voltage", "fault code")),
        Group("Recording & data", "Rekaman & data", listOf("rekam", "kejadian", "dataset", "sesi", "replay", "putar ulang", "fine-tune",
            "record", "incident", "session", "playback", "benturan", "tabrakan", "impact", "crash", "durasi", "detik", "menit", "sebelum", "sesudah", "duration", "before", "after")),
        Group("Camera calibration", "Kalibrasi kamera", listOf("kalibrasi", "hfov", "papan catur", "distorsi", "horizon", "tinggi kamera",
            "jarak", "skala", "lebar lajur", "intrinsik", "ekstrinsik", "pitch",
            "calibration", "checkerboard", "distortion", "camera height", "distance", "scale", "lane width", "intrinsics", "extrinsics")),
        Group("System", "Sistem", listOf("yolo", "model", "versi", "lisensi", "version", "license",
            "sumber kamera", "kamera android", "camera2", "f-vision", "dashcam", "camera source", "android camera",
            "kamera malam", "gelap", "blur", "night camera",
            "hemat panas", "panas", "suhu hp", "overheat", "heat", "cool",
            "update", "pembaruan", "perbarui", "upgrade"))
    )

    /** Indeks grup yang cocok dengan [query] (judul atau kata kunci, tanpa beda huruf besar/diakritik); kosong = semua. */
    fun filter(query: String): List<Int> {
        val q = norm(query)
        if (q.isEmpty()) return GROUPS.indices.toList()
        val words = q.split(' ').filter { it.isNotEmpty() }
        return GROUPS.indices.filter { i ->
            val g = GROUPS[i]
            val hay = norm(g.titleEn) + " " + norm(g.titleId) + " " + g.keywords.joinToString(" ") { norm(it) }
            words.all { hay.contains(it) }
        }
    }

    /** Grup yang ditampilkan: [current] bila masih lolos filter, selain itu hasil pertama (atau [current] bila kosong). */
    fun effective(current: Int, matches: List<Int>): Int =
        if (matches.isEmpty() || current in matches) current else matches.first()

    /** Pilihan kecepatan minimum peringatan (km/h); 0 = selalu aktif. */
    val MIN_SPEEDS = intArrayOf(0, 30, 50, 60, 80)

    /** Indeks pilihan terdekat dengan nilai lama (mis. 20 dari slider v1.3 → 30). Seri → yang lebih kecil. */
    fun nearestIndex(options: IntArray, v: Int): Int {
        var best = 0
        for (i in options.indices) if (kotlin.math.abs(options[i] - v) < kotlin.math.abs(options[best] - v)) best = i
        return best
    }

    private fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
}
