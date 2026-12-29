package com.customadas.util

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * ADAS Mobile: kalibrasi otomatis HP di dudukan dasbor dari sensor gravitasi + lensa kamera.
 *
 * HP mendatar (landscape), kamera belakang menghadap jalan. Accelerometer saat diam menunjuk ke ATAS; komponen
 * pada sumbu Z perangkat (keluar dari layar) = sinus sudut kamera menunduk. Dari sudut itu dan focal length,
 * baris horizon di gambar dihitung: horizonY = principalY − f·tan(θ)/H (kebalikan [Calibration.pitchRad]).
 *
 * Hanya dipakai selama pengguna belum menyelesaikan kalibrasi manual ([Calibration.isCalibrated] = false), dan
 * hanya saat mobil diam (percepatan mobil tidak mengganggu arah gravitasi).
 */
class PhoneMount(context: Context, private val rough: com.customadas.assist.RoughRoad? = null,
                 private val crash: com.customadas.assist.CrashTrigger? = null,
                 private val onYaw: ((Float) -> Unit)? = null) : SensorEventListener {

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val acc = FloatArray(3)
    @Volatile private var samples = 0
    private var yaw = 0f
    @Volatile private var lastNs = 0L

    fun start() {
        val s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        // GAME (±50 Hz): guncangan lubang jalan hanya ±50–100 ms
        sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        if (rough != null) sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() = sm.unregisterListener(this)

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values
        val nowMs = e.timestamp / 1_000_000L
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) {
            if (samples >= 30) {
                val y = yawDegS(v[0], v[1], v[2], acc[0], acc[1], acc[2])
                if (!y.isNaN()) { yaw += YAW_LOWPASS * (y - yaw); onYaw?.invoke(yaw) }
            }
            rough?.onSample(0f, sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]), nowMs)
            return
        }
        rough?.onSample(abs(sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]) - SensorManager.GRAVITY_EARTH), 0f, nowMs)
        crash?.onSample(v[0], v[1], v[2], nowMs)
        val k = if (samples < 10) 1f / (samples + 1) else LOWPASS
        for (i in 0..2) acc[i] += k * (e.values[i] - acc[i])
        samples++
        lastNs = e.timestamp
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /** Sudut kamera menunduk (rad, + = ke bawah), NaN bila data belum cukup / HP bergerak / tidak mendatar. */
    fun pitchRad(): Float = if (samples < 30) Float.NaN else pitchFromGravity(acc[0], acc[1], acc[2])

    companion object {
        private const val LOWPASS = 0.01f
        private const val YAW_LOWPASS = 0.15f     // ±0,13 s pada 50 Hz

        /**
         * Laju putar mobil (derajat/s, searah jarum jam dilihat dari atas = belok kanan +) dari giroskop (gx, gy, gz) rad/s:
         * komponen pada sumbu tegak, apa pun kemiringan HP. (ax, ay, az) = vektor "atas" accelerometer.
         */
        fun yawDegS(gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float): Float {
            val n = sqrt(ax * ax + ay * ay + az * az)
            if (n < 8.5f || n > 11.0f) return Float.NaN
            return -Math.toDegrees(((gx * ax + gy * ay + gz * az) / n).toDouble()).toFloat()
        }

        /**
         * @return sudut menunduk (rad) dari vektor "atas" accelerometer di koordinat perangkat, NaN bila HP tidak
         * landscape (gravitasi tidak terutama di sumbu X) atau sedang diguncang (|a| jauh dari 1 g).
         */
        fun pitchFromGravity(ax: Float, ay: Float, az: Float): Float {
            val n = sqrt(ax * ax + ay * ay + az * az)
            if (n < 8.5f || n > 11.0f) return Float.NaN
            if (abs(ax) < abs(ay)) return Float.NaN          // bukan landscape
            return asin((az / n).coerceIn(-1f, 1f))
        }

        /** Baris horizon (0..1) untuk sudut menunduk [pitchRad]. */
        fun horizonY(pitchRad: Float, cal: Calibration): Float =
            (cal.principalY - tan(pitchRad) * cal.focalPx / cal.frameHeight).coerceIn(0.2f, 0.8f)

        /** HFOV (derajat) lensa dari lebar sensor fisik & focal length (mm); frame 16:9 memakai lebar penuh sensor. */
        fun hfovDeg(sensorWidthMm: Float, focalMm: Float): Float =
            if (sensorWidthMm <= 0f || focalMm <= 0f) Float.NaN
            else Math.toDegrees(2.0 * atan(sensorWidthMm / (2.0 * focalMm))).toFloat()
    }
}
