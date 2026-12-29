package com.customadas.car

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager as CarNavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Maneuver as CarManeuver
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.customadas.CustomAdasApplication
import com.customadas.nav.Maneuver
import com.customadas.nav.NavState
import com.customadas.ui.ManeuverBitmap
import com.customadas.util.tr
import java.util.TimeZone

/**
 * Layar Android Auto: [NavigationTemplate] dengan tampilan jalan 3D di surface ([CarSurfaceRenderer]),
 * kartu belokan dari navigasi Lajur (OSM atau Google Maps/Waze), dan status ADAS bila tidak bernavigasi.
 *
 * Peringatan tabrakan/keluar lajur: suara dari HP (sudah lewat audio mobil) + efek di 3D (sorot merah mobil depan,
 * garis lajur berkedip). Teks status ikut berganti ("REM!") tanpa menutupi jalan; saat bernavigasi "REM!" dan
 * keluar lajur sebentar menggantikan kartu belokan. Peringatan diperiksa tiap [ALERT_TICK_MS], teks lain tiap detik.
 */
class AdasNavScreen(carContext: CarContext) : Screen(carContext), DefaultLifecycleObserver {

    private val app = carContext.applicationContext as CustomAdasApplication
    private val surface = CarSurfaceRenderer(carContext, app)
    private val handler = Handler(Looper.getMainLooper())
    private var lastKey = ""
    private var lastAlert = 0
    private var ticks = 0
    private var carNavStarted = false

    private val carNav: CarNavigationManager get() = carContext.getCarService(CarNavigationManager::class.java)

    private val tick = object : Runnable {
        override fun run() {
            val alert = alertKey()
            val full = ++ticks % FULL_EVERY == 0
            if (alert != lastAlert || full) {
                val key = stateKey()
                if (alert != lastAlert || key != lastKey) invalidate()
                lastAlert = alert; lastKey = key
            }
            if (full) syncCarNavigation()
            handler.postDelayed(this, ALERT_TICK_MS)
        }
    }

    init { lifecycle.addObserver(this) }

    override fun onCreate(owner: LifecycleOwner) {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surface)
        carNav.setNavigationManagerCallback(object : NavigationManagerCallback {
            override fun onStopNavigation() {
                app.nav.stopNavigation()
                invalidate()
            }
        })
    }

    override fun onStart(owner: LifecycleOwner) { handler.post(tick) }
    override fun onStop(owner: LifecycleOwner) { handler.removeCallbacks(tick) }

    override fun onDestroy(owner: LifecycleOwner) {
        handler.removeCallbacks(tick)
        if (carNavStarted) runCatching { carNav.navigationEnded() }
        carNavStarted = false
        runCatching { carNav.clearNavigationManagerCallback() }
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
        surface.release()
    }

    private fun activeNav(): NavState? = app.nav.state.get()?.takeIf { !it.arrived && it.instruction.isNotEmpty() }

    private fun syncCarNavigation() {
        val active = activeNav() != null
        if (active && !carNavStarted) {
            carNavStarted = runCatching { carNav.navigationStarted() }.isSuccess
        } else if (!active && carNavStarted) {
            runCatching { carNav.navigationEnded() }
            carNavStarted = false
        }
    }

    /** Kunci tampilan yang dibulatkan: template hanya dibangun ulang bila teks yang terlihat berubah. */
    private fun stateKey(): String {
        val n = activeNav()
        val w = app.pipeline.latestWorld.get()
        val speed = Math.round(app.speed.currentKmh)
        val dark = cameraDark()
        return if (n != null) {
            "N${n.maneuver}|${n.instruction}|${roundDist(n.distToManeuverM)}|${roundDist(n.remainingM)}|${n.etaEpochMs / 60000}|${surface.viewMode}"
        } else "A${w.fcwAlertState}|${w.ldwAlertState}|$speed|${leadDistance()}|$dark|${surface.viewMode}"
    }

    private fun alertKey(): Int {
        val w = app.pipeline.latestWorld.get()
        return w.fcwAlertState * 4 + w.ldwAlertState
    }

    /** Peringatan yang cukup penting untuk menggantikan kartu belokan ("jaga jarak" cukup lewat suara & 3D). */
    private fun urgentWhileNavigating(): Boolean {
        val w = app.pipeline.latestWorld.get()
        return w.fcwAlertState >= 2 || w.ldwAlertState != 0
    }

    private fun cameraDark() = app.settings.current.darkWarning && app.pipeline.cameraDark

    private fun leadDistance(): Int {
        val w = app.pipeline.latestWorld.get()
        var best = Float.MAX_VALUE
        for (o in w.objects) {
            if (o.classId == 6 || o.classId == 7) continue
            if (kotlin.math.abs(o.position.x) <= 1.6f && o.distanceM in 0f..best) best = o.distanceM
        }
        return if (best == Float.MAX_VALUE) -1 else Math.round(best)
    }

    override fun onGetTemplate(): Template {
        val strip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(if (surface.viewMode == 0) tr("Top view", "Tampak atas") else tr("Rear view", "Tampak belakang"))
                    .setOnClickListener { surface.viewMode = 1 - surface.viewMode; invalidate() }
                    .build()
            )
            .apply {
                if (activeNav() != null) addAction(
                    Action.Builder()
                        .setTitle(tr("End", "Akhiri"))
                        .setOnClickListener { app.nav.stopNavigation(); invalidate() }
                        .build()
                )
            }
            .build()

        val b = NavigationTemplate.Builder().setActionStrip(strip)
        val n = activeNav()
        if (n != null && !urgentWhileNavigating()) {
            val icon = CarIcon.Builder(IconCompat.createWithBitmap(ManeuverBitmap.get(n.maneuver, Color.WHITE))).build()
            val step = Step.Builder(n.instruction)
                .setManeuver(CarManeuver.Builder(carManeuver(n.maneuver)).setIcon(icon).build())
                .apply { if (n.roadName.isNotEmpty()) setRoad(n.roadName) }
                .build()
            val d = if (n.distToManeuverM.isNaN()) 0f else n.distToManeuverM
            b.setNavigationInfo(RoutingInfo.Builder().setCurrentStep(step, distance(d)).build())
            if (!n.remainingM.isNaN() && n.etaEpochMs > 0) {
                b.setDestinationTravelEstimate(
                    TravelEstimate.Builder(distance(n.remainingM), DateTimeWithZone.create(n.etaEpochMs, TimeZone.getDefault()))
                        .setRemainingTimeSeconds(((n.etaEpochMs - System.currentTimeMillis()) / 1000).coerceAtLeast(0))
                        .build()
                )
            }
        } else {
            val w = app.pipeline.latestWorld.get()
            val title = when {
                w.fcwAlertState >= 2 -> tr("BRAKE!", "REM!")
                w.fcwAlertState == 1 -> tr("Keep your distance", "Jaga jarak")
                w.ldwAlertState == 1 -> tr("Drifting left", "Keluar lajur kiri")
                w.ldwAlertState == 2 -> tr("Drifting right", "Keluar lajur kanan")
                cameraDark() -> tr("Camera too dark", "Kamera terlalu gelap")
                else -> tr("ADAS active", "ADAS aktif")
            }
            val lead = leadDistance()
            val text = buildString {
                append(Math.round(app.speed.currentKmh)).append(" km/h")
                if (lead >= 0) append(" · ").append(tr("car ahead ", "mobil depan ")).append(lead).append(" m")
            }
            b.setNavigationInfo(MessageInfo.Builder(title).setText(text).build())
        }
        return b.build()
    }

    private fun roundDist(m: Float): Int = when {
        m.isNaN() -> -1
        m < 100f -> (m / 10f).toInt() * 10
        m < 1000f -> (m / 50f).toInt() * 50
        else -> (m / 100f).toInt() * 100
    }

    private fun distance(m: Float): Distance =
        if (m >= 1000f) Distance.create(m / 1000.0, Distance.UNIT_KILOMETERS)
        else Distance.create(roundDist(m).coerceAtLeast(0).toDouble(), Distance.UNIT_METERS)

    private fun carManeuver(m: Maneuver): Int = when (m) {
        Maneuver.DEPART -> CarManeuver.TYPE_DEPART
        Maneuver.STRAIGHT -> CarManeuver.TYPE_STRAIGHT
        Maneuver.SLIGHT_LEFT -> CarManeuver.TYPE_TURN_SLIGHT_LEFT
        Maneuver.LEFT -> CarManeuver.TYPE_TURN_NORMAL_LEFT
        Maneuver.SHARP_LEFT -> CarManeuver.TYPE_TURN_SHARP_LEFT
        Maneuver.SLIGHT_RIGHT -> CarManeuver.TYPE_TURN_SLIGHT_RIGHT
        Maneuver.RIGHT -> CarManeuver.TYPE_TURN_NORMAL_RIGHT
        Maneuver.SHARP_RIGHT -> CarManeuver.TYPE_TURN_SHARP_RIGHT
        Maneuver.UTURN -> CarManeuver.TYPE_U_TURN_RIGHT     // Indonesia lajur kiri: putar balik ke kanan
        Maneuver.ROUNDABOUT -> CarManeuver.TYPE_ROUNDABOUT_ENTER_CW
        Maneuver.KEEP_LEFT -> CarManeuver.TYPE_KEEP_LEFT
        Maneuver.KEEP_RIGHT -> CarManeuver.TYPE_KEEP_RIGHT
        Maneuver.MERGE -> CarManeuver.TYPE_MERGE_SIDE_UNSPECIFIED
        Maneuver.ARRIVE -> CarManeuver.TYPE_DESTINATION
        Maneuver.UNKNOWN -> CarManeuver.TYPE_UNKNOWN
    }

    companion object {
        private const val ALERT_TICK_MS = 200L
        private const val FULL_EVERY = 5
    }
}
