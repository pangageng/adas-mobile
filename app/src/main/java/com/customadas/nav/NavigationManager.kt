package com.customadas.nav

import com.customadas.util.tr

import com.customadas.util.Voice
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.customadas.util.SpeedProvider
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Navigasi gabungan (v1.0): rute OSM bawaan (garis 3D + kartu + suara) digabung dengan petunjuk notifikasi
 * Google Maps / Waze (kartu + panah, dengan info macet). Aturan gabung: [NavMerge].
 *
 * Semua kerja (tick 5 Hz, unduh rute) di satu thread "Nav"; UI & renderer hanya membaca snapshot volatile/atomic.
 */
class NavigationManager(context: Context, private val speed: SpeedProvider) {

    private val exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "Nav").apply { isDaemon = true } }
    /** Unduhan rute di thread terpisah agar tick (HUD/suara) tidak macet saat jaringan lambat. */
    private val net = Executors.newSingleThreadExecutor { r -> Thread(r, "NavNet").apply { isDaemon = true } }
    private var tickFuture: ScheduledFuture<*>? = null
    private val appContext = context.applicationContext

    val places = PlaceStore(File(context.filesDir, "nav/places.json"))
    /** v1.2.2: tujuan aktif di disk → navigasi berlanjut setelah proses mati ([ActiveNav]). */
    private val activeFile = File(context.filesDir, "nav/active.json")

    /** Snapshot untuk HUD (null = tidak ada navigasi). */
    val state = AtomicReference<NavState?>(null)
    /** Rute OSM aktif (panel peta). */
    val route = AtomicReference<Route?>(null)
    /** Mesh garis rute untuk renderer 3D. */
    val routeMesh = AtomicReference<RouteMesh?>(null)
    /** Rentang segmen yang digambar [drawFromSeg, drawToSeg) + panah langkah berikutnya (-1 = tidak ada). */
    @Volatile var drawFromSeg = 0
    @Volatile var drawToSeg = 0
    @Volatile var nextArrow = -1
    @Volatile var dimRoute = false
    /** Geser garis rute (m, timur/utara) agar lewat di bawah ego; 0 saat keluar rute (> [SNAP_MAX_M]). */
    @Volatile var routeShiftE = 0f
    @Volatile var routeShiftN = 0f

    // preferensi (disetel MainActivity / service)
    @Volatile var voiceEnabled = true
    @Volatile var externalEnabled = true
    /** false saat termal HOT/CRITICAL: tidak hitung ulang rute (rute yang ada tetap dipandu). */
    @Volatile var allowNetwork = true

    @Volatile private var voice: Voice? = null
    private val planner = VoicePlanner()
    private val divergence = NavMerge.Divergence()

    // hanya diakses di thread Nav
    private var tracker: RouteTracker? = null
    private var dest: Place? = null
    private var lastRouteReqMs = 0L
    private var fetching = false
    private var arrivedAtMs = -1L
    private var transientStatus = ""
    private var transientUntilMs = 0L
    private var waitGpsSinceMs = -1L
    private var meshVersion = 0
    /** Tujuan dipulihkan dari disk: gagal unduh → coba lagi (bukan dibuang), tunggu GPS lebih lama. */
    private var restoring = false

    /** @param v suara bersama milik AdasService (v1.2; peringatan bisa memotong navigasi). */
    fun start(v: Voice) {
        voice = v
        if (tickFuture != null) return
        exec.execute { restoreActive() }
        tickFuture = exec.scheduleAtFixedRate({
            try { tick() } catch (e: Exception) { Log.w(TAG, "tick gagal: $e") }
        }, 200, TICK_MS, TimeUnit.MILLISECONDS)
    }

    fun shutdown() {
        tickFuture?.cancel(false); tickFuture = null
        voice = null           // dilepas oleh pemiliknya (AdasService)
    }

    /** Mulai navigasi OSM ke [to] (disimpan ke tujuan terakhir). */
    fun navigateTo(to: Place) {
        places.addRecent(to)
        exec.execute {
            dest = to
            restoring = false
            saveActive(to)
            tracker = null; route.set(null); routeMesh.set(null)
            planner.reset(); divergence.reset()
            arrivedAtMs = -1; waitGpsSinceMs = -1
            lastRouteReqMs = 0
            requestRoute(tr("Calculating route…", "Menghitung rute…"))
        }
    }

    fun stopNavigation() {
        exec.execute { clearRoute(); voice?.stop() }
    }

    /** Dipanggil saat FCW kritis berbunyi (thread apa saja). */
    fun silence() { voice?.stop() }

    val voiceLanguageOk get() = voice?.languageOk ?: true

    private fun clearRoute() {
        dest = null; tracker = null
        restoring = false
        runCatching { activeFile.delete() }
        route.set(null); routeMesh.set(null)
        drawFromSeg = 0; drawToSeg = 0; nextArrow = -1; dimRoute = false
        planner.reset(); divergence.reset()
        transientStatus = ""
    }

    /** Thread Nav. */
    private fun requestRoute(status: String) {
        val d = dest ?: return
        if (fetching) return
        if (!speed.hasLocation) {
            if (waitGpsSinceMs < 0) waitGpsSinceMs = SystemClock.elapsedRealtime()
            return
        }
        fetching = true
        lastRouteReqMs = SystemClock.elapsedRealtime()
        setTransient(status, 60_000)
        publish()
        val lat = speed.lat; val lon = speed.lon
        val bearing = if (speed.hasBearing) speed.bearingDeg else null
        net.execute {
            val r = RouteClient.fetch(lat, lon, bearing, d)
            exec.execute { applyRoute(d, r) }
        }
    }

    /** Thread Nav: pasang hasil unduhan rute. */
    private fun applyRoute(d: Place, r: Route?) {
        run {
            fetching = false
            if (dest !== d) return                     // dibatalkan / tujuan diganti
            if (r == null) {
                if (restoring && tracker == null) {          // head unit baru nyala: internet belum siap → coba lagi
                    setTransient(tr("Resuming navigation — waiting for internet…", "Melanjutkan navigasi — menunggu internet…"), REROUTE_MIN_MS)
                    return
                }
                setTransient(if (tracker == null) tr("Route calculation failed (check internet)", "Gagal menghitung rute (cek internet)") else tr("Can't recalculate route", "Tidak bisa hitung ulang rute"), 8000)
                if (tracker == null) { dest = null; runCatching { activeFile.delete() } }
                return
            }
            restoring = false
            tracker = RouteTracker(r)
            route.set(r)
            routeMesh.set(RouteGeometry.build(r, ++meshVersion))
            planner.reset()
            transientStatus = ""
            Log.i(TAG, "rute: ${r.size} titik, %.1f km, %d langkah".format(r.lengthM / 1000, r.steps.size))
        }
    }

    /** Thread Nav. */
    private fun saveActive(p: Place) {
        try {
            activeFile.parentFile?.mkdirs()
            val tmp = File(activeFile.path + ".tmp")
            tmp.writeText(ActiveNav.toJson(p, System.currentTimeMillis()))
            if (!tmp.renameTo(activeFile)) { activeFile.delete(); tmp.renameTo(activeFile) }
        } catch (e: Exception) { Log.w(TAG, "simpan tujuan gagal: $e") }
    }

    /** Thread Nav: lanjutkan navigasi yang terputus karena proses mati (sekali per proses). */
    private fun restoreActive() {
        if (dest != null) return
        val text = try { if (activeFile.exists()) activeFile.readText() else null } catch (_: Exception) { null }
        val p = ActiveNav.parse(text, System.currentTimeMillis())
        if (p == null) { if (text != null) runCatching { activeFile.delete() }; return }
        Log.i(TAG, "melanjutkan navigasi ke ${p.name}")
        dest = p; restoring = true
        tracker = null; route.set(null); routeMesh.set(null)
        planner.reset(); divergence.reset()
        arrivedAtMs = -1; waitGpsSinceMs = -1; lastRouteReqMs = 0
    }

    private fun setTransient(s: String, ms: Long) {
        transientStatus = s; transientUntilMs = SystemClock.elapsedRealtime() + ms
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        if (transientStatus.isNotEmpty() && now > transientUntilMs) transientStatus = ""
        // tujuan dipilih sebelum GPS fix → minta rute begitu ada lokasi (maks 2 menit menunggu)
        if (dest != null && tracker == null && !fetching) {
            if (speed.hasLocation) {
                // pemulihan yang gagal diunduh: coba lagi maks 1/20 s (permintaan pertama langsung)
                if (!restoring || lastRouteReqMs == 0L || now - lastRouteReqMs > REROUTE_MIN_MS) {
                    if (!restoring || allowNetwork) requestRoute(if (restoring) tr("Resuming navigation…", "Melanjutkan navigasi…") else tr("Calculating route…", "Menghitung rute…"))
                }
            } else {
                if (waitGpsSinceMs < 0) waitGpsSinceMs = now
                setTransient(if (restoring) tr("Resuming navigation — waiting for GPS…", "Melanjutkan navigasi — menunggu GPS…") else tr("Waiting for GPS…", "Menunggu GPS…"), 1000)
                val maxWait = if (restoring) RESTORE_GPS_WAIT_MS else GPS_WAIT_MS
                if (now - waitGpsSinceMs > maxWait) { clearRoute(); setTransient(tr("GPS not available", "GPS tidak tersedia"), 8000) }
            }
        }
        publish()
    }

    /** Thread Nav: hitung progres, suara, gabung sumber, terbitkan state. */
    private fun publish() {
        val now = SystemClock.elapsedRealtime()
        val ext = ExternalNavHub.latest.get()?.takeIf { externalEnabled && NavMerge.isFresh(it, now) }
        var internal: InternalNav? = null
        val t = tracker
        val d = dest
        if (t != null && d != null && speed.hasLocation) {
            val kmh = speed.speedKmh
            val p = t.update(speed.lat, speed.lon, kmh, now, if (speed.hasBearing) speed.bearingDeg else Float.NaN)
            val r = t.route
            drawFromSeg = p.segIndex
            val snap = p.lateralM <= SNAP_MAX_M
            routeShiftE = if (snap) p.offE.toFloat() else 0f
            routeShiftN = if (snap) p.offN.toFloat() else 0f
            drawToSeg = RouteGeometry.endSeg(r, p.segIndex, p.alongM, DRAW_AHEAD_M)
            // mobil sudah maju sejak fix GPS (1 Hz, terlambat) → petunjuk belok jangan ikut terlambat
            val fixAgeS = ((SystemClock.elapsedRealtimeNanos() - speed.fixRealtimeNs) / 1e9f).coerceIn(0f, 2f)
            val distToStepM = (p.distToStepM - kmh / 3.6 * fixAgeS).coerceAtLeast(0.0)
            val step = if (p.nextStep >= 0) r.steps[p.nextStep] else null
            nextArrow = if (step != null && distToStepM < ARROW_SHOW_M && p.nextStep < RouteGeometry.MAX_ARROWS) p.nextStep else -1

            if (p.offRoute && !fetching) {
                if (allowNetwork && now - lastRouteReqMs > REROUTE_MIN_MS) {
                    voiceSay(ext, tr("Recalculating route", "Menghitung ulang rute"))
                    requestRoute(tr("Recalculating route…", "Menghitung ulang rute…"))
                } else if (!allowNetwork) setTransient(tr("Can't recalculate route", "Tidak bisa hitung ulang rute"), 3000)
            }
            if (p.arrived && arrivedAtMs < 0) {
                arrivedAtMs = now
                voiceSay(ext, tr("You have arrived at your destination", "Anda telah tiba di tujuan"))
            }
            if (arrivedAtMs >= 0 && now - arrivedAtMs > ARRIVED_HOLD_MS) { clearRoute(); state.set(null); return }

            val etaMs = System.currentTimeMillis() + (t.remainingS() * 1000).toLong()
            internal = InternalNav(
                maneuver = if (p.arrived) Maneuver.ARRIVE else step?.maneuver ?: Maneuver.STRAIGHT,
                distToManeuverM = if (p.arrived) 0f else distToStepM.toFloat(),
                instruction = if (p.arrived) tr("Arrived at destination", "Tiba di tujuan") else step?.instruction ?: tr("Follow the route", "Ikuti rute"),
                roadName = step?.name.orEmpty(),
                etaEpochMs = etaMs,
                remainingM = p.remainingM.toFloat(),
                offRoute = p.offRoute,
                arrived = p.arrived,
                destination = d.name,
                status = transientStatus.ifEmpty { if (p.offRoute) tr("Off route", "Keluar rute") else "" },
                then = if (p.arrived) null else NavMerge.thenStep(r, p.nextStep),
                upcoming = if (p.arrived) emptyList() else NavMerge.upcoming(r, p.nextStep, distToStepM.toFloat())
            )
            // suara OSM hanya bila tidak ada pemandu eksternal (Google Maps/Waze bicara sendiri)
            if (ext == null && voiceEnabled && !p.arrived && step != null) {
                val stage = planner.next(p.nextStep, distToStepM.toFloat(), kmh)
                if (stage != 0) voice?.speak(VoicePlanner.phrase(stage, distToStepM.toFloat(), step.instruction))
            }
            dimRoute = divergence.update(step?.name, ext?.roadName, now)
        } else if (d != null) {
            // tujuan ada tapi rute belum siap (menghitung / menunggu GPS)
            internal = InternalNav(Maneuver.UNKNOWN, Float.NaN, transientStatus.ifEmpty { tr("Calculating route…", "Menghitung rute…") }, "", 0L,
                Float.NaN, false, false, d.name, transientStatus)
            dimRoute = false
        } else {
            dimRoute = false
        }
        var s = NavMerge.merge(internal, ext, dimRoute)
        if (s == null && transientStatus.isNotEmpty()) {
            // mis. "Gagal menghitung rute" setelah tujuan dibatalkan
            s = NavState(NavSource.OSM, Maneuver.UNKNOWN, Float.NaN, transientStatus, "", 0L, "", Float.NaN, null,
                false, false, false, false, "", transientStatus)
        }
        // hanya routeActive bila mesh benar-benar ada (status "menghitung" tidak menggambar garis)
        if (s != null && s.routeActive && tracker == null) s = s.copy(routeActive = false)
        state.set(s)
    }

    private fun voiceSay(ext: ExternalNav?, text: String) {
        if (ext == null && voiceEnabled) voice?.speak(text)
    }

    private companion object {
        const val TAG = "Navigation"
        const val TICK_MS = 200L
        const val DRAW_AHEAD_M = 800.0
        const val ARROW_SHOW_M = 400.0
        const val REROUTE_MIN_MS = 20_000L
        const val GPS_WAIT_MS = 120_000L
        /** Pemulihan setelah head unit nyala: GPS dingin bisa lama. */
        const val RESTORE_GPS_WAIT_MS = 600_000L
        const val ARRIVED_HOLD_MS = 15_000L
        /** Garis rute digeser ke bawah ego hanya bila menyimpang ≤ ini (GPS/lajur), bukan saat salah jalan. */
        const val SNAP_MAX_M = 12.0
    }
}
