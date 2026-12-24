package com.customadas

import android.app.Application
import android.util.Log
import com.customadas.map.MapRoads
import com.customadas.nav.NavigationManager
import com.customadas.pipeline.AdasPipeline
import com.customadas.util.AppSettings
import com.customadas.util.AppPrefs
import com.customadas.util.CalibrationManager
import com.customadas.util.DatasetRecorder
import com.customadas.util.IntrinsicCalibrationSession
import com.customadas.util.SessionRecorder
import com.customadas.util.SpeedProvider
import com.customadas.util.ThermalMonitor

/**
 * Pemegang singleton aplikasi (Agent 1).
 *
 * Pipeline hidup di level Application (bukan Activity) supaya rotasi /
 * recreate Activity tidak me-restart kamera & engine native. Library native
 * TIDAK dimuat di sini: dimuat malas oleh AdasJniInterface / UvcCamera di
 * thread worker, sehingga crash JNI tidak terjadi saat app baru dibuka.
 */
class CustomAdasApplication : Application() {

    lateinit var calibration: CalibrationManager
        private set
    lateinit var speed: SpeedProvider
        private set
    lateinit var thermal: ThermalMonitor
        private set
    /** ADAS Mobile: guncangan HP di dudukan → jalan rusak ([com.customadas.util.PhoneMount] mengisi). */
    val roughRoad = com.customadas.assist.RoughRoad()
    /** ADAS Mobile: benturan dari accelerometer HP → rekam kejadian. */
    val crash = com.customadas.assist.CrashTrigger()
    lateinit var pipeline: AdasPipeline
        private set
    lateinit var settings: AppSettings
        private set
    /** Perekam dataset dashcam (dijalankan oleh AdasService). */
    val recorder by lazy { DatasetRecorder(pipeline.ring, speed, pipeline.latestWorld) }

    /** Perekam sesi berkendara (frame + hasil) untuk replay & analisis PC (Fase 5). */
    val session by lazy { SessionRecorder(pipeline.ring, { pipeline.egoSpeedKmh }, pipeline.latestWorld) }

    /** Terapkan preferensi ke komponen yang sedang hidup. */
    fun applyPrefs(p: AppPrefs) {
        settings.update(p)
        recorder.enabled = p.recordDataset
        recorder.intervalMs = (p.recordIntervalS * 1000).toLong()
        recorder.minSpeedKmh = p.recordMinSpeedKmh
        recorder.smart = p.datasetSmart
        pipeline.setYoloModel(p.yoloModel)
        pipeline.cameraSource = p.cameraSource
        pipeline.coolMode = p.coolMode
        pipeline.nightCamera = p.nightCamera
        speed.configureObd(p.obdEnabled, p.obdAddress)
        nav.voiceEnabled = p.navVoice
        nav.externalEnabled = p.navExternal
    }

    /** Jalan peta OSM untuk 3D (v0.9) — cache di filesDir/maps. */
    val mapRoads by lazy { MapRoads(filesDir) }

    /** v1.7: cuaca Open-Meteo (efek hujan) — diperbarui dari loop MainActivity tiap ~2 s. */
    val weather by lazy { com.customadas.weather.WeatherMonitor() }

    /** v1.7: lampu mobil otomatis (malam / kamera gelap); dipakai di main thread. */
    val headlights by lazy { com.customadas.assist.Headlights() }

    /** Asisten v1.2 (batas kecepatan, mobil depan jalan, kejadian, istirahat, perjalanan); dijalankan AdasService. */
    val assist by lazy { com.customadas.assist.AssistCenter(this) }

    /** Navigasi gabungan OSM + Google Maps/Waze (v1.0); tick dijalankan AdasService. */
    val nav by lazy { NavigationManager(this, speed) }

    /** Sesi kalibrasi papan catur (dibuat saat wizard pertama dibuka). */
    val intrinsic by lazy { IntrinsicCalibrationSession(pipeline.ring) }

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
        calibration = CalibrationManager(this)
        speed = SpeedProvider(this)
        thermal = ThermalMonitor(this)
        pipeline = AdasPipeline(this, calibration, speed)
        applyPrefs(settings.current)
        Log.i(TAG, "CustomAdas ${BuildConfig.VERSION_NAME} siap (abi=${android.os.Build.SUPPORTED_ABIS.joinToString()})")
    }

    companion object {
        private const val TAG = "CustomAdas"
    }
}
