package com.customadas.assist

import com.customadas.util.tr

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.customadas.CustomAdasApplication
import com.customadas.map.RoadGeometry
import com.customadas.service.AlertPolicy
import com.customadas.service.AlertSounder
import com.customadas.ui.HudState
import com.customadas.util.EventRecorder
import com.customadas.util.Voice
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Koordinator asisten (v1.2), dijalankan [com.customadas.service.AdasService] di main thread 10 Hz — di luar hot path.
 * Menggabungkan: nada/suara FCW-LDW ([AlertPolicy]), batas kecepatan OSM, "mobil depan sudah jalan", rekam kejadian,
 * pengingat istirahat, dan pelacak perjalanan. Semua logika keputusan ada di kelas murni paket ini (diuji JVM).
 */
class AssistCenter(private val app: CustomAdasApplication) {

    val state = AtomicReference(AssistState())
    val trips = TripStore(File(app.filesDir, "trips.jsonl"))
    val events = EventRecorder(
        app.pipeline.ring, { app.pipeline.egoSpeedKmh }, app.pipeline.latestWorld,
        paused = { app.thermal.level.lowPoly || app.pipeline.replay.isRunning || app.pipeline.demoMode }
    )

    private val handler = Handler(Looper.getMainLooper())
    private val sounder = AlertSounder()
    private var voice: Voice? = null
    private var running = false
    private var n = 0

    private val policy = AlertPolicy()
    private val limitTracker = SpeedLimitTracker()
    private val overspeed = OverspeedPolicy()
    private val lead = LeadDeparture()
    private val trigger = EventTrigger()
    private val fatigue = FatigueMonitor()
    private val trip = TripTracker()
    private val darkAlerter = DarkViewAlerter()
    private val lights = TrafficLightMonitor()
    private val cameraAlerter = SpeedCameraAlerter()
    private val engine = EngineMonitor()
    private val camDist = FloatArray(1)
    private val tollAlerter = TollGateAlerter()
    private val tollDist = FloatArray(1)
    private var leadFiredMs = Long.MIN_VALUE / 2
    private var prevFcw = 0
    private var prevLdw = 0
    private var bannerText = ""
    private var bannerKind = AssistState.BANNER_NONE
    private var bannerUntil = 0L
    @Volatile private var manualPending = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            try { update() } catch (e: Exception) { Log.w(TAG, "tick gagal: $e") }
            handler.postDelayed(this, PERIOD_MS)
        }
    }

    fun start(v: Voice) {
        if (running) return
        voice = v
        running = true
        sounder.start()
        policy.reset(); limitTracker.reset(); lead.reset(); trigger.reset(); app.crash.reset()
        lights.reset(); cameraAlerter.reset(); engine.reset()
        events.preS = app.settings.current.eventPreS
        events.postS = app.settings.current.eventPostS
        events.start()
        handler.post(tick)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
        trip.finish(System.currentTimeMillis())?.let { trips.add(it) }
        events.stop()
        sounder.stop()
        voice = null
        state.set(AssistState())
    }

    /** Tombol "Simpan kejadian" (thread apa saja). */
    fun manualEvent() { manualPending = true }

    private fun update() {
        val now = SystemClock.elapsedRealtime()
        val epoch = System.currentTimeMillis()
        val prefs = app.settings.current
        val p = app.pipeline
        val sp = app.speed
        val w = p.latestWorld.get()
        val ego = if (p.demoMode) w.egoSpeedKmh else p.egoSpeedKmh
        val fcw = w.fcwAlertState
        val ldw = w.ldwAlertState
        val fcwRose = fcw > prevFcw
        val ldwStarted = ldw != 0 && prevLdw == 0
        prevFcw = fcw; prevLdw = ldw
        n++

        // ---- 1. FCW / LDW: nada + suara ----
        val tone = policy.update(fcw, ldw, now)
        if (tone != AlertPolicy.Tone.NONE && prefs.alertSound) playAlert(tone, fcwRose, ldw, prefs.alertVoice)
        if (fcwRose && fcw == 2) trip.onFcwCritical() else if (fcwRose && fcw == 1) trip.onFcwCaution()
        if (ldwStarted) trip.onLdw()

        // ---- 2. batas kecepatan (2 Hz) ----
        if (prefs.speedLimit) {
            if (n % 5 == 0) updateLimit(ego, now)
            if (n % 20 == 0 && sp.hasLocation) {
                // jalan peta juga dibutuhkan saat app tidak tampil; unduh hanya bila peta diizinkan
                app.mapRoads.update(sp.lat, sp.lon, allowDownload = prefs.mapEnabled && !app.thermal.level.lowPoly)
            }
        } else limitTracker.reset()
        val limit = if (prefs.speedLimit) limitTracker.current else 0
        if (overspeed.update(ego, limit, prefs.speedTolerance, now) && prefs.alertSound && fcw == 0) {
            sounder.chime()
            if (prefs.alertVoice) voice?.speak(AlertPhrases.speedLimit(limit))
        }

        // ---- 3. mobil depan sudah jalan ----
        if (prefs.leadDeparture) {
            val (leadDist, _) = HudState.leadOf(w)
            if (lead.update(ego, leadDist, fcw, now)) {
                if (prefs.alertSound) { sounder.chime(); if (prefs.alertVoice) voice?.speak(AlertPhrases.LEAD_DEPARTED) }
                banner(AlertPhrases.LEAD_DEPARTED, AssistState.BANNER_LEAD, now, 4000L)
                leadFiredMs = now
            }
        }

        // ---- 3a. jalan rusak (ADAS Mobile: guncangan HP) ----
        val rough = app.roughRoad
        p.setRoadShake(rough.shaky(now))
        if (prefs.roughRoad && rough.update(ego, now) && fcw == 0) {
            if (prefs.alertSound) { sounder.soft(); if (prefs.alertVoice) voice?.speak(AlertPhrases.ROUGH_ROAD) }
            banner(AlertPhrases.ROUGH_ROAD, AssistState.BANNER_ENGINE, now, 5000L)
        }

        // ---- 3a'. kamera terlalu gelap (ADAS Mobile) ----
        val dark = prefs.darkWarning && p.cameraDark
        if (fcw == 0 && darkAlerter.update(dark, ego, now)) {
            if (prefs.alertSound) { sounder.chime(); if (prefs.alertVoice) voice?.speak(AlertPhrases.CAMERA_DARK) }
            banner(AlertPhrases.CAMERA_DARK, AssistState.BANNER_CAMERA, now, 8000L)
        }

        // ---- 3b. lampu lalu lintas (v1.9) ----
        if (prefs.greenLight || prefs.redLightWarning || prefs.longRedReminder) {
            val fresh = System.nanoTime() - p.lightNs < LIGHT_STALE_NS && !p.replay.isRunning
            val color = if (fresh) p.lightColor else TrafficLightColor.NONE
            when (lights.update(color, if (fresh) p.lightHeight else 0f, ego, prefs.redLightWarning, now, prefs.longRedReminder)) {
                // v1.9.3: merah sudah ±60 s → nada pelan saja (tanpa suara), banner singkat
                TrafficLightMonitor.Alert.LONG_RED -> if (fcw == 0) {
                    if (prefs.alertSound) sounder.soft()
                    banner(AlertPhrases.LONG_RED, AssistState.BANNER_LIGHT, now, 4000L)
                }
                TrafficLightMonitor.Alert.GREEN_GO -> if (prefs.greenLight && now - leadFiredMs > 5000L) {
                    if (prefs.alertSound) { sounder.chime(); if (prefs.alertVoice) voice?.speak(AlertPhrases.GREEN_LIGHT) }
                    banner(AlertPhrases.GREEN_LIGHT, AssistState.BANNER_LIGHT, now, 4000L)
                }
                TrafficLightMonitor.Alert.RED_AHEAD -> if (fcw == 0) {
                    if (prefs.alertSound) { sounder.chime(); if (prefs.alertVoice) voice?.speak(AlertPhrases.RED_LIGHT) }
                    banner(AlertPhrases.RED_LIGHT, AssistState.BANNER_ENGINE, now, 3000L)
                }
                TrafficLightMonitor.Alert.NONE -> Unit
            }
        } else lights.reset()

        // ---- 3c. kamera kecepatan OSM (v1.9, 2 Hz) ----
        if (prefs.speedCameras && n % 5 == 2 && sp.hasLocation && sp.hasBearing && ego >= SpeedCameraAlerter.MIN_KMH) {
            if (!prefs.speedLimit && n % 20 == 2) {
                app.mapRoads.update(sp.lat, sp.lon, allowDownload = prefs.mapEnabled && !app.thermal.level.lowPoly)
            }
            val cams = app.mapRoads.cameras.get()
            if (cams != null && cams.count > 0) {
                val i = SpeedCameraMatcher.ahead(cams,
                    RoadGeometry.eastM(sp.lon, cams.originLon, cams.originLat).toFloat(),
                    RoadGeometry.northM(sp.lat, cams.originLat).toFloat(), sp.bearingDeg, camDist)
                if (i >= 0 && cameraAlerter.update(cams.lat[i], cams.lon[i], camDist[0], ego, now) && fcw == 0) {
                    val text = AlertPhrases.speedCamera(camDist[0].toInt(), cams.maxKmh[i])
                    if (prefs.alertSound) { sounder.chime(); if (prefs.alertVoice) voice?.speak(text) }
                    banner(text, AssistState.BANNER_CAMERA, now, 6000L)
                }
            }
        }

        // ---- 3c'. gerbang tol OSM (v1.10, 2 Hz) ----
        if (prefs.tollGates && n % 5 == 3 && sp.hasLocation && sp.hasBearing && ego >= TollGateAlerter.MIN_KMH) {
            if (!prefs.speedLimit && !prefs.speedCameras && n % 20 == 3) {
                app.mapRoads.update(sp.lat, sp.lon, allowDownload = prefs.mapEnabled && !app.thermal.level.lowPoly)
            }
            val t = app.mapRoads.tolls.get()
            if (t != null && t.count > 0) {
                val i = SpeedCameraMatcher.ahead(t.x, t.y, t.count,
                    RoadGeometry.eastM(sp.lon, t.originLon, t.originLat).toFloat(),
                    RoadGeometry.northM(sp.lat, t.originLat).toFloat(), sp.bearingDeg, tollDist)
                if (i >= 0 && tollAlerter.update(t.lat[i], t.lon[i], tollDist[0], ego, now) && fcw == 0) {
                    val text = AlertPhrases.tollGate(tollDist[0].toInt(), t.name[i])
                    if (prefs.alertSound) { sounder.chime(); if (prefs.alertVoice) voice?.speak(text) }
                    banner(text, AssistState.BANNER_CAMERA, now, 6000L)
                }
            }
        }

        // ---- 3d. mesin dari OBD (v1.9, 1 Hz) ----
        if (prefs.engineAlerts && prefs.obdEnabled && n % 10 == 4) {
            val o = sp.obd
            val stale = android.os.SystemClock.elapsedRealtime() - o.engineUpdateMs > ENGINE_STALE_MS
            val a = engine.update(if (stale) Int.MIN_VALUE else o.coolantC, if (stale) -1 else o.rpm,
                if (stale) Float.NaN else o.voltage, o.dtcs, now)
            val text = when (a) {
                is EngineMonitor.Alert.Hot -> AlertPhrases.coolantHot(a.celsius)
                EngineMonitor.Alert.ChargingLow -> AlertPhrases.CHARGING_LOW
                EngineMonitor.Alert.BatteryLow -> AlertPhrases.BATTERY_LOW
                is EngineMonitor.Alert.Dtc -> AlertPhrases.checkEngine(a.code)
                null -> null
            }
            if (text != null && fcw == 0) {
                if (prefs.alertSound) { sounder.chime(); if (prefs.alertVoice) voice?.speak(text) }
                banner(text, AssistState.BANNER_ENGINE, now, 8000L)
            }
        }

        // ---- 4. rekam kejadian ----
        events.enabled = prefs.eventRec
        events.keep = prefs.eventKeep
        events.preS = prefs.eventPreS
        events.postS = prefs.eventPostS
        val fresh = p.demoMode || sp.source == "OBD" || sp.source == "GPS"
        val crashed = app.crash.consume() && prefs.crashRec && !p.demoMode && !p.replay.isRunning
        val reason = if (crashed) EventTrigger.Reason.CRASH
            else if (manualPending) { manualPending = false; EventTrigger.Reason.MANUAL }
            else trigger.update(ego, fresh, fcw, now)
        if (reason != null && prefs.eventRec) {
            val wasRecording = events.recording
            events.trigger(reason.tag)
            if (!wasRecording) trip.onEvent()
            if (reason == EventTrigger.Reason.CRASH) banner(tr("Impact detected, saving recording", "Benturan terdeteksi, rekaman disimpan"), AssistState.BANNER_EVENT, now, 5000L)
            if (reason == EventTrigger.Reason.MANUAL) banner(tr("Event saved", "Kejadian disimpan"), AssistState.BANNER_EVENT, now, 2500L)
        }

        // ---- 5. istirahat ----
        val rest = fatigue.update(ego, ldwStarted, fcw != 0, now)
        if (rest != FatigueMonitor.Alert.NONE && prefs.restReminder) {
            val text = if (rest == FatigueMonitor.Alert.TIME) AlertPhrases.restTime(fatigue.drivingMs) else AlertPhrases.REST_LDW
            if (prefs.alertSound) { sounder.chime(); if (prefs.alertVoice) voice?.speak(text) }
            banner(text, AssistState.BANNER_REST, now, 8000L)
            trip.onRest()
        }

        // ---- 7. perjalanan ----
        trip.update(ego, overspeed.over, now, epoch)?.let { trips.add(it); Log.i(TAG, "Perjalanan selesai: ${it.toJson()}") }

        if (now >= bannerUntil) { bannerText = ""; bannerKind = AssistState.BANNER_NONE }
        val s = AssistState(
            limitKmh = limit,
            overspeed = overspeed.over,
            banner = bannerText,
            bannerKind = bannerKind,
            recording = events.recording,
            cameraDark = dark,
            tripKm = if (trip.active) kotlin.math.round(trip.distanceM / 100f) / 10f else -1f,
            tripMin = (fatigue.drivingMs / 60_000L).toInt()
        )
        if (s != state.get()) state.set(s)
    }

    private fun updateLimit(ego: Float, now: Long) {
        val sp = app.speed
        // diam / tanpa arah GPS: pertahankan batas terakhir (arah GPS tidak andal di bawah 5 km/h)
        if (!sp.hasLocation || !sp.hasBearing || ego < 5f) return
        val seg = app.mapRoads.limits.get()
        val matched = if (seg == null) SpeedLimitMatcher.NO_MATCH else SpeedLimitMatcher.match(
            seg,
            RoadGeometry.eastM(sp.lon, seg.originLon, seg.originLat).toFloat(),
            RoadGeometry.northM(sp.lat, seg.originLat).toFloat(),
            sp.bearingDeg
        )
        limitTracker.update(matched, now)
    }

    private fun playAlert(t: AlertPolicy.Tone, fcwRose: Boolean, ldw: Int, useVoice: Boolean) {
        val v = voice
        when (t) {
            AlertPolicy.Tone.FCW_CRITICAL -> {
                sounder.play(t)                                  // nada instan, diulang 700 ms
                if (fcwRose && useVoice && v != null) v.speakUrgent(AlertPhrases.FCW_CRITICAL)
                else if (!useVoice) v?.stop()                    // perilaku v1.0: diamkan navigasi
            }
            // Waspada = lembut: nada pelan + suara biasa (tidak memotong navigasi). Nada keras & "Awas, rem!"
            // hanya untuk kritis.
            AlertPolicy.Tone.FCW_CAUTION -> {
                sounder.soft()
                if (useVoice && v != null) v.speak(AlertPhrases.FCW_CAUTION)
            }
            AlertPolicy.Tone.LDW ->
                if (!(useVoice && v != null && v.speakUrgent(AlertPhrases.ldw(ldw)))) sounder.play(t)
            AlertPolicy.Tone.NONE -> Unit
        }
    }

    private fun banner(text: String, kind: Int, now: Long, durMs: Long) {
        bannerText = text; bannerKind = kind; bannerUntil = now + durMs
    }

    private companion object {
        const val TAG = "AssistCenter"
        const val PERIOD_MS = 100L
        const val LIGHT_STALE_NS = 1_000_000_000L
        const val ENGINE_STALE_MS = 30_000L
    }
}
