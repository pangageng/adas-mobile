package com.customadas.yolo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpuGuardTest {
    @Test fun crashTwice_blocksThisBuildOnly() {
        val m = HashMap<String, Int>()
        fun g(b: Int) = GpuGuard(b, { m[it] ?: 0 }, { k, v -> m[k] = v })
        repeat(2) { assertTrue(g(30).mayTry()); g(30).begin() }   // proses mati: done() tidak pernah dipanggil
        assertFalse(g(30).mayTry())
        assertTrue(g(31).mayTry())
    }

    @Test fun cleanFinish_resetsCount() {
        val m = HashMap<String, Int>()
        val g = GpuGuard(1, { m[it] ?: 0 }, { k, v -> m[k] = v })
        repeat(10) { assertTrue(g.mayTry()); g.begin(); g.done() }
    }

    @Test fun output_isCheckedAgainstCpu() {
        val cpu = floatArrayOf(0.5f, 0.2f, 0.1f, 0f)
        assertTrue(GpuGuard.accept(GpuGuard.relativeError(cpu, floatArrayOf(0.51f, 0.19f, 0.1f, 0.01f))))
        assertFalse(GpuGuard.accept(GpuGuard.relativeError(cpu, FloatArray(4))))
        assertFalse(GpuGuard.accept(GpuGuard.relativeError(cpu, floatArrayOf(Float.NaN, 0.2f, 0.1f, 0f))))
        assertFalse(GpuGuard.accept(GpuGuard.relativeError(cpu, FloatArray(3))))
    }
}
