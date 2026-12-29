package com.customadas.map

import com.customadas.assist.LimitSegments
import com.customadas.assist.SpeedLimit
import kotlin.math.sqrt

/**
 * ADAS Mobile: menahan mobil tetap DI ATAS jalan peta di 3D. GPS HP meleset 3–10 m, sehingga jalan tampak bergeser
 * ke samping mobil dan bolak-balik. Ruas searah terdekat dicari; bila mobil berada di luar badan jalan, jalan digeser
 * secukupnya. Jalan dua arah: mobil di sisi kiri sumbu jalan (Indonesia). Murni, tanpa alokasi (diuji JVM).
 */
object RoadSnap {
    const val MAX_DIST_M = 15f
    private const val MAX_ANGLE_DEG = 35f
    private const val ONE_WAY_HALF_M = 2.5f
    private const val TWO_WAY_MIN_M = 0.8f
    private const val TWO_WAY_MAX_M = 2.6f

    /**
     * @param out geseran jalan (m, timur/utara) agar mobil di ([x],[y]) berada di badan jalan
     * @return false bila tidak ada ruas searah dalam [MAX_DIST_M]
     */
    fun shift(seg: LimitSegments, x: Float, y: Float, headingDeg: Float, out: FloatArray): Boolean {
        var best = Float.MAX_VALUE
        var lat = 0f; var rE = 0f; var rN = 0f; var twoWay = false
        for (i in 0 until seg.count) {
            val dx = seg.bx[i] - seg.ax[i]; val dy = seg.by[i] - seg.ay[i]
            val l2 = dx * dx + dy * dy
            if (l2 < 1e-4f) continue
            val t = (((x - seg.ax[i]) * dx + (y - seg.ay[i]) * dy) / l2).coerceIn(0f, 1f)
            val ox = x - (seg.ax[i] + t * dx); val oy = y - (seg.ay[i] + t * dy)
            val d2 = ox * ox + oy * oy
            if (d2 > MAX_DIST_M * MAX_DIST_M) continue
            val b = SpeedLimit.bearingOf(dx, dy)
            val dF = SpeedLimit.angleDiff(headingDeg, b)
            val dB = SpeedLimit.angleDiff(headingDeg, b + 180f)
            val fwd = dF <= dB
            val diff = if (fwd) dF else dB
            if (diff >= MAX_ANGLE_DEG || (if (fwd) seg.fwd[i] else seg.bwd[i]) < 0) continue
            val score = sqrt(d2) + diff * 0.2f
            if (score >= best) continue
            best = score
            val l = sqrt(l2) * (if (fwd) 1f else -1f)
            rE = dy / l; rN = -dx / l                   // vektor satuan ke KANAN arah laju
            lat = ox * rE + oy * rN
            twoWay = seg.fwd[i] >= 0 && seg.bwd[i] >= 0
        }
        if (best == Float.MAX_VALUE) return false
        val want = if (twoWay) lat.coerceIn(-TWO_WAY_MAX_M, -TWO_WAY_MIN_M) else lat.coerceIn(-ONE_WAY_HALF_M, ONE_WAY_HALF_M)
        out[0] = (lat - want) * rE
        out[1] = (lat - want) * rN
        return true
    }
}
