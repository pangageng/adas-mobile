package com.customadas

import com.customadas.util.GroundFit
import com.customadas.util.tr

import android.Manifest
import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.os.Build
import android.view.Display
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.customadas.camera.CameraPreviewView
import com.customadas.camera.FVisionCamera
import com.customadas.fusion.WorldState
import com.customadas.weather.Weather
import com.customadas.weather.WeatherFx
import com.customadas.render.BirdEyeView
import com.customadas.render.RenderPalette
import com.customadas.service.AdasService
import com.customadas.ui.HUDOverlay
import com.customadas.ui.HudActions
import com.customadas.ui.HudState
import com.customadas.ui.HudPalette
import com.customadas.ui.animatedHudPalette
import com.customadas.ui.MapPanel
import com.customadas.ui.QuickDestUi
import com.customadas.ui.NavSheetRules
import com.customadas.ui.PausedPill
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import com.customadas.ui.NavSheet
import com.customadas.nav.GeoUri
import com.customadas.ui.LayoutMode
import com.customadas.ui.PipLayout
import com.customadas.util.EventRecorder
import com.customadas.render.BirdEyeRenderer
import com.customadas.nav.NavNotificationParser
import com.customadas.nav.Place
import com.customadas.nav.Route
import com.customadas.ui.MapPose
import com.customadas.ui.SessionUi
import com.customadas.ui.SettingsScreen
import com.customadas.util.SessionRecorder
import com.customadas.util.AppPrefs
import com.customadas.util.CalibrationManager
import com.customadas.util.SunCalc
import com.customadas.util.HeatPolicy
import com.customadas.util.ThermalMonitor
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * Entry point (Agent 1 + 5).
 *
 * Lapisan tampilan (bawah -> atas):
 *   1. [BirdEyeView]        GLSurfaceView ES 3.0 — visualisasi 3D
 *   2. [MapPanel]           peta OSM 2D di kiri (v0.9, opsional)
 *   3. [CameraPreviewView]  GLSurfaceView ES 2.0 media-overlay — preview kamera (PiP, opsional)
 *   4. HUD Compose          — kecepatan, peringatan, status, tombol
 *   4. SettingsScreen       — wizard kalibrasi (bila dibuka)
 *
 * Lifecycle (Fase 2): pipeline/GPS/termal/bunyi dimiliki [AdasService] (foreground service).
 * onStart memulai service; onStop menghentikannya KECUALI mode latar belakang aktif
 * (default: berhenti, agar kamera dilepas untuk app lain).
 */
class MainActivity : ComponentActivity() {

    private val app get() = application as CustomAdasApplication

    private lateinit var birdEye: BirdEyeView

    /** v1.1: teks pencarian dari tautan `geo:…?q=…` yang menunggu lembar navigasi dibuka. */
    private val pendingNavQuery = mutableStateOf<String?>(null)

    /** v1.1: app tampil sebagai kartu homescreen / jendela kecil di sesi proses ini → service tidak dihentikan di onStop. */

    /** v1.2.1: jendela freeform/split/PiP (kartu launcher TS10s = freeform). */
    private val multiWindow = mutableStateOf(false)

    private val calibListener = CalibrationManager.Listener { c ->
        birdEye.renderer.laneWidthM = c.laneWidthM
        birdEye.renderer.hfovDeg = c.hfovDeg
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            Log.i(TAG, "Izin: $result")
            // Service membaca ulang izin GPS di onStartCommand
            if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) AdasService.start(this)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // immersive diatur per tata letak (layar penuh saja) di setContent

        val pipeline = app.pipeline
        birdEye = BirdEyeView(this, pipeline.latestWorld)
        calibListener.onCalibrationChanged(app.calibration.current())
        birdEye.renderer.viewMode = app.settings.current.viewMode
        birdEye.renderer.navSource = app.nav
        multiWindow.value = isInMultiWindowMode
        // recreate (rotasi/ubah ukuran jendela) membawa intent lama → jangan mulai navigasi dua kali
        if (savedInstanceState == null) handleNavIntent(intent)

        setContent {
            var hud by remember { mutableStateOf(HudState()) }
            var sessionListKey by remember { mutableIntStateOf(0) }
            var showSettings by remember { mutableStateOf(false) }
            var settingsPaused by remember { mutableStateOf(false) }
            var showCamera by remember { mutableStateOf(false) }
            var laneWidth by remember { mutableStateOf(-1f) }
            var calibTarget by remember { mutableStateOf<GroundFit.Target?>(null) }   // v1.10: kalibrasi jarak (Pengaturan)
            var mapPose by remember { mutableStateOf(MapPose()) }
            var dayTheme by remember { mutableStateOf(false) }
            var sunNight by remember { mutableStateOf(false) }
            var rainLabel by remember { mutableStateOf("") }
            var showNav by remember { mutableStateOf(false) }
            var navRoute by remember { mutableStateOf<Route?>(null) }
            var placesTick by remember { mutableIntStateOf(0) }
            val navQuery = pendingNavQuery.value
            LaunchedEffect(navQuery) { if (navQuery != null) showNav = true }

            // Polling status ~10 Hz (main thread, di luar hot path)
            LaunchedEffect(Unit) {
                var n = 0
                var appliedLevel: ThermalMonitor.Level? = null
                var appliedFps = -1
                while (true) {
                    val level = app.thermal.level
                    if (level != appliedLevel) {
                        appliedLevel = level
                        birdEye.setLowPoly(level.lowPoly)
                    }
                    val cool = app.settings.current.coolMode
                    val fps = HeatPolicy.renderFps(level, BuildConfig.PHONE, cool)
                    if (fps != appliedFps) { appliedFps = fps; birdEye.setTargetFps(fps) }
                    // Layar 120 Hz percuma untuk 3D 15 fps
                    val hz = if (BuildConfig.PHONE && cool) 60f else 0f
                    if (window.attributes.preferredRefreshRate != hz)
                        window.attributes = window.attributes.apply { preferredRefreshRate = hz }
                    // ADAS Mobile: tampilan sudah di layar mobil & HP tidak disentuh → layar HP gelap, 3D HP berhenti
                    setPhoneDark(HeatPolicy.darkScreen(BuildConfig.PHONE, cool, AdasService.carVisible,
                        busy = showSettings || showNav || showCamera, idleMs = SystemClock.elapsedRealtime() - lastTouchMs))
                    // v0.9: pose ego untuk jalan peta 3D + panel peta (10 Hz)
                    val sp = app.speed
                    val prefs = app.settings.current
                    birdEye.renderer.setEgoPose(sp.lat, sp.lon, sp.bearingDeg, sp.gpsSpeedMs, sp.fixRealtimeNs, sp.yawDegS)
                    if (prefs.mapEnabled && sp.hasLocation) {
                        val np = MapPose(q5(sp.lat), q5(sp.lon), kotlin.math.round(sp.bearingDeg))
                        if (np != mapPose) mapPose = np
                    }
                    // v1.7: lampu mobil (malam matahari / kamera gelap / manual) — 10 Hz, hysteresis di Headlights
                    birdEye.renderer.headlightsOn = app.headlights.update(System.currentTimeMillis(), prefs.headlightMode,
                        sunNight, if (pipeline.demoMode) Float.NaN else pipeline.frameLuma)
                    // v1.9.2: warna lampu lalu lintas terbaca → lampu terdekat di 3D (basi > 1 s / replay = tidak diketahui)
                    birdEye.renderer.trafficLightColor =
                        if (System.nanoTime() - pipeline.lightNs < 1_000_000_000L &&
                            !pipeline.replay.isRunning) pipeline.lightColor else 0
                    // tema + jalan peta tiap ~2 s
                    if (n % 20 == 0) {
                        val nowMs = System.currentTimeMillis()
                        sunNight = !SunCalc.isDay(nowMs, sp.lat, sp.lon)
                        // v1.7: efek cuaca — otomatis dari cuaca internet (Open-Meteo), atau dipaksa di Pengaturan
                        val auto = prefs.weatherMode == Weather.MODE_AUTO
                        app.weather.update(sp.lat, sp.lon, sp.hasLocation, prefs.weatherEnabled && auto, nowMs)
                        val fx = if (!auto) Weather.manual(prefs.weatherMode)
                        else if (prefs.weatherEnabled) Weather.effects(app.weather.latest.get(), nowMs) else WeatherFx.NONE
                        birdEye.renderer.weatherFx = fx
                        rainLabel = fx.label
                        val day = when (prefs.themeMode) {
                            AppPrefs.THEME_DAY -> true
                            AppPrefs.THEME_NIGHT -> false
                            else -> SunCalc.isDay(System.currentTimeMillis(), sp.lat, sp.lon)
                        }
                        dayTheme = day
                        birdEye.renderer.palette = if (day) RenderPalette.DAY else RenderPalette.NIGHT
                        val hot = level == ThermalMonitor.Level.HOT || level == ThermalMonitor.Level.CRITICAL
                        if (prefs.mapEnabled) {
                            birdEye.renderer.mapSource = app.mapRoads.latest
                            app.mapRoads.update(sp.lat, sp.lon, allowDownload = !hot)
                        } else birdEye.renderer.mapSource = null
                        // v1.10: gerbang tol 3D memakai data peta yang sama (diunduh hanya bila peta / asisten aktif)
                        birdEye.renderer.roadSource = app.mapRoads.limits
                        birdEye.renderer.tollSource = if (prefs.tollGates) app.mapRoads.tolls else null
                    }
                    val world = pipeline.latestWorld.get()
                    hud = buildHud(world, showCamera, dayTheme).copy(weatherLabel = rainLabel)
                    navRoute = app.nav.route.get()
                    laneWidth = measureLaneWidth(world)
                    calibTarget = if (!showSettings) null else GroundFit.targetIndex(world.objects).let { i ->
                        if (i < 0) null else world.objects[i].let { o ->
                            fun r(v: Float) = Math.round(v * 1000f) / 1000f
                            GroundFit.Target(o.classId, r(o.bbox.left), r(o.bbox.top), r(o.bbox.right), r(o.bbox.bottom))
                        }
                    }
                    // Baris STATS tiap 5 s -> diparse scripts/benchmark.*
                    if (++n % 50 == 0) logStats(hud)
                    delay(if (phoneDark.value) 500 else 100)
                }
            }

            BoxWithConstraints(Modifier.fillMaxSize()) {
                AndroidView(factory = { birdEye }, modifier = Modifier.fillMaxSize())

                // v1.1: kartu homescreen / jendela kecil / display lain → tata letak ringkas
                val compact = LayoutMode.isCompact(maxWidth.value, maxHeight.value, onDefaultDisplay(), multiWindow.value)
                LaunchedEffect(compact) { onLayoutModeChanged(compact) }
                val showMap = hud.mapVisible && !compact

                // v0.9: panel peta OSM di kiri (disembunyikan saat termal HOT/CRITICAL); v1.3.1: lebar bisa diseret
                var mapFrac by remember { mutableStateOf(app.settings.current.mapWidthFrac) }
                var northUp by remember { mutableStateOf(app.settings.current.mapNorthUp) }
                val mapW = if (showMap) maxWidth * mapFrac else 0.dp
                val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
                // pusatkan 3D di area kanan panel peta (lens shift, tanpa mengubah ukuran surface GL)
                SideEffect {
                    birdEye.renderer.lensShiftX = if (showMap) mapFrac else 0f
                    birdEye.renderer.lensShiftY = if (compact) BirdEyeRenderer.LENS_SHIFT_Y_COMPACT else BirdEyeRenderer.LENS_SHIFT_Y
                }
                if (showMap) {
                    // v1.4 (F4): kartu tujuan cepat hanya saat tidak navigasi; jarak = garis lurus lokal (tanpa jaringan)
                    val quickSnap = remember(placesTick, showNav) { app.nav.places.snapshot }
                    MapPanel(
                        quick = if (hud.nav == null) QuickDestUi(
                            home = quickSnap.home, work = quickSnap.work,
                            onGo = { startNavigation(it, false) },
                            onSearch = { showNav = true }
                        ) else null,
                        pose = mapPose,
                        day = dayTheme,
                        palette = animatedHudPalette(dayTheme),
                        onHide = { setPrefs(app.settings.current.copy(mapEnabled = false)); hud = hud.copy(mapVisible = false) },
                        route = navRoute,
                        speedKmh = hud.speedKmh,
                        onResize = { dx -> mapFrac = (mapFrac + dx / widthPx).coerceIn(AppPrefs.MAP_W_MIN, AppPrefs.MAP_W_MAX) },
                        onResizeEnd = { setPrefs(app.settings.current.copy(mapWidthFrac = mapFrac)) },
                        northUp = northUp,
                        onToggleNorthUp = { northUp = !northUp; setPrefs(app.settings.current.copy(mapNorthUp = northUp)) },
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp)
                            .width(mapW - 12.dp)
                            .fillMaxHeight()
                    )
                }

                if (showCamera && !compact) {
                    val streaming = hud.cameraStatus == FVisionCamera.Status.STREAMING
                    // v1.2.2: kanan atas, lebar adaptif (dulu kiri bawah 480×270 dp → menutupi ego di layar 5:3 TS10s)
                    val pip = PipLayout.compute(maxWidth.value, maxHeight.value, mapW.value)
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(start = pip.left.dp, top = pip.top.dp)
                            .size(width = pip.width.dp, height = pip.height.dp)
                            .border(2.dp, Color(0xFF3FA9FF), RoundedCornerShape(6.dp))
                            .background(Color(0xFF05070A)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (streaming && app.pipeline.camera.hasNativePreview) {
                            AndroidView(factory = { CameraPreviewView(it) }, modifier = Modifier.fillMaxSize())
                        } else if (streaming) {
                            com.customadas.ui.CameraFeed(app.pipeline.ring, Modifier.fillMaxSize())
                        } else {
                            Text(tr("Camera not streaming yet", "Kamera belum streaming"), color = Color.White, fontSize = 18.sp)
                        }
                    }
                }

                HUDOverlay(
                    state = hud,
                    actions = HudActions(
                        onSettings = { showSettings = true },
                        onToggleDemo = { pipeline.demoMode = !pipeline.demoMode },
                        onToggleCamera = { showCamera = !showCamera },
                        onToggleYolo = { pipeline.yoloEnabled = !pipeline.yoloEnabled },
                        onToggleAdas = { pipeline.adasEnabled = !pipeline.adasEnabled },
                        onViewMode = { v ->
                            birdEye.renderer.viewMode = v
                            setPrefs(app.settings.current.copy(viewMode = v))
                            hud = hud.copy(viewMode = v)
                        },
                        onNavigate = { showNav = true },
                        onFullscreen = { openFullscreen() },
                        onSaveEvent = { app.assist.manualEvent() },
                        onStopNav = { app.nav.stopNavigation() },
                        onToggleMap = {
                            val p = app.settings.current
                            setPrefs(p.copy(mapEnabled = !p.mapEnabled))
                            hud = hud.copy(mapVisible = !p.mapEnabled && !app.thermal.level.lowPoly)
                        }
                    ),
                    contentStartPadding = mapW,
                    compact = compact
                )

                if (showNav) {
                    val snap = remember(placesTick, showNav) { app.nav.places.snapshot }
                    val waze = app.settings.current.navApp == AppPrefs.NAV_APP_WAZE
                    NavSheet(
                        pal = if (dayTheme) HudPalette.DAY else HudPalette.NIGHT,
                        speedKmh = hud.speedKmh,
                        places = snap,
                        lat = app.speed.lat,
                        lon = app.speed.lon,
                        externalLabel = if (waze) "Waze" else "Google Maps",
                        onExternalSearch = { text -> externalSearch(text) },
                        navigating = hud.nav != null,
                        initialQuery = navQuery ?: "",
                        onStart = { place, external -> startNavigation(place, external) },
                        onStop = { app.nav.stopNavigation() },
                        onSaveHome = { app.nav.places.setHome(Place(tr("Home", "Rumah"), "", app.speed.lat, app.speed.lon)); placesTick++ },
                        onSaveWork = { app.nav.places.setWork(Place(tr("Work", "Kantor"), "", app.speed.lat, app.speed.lon)); placesTick++ },
                        onClose = { showNav = false; pendingNavQuery.value = null }
                    )
                }

                if (showSettings) {
                    // v1.5 (G4): mobil mulai jalan (kecepatan nyata, bukan DEMO; ≥ 8 km/h, lepas < 5) → Pengaturan dilipat
                    // supaya HUD & peringatan terlihat; tetap tersusun (ukuran 0) sehingga draft tidak hilang.
                    NavSheetRules.moving(settingsPaused, pipeline.egoSpeedKmh).let { if (it != settingsPaused) settingsPaused = it }
                    if (settingsPaused) {
                        val kb = LocalSoftwareKeyboardController.current
                        val fm = LocalFocusManager.current
                        LaunchedEffect(Unit) { kb?.hide(); fm.clearFocus(force = true) }
                    }
                    Box(if (settingsPaused) Modifier.size(0.dp) else Modifier.fillMaxSize()) {
                    SettingsScreen(
                        initial = app.calibration.current(),
                        initialAdas = pipeline.adasConfig,
                        initialPrefs = app.settings.current,
                        intrinsic = app.intrinsic,
                        cameraStreaming = hud.cameraStatus == FVisionCamera.Status.STREAMING,
                        autoHorizon = pipeline.autoHorizon.estimate,
                        autoHorizonSamples = pipeline.autoHorizon.accepted,
                        session = SessionUi(
                            recording = app.session.isRecording,
                            frames = app.session.frames,
                            error = app.session.lastError.ifEmpty { pipeline.replay.error },
                            sessions = remember(sessionListKey) {
                                SessionRecorder.listSessions().map { it.name } +
                                    SessionRecorder.listSessions(EventRecorder.defaultRoot()).map { EVENT_PREFIX + it.name }
                            },
                            replaying = pipeline.replay.dir?.name,
                            replayPos = pipeline.replay.position,
                            replayTotal = pipeline.replay.total
                        ),
                        onToggleSessionRec = {
                            if (app.session.isRecording) app.session.stop() else app.session.start()
                            sessionListKey++
                        },
                        onReplay = { name ->
                            pipeline.demoMode = false
                            pipeline.setReplay(name?.let {
                                if (it.startsWith(EVENT_PREFIX)) java.io.File(EventRecorder.defaultRoot(), it.removePrefix(EVENT_PREFIX))
                                else java.io.File(SessionRecorder.defaultRoot(), it)
                            })
                        },
                        obdDevices = remember { com.customadas.util.ObdSpeedSource.pairedDevices() },
                        obdStatus = app.speed.obd.status.name + app.speed.obd.deviceName.let { if (it.isEmpty()) "" else " ($it)" },
                        obdStats = engineStats(),
                        liveLeadDistanceM = hud.leadDistanceM,
                        liveLaneWidthM = laneWidth,
                        liveTarget = calibTarget,
                        frameRing = pipeline.ring,
                        onSave = { cal, adasCfg, prefs ->
                            app.calibration.update(cal)
                            pipeline.updateAdasConfig(adasCfg)
                            // prefs tampilan (kamera/peta) bisa diubah dari HUD saat Pengaturan terbuka -> pertahankan
                            val cur = app.settings.current
                            app.applyPrefs(prefs.copy(viewMode = cur.viewMode, compactSeen = cur.compactSeen,
                                mapWidthFrac = cur.mapWidthFrac, mapNorthUp = cur.mapNorthUp))
                        },
                        onReset = { app.calibration.reset() },
                        trips = remember { app.assist.trips.list() },
                        eventsInfo = remember {
                            val n = SessionRecorder.listSessions(EventRecorder.defaultRoot()).size
                            tr("Saved: $n events.", "Tersimpan: $n kejadian.")
                        },
                        onClose = { showSettings = false },
                        day = dayTheme,
                        onDemo = { showSettings = false; pipeline.demoMode = true },
                        licenseText = if (hud.verifyResult == 1) tr("ADAS license valid", "ADAS lisensi valid") else ""
                    )
                    }
                    if (settingsPaused) {
                        PausedPill(
                            tr("Settings paused while driving", "Pengaturan dijeda saat berkendara"),
                            tr("Changes are kept — continue when stopped", "Perubahan disimpan sementara — lanjutkan saat berhenti"),
                            if (dayTheme) HudPalette.DAY else HudPalette.NIGHT,
                            Modifier.align(Alignment.BottomCenter).padding(bottom = 104.dp)
                        )
                    }
                }

                if (phoneDark.value) Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    Text(tr("Showing on the car screen · tap to wake", "Tampil di layar mobil · ketuk untuk menyalakan"),
                        color = Color(0xFF5A6472), fontSize = 16.sp)
                }
            }
        }

        requestMissingPermissions()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        multiWindow.value = isInMultiWindowMode
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNavIntent(intent)
    }

    /** v1.1: tautan lokasi `geo:` (WhatsApp, kontak, launcher) → koordinat langsung dinavigasi, teks → lembar cari. */
    private fun handleNavIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        when (val r = GeoUri.parse(intent.dataString)) {
            is GeoUri.Result.Coord -> {
                Log.i(TAG, "geo: navigasi ke ${r.place.name}")
                app.nav.navigateTo(r.place)
            }
            is GeoUri.Result.Query -> pendingNavQuery.value = r.text
            null -> Log.w(TAG, "URI geo tidak dikenali")
        }
    }

    private val phoneDark = mutableStateOf(false)
    private var lastTouchMs = 0L

    /** Hitam + kecerahan minimum (OLED hampir tanpa daya); kamera & deteksi tetap jalan. */
    private fun setPhoneDark(dark: Boolean) {
        if (dark == phoneDark.value) return
        phoneDark.value = dark
        birdEye.setPaused(dark)
        window.attributes = window.attributes.apply {
            screenBrightness = if (dark) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    /** Sentuhan pertama saat gelap hanya menyalakan layar, tidak menekan tombol di bawahnya. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastTouchMs = SystemClock.elapsedRealtime()
        if (phoneDark.value) { setPhoneDark(false); swallowTouch = true }
        if (swallowTouch) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) swallowTouch = false
            return true
        }
        return super.dispatchTouchEvent(ev)
    }
    private var swallowTouch = false

    override fun onStart() {
        super.onStart()
        lastTouchMs = SystemClock.elapsedRealtime()
        setPhoneDark(false)
        app.calibration.addListener(calibListener)
        AdasService.start(this)
        AdasService.uiVisible = true
        // v1.1: render 3D jalan selama terlihat (onStart..onStop), bukan hanya saat fokus: di multi-window Android 12
        // kartu homescreen bisa ter-pause saat jendela lain fokus padahal masih tampil.
        birdEye.onResume()
    }

    override fun onStop() {
        AdasService.uiVisible = false
        birdEye.onPause()
        app.calibration.removeListener(calibListener)
        // Rotasi/recreate juga lewat onStop — jangan hentikan service saat itu.
        // v1.1: kartu homescreen ikut stop saat app lain dibuka layar penuh → peringatan harus tetap jalan.
        val keep = app.settings.current.backgroundMode || shownCompact || isInMultiWindowMode || AdasService.carActive
        if (!isChangingConfigurations && !keep) AdasService.stop(this)
        super.onStop()
    }

    private fun onDefaultDisplay(): Boolean {
        val d = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
        return d == null || d.displayId == Display.DEFAULT_DISPLAY
    }

    /** v1.1: immersive hanya di layar penuh; kartu pertama kali → mode latar dinyalakan (sekali). */
    private fun onLayoutModeChanged(compact: Boolean) {
        Log.i(TAG, "Tata letak: " + if (compact) "KARTU" else "PENUH")
        WindowCompat.getInsetsController(window, window.decorView).apply {
            if (compact) show(WindowInsetsCompat.Type.systemBars())
            else {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
        if (!compact) return
        shownCompact = true                          // per proses: activity dibuat ulang saat pindah ke kartu
        val p = app.settings.current
        if (!p.compactSeen) app.applyPrefs(p.copy(compactSeen = true, backgroundMode = true))
    }

    /** v1.1: tombol ⛶ di kartu → buka app di layar utama (launcher bisa juga menangani ketukan kartu sendiri). */
    private fun openFullscreen() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
        try {
            startActivity(i, opts.toBundle())
        } catch (e: Exception) {
            Log.w(TAG, "Buka layar penuh gagal: $e")
            Toast.makeText(this, tr("Open the app from the app menu for full screen", "Buka app dari menu aplikasi untuk layar penuh"), Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Mulai navigasi OSM; bila [external], buka juga Google Maps/Waze ke tujuan yang sama (petunjuk + info macet
     * dari sana, garis biru tetap dari OSM). Setelah ~5 s app dicoba dibawa kembali ke depan.
     */
    private fun startNavigation(place: Place, external: Boolean) {
        app.nav.navigateTo(place)
        if (!external) return
        val waze = app.settings.current.navApp == AppPrefs.NAV_APP_WAZE
        val ll = String.format(java.util.Locale.US, "%.6f,%.6f", place.lat, place.lon)
        val intent = if (waze) {
            Intent(Intent.ACTION_VIEW, Uri.parse("waze://?ll=$ll&navigate=yes")).setPackage(NavNotificationParser.PKG_WAZE)
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$ll&mode=d")).setPackage(NavNotificationParser.PKG_GMAPS)
        }
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Toast.makeText(this, tr("Come back to ${BuildConfig.APP_NAME} after ${if (waze) "Waze" else "Google Maps"} navigation starts", "Kembali ke ${BuildConfig.APP_NAME} setelah navigasi ${if (waze) "Waze" else "Google Maps"} dimulai"), Toast.LENGTH_LONG).show()
            window.decorView.postDelayed({
                try {
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                } catch (e: Exception) { Log.w(TAG, "kembali ke depan gagal: $e") }
            }, 5000)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, tr("${if (waze) "Waze" else "Google Maps"} is not installed — OSM navigation only", "${if (waze) "Waze" else "Google Maps"} tidak terpasang — navigasi OSM saja"), Toast.LENGTH_LONG).show()
        }
    }

    /**
     * v1.5: tujuan tidak ada di OSM → serahkan teks pencarian ke Google Maps / Waze (dipicu tombol pengguna).
     * Navigasi OSM Lajur tidak berjalan; kartu belokan memakai petunjuk notifikasi app itu (bila diizinkan).
     */
    private fun externalSearch(text: String) {
        val waze = app.settings.current.navApp == AppPrefs.NAV_APP_WAZE
        val enc = Uri.encode(text)
        val intent = if (waze) {
            Intent(Intent.ACTION_VIEW, Uri.parse("waze://?q=$enc&navigate=yes")).setPackage(NavNotificationParser.PKG_WAZE)
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$enc&mode=d")).setPackage(NavNotificationParser.PKG_GMAPS)
        }
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, tr("${if (waze) "Waze" else "Google Maps"} is not installed", "${if (waze) "Waze" else "Google Maps"} tidak terpasang"), Toast.LENGTH_LONG).show()
        }
    }

    /** Simpan prefs tampilan saja (tanpa efek samping applyPrefs seperti OBD/YOLO). */
    private fun setPrefs(p: AppPrefs) = app.settings.update(p)

    /** v1.9: data mesin OBD untuk Pengaturan (kosong bila belum ada data); batas peringatan = [EngineMonitor]. */
    private fun engineStats(): List<com.customadas.ui.ObdStat> {
        val o = app.speed.obd
        val out = ArrayList<com.customadas.ui.ObdStat>(4)
        if (o.coolantC != Int.MIN_VALUE) out.add(com.customadas.ui.ObdStat(tr("Coolant", "Suhu mesin"), "${o.coolantC} °C",
            o.coolantC >= com.customadas.assist.EngineMonitor.HOT_C))
        if (o.rpm >= 0) out.add(com.customadas.ui.ObdStat("RPM", o.rpm.toString()))
        if (!o.voltage.isNaN()) {
            val running = o.rpm >= com.customadas.assist.EngineMonitor.RUN_RPM
            val low = if (running) o.voltage < com.customadas.assist.EngineMonitor.CHARGE_MIN_V
                      else o.voltage < com.customadas.assist.EngineMonitor.BATTERY_MIN_V
            out.add(com.customadas.ui.ObdStat(tr("Battery", "Aki"), com.customadas.util.fmt("%.1f V", o.voltage), low))
        }
        o.dtcs?.let { out.add(com.customadas.ui.ObdStat(tr("Fault codes", "Kode kerusakan"),
            if (it.isEmpty()) tr("None", "Tidak ada") else it.joinToString(" "), it.isNotEmpty())) }
        return out
    }

    /** Bulatkan koordinat ke 1e-5° (~1 m) supaya panel peta tidak di-recompose oleh derau GPS. */
    private fun q5(v: Double): Double = kotlin.math.round(v * 1e5) / 1e5

    private fun buildHud(world: WorldState, showCamera: Boolean, dayTheme: Boolean): HudState {
        val p = app.pipeline
        val prefs = app.settings.current
        val (leadDist, leadRel) = HudState.leadOf(world)
        return HudState(
            speedKmh = q(if (p.demoMode) world.egoSpeedKmh else p.egoSpeedKmh),
            speedSource = if (p.replay.isRunning) "REPLAY" else app.speed.source,
            gpsFix = app.speed.hasFix,
            obdStatus = if (app.settings.current.obdEnabled) app.speed.obd.status.name else "",
            ldwState = world.ldwAlertState,
            fcwState = world.fcwAlertState,
            leadDistanceM = q(leadDist),
            leadRelSpeedKmh = q(leadRel),
            // v1.3: dibulatkan 1/400 layar (±3 px) → recomposition hanya bila tag benar-benar bergeser
            leadFx = qf(birdEye.renderer.leadFx),
            leadFy = qf(birdEye.renderer.leadFy),
            objectCount = world.objects.size,
            adasState = p.adas.state,
            verifyResult = p.adas.verifyResult,
            adasError = p.adas.lastError,
            cameraStatus = p.camera.status,
            cameraMessage = p.camera.message,
            yoloBackend = if (p.yolo.isReady) "${p.yolo.backend.name}/${p.yolo.preprocessBackend}" else "NONE",
            yoloModel = p.yolo.modelName,
            yoloMs = q(p.yolo.lastInferenceMs),
            preMs = q(p.yolo.lastPreprocessMs),
            yoloEvery = p.yoloScheduler.every,
            recCount = if (app.settings.current.recordDataset) app.recorder.savedCount else -1,
            recError = app.recorder.lastError,
            sessionFrames = if (app.session.isRecording) app.session.frames else -1,
            replayInfo = p.replay.dir?.let { "${it.name} ${p.replay.position}/${p.replay.total}" } ?: "",
            adasMs = q(p.lastAdasMs),
            renderFps = q(birdEye.renderer.fps.fps),
            pipelineFps = q(p.pipelineFps.fps),
            adasFps = q(p.adasFps.fps),
            yoloFps = q(p.yoloFps.fps),
            cameraFps = q(p.camera.fps.fps),
            tempC = q(app.thermal.tempC),
            heatInfo = app.thermal.info,
            thermalLevel = app.thermal.level,
            demoMode = p.demoMode,
            yoloEnabled = p.yoloEnabled,
            adasEnabled = p.adasEnabled,
            showCamera = showCamera,
            dayTheme = dayTheme,
            viewMode = prefs.viewMode,
            mapVisible = prefs.mapEnabled && !app.thermal.level.lowPoly,
            assist = app.assist.state.get(),
            nav = app.nav.state.get()?.let { n ->
                // dibulatkan: jarak 10 m, sisa 100 m, ETA per menit -> HUD tidak recompose tiap tick
                n.copy(
                    distToManeuverM = if (n.distToManeuverM.isNaN()) n.distToManeuverM else kotlin.math.round(n.distToManeuverM / 10f) * 10f,
                    remainingM = if (n.remainingM.isNaN()) n.remainingM else kotlin.math.round(n.remainingM / 100f) * 100f,
                    etaEpochMs = n.etaEpochMs / 60_000L * 60_000L
                )
            }
        )
    }

    /** Bulatkan pecahan layar ke 1/400 (NaN tetap NaN). */
    private fun qf(v: Float): Float = if (v.isNaN()) v else kotlin.math.round(v * 400f) / 400f

    /**
     * Bulatkan ke bilangan bulat (HUD menampilkan %.0f). v0.8: tanpa ini HudState hampir selalu berbeda tiap
     * poll 100 ms (ms/fps mentah) -> seluruh konten setContent di-recompose 10x/detik di main thread.
     */
    private fun q(v: Float): Float = if (v.isNaN()) v else kotlin.math.round(v)

    private fun logStats(h: HudState) {
        Log.i(
            TAG,
            String.format(
                java.util.Locale.US,
                "STATS render=%.1f pipe=%.1f adas=%.1f yolo=%.1f cam=%.1f yoloMs=%.1f preMs=%.1f adasMs=%.1f temp=%.1f level=%s obj=%d backend=%s demo=%b stopgo=%d lead=%.1f limit=%d map=%d",
                h.renderFps, h.pipelineFps, h.adasFps, h.yoloFps, h.cameraFps, h.yoloMs, h.preMs, h.adasMs,
                h.tempC, h.thermalLevel, h.objectCount, h.yoloBackend, h.demoMode,
                app.pipeline.adas.stopGo, h.leadDistanceM, h.assist.limitKmh, birdEye.renderer.mapState
            )
        )
    }

    /** Lebar lajur (m) dari titik lajur kiri/kanan terdekat (bird's-eye), -1 bila tidak ada. */
    private fun measureLaneWidth(world: WorldState): Float {
        val l = world.leftLanePoints
        val r = world.rightLanePoints
        if (l.size < 2 || r.size < 2) return -1f
        val li = nearestIndex(l)
        val ri = nearestIndex(r)
        if (abs(l[li + 1] - r[ri + 1]) > 3f) return -1f
        val w = r[ri] - l[li]
        return if (w > 0f) w else -1f
    }

    /** Indeks (genap) titik lajur yang jaraknya paling dekat ke 6 m di depan. */
    private fun nearestIndex(pts: FloatArray): Int {
        var best = 0
        var bestErr = Float.MAX_VALUE
        var i = 0
        while (i + 1 < pts.size) {
            val err = abs(pts[i + 1] - LANE_PROBE_Y_M)
            if (err < bestErr) {
                bestErr = err
                best = i
            }
            i += 2
        }
        return best
    }

    private fun requestMissingPermissions() {
        val wanted = arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.CAMERA
        )
        val missing = wanted.filterNot { hasPermission(it) }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    private fun hasPermission(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "CustomAdas"
        private const val LANE_PROBE_Y_M = 6f
        /** v1.2: entri replay dari folder kejadian (bukan sesi). */
        private const val EVENT_PREFIX = "kejadian/"
        /** Pernah tampil kompak (kartu) di proses ini — per proses, karena activity dibuat ulang saat masuk kartu. */
        @Volatile private var shownCompact = false
    }
}
