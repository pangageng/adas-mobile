package com.customadas.render

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * ADAS Mobile: posisi & arah mobil untuk jalan peta / garis rute di 3D, dari GPS 1 Hz + giroskop HP.
 *
 * Dulu tampilan mengejar fix GPS terakhir: tiap detik jalan ditarik ke posisi baru, berputar mendadak saat arah GPS
 * diperbarui, dan bergoyang saat mobil berhenti (derau GPS). Kini mobil DIJALANKAN terus dari kecepatan + putaran
 * giroskop, dan GPS hanya mengoreksi pelan-pelan. Saat berhenti posisi & arah dibekukan.
 * Meter lokal (timur/utara), arah derajat searah jarum jam dari utara. Murni & tanpa alokasi (diuji JVM).
 */
class EgoPoseFilter {
    var e = 0.0
        private set
    var n = 0.0
        private set
    var headingDeg = 0f
        private set
    private var init = false
    private var speed = 0f
    private var fixId = 0L
    private var turnSinceFix = 0f

    fun reset() { init = false }

    /**
     * @param fixE,fixN posisi fix GPS terakhir; [bearingDeg] arah GPS; [speedMs] kecepatan; [fixId] waktu fix (ns, unik)
     * @param ageS umur fix (s); [yawDegS] laju putar dari giroskop (searah jarum jam +), NaN = tidak ada
     */
    fun update(fixE: Double, fixN: Double, bearingDeg: Float, speedMs: Float, fixId: Long, ageS: Float, yawDegS: Float, dt: Float) {
        val age = ageS.coerceIn(0f, MAX_AGE_S)
        val moving = speedMs >= STOP_MS && ageS < MAX_AGE_S
        val v = if (moving) speedMs else 0f
        val gyro = !yawDegS.isNaN()
        if (fixId != this.fixId) { this.fixId = fixId; turnSinceFix = if (gyro) yawDegS * age else 0f }
        if (!init) {
            init = true; e = fixE; n = fixN; headingDeg = bearingDeg; speed = v
            return
        }
        speed += (v - speed) * (1f - exp(-dt * SPEED_RATE))
        // arah: giroskop langsung, GPS mengoreksi (arah GPS + putaran sejak fix itu)
        val turn = if (gyro && moving) yawDegS * dt else 0f
        turnSinceFix += turn
        headingDeg = norm(headingDeg + turn)
        if (moving) {
            val dh = wrap(bearingDeg + turnSinceFix - headingDeg)
            headingDeg = norm(headingDeg + dh * (1f - exp(-dt * (if (gyro) HEADING_GYRO_RATE else HEADING_RATE))))
        }
        // posisi: maju menurut kecepatan, GPS (diteruskan sebesar umurnya) mengoreksi
        val h = Math.toRadians(headingDeg.toDouble())
        val s = sin(h); val c = cos(h)
        e += s * speed * dt; n += c * speed * dt
        val dE = fixE + s * v * age - e
        val dN = fixN + c * v * age - n
        val err = abs(dE) + abs(dN)
        if (err > SNAP_M) { e += dE; n += dN; headingDeg = bearingDeg; return }
        val rate = if (moving) POS_RATE else if (err > PARKED_DRIFT_M) PARKED_RATE else 0f
        val k = 1f - exp(-dt * rate)
        e += dE * k; n += dN * k
    }

    private fun wrap(d: Float): Float { var x = d % 360f; if (x > 180f) x -= 360f else if (x < -180f) x += 360f; return x }
    private fun norm(d: Float): Float { val x = d % 360f; return if (x < 0f) x + 360f else x }

    companion object {
        const val STOP_MS = 1.2f
        /** Fix lebih tua dari ini (terowongan) → berhenti melaju, jangan menebak lebih jauh. */
        const val MAX_AGE_S = 3f
        const val SPEED_RATE = 2f
        const val HEADING_GYRO_RATE = 0.8f
        const val HEADING_RATE = 2.5f
        const val POS_RATE = 0.5f
        const val PARKED_DRIFT_M = 12.0
        const val PARKED_RATE = 0.3f
        const val SNAP_M = 40.0
    }
}
