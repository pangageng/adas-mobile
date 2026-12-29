package com.customadas.adas

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Deteksi lajur sendiri (ADAS Mobile) dari bidang Y frame I420 — pengganti libAdasLib vendor
 * untuk kamera HP / kamera USB biasa. Kotlin murni (diuji JVM), tanpa alokasi per frame.
 *
 * Cara kerja:
 * 1. Baris dipindai dari bawah horizon sampai di atas kap mesin. Tiap baris mencari "garis cat":
 *    piksel yang lebih terang dari tetangganya di kiri DAN kanan sejauh d, dengan d ≈ lebar cat
 *    di baris itu (0,1 × jarak ke horizon). Pusat tiap run terang = kandidat.
 * 2. Untuk jalan datar, garis lajur sejajar sumbu mobil melewati titik hilang (xh, horizon) dan
 *    `x − xh = (X / h)·(y − horizon)`: kemiringan = posisi lateral X (m) dibagi tinggi kamera h.
 *    Jadi setiap kandidat memilih (xh, X) di Hough kecil (xh ±10 % lebar, X 0,1 m). Puncak X < 0
 *    = garis kiri, X > 0 = garis kanan.
 * 3. Inlier dari puncak dirapikan dengan kuadrat terkecil, lalu dihaluskan antar-frame (EMA) dan
 *    harus terlihat beberapa frame berturut-turut sebelum dianggap kredibel. Lompatan > [JUMP_M] dalam satu
 *    frame diabaikan kecuali bertahan [JUMP_FRAMES] frame.
 * 4. Kedua garis digambar melewati SATU titik hilang (perpotongan keduanya, dihaluskan lambat). Dulu tiap sisi
 *    punya titik hilang sendiri: HP mengangguk sedikit → ujung jauh kedua garis berayun berlawanan arah.
 *
 * Output: [left]/[right] (titik piksel frame, sama seperti format vendor) dan [leftX]/[rightX]
 * (posisi lateral garis dalam meter dari kamera, + = kanan). NaN = tidak ada.
 */
class LaneDetector(
    private val width: Int = 1280,
    private val height: Int = 720
) {
    // --- konfigurasi (dari kalibrasi) ---
    private var horizonPx = height * 0.5f
    private var centerPx = width * 0.5f
    private var camHeightM = 1.2f

    fun configure(horizonY: Float, horizonX: Float, cameraHeightM: Float) {
        horizonPx = horizonY.coerceIn(0.1f, 0.85f) * height
        centerPx = horizonX.coerceIn(0.2f, 0.8f) * width
        camHeightM = cameraHeightM.coerceIn(0.5f, 3f)
        reset()
    }

    fun reset() {
        lState.reset(); rState.reset()
        vpX = Float.NaN; vpY = Float.NaN
    }

    // --- kandidat (pre-allocated) ---
    private val candX = FloatArray(MAX_CAND)
    private val candY = FloatArray(MAX_CAND)
    private var nCand = 0

    // --- Hough (xh, X) ---
    private val acc = IntArray(XH_BINS * X_BINS)
    private val rowSeen = IntArray(XH_BINS * X_BINS)   // baris terakhir yang memberi suara (1 suara per baris per sel)

    // --- hasil ---
    private class Side {
        var x = Float.NaN          // lateral (m)
        var xh = Float.NaN         // titik hilang x (px)
        var yMin = 0f              // rentang baris yang benar-benar terlihat
        var hits = 0               // frame berturut-turut terdeteksi
        var misses = 0
        var jumps = 0              // frame berturut-turut dengan posisi yang melompat
        var rawM = 0f              // hasil fit frame ini, sebelum dihaluskan
        var rawXh = 0f
        fun reset() { x = Float.NaN; xh = Float.NaN; hits = 0; misses = 0; jumps = 0 }
        val credible get() = hits >= MIN_HITS && !x.isNaN()
    }
    private val lState = Side()
    private val rState = Side()
    // titik hilang bersama (px), NaN = belum ada; kemiringan mentah frame ini untuk menghitungnya
    private var vpX = Float.NaN
    private var vpY = Float.NaN

    /** Posisi lateral garis kiri/kanan (m, + kanan dari kamera), NaN bila tidak kredibel. */
    val leftX: Float get() = if (lState.credible) lState.x else Float.NaN
    val rightX: Float get() = if (rState.credible) rState.x else Float.NaN
    /** Frame berturut-turut garis terlihat (dipakai LDW: hanya garis yang sudah stabil). */
    val leftHits: Int get() = lState.hits
    val rightHits: Int get() = rState.hits

    var left: LaneInfo = LaneInfo.EMPTY
        private set
    var right: LaneInfo = LaneInfo.EMPTY
        private set

    /** Jumlah kandidat cat pada frame terakhir (diagnostik). */
    val candidates: Int get() = nCand

    /**
     * Proses satu frame. [yPlane] = bidang luma (I420/NV21: [width]×[height] byte pertama).
     */
    fun process(yPlane: ByteArray) {
        if (yPlane.size < width * height) return
        collectCandidates(yPlane)
        val fl = fitSide(-1, lState)
        val fr = fitSide(+1, rState)
        // Konsistensi lebar lajur bila keduanya terlihat
        if (fl && fr) {
            val w = rState.x - lState.x
            if (w < MIN_LANE_W || w > MAX_LANE_W) {
                // buang sisi yang lebih baru/lemah
                if (lState.hits <= rState.hits) miss(lState) else miss(rState)
            } else if (lState.jumps == 0 && rState.jumps == 0) updateVanishing()
        }
        left = toLane(lState)
        right = toLane(rState)
    }

    // ------------------------------------------------------------------
    private fun collectCandidates(y: ByteArray) {
        nCand = 0
        val yTop = (horizonPx + height * TOP_GAP).toInt()
        val yBot = (height * BOTTOM_LIMIT).toInt()
        var row = yBot
        while (row >= yTop && nCand < MAX_CAND - MAX_PER_ROW) {
            scanRow(y, row)
            row -= ROW_STEP
        }
    }

    private fun lum(y: ByteArray, base: Int, x: Int): Int {
        val i = base + x
        return ((y[i - 1].toInt() and 0xFF) + 2 * (y[i].toInt() and 0xFF) + (y[i + 1].toInt() and 0xFF)) shr 2
    }

    private fun scanRow(y: ByteArray, row: Int) {
        val dy = row - horizonPx
        val d = (dy * STRIPE_K).roundToInt().coerceIn(2, 40)
        val base = row * width
        val x0 = d + 2
        val x1 = width - d - 3
        var runStart = -1
        var perRow = 0
        var x = x0
        while (x <= x1) {
            val c = lum(y, base, x)
            val l = lum(y, base, x - d)
            val r = lum(y, base, x + d)
            val on = c - l >= SIDE_DIFF && c - r >= SIDE_DIFF && (2 * c - l - r) >= RESP_MIN
            if (on) {
                if (runStart < 0) runStart = x
            } else if (runStart >= 0) {
                val runW = x - runStart
                if (runW <= d * 2 + 2 && perRow < MAX_PER_ROW) {
                    candX[nCand] = (runStart + x - X_STEP) * 0.5f
                    candY[nCand] = row.toFloat()
                    nCand++; perRow++
                }
                runStart = -1
            }
            x += X_STEP
        }
    }

    private fun xBin(xm: Float): Int = ((xm - X_MIN) / X_RES).toInt()
    private fun xOf(bin: Int): Float = X_MIN + (bin + 0.5f) * X_RES

    /** @return true bila sisi ini terdeteksi di frame ini. */
    private fun fitSide(sign: Int, st: Side): Boolean {
        java.util.Arrays.fill(acc, 0)
        java.util.Arrays.fill(rowSeen, -1)
        val hasPrior = st.hits > 0 && !st.x.isNaN()
        val xhMin = centerPx - width * XH_SPAN
        val xhStep = (2f * width * XH_SPAN) / XH_BINS
        for (i in 0 until nCand) {
            val cy = candY[i]
            val dy = cy - horizonPx
            if (dy <= 1f) continue
            val cx = candX[i]
            if (sign < 0 && cx >= centerPx + width * 0.05f) continue
            if (sign > 0 && cx <= centerPx - width * 0.05f) continue
            val rowId = cy.toInt()
            for (b in 0 until XH_BINS) {
                val xh = xhMin + (b + 0.5f) * xhStep
                val xm = (cx - xh) / dy * camHeightM
                if (sign < 0 && (xm > -MIN_ABS_X || xm < -MAX_ABS_X)) continue
                if (sign > 0 && (xm < MIN_ABS_X || xm > MAX_ABS_X)) continue
                if (hasPrior && abs(xm - st.x) > PRIOR_WIN_M) continue
                val xb = xBin(xm)
                if (xb < 0 || xb >= X_BINS) continue
                val k = b * X_BINS + xb
                if (rowSeen[k] == rowId) continue
                rowSeen[k] = rowId
                acc[k]++
            }
        }
        var best = -1
        var bestV = 0
        for (k in acc.indices) if (acc[k] > bestV) { bestV = acc[k]; best = k }
        if (best < 0 || bestV < MIN_VOTES) { miss(st); return false }
        val bxh = xhMin + (best / X_BINS + 0.5f) * xhStep
        val bx = xOf(best % X_BINS)

        // Rapikan: kuadrat terkecil x = xh + m·dy pada inlier (m = X/h)
        val mGuess = bx / camHeightM
        var sw = 0f; var sd = 0f; var sx = 0f; var sdd = 0f; var sdx = 0f
        var yMin = Float.MAX_VALUE; var yMax = 0f
        for (i in 0 until nCand) {
            val dy = candY[i] - horizonPx
            if (dy <= 1f) continue
            val pred = bxh + mGuess * dy
            val tol = max(INLIER_MIN_PX, dy * STRIPE_K * 1.5f)
            if (abs(candX[i] - pred) > tol) continue
            sw += 1f; sd += dy; sx += candX[i]; sdd += dy * dy; sdx += dy * candX[i]
            yMin = min(yMin, candY[i]); yMax = max(yMax, candY[i])
        }
        if (sw < MIN_VOTES || (yMax - yMin) < height * MIN_SPAN) { miss(st); return false }
        val det = sw * sdd - sd * sd
        var xh = bxh
        var m = mGuess
        if (abs(det) > 1e-3f) {
            val mm = (sw * sdx - sd * sx) / det
            val xx = (sx - mm * sd) / sw
            // Terima hanya bila hasilnya masih masuk akal (titik hilang tidak melompat jauh)
            if (abs(xx - bxh) < width * XH_SPAN * 1.5f) { m = mm; xh = xx }
        }
        val xm = m * camHeightM
        if (sign < 0 && xm > -MIN_ABS_X) { miss(st); return false }
        if (sign > 0 && xm < MIN_ABS_X) { miss(st); return false }

        st.rawM = m; st.rawXh = xh
        if (st.hits > 0 && !st.x.isNaN()) {
            if (abs(xm - st.x) > JUMP_M && ++st.jumps < JUMP_FRAMES) return true
            st.jumps = 0
            st.x += SMOOTH * (xm - st.x)
            st.xh += SMOOTH * (xh - st.xh)
            st.yMin += SMOOTH * (yMin - st.yMin)
        } else {
            st.x = xm; st.xh = xh; st.yMin = yMin
        }
        st.hits = min(st.hits + 1, 1000)
        st.misses = 0
        return true
    }

    /** Perpotongan kedua garis pada frame ini → titik hilang bersama (EMA lambat, menyaring anggukan HP). */
    private fun updateVanishing() {
        val dm = rState.rawM - lState.rawM
        if (dm < 0.5f) return
        val dy = (lState.rawXh - rState.rawXh) / dm
        val x = lState.rawXh + lState.rawM * dy
        if (abs(dy) > height * VP_MAX_DY || abs(x - centerPx) > width * XH_SPAN * 1.5f) return
        if (vpX.isNaN()) { vpX = x; vpY = horizonPx + dy }
        else { vpX += VP_SMOOTH * (x - vpX); vpY += VP_SMOOTH * (horizonPx + dy - vpY) }
    }

    private fun miss(st: Side) {
        st.misses++
        if (st.misses > MAX_MISSES) st.reset()
    }

    private fun toLane(st: Side): LaneInfo {
        if (!st.credible) return LaneInfo.EMPTY
        val m = st.x / camHeightM
        val yBot = height * BOTTOM_LIMIT
        val yTop = max(st.yMin, horizonPx + height * TOP_GAP)
        val pts = FloatArray(LANE_POINTS * 2)
        var j = 0
        for (i in 0 until LANE_POINTS) {
            val yy = yBot + (yTop - yBot) * i / (LANE_POINTS - 1)
            pts[j++] = if (vpX.isNaN()) st.xh + m * (yy - horizonPx) else vpX + m * (yy - vpY)
            pts[j++] = yy
        }
        return LaneInfo(1, pts)
    }

    companion object {
        const val ROW_STEP = 6
        const val X_STEP = 2
        const val MAX_PER_ROW = 12
        const val MAX_CAND = 1024
        const val STRIPE_K = 0.1f           // lebar cat (px) ≈ 0,1 × jarak baris ke horizon (cat 0,12 m, h 1,2 m)
        const val SIDE_DIFF = 14            // cat harus lebih terang dari aspal di kedua sisi
        const val RESP_MIN = 40
        const val TOP_GAP = 0.06f           // mulai sedikit di bawah horizon (jarak jauh = derau)
        const val BOTTOM_LIMIT = 0.92f      // hindari kap mesin / dasbor
        const val XH_SPAN = 0.10f
        const val XH_BINS = 25
        const val X_MIN = -4.0f
        const val X_RES = 0.1f
        const val X_BINS = 80
        const val MIN_ABS_X = 0.4f
        const val MAX_ABS_X = 3.6f
        const val PRIOR_WIN_M = 0.6f
        const val MIN_VOTES = 6
        const val MIN_SPAN = 0.08f
        const val INLIER_MIN_PX = 4f
        const val SMOOTH = 0.5f
        const val JUMP_M = 0.35f
        const val JUMP_FRAMES = 3
        /** ±1 s pada 12 Hz. */
        const val VP_SMOOTH = 0.08f
        const val VP_MAX_DY = 0.12f
        const val MIN_HITS = 3
        const val MAX_MISSES = 6
        const val MIN_LANE_W = 2.2f
        const val MAX_LANE_W = 5.0f
        const val LANE_POINTS = 8
    }
}
