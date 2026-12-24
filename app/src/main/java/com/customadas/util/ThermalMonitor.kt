package com.customadas.util

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.io.File

/**
 * Monitor suhu SoC dari /sys/class/thermal (UIS7862) + kebijakan throttling.
 *
 * Level (render v0.8: data baru hanya ~15 Hz, GPU dibagi dengan YOLO):
 *   NORMAL   < 55 °C : YOLO tiap frame terjadwal, render 20 FPS
 *   WARM     55–65 °C: YOLO tiap 2 siklus, render 20 FPS
 *   HOT      65–75 °C: YOLO tiap 4 siklus, render low-poly 15 FPS
 *   CRITICAL > 75 °C : YOLO mati, ADAS vendor saja, render 10 FPS
 * Hysteresis [HYSTERESIS_C]: naik level langsung, turun hanya bila suhu < ambang − 2 °C
 * (tanpa ini level berkedip tiap 2 s saat suhu parkir ~55 °C).
 *
 * HP (flavor phone) memakai [HeatPolicy]: headroom + status termal Android + suhu baterai, bukan /sys.
 * [tempC] di HP = suhu baterai.
 */
class ThermalMonitor(private val context: Context, private val intervalMs: Long = 2000L) {

    enum class Level(val yoloEvery: Int, val renderFps: Int, val lowPoly: Boolean) {
        NORMAL(1, 20, false),
        WARM(2, 20, false),
        // ADAS Mobile: bentuk 3D (mobil, motor, orang, sepeda, truk) tetap utuh saat HOT; kotak hanya saat CRITICAL
        HOT(4, 15, !com.customadas.BuildConfig.PHONE),
        CRITICAL(0, 10, true)
    }

    fun interface Listener {
        fun onThermal(tempC: Float, level: Level)
    }

    @Volatile var tempC: Float = Float.NaN
        private set
    @Volatile var level: Level = Level.NORMAL
        private set

    private var listener: Listener? = null
    private val handler = Handler(Looper.getMainLooper())
    private var zones: List<File> = emptyList()
    private var running = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            sample()
            handler.postDelayed(this, intervalMs)
        }
    }

    fun start(listener: Listener?) {
        this.listener = listener
        zones = discoverZones()
        Log.i(TAG, "Thermal zones: ${zones.map { it.parentFile?.name }}")
        running = true
        handler.post(tick)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
    }

    private fun discoverZones(): List<File> {
        val base = File("/sys/class/thermal")
        val dirs = base.listFiles { f -> f.name.startsWith("thermal_zone") } ?: return emptyList()
        // Prioritaskan zona CPU/SoC; fallback semua zona yang terbaca
        val preferred = dirs.filter { d ->
            val type = runCatching { File(d, "type").readText().trim().lowercase() }.getOrDefault("")
            type.contains("cpu") || type.contains("soc") || type.contains("board") || type.contains("gpu")
        }
        return (preferred.ifEmpty { dirs.toList() }).map { File(it, "temp") }.filter { it.canRead() }
    }

    private fun sample() {
        if (com.customadas.BuildConfig.PHONE) { samplePhone(); return }
        var max = Float.NaN
        for (z in zones) {
            val raw = runCatching { z.readText().trim().toFloat() }.getOrNull() ?: continue
            // Kernel melaporkan mili-derajat (45000) atau derajat (45)
            val c = if (raw > 1000f) raw / 1000f else raw
            if (c in 0f..150f && (max.isNaN() || c > max)) max = c
        }
        tempC = max
        level = classify(max, level)
        listener?.onThermal(max, level)
    }

    private val power by lazy { context.getSystemService(Context.POWER_SERVICE) as PowerManager }
    private val battery by lazy { context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager }
    /** HP: ringkasan untuk layar Diagnostik (headroom, status, arus baterai, mengecas). */
    @Volatile var info = ""
        private set
    private val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
    private var headroom = Float.NaN
    private var headroomMs = 0L
    private var hotSinceMs = 0L   // terakhir kali sinyal masih setinggi level sekarang

    /** HP: level dari sinyal Android; naik langsung, turun setelah [HeatPolicy.COOL_DOWN_MS]. */
    private fun samplePhone() {
        val now = SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT >= 30 && (headroomMs == 0L || now - headroomMs >= HEADROOM_MS)) {
            headroomMs = now
            headroom = runCatching { power.getThermalHeadroom(HEADROOM_FORECAST_S) }.getOrDefault(Float.NaN)
        }
        val status = if (Build.VERSION.SDK_INT >= 29) runCatching { power.currentThermalStatus }.getOrDefault(0) else 0
        // siaran "sticky": tanpa receiver, hanya membaca nilai terakhir
        val raw = runCatching { context.registerReceiver(null, batteryFilter) }.getOrNull()
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val batt = if (raw == Int.MIN_VALUE) Float.NaN else raw / 10f
        tempC = batt
        val charging = runCatching { battery.isCharging }.getOrDefault(false)
        val ua = runCatching { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) }.getOrDefault(Int.MIN_VALUE)
        info = "headroom " + (if (headroom.isNaN()) "-" else String.format(java.util.Locale.US, "%.2f", headroom)) +
            " · status $status" + (if (ua == Int.MIN_VALUE) "" else " · ${ua / 1000} mA") + (if (charging) tr(" · charging", " · mengecas") else "")
        val target = HeatPolicy.classify(headroom, status, batt)
        // Suhu baterai baru dianggap turun setelah 1 °C di bawah ambang
        val stay = maxOf(target, HeatPolicy.classify(headroom, status, batt + HeatPolicy.BATT_HYSTERESIS_C))
        if (target > level) { level = target; hotSinceMs = now }
        else if (stay >= level) hotSinceMs = now
        else if (now - hotSinceMs >= HeatPolicy.COOL_DOWN_MS) { level = stay; hotSinceMs = now }
        if (now - lastLogMs >= 30_000L) {
            lastLogMs = now
            Log.i(TAG, "HP: headroom=$headroom baterai=$batt °C level=$level $info")
        }
        listener?.onThermal(batt, level)
    }
    private var lastLogMs = 0L

    companion object {
        private const val TAG = "ThermalMonitor"
        const val ALERT_C = 55f

        const val HYSTERESIS_C = 2f
        /** getThermalHeadroom lebih sering dari tiap 10 s bisa mengembalikan NaN. */
        private const val HEADROOM_MS = 10_000L
        private const val HEADROOM_FORECAST_S = 10

        fun classify(c: Float): Level = when {
            c.isNaN() -> Level.NORMAL
            c >= 75f -> Level.CRITICAL
            c >= 65f -> Level.HOT
            c >= ALERT_C -> Level.WARM
            else -> Level.NORMAL
        }

        /** Dengan hysteresis: level lebih tinggi dipakai langsung; turun hanya bila c + [HYSTERESIS_C] juga turun. */
        fun classify(c: Float, prev: Level): Level {
            if (c.isNaN()) return prev
            val up = classify(c)
            if (up.ordinal >= prev.ordinal) return up
            val down = classify(c + HYSTERESIS_C)
            return if (down.ordinal < prev.ordinal) down else prev
        }
    }
}
