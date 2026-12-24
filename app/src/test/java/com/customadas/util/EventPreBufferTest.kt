package com.customadas.util

import com.customadas.assist.EventRetention
import com.customadas.fusion.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EventPreBufferTest {
    @get:Rule val tmp = TemporaryFolder()
    private val world = WorldState(0, 0f, FloatArray(0), FloatArray(0), 0, 0, emptyList(), 0, 0, 0, 0)

    private fun EventPreBuffer.put(v: Int, w: WorldState? = world) {
        target().write(byteArrayOf(v.toByte()))
        commit(v * 1000L, v.toFloat(), w)
    }

    private fun check(dir: File?) {
        val b = EventPreBuffer(4, dir)
        val out = tmp.newFolder()
        for (v in 1..7) b.put(v, if (v == 6) null else world)          // sisa 4,5,6,7; 6 tanpa hasil deteksi
        val seen = ArrayList<Pair<String, Long>>()
        assertEquals(3, b.saveTo(out, 0L) { n, t, _, _ -> seen += n to t })
        b.movePending { true }
        assertEquals(listOf("000001.jpg" to 4000L, "000002.jpg" to 5000L, "000003.jpg" to 7000L), seen)
        assertEquals(listOf(4, 5, 7), seen.map { File(out, it.first).readBytes().single().toInt() })
    }

    @Test fun memoryRingSavesOldestToNewest() = check(null)
    @Test fun diskRingSavesOldestToNewest() = check(File(tmp.root, "buf"))

    @Test fun staleFramesAreSkipped() {
        val b = EventPreBuffer(4, null)
        for (v in 1..4) b.put(v)
        assertEquals(2, b.saveTo(tmp.newFolder(), 3000L) { _, _, _, _ -> })
    }

    @Test fun diskMovesInStepsThenRefills() {
        val dir = File(tmp.root, "buf")
        val b = EventPreBuffer(3, dir)
        for (v in 1..3) b.put(v)
        val out = tmp.newFolder()
        b.saveTo(out, 0L) { _, _, _, _ -> }
        var budget = 1
        b.movePending { budget-- > 0 }
        assertEquals(1, out.list()!!.size); assertTrue(b.hasPending)
        b.movePending { true }
        assertEquals(3, out.list()!!.size); assertFalse(b.hasPending); assertEquals(0, b.filled)
        b.put(9)
        val out2 = tmp.newFolder()
        assertEquals(1, b.saveTo(out2, 0L) { _, _, _, _ -> })
        b.movePending { true }
        assertEquals(9, File(out2, "000001.jpg").readBytes().single().toInt())
        b.close(); assertFalse(dir.exists())
    }

    @Test fun windowOptions() {
        assertEquals(10, EventWindow.snap(10)); assertEquals(300, EventWindow.snap(9999)); assertEquals(60, EventWindow.snap(55))
        assertEquals("30 s", EventWindow.label(30)); assertEquals("5 min", EventWindow.label(300))
        assertEquals(6, EventWindow.eventMb(10, 10)); assertEquals(180, EventWindow.eventMb(300, 300))
    }

    @Test fun retentionByTotalSizeKeepsNewest() {
        val n = listOf("1", "2", "3", "4")
        assertEquals(setOf("1", "2"), EventRetention.toDelete(n, 10, 20) { 10 }.toSet())
        assertEquals(setOf("1", "2", "3"), EventRetention.toDelete(n, 10, 5) { 10 }.toSet())
        assertEquals(setOf("1", "2"), EventRetention.toDelete(n, 2, 100) { 10 }.toSet())
        assertTrue(EventRetention.toDelete(n, 10, 40) { 10 }.isEmpty())
    }
}
