package com.customadas.adas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LaneDetectorTest {

    private val w = 1280
    private val h = 720
    private val horizon = 0.5f
    private val camH = 1.2f

    /** Jalan sintetis: aspal abu + garis cat putih lebar 0,12 m di posisi lateral [lines] (m). */
    private fun road(lines: FloatArray, xhOffsetPx: Float = 0f, noise: Int = 6): ByteArray {
        val y = ByteArray(w * h * 3 / 2)
        val hy = horizon * h
        val cx = w / 2f + xhOffsetPx
        var seed = 12345
        for (row in 0 until h) {
            val dy = row - hy
            for (col in 0 until w) {
                seed = seed * 1103515245 + 12345
                var v = if (row < hy) 150 else 70
                if (dy > 0) {
                    for (X in lines) {
                        val xc = cx + X / camH * dy
                        val half = 0.06f / camH * dy
                        if (col >= xc - half && col <= xc + half) v = 210
                    }
                }
                v += ((seed ushr 16) % (2 * noise + 1)) - noise
                y[row * w + col] = v.coerceIn(0, 255).toByte()
            }
        }
        return y
    }

    private fun detector() = LaneDetector(w, h).apply { configure(horizon, 0.5f, camH) }

    @Test
    fun findsBothLinesOfCenteredLane() {
        val d = detector()
        val img = road(floatArrayOf(-1.75f, 1.75f))
        repeat(4) { d.process(img) }
        assertEquals(-1.75f, d.leftX, 0.15f)
        assertEquals(1.75f, d.rightX, 0.15f)
        assertEquals(1, d.left.isCredible)
        assertEquals(1, d.right.isCredible)
        assertTrue(d.left.points.size >= 8)
    }

    @Test
    fun toleratesVanishingPointOffset() {
        val d = detector()
        val img = road(floatArrayOf(-1.2f, 2.3f), xhOffsetPx = 60f)
        repeat(4) { d.process(img) }
        assertEquals(-1.2f, d.leftX, 0.2f)
        assertEquals(2.3f, d.rightX, 0.2f)
    }

    @Test
    fun emptyRoadGivesNoLanes() {
        val d = detector()
        val img = road(floatArrayOf())
        repeat(4) { d.process(img) }
        assertTrue(d.leftX.isNaN())
        assertTrue(d.rightX.isNaN())
        assertEquals(LaneInfo.EMPTY, d.left)
    }

    @Test
    fun needsSeveralFramesBeforeCredible() {
        val d = detector()
        val img = road(floatArrayOf(-1.75f, 1.75f))
        d.process(img)
        assertTrue(d.leftX.isNaN())
    }

    @Test
    fun departureWarnsOnceWhenDriftingLeft() {
        val ldw = LaneDeparture()
        // mobil lebar 1,6 m: setengah 0,8 m. Garis kiri 1,75 m → jarak roda 0,95 m (aman)
        assertEquals(0, ldw.update(-1.75f, 1.75f, 80f, 50f, 1.6f, 0f, 1, 0L))
        // roda kiri 0,05 m MELEWATI garis (sedang = 0): harus bertahan PERSIST_MS dulu
        assertEquals(0, ldw.update(-0.75f, 2.7f, 80f, 50f, 1.6f, 0f, 1, 100L))
        assertEquals(1, ldw.update(-0.75f, 2.7f, 80f, 50f, 1.6f, 0f, 1, 100L + LaneDeparture.PERSIST_MS))
        // tetap di garis: ditahan, tidak memicu ulang setelah lepas
        assertEquals(0, ldw.update(-0.75f, 2.7f, 80f, 50f, 1.6f, 0f, 1, 3000L))
        // kembali ke tengah lalu bergeser lagi → memicu lagi
        ldw.update(-1.75f, 1.75f, 80f, 50f, 1.6f, 0f, 1, 3100L)
        ldw.update(-0.7f, 2.7f, 80f, 50f, 1.6f, 0f, 1, 3200L)
        assertEquals(1, ldw.update(-0.7f, 2.7f, 80f, 50f, 1.6f, 0f, 1, 3200L + LaneDeparture.PERSIST_MS))
    }

    @Test
    fun departureIgnoresOneFrameJumpAndNearLineAtLowSensitivity() {
        val ldw = LaneDeparture()
        // satu frame garis meloncat lalu kembali → diam
        ldw.update(-0.6f, 2.9f, 80f, 50f, 1.6f, 0f, 1, 0L)
        assertEquals(0, ldw.update(-1.75f, 1.75f, 80f, 50f, 1.6f, 0f, 1, 100L))
        // rendah (bawaan): roda tepat di garis belum dianggap keluar
        assertEquals(0, ldw.update(-0.8f, 2.7f, 80f, 50f, 1.6f, 0f, 0, 200L))
        assertEquals(0, ldw.update(-0.8f, 2.7f, 80f, 50f, 1.6f, 0f, 0, 1000L))
    }

    /** Hanyut 0,4 m/s ke garis kiri: peringatan sebelum ambang posisi (roda 10 cm lewat) tercapai, bukan sesudahnya. */
    @Test
    fun departureWarnsWhileDrifting_butNotWhenHuggingTheLine() {
        val ldw = LaneDeparture()
        var warnedAt = Float.NaN
        for (i in 0 until 60) {
            val x = -1.75f + 0.4f * i * 0.083f
            if (ldw.update(x, x + 3.5f, 80f, 50f, 1.6f, 0f, 0, i * 83L) == 1) { warnedAt = -x - 0.8f; break }
        }
        assertTrue("jarak roda saat peringatan $warnedAt", warnedAt in -0.08f..0.15f)
        ldw.reset()
        for (i in 0 until 200) {
            val x = -0.95f + 0.04f * kotlin.math.sin(i * 0.3f)      // 15 cm dari garis, bergoyang kecil
            assertEquals(0, ldw.update(x, x + 3.5f, 80f, 50f, 1.6f, 0f, 0, i * 83L))
        }
    }

    @Test
    fun departureSilentBelowMinSpeed() {
        val ldw = LaneDeparture()
        assertEquals(0, ldw.update(-0.8f, 2.7f, 30f, 50f, 1.6f, 0f, 2, 0L))
    }

    @Test
    fun visionAdasProducesVendorShapedResult() {
        val va = VisionLaneAdas(w, h)
        va.configure(com.customadas.util.Calibration(horizonY = horizon, cameraHeightM = camH))
        val img = road(floatArrayOf(-1.75f, 1.75f))
        var r: AdasResult? = null
        for (i in 0 until 5) r = va.process(img, 60f, AdasConfig(), nowMs = i * 100L) ?: r
        assertEquals(1, r!!.ldw.left.isCredible)
        assertEquals(0, r.ldw.state)
    }
}
