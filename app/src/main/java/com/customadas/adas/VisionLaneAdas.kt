package com.customadas.adas

import com.customadas.util.Calibration

/**
 * ADAS lajur tanpa pustaka vendor (ADAS Mobile): [LaneDetector] + [LaneDeparture] → [AdasResult]
 * dengan format yang sama seperti libAdasLib, sehingga PerceptionFusion, tampilan 3D, horizon otomatis,
 * suara LDW, dan perekam sesi bekerja tanpa diubah. FCW tetap dari YOLO + Kalman (TTC) di fusion.
 *
 * Dipanggil dari thread worker pipeline (sama seperti [AdasEngine.process]); dibatasi ~12 Hz.
 */
class VisionLaneAdas(width: Int = 1280, height: Int = 720) {

    private val detector = LaneDetector(width, height)
    private val departure = LaneDeparture()
    private var cal = Calibration()
    private var lastMs = 0L

    @Volatile var lastMsTaken = 0f
        private set

    fun configure(c: Calibration) {
        cal = c
        detector.configure(c.horizonY, c.horizonX, c.cameraHeightM)
        departure.reset()
    }

    /**
     * @return hasil baru, atau null bila belum waktunya (throttle) / frame tidak lengkap.
     */
    fun process(i420: ByteArray, speedKmh: Float, cfg: AdasConfig, nowMs: Long = System.currentTimeMillis()): AdasResult? {
        if (nowMs - lastMs < MIN_INTERVAL_MS) return null
        lastMs = nowMs
        val t0 = System.nanoTime()
        detector.process(i420)
        // 0 = "Selalu" di Pengaturan; tetap ada lantai kecil agar parkir/merayap tidak berbunyi
        val minKmh = maxOf(cfg.ldwMinVelocity.toFloat(), LaneDeparture.FLOOR_KMH)
        val state = if (cfg.isLdwEnable == 0) 0 else departure.update(
            detector.leftX, detector.rightX, speedKmh, minKmh,
            cal.vehicleWidthM, cal.lateralOffsetM, cfg.ldwSensitivity, nowMs
        )
        val ms = (System.nanoTime() - t0) / 1_000_000f
        lastMsTaken = ms
        return AdasResult(
            ldw = LdwInfo(state, detector.left, detector.right),
            fcw = FcwInfo.EMPTY,
            verifyResult = 0,
            processReturn = detector.candidates,
            processTimeMs = ms,
            timestampNs = System.nanoTime()
        )
    }

    companion object {
        const val MIN_INTERVAL_MS = 80L
    }
}
