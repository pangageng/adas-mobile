package com.customadas.ui

import com.customadas.adas.AdasEngine
import com.customadas.assist.AssistState
import com.customadas.camera.FVisionCamera
import com.customadas.fusion.WorldState
import com.customadas.nav.NavState
import com.customadas.util.ThermalMonitor

/**
 * Snapshot status untuk HUD (dibuat di main thread ~10 Hz, BUKAN di hot path).
 * Immutable supaya Compose bisa membandingkan & recompose seperlunya.
 */
data class HudState(
    val speedKmh: Float = 0f,
    /** v1.7: "Hujan ringan" / "Hujan" / "Hujan lebat" di samping jam ("" = tidak hujan). */
    val weatherLabel: String = "",
    val gpsFix: Boolean = false,
    /** "OBD" / "GPS" / "MANUAL" / "-" */
    val speedSource: String = "-",
    /** Status ObdSpeedSource bila OBD diaktifkan, "" bila tidak. */
    val obdStatus: String = "",
    val ldwState: Int = 0,               // 0 normal, 1 kiri, 2 kanan, 3 keduanya
    val fcwState: Int = 0,               // 0 aman, 1 waspada, 2 kritis
    val leadDistanceM: Float = -1f,      // objek terdekat di lajur ego, -1 = tidak ada
    val leadRelSpeedKmh: Float = 0f,     // negatif = mendekat
    /** v1.3: posisi layar tag mobil depan (pecahan 0..1 view 3D, dari renderer); NaN = tidak tampil. */
    val leadFx: Float = Float.NaN,
    val leadFy: Float = Float.NaN,
    val objectCount: Int = 0,
    val adasState: AdasEngine.State = AdasEngine.State.NOT_INITIALIZED,
    val verifyResult: Int = 0,
    val adasError: String = "",
    val cameraStatus: FVisionCamera.Status = FVisionCamera.Status.IDLE,
    val cameraMessage: String = "",
    val yoloBackend: String = "NONE",
    val yoloModel: String = "",
    val yoloMs: Float = 0f,
    val preMs: Float = 0f,
    /** YOLO dijalankan tiap N frame (penjadwal adaptif); 0 = mati. */
    val yoloEvery: Int = 1,
    /** Jumlah frame dataset terekam; -1 = perekam mati. */
    val recCount: Int = -1,
    val recError: String = "",
    /** Frame sesi terekam; -1 = tidak merekam sesi. */
    val sessionFrames: Int = -1,
    /** "nama 123/456" saat replay, "" bila kamera asli. */
    val replayInfo: String = "",
    val adasMs: Float = 0f,
    val renderFps: Float = 0f,
    val pipelineFps: Float = 0f,
    val adasFps: Float = 0f,
    val yoloFps: Float = 0f,
    val cameraFps: Float = 0f,
    val tempC: Float = Float.NaN,
    /** ADAS Mobile: rincian panas/daya untuk Diagnostik (kosong di head unit). */
    val heatInfo: String = "",
    val thermalLevel: ThermalMonitor.Level = ThermalMonitor.Level.NORMAL,
    val demoMode: Boolean = false,
    val yoloEnabled: Boolean = true,
    val adasEnabled: Boolean = true,
    val showCamera: Boolean = false,
    /** v0.9: tema siang (terang) / malam (gelap). */
    val dayTheme: Boolean = false,
    /** v0.9: AppPrefs.VIEW_REAR / VIEW_TOP. */
    val viewMode: Int = 0,
    /** v0.9: panel peta OSM tampil. */
    val mapVisible: Boolean = false,
    /** v1.0: navigasi (null = tidak aktif); nilai jarak/ETA sudah dibulatkan agar recomposition jarang. */
    val nav: NavState? = null,
    /** v1.2: asisten (batas kecepatan, banner info, REC kejadian, perjalanan). */
    val assist: AssistState = AssistState()
) {
    companion object {
        /** Lebar setengah koridor lajur ego untuk memilih "lead vehicle" (meter). */
        private const val EGO_HALF_CORRIDOR_M = 1.6f

        /** Cari objek terdekat di depan, di dalam koridor ego. */
        fun leadOf(world: WorldState): Pair<Float, Float> {
            var best = -1f
            var rel = 0f
            val objs = world.objects
            for (i in objs.indices) {
                val o = objs[i]
                if (!o.isValid || o.distanceM <= 0f) continue
                if (o.classId == 6 || o.classId == 7) continue   // v1.9.2: lampu/rambu bukan kendaraan depan
                if (kotlin.math.abs(o.position.x) > EGO_HALF_CORRIDOR_M) continue
                if (best < 0f || o.distanceM < best) {
                    best = o.distanceM
                    rel = o.relativeSpeedKmh
                }
            }
            return best to rel
        }
    }
}
