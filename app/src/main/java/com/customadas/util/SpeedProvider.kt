package com.customadas.util

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.util.Log

/**
 * Kecepatan ego-vehicle (km/h) untuk ADAS (min-velocity LDW/FCW), TTC, perekam & HUD.
 * Prioritas sumber: override manual -> OBD-II ELM327 (bila aktif & segar) -> GPS head unit.
 * Jika tidak ada sumber, nilai = 0 dan [source] = "-".
 */
class SpeedProvider(context: Context) : LocationListener {

    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager?

    @Volatile var speedKmh: Float = 0f
        private set
    @Volatile var hasFix: Boolean = false
        private set
    @Volatile private var lastFixMs = 0L

    /**
     * Posisi + arah terakhir dari GPS (v0.9: peta OSM, tema siang/malam). NaN = belum ada fix.
     * Bearing GPS tidak andal di bawah [BEARING_MIN_KMH] -> nilai terakhir dipertahankan.
     */
    @Volatile var lat: Double = Double.NaN
        private set
    @Volatile var lon: Double = Double.NaN
        private set
    @Volatile var bearingDeg: Float = 0f
        private set
    @Volatile var hasBearing: Boolean = false
        private set
    val hasLocation: Boolean get() = !lat.isNaN()
    /** Waktu fix lokasi terakhir (SystemClock.elapsedRealtimeNanos) + kecepatan GPS m/s — untuk ekstrapolasi posisi di 3D. */
    @Volatile var fixRealtimeNs: Long = 0L
        private set
    @Volatile var gpsSpeedMs: Float = 0f
        private set

    /** ADAS Mobile: laju putar mobil (derajat/s, searah jarum jam +) dari giroskop HP; NaN = tidak ada / basi. */
    val yawDegS: Float
        get() = if (android.os.SystemClock.elapsedRealtime() - yawMs > 500L) Float.NaN else yawRaw
    @Volatile private var yawRaw = Float.NaN
    @Volatile private var yawMs = 0L
    fun setYaw(degS: Float) { yawRaw = degS; yawMs = android.os.SystemClock.elapsedRealtime() }

    /** Override manual (mode demo / uji di garasi). NaN = pakai GPS. */
    @Volatile var overrideKmh: Float = Float.NaN

    /** Sumber OBD-II (Fase 4). Aktif hanya bila [configureObd] enabled. */
    val obd = ObdSpeedSource()
    @Volatile private var obdEnabled = false
    @Volatile private var started = false

    /** Nama sumber kecepatan yang sedang dipakai: "OBD", "GPS", atau "-". */
    val source: String
        get() = when {
            !overrideKmh.isNaN() -> "MANUAL"
            obd.isFresh -> "OBD"
            hasFix -> "GPS"
            else -> "-"
        }

    fun configureObd(enabled: Boolean, address: String) {
        obd.preferredAddress = address
        obdEnabled = enabled
        if (started) {
            if (enabled) obd.start() else obd.stop()
        }
    }

    val currentKmh: Float
        get() {
            if (!overrideKmh.isNaN()) return overrideKmh
            if (obd.isFresh) return obd.speedKmh
            if (hasFix && System.currentTimeMillis() - lastFixMs > STALE_MS) {
                hasFix = false
                speedKmh = 0f
            }
            return speedKmh
        }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        started = true
        if (obdEnabled) obd.start()
        val m = lm ?: return false
        return try {
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 200L, 0f, this, Looper.getMainLooper())
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Izin lokasi belum diberikan")
            false
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "GPS provider tidak tersedia")
            false
        }
    }

    fun stop() {
        started = false
        obd.stop()
        lm?.removeUpdates(this)
    }

    override fun onLocationChanged(location: Location) {
        // Fix yang sangat kabur (parkiran, antara gedung) akan melempar jalan peta puluhan meter; tahan posisi lama
        if (!hasLocation || !location.hasAccuracy() || location.accuracy <= MAX_ACCURACY_M) {
            lat = location.latitude
            lon = location.longitude
            // waktu fix sebenarnya, bukan waktu tiba (bisa 0,1–0,5 s kemudian)
            val nowNs = android.os.SystemClock.elapsedRealtimeNanos()
            fixRealtimeNs = location.elapsedRealtimeNanos.let { if (it in (nowNs - 2_000_000_000L)..nowNs) it else nowNs }
        }
        gpsSpeedMs = if (location.hasSpeed()) location.speed else 0f
        if (location.hasBearing() && location.hasSpeed() && location.speed * 3.6f >= BEARING_MIN_KMH) {
            bearingDeg = location.bearing
            hasBearing = true
        }
        if (location.hasSpeed()) {
            speedKmh = location.speed * 3.6f
            hasFix = true
            lastFixMs = System.currentTimeMillis()
        }
    }

    @Deprecated("Deprecated in API 29")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) {
        hasFix = false
    }

    companion object {
        private const val TAG = "SpeedProvider"
        private const val STALE_MS = 3000L
        private const val MAX_ACCURACY_M = 40f
        private const val BEARING_MIN_KMH = 5f
    }
}
