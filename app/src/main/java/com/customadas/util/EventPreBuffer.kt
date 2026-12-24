package com.customadas.util

import com.customadas.fusion.WorldState
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Pra-buffer melingkar JPEG untuk [EventRecorder], satu thread saja.
 *  - [dir] null: JPEG di memori (durasi pendek).
 *  - [dir] terisi: JPEG di file `dir/<slot>.jpg` yang ditimpa bergilir. Saat kejadian, file DIPINDAH (rename), tidak
 *    disalin, dan bertahap lewat [movePending] supaya kamera tidak berhenti terekam selama ribuan rename.
 */
class EventPreBuffer(val capacity: Int, private val dir: File?) {
    class JpegBuf : ByteArrayOutputStream(160 * 1024) { fun bytes(): ByteArray = buf }

    private class Slot(val jpeg: JpegBuf?) {
        var epochMs = 0L
        var speedKmh = 0f
        var world: WorldState? = null
    }

    val onDisk: Boolean get() = dir != null
    private val shared = if (dir != null) JpegBuf() else null
    private val slots = Array(capacity) { Slot(if (dir == null) JpegBuf() else null) }
    private var head = 0
    var filled = 0
        private set

    private var moveDir: File? = null
    private val moveSlot = IntArray(capacity)
    private val moveNo = IntArray(capacity)
    private var moveCount = 0
    private var moveNext = 0
    val hasPending: Boolean get() = moveNext < moveCount

    init {
        if (dir != null) {
            dir.deleteRecursively()      // sisa proses sebelumnya
            if (!dir.mkdirs()) throw IOException("mkdirs $dir")
        }
    }

    /** Buffer kosong untuk JPEG berikutnya; isi, lalu [commit]. */
    fun target(): JpegBuf = (shared ?: slots[head].jpeg!!).also { it.reset() }

    fun commit(epochMs: Long, speedKmh: Float, world: WorldState?) {
        check(!hasPending)
        val s = slots[head]
        if (dir != null) FileOutputStream(slotFile(head)).use { it.write(shared!!.bytes(), 0, shared.size()) }
        s.epochMs = epochMs; s.speedKmh = speedKmh; s.world = world
        head = (head + 1) % capacity
        if (filled < capacity) filled++
    }

    /**
     * Tulis isi buffer (tertua → terbaru, hanya yang ≥ [minEpochMs] dan punya hasil deteksi) ke [out] mulai nomor 1.
     * Mode file: hanya dijadwalkan, selesaikan dengan [movePending]; buffer menjadi kosong.
     * @return jumlah frame.
     */
    fun saveTo(out: File, minEpochMs: Long, onFrame: (String, Long, Float, WorldState) -> Unit): Int {
        var n = 0
        moveDir = out; moveCount = 0; moveNext = 0
        for (k in 0 until filled) {
            val i = (head - filled + k + capacity) % capacity
            val s = slots[i]
            val w = s.world ?: continue
            if (s.epochMs < minEpochMs) continue
            n++
            val name = frameName(n)
            if (dir != null) { moveSlot[moveCount] = i; moveNo[moveCount] = n; moveCount++ }
            else FileOutputStream(File(out, name)).use { it.write(s.jpeg!!.bytes(), 0, s.jpeg.size()) }
            onFrame(name, s.epochMs, s.speedKmh, w)
        }
        if (dir != null) clear()
        return n
    }

    /** Pindahkan file yang dijadwalkan selama [keepGoing] benar. */
    fun movePending(keepGoing: () -> Boolean) {
        val out = moveDir ?: return
        while (hasPending && keepGoing()) {
            slotFile(moveSlot[moveNext]).renameTo(File(out, frameName(moveNo[moveNext])))
            moveNext++
        }
    }

    fun clear() { filled = 0; head = 0; for (s in slots) s.world = null }

    /** Buang buffer beserta file-filenya. */
    fun close() { clear(); dir?.deleteRecursively() }

    private fun slotFile(i: Int) = File(dir, "$i.jpg")

    companion object {
        fun frameName(n: Int): String = String.format(java.util.Locale.US, "%06d.jpg", n)
    }
}
