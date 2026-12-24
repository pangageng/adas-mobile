package com.customadas.assist

import com.customadas.util.tr

/** Kalimat suara peringatan EN/ID (v1.2 → v1.8 dua bahasa, murni). Singkat: TTS harus selesai < 2 s. */
object AlertPhrases {
    val FCW_CRITICAL get() = tr("Brake!", "Awas, rem!")
    val FCW_CAUTION get() = tr("Keep your distance", "Jaga jarak")
    val ROUGH_ROAD get() = tr("Rough road, slow down", "Jalan rusak, pelan-pelan")
    val CAMERA_DARK get() = tr("Camera too dark, objects may be missed", "Kamera terlalu gelap, objek bisa terlewat")
    val LEAD_DEPARTED get() = tr("The car ahead is moving", "Mobil depan sudah jalan")
    val REST_LDW get() = tr("Drifting out of lane often, take a break", "Sering keluar lajur, sebaiknya istirahat")

    val GREEN_LIGHT get() = tr("The light is green", "Lampu sudah hijau")
    /** v1.9.3: banner saat lampu merah sudah ±1 menit (hanya nada pelan, tidak diucapkan). */
    val LONG_RED get() = tr("Red for a minute — get ready", "Sudah semenit merah — siap-siap jalan")
    val RED_LIGHT get() = tr("Red light ahead", "Lampu merah di depan")
    val CHARGING_LOW get() = tr("Battery is not charging well", "Pengisian aki lemah")
    val BATTERY_LOW get() = tr("Car battery is low", "Aki mobil lemah")

    fun coolantHot(c: Int): String = tr("Engine is hot, $c degrees", "Mesin panas, $c derajat")
    fun checkEngine(code: String): String = tr("Check engine: $code", "Periksa mesin: $code")

    /** "Speed camera in 300 metres, limit 60" / "Kamera kecepatan 300 meter lagi, batas 60". */
    fun speedCamera(distM: Int, limitKmh: Int): String {
        val d = (distM / 50).coerceAtLeast(1) * 50
        return if (limitKmh > 0) tr("Speed camera in $d metres, limit $limitKmh", "Kamera kecepatan $d meter lagi, batas $limitKmh")
        else tr("Speed camera in $d metres", "Kamera kecepatan $d meter lagi")
    }

    /** "Toll gate in 500 metres" / "Gerbang tol 500 meter lagi" (+ nama gerbang bila ada di OSM). */
    fun tollGate(distM: Int, name: String): String {
        val d = ((distM + 25) / 50).coerceAtLeast(1) * 50          // dibulatkan terdekat: 498 → 500
        return if (name.isNotEmpty()) tr("Toll gate in $d metres, $name", "Gerbang tol $d meter lagi, $name")
        else tr("Toll gate in $d metres", "Gerbang tol $d meter lagi")
    }

    fun ldw(state: Int): String = when (state) {
        1 -> tr("Leaving lane, left", "Keluar lajur kiri")
        2 -> tr("Leaving lane, right", "Keluar lajur kanan")
        else -> tr("Leaving lane", "Keluar lajur")
    }

    fun speedLimit(kmh: Int): String = tr("Speed limit $kmh", "Batas kecepatan $kmh")

    /** "Sudah 2 jam menyetir, …" / "You've been driving for 2 hours 30 minutes, …". */
    fun restTime(drivingMs: Long): String {
        val min = (drivingMs / 60_000L).toInt()
        val h = min / 60; val m = (min % 60) / 10 * 10
        val hEn = if (h == 1) "1 hour" else "$h hours"
        val dur = if (m == 0) tr(hEn, "$h jam") else tr("$hEn $m minutes", "$h jam $m menit")
        return tr("You've been driving for $dur, take a break", "Sudah $dur menyetir, sebaiknya istirahat")
    }
}
