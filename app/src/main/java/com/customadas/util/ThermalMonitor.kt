package com.customadas.util

import android.os.Handler
import android.os.Looper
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
 */
class ThermalMonitor(private val intervalMs: Long = 2000L) {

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
        var max = Float.NaN
        for (z in zones) {
            val raw = runCatching { z.readText().trim().toFloat() }.getOrNull() ?: continue
            // Kernel melaporkan mili-derajat (45000) atau derajat (45)
            val c = if (raw > 1000f) raw / 1000f else raw
            if (c in 0f..150f && (max.isNaN() || c > max)) max = c
        }
        tempC = max
        // ADAS Mobile: SoC HP biasa 60–75 °C saat kamera + YOLO + GPU jalan, dan Android sudah membatasi sendiri →
        // ambang digeser +[PHONE_OFFSET_C] (WARM 65 · HOT 75 · CRITICAL 85). Head unit tidak berubah.
        level = classify(if (com.customadas.BuildConfig.PHONE) max - PHONE_OFFSET_C else max, level)
        listener?.onThermal(max, level)
    }

    companion object {
        private const val TAG = "ThermalMonitor"
        const val ALERT_C = 55f

        const val HYSTERESIS_C = 2f
        const val PHONE_OFFSET_C = 10f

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
