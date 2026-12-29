package com.customadas.map

import com.customadas.assist.LimitSegments
import com.customadas.util.PhoneMount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadSnapTest {
    /** Satu jalan ke utara di x=0. */
    private fun road(bwd: Int) = LimitSegments(0.0, 0.0, floatArrayOf(0f), floatArrayOf(-100f), floatArrayOf(0f), floatArrayOf(100f),
        intArrayOf(0), intArrayOf(bwd), 1)
    private val out = FloatArray(2)

    @Test fun twoWay_keepsCarOnLeftHalf_bothDirections() {
        assertTrue(RoadSnap.shift(road(0), 6f, 0f, 5f, out))          // ke utara, GPS 6 m di kanan
        assertEquals(-0.8f, 6f - out[0], 1e-3f)                       // mobil 0,8 m di KIRI sumbu
        assertTrue(RoadSnap.shift(road(0), 6f, 0f, 180f, out))        // ke selatan: kiri = timur
        assertEquals(2.6f, 6f - out[0], 1e-3f)
        assertEquals(0f, out[1], 1e-3f)
    }

    @Test fun insideRoad_noShift_farOrCrossingRoadIgnored() {
        assertTrue(RoadSnap.shift(road(-1), 1.5f, 0f, 0f, out))
        assertEquals(0f, out[0], 1e-3f)
        assertFalse(RoadSnap.shift(road(0), 20f, 0f, 0f, out))
        assertFalse(RoadSnap.shift(road(0), 2f, 0f, 90f, out))
        assertFalse(RoadSnap.shift(road(-1), 2f, 0f, 180f, out))      // lawan arah jalan searah
    }

    @Test fun yaw_rightTurnPositive_whateverTheTilt() {
        // HP landscape, "atas" = sumbu X. Belok kanan = putar searah jarum jam dari atas = −atas
        assertEquals(10f, PhoneMount.yawDegS(-Math.toRadians(10.0).toFloat(), 0f, 0f, 9.81f, 0f, 0f), 0.01f)
        assertEquals(0f, PhoneMount.yawDegS(0f, 1f, 0f, 9.81f, 0f, 0f), 0.01f)      // mengangguk saja
    }
}
