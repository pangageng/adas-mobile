package com.customadas.fusion

/**
 * Bank filter Kalman 1-D model kecepatan-konstan (CV) untuk banyak track — Fase 4.
 *
 * State per slot: [posisi, kecepatan], kovarians simetris 2x2 (p00, p01, p11).
 * Noise proses: percepatan acak berdeviasi [accelSigma] (model white-noise acceleration):
 *   Q = a²·[dt⁴/4, dt³/2; dt³/2, dt²]
 * Deteksi manuver: bila NIS (inovasi² / S) > [NIS_MANEUVER], skala Q dinaikkan x[MANEUVER_BOOST]
 * (maks [MAX_Q_SCALE]) agar pengereman mendadak cepat terkejar; kembali turun x[Q_DECAY] per update.
 * Parameter dituning lewat simulasi Monte-Carlo (noise monokular 0.5 m + 6%·jarak, 12 Hz).
 * Semua state di array primitif pre-allocated -> TANPA alokasi per frame.
 * Dipakai PerceptionFusion untuk sumbu maju (y) & lateral (x) secara terpisah.
 */
class KalmanCvBank(capacity: Int, private val accelSigma: Float) {

    val pos = FloatArray(capacity)
    val vel = FloatArray(capacity)
    private val p00 = FloatArray(capacity)
    private val p01 = FloatArray(capacity)
    private val p11 = FloatArray(capacity)
    private val qScale = FloatArray(capacity) { 1f }

    /** Inisialisasi slot dari pengukuran pertama (kecepatan tak diketahui -> varians besar). */
    fun init(i: Int, z: Float, measSigma: Float, velSigma: Float = INIT_VEL_SIGMA) {
        pos[i] = z
        vel[i] = 0f
        p00[i] = measSigma * measSigma
        p01[i] = 0f
        p11[i] = velSigma * velSigma
        qScale[i] = 1f
    }

    /** @param accel percepatan relatif yang sudah diketahui (mobil sendiri mengerem), m/s². */
    fun predict(i: Int, dt: Float, accel: Float = 0f) {
        if (dt <= 0f) return
        pos[i] += vel[i] * dt + accel * dt * dt / 2f
        vel[i] += accel * dt
        // P = F P Fᵀ + Q,  F = [1 dt; 0 1]
        val a2 = accelSigma * accelSigma * qScale[i]
        val dt2 = dt * dt
        val n00 = p00[i] + 2f * dt * p01[i] + dt2 * p11[i] + a2 * dt2 * dt2 / 4f
        val n01 = p01[i] + dt * p11[i] + a2 * dt2 * dt / 2f
        val n11 = p11[i] + a2 * dt2
        p00[i] = n00; p01[i] = n01; p11[i] = n11
    }

    /** Update dengan pengukuran posisi z (deviasi [measSigma]). @return inovasi (z - prediksi). */
    fun update(i: Int, z: Float, measSigma: Float): Float {
        val r = measSigma * measSigma
        val y = z - pos[i]
        val s = p00[i] + r
        val nis = y * y / s
        qScale[i] = if (nis > NIS_MANEUVER) (qScale[i] * MANEUVER_BOOST).coerceAtMost(MAX_Q_SCALE)
        else (qScale[i] * Q_DECAY).coerceAtLeast(1f)
        val k0 = p00[i] / s
        val k1 = p01[i] / s
        pos[i] += k0 * y
        vel[i] += k1 * y
        // P = (I - K H) P   (H = [1 0])
        val n00 = (1f - k0) * p00[i]
        val n01 = (1f - k0) * p01[i]
        val n11 = p11[i] - k1 * p01[i]
        p00[i] = n00; p01[i] = n01; p11[i] = n11
        return y
    }

    /** Deviasi standar kecepatan (untuk menilai keyakinan TTC). */
    fun velSigma(i: Int): Float = kotlin.math.sqrt(p11[i].coerceAtLeast(0f))

    /** Deviasi standar posisi prediksi (untuk gating asosiasi). */
    fun posSigma(i: Int): Float = kotlin.math.sqrt(p00[i].coerceAtLeast(0f))

    companion object {
        const val INIT_VEL_SIGMA = 8f   // m/s
        const val NIS_MANEUVER = 4f
        const val MANEUVER_BOOST = 4f
        const val Q_DECAY = 0.5f
        const val MAX_Q_SCALE = 30f
    }
}
