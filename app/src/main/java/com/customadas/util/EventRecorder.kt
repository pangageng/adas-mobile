package com.customadas.util

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import com.customadas.assist.EventRetention
import com.customadas.camera.FrameRingBuffer
import com.customadas.fusion.WorldState
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Rekam kejadian otomatis (v1.2). Thread latar menyimpan pra-buffer melingkar [preS] s × [FPS] fps JPEG
 * ([EventPreBuffer]: memori sampai [EventWindow.MEMORY_MAX_S] s, lebih lama → file bergilir di folder tersembunyi);
 * [trigger] menulis pra-buffer + [postS] s berikutnya ke `/sdcard/CustomAdas/events/<tgl_jam>_<alasan>/` dengan
 * format sesi (`NNNNNN.jpg` + `results.jsonl`) → bisa diputar di Replay & `scripts/session_view.py`.
 * Pemicu baru selama merekam memperpanjang perekaman (total pasca-pemicu maks [EventWindow.postMaxS]).
 * Bukan hot path: menyalin frame terbaru 4×/s (sama seperti SessionRecorder).
 */
class EventRecorder(
    private val ring: FrameRingBuffer,
    private val speed: () -> Float,
    private val world: AtomicReference<WorldState>,
    /** true = jeda pra-buffer (termal HOT/CRITICAL, replay). */
    private val paused: () -> Boolean,
    private val rootDir: File = defaultRoot()
) {
    @Volatile var enabled = true
    @Volatile var keep = 100
    /** Detik sebelum / sesudah pemicu; perubahan berlaku setelah kejadian yang sedang direkam selesai. */
    @Volatile var preS = 10
    @Volatile var postS = 10
    @Volatile var recording = false
        private set
    @Volatile var savedEvents = 0
        private set
    @Volatile var lastError = ""
        private set
    @Volatile var lastDir: File? = null
        private set

    private var pre: EventPreBuffer? = null       // hanya thread EventRecorder
    private var preFor = 0
    private val frame = ByteArray(FrameRingBuffer.I420_1280x720)
    private val nv21 = ByteArray(FrameRingBuffer.I420_1280x720)
    private val rect = Rect(0, 0, W, H)
    private val line = StringBuilder(4096)

    @Volatile private var running = false
    private var thread: Thread? = null
    @Volatile private var pendingReason: String? = null
    @Volatile private var postEndMs = 0L
    @Volatile private var postStartMs = 0L
    @Volatile private var eventPostS = 10

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "EventRecorder").apply { start() }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread?.join(1500)
        thread = null
    }

    /** Thread apa saja. @param reason tag folder ("fcw", "rem", "benturan", "manual"). */
    fun trigger(reason: String) {
        if (!enabled || !running) return
        val now = SystemClock.elapsedRealtime()
        if (recording) {
            postEndMs = maxOf(postEndMs, minOf(now + eventPostS * 1000L, postStartMs + EventWindow.postMaxS(eventPostS) * 1000L))
        } else pendingReason = reason
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        var lastSeq = -1L
        try {
            while (running) {
                val t0 = SystemClock.elapsedRealtime()
                if (!recording && (pre == null || preFor != preS)) preparePre()
                val reason = pendingReason
                if (reason != null && !recording) {
                    pendingReason = null
                    beginEvent(reason, t0)
                }
                if (enabled && (recording || !paused())) {
                    val seq = ring.copyLatest(frame)
                    if (seq >= 0 && seq != lastSeq) {
                        lastSeq = seq
                        capture()
                    }
                }
                pre?.movePending { SystemClock.elapsedRealtime() - t0 < PERIOD_MS - 20 }
                if (recording && t0 >= postEndMs) endEvent()
                val wait = PERIOD_MS - (SystemClock.elapsedRealtime() - t0)
                if (wait > 0) Thread.sleep(wait)
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            lastError = t.toString()
            Log.w(TAG, "Rekam kejadian gagal: $t")
        } finally {
            if (recording) endEvent()
            pre?.close(); pre = null
        }
    }

    private fun preparePre() {
        val want = preS
        pre?.close()
        pre = null
        preFor = want
        if (want > EventWindow.MEMORY_MAX_S && freeBytes() >= MIN_FREE_BYTES) {
            try { pre = EventPreBuffer(want * FPS, bufferDir) }
            catch (e: IOException) { Log.w(TAG, "pra-buffer file gagal: $e") }
        }
        if (pre == null) pre = EventPreBuffer(minOf(want, EventWindow.MEMORY_MAX_S) * FPS, null)
    }

    private fun capture() {
        val p = pre ?: return
        val epochMs = System.currentTimeMillis()
        val v = speed()
        val w = world.get()
        // mode file saat merekam: langsung ke folder kejadian (tidak ditulis dua kali)
        val direct = recording && p.onDisk
        val jpeg = if (direct) eventJpeg else p.target()
        if (direct) jpeg.reset()
        DatasetRecorder.i420ToNv21(frame, nv21, W, H)
        YuvImage(nv21, ImageFormat.NV21, W, H, null).compressToJpeg(rect, JPEG_QUALITY, jpeg)
        if (recording && w != null) writeFrame(jpeg, epochMs, v, w)
        if (direct) return
        try { p.commit(epochMs, v, w) }
        catch (e: IOException) {                 // penyimpanan penuh / dicabut → lanjut dengan memori
            Log.w(TAG, "pra-buffer file gagal, pindah ke memori: $e")
            p.close()
            pre = EventPreBuffer(EventWindow.MEMORY_MAX_S * FPS, null)
        }
    }

    // ---- penulisan (hanya thread EventRecorder) ----
    private var dir: File? = null
    private var writer: java.io.BufferedWriter? = null
    private var frames = 0
    private val eventJpeg by lazy { EventPreBuffer.JpegBuf() }

    private fun beginEvent(reason: String, nowMs: Long) {
        if (freeBytes() < MIN_FREE_BYTES) { lastError = tr("Storage < 500 MB — event not saved", "Ruang < 500 MB — kejadian tidak disimpan"); return }
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + "_" + reason
        val d = File(rootDir, name)
        if (!d.mkdirs()) { lastError = tr("Can't create $d (storage permission?)", "Tidak bisa membuat $d (izin penyimpanan?)"); return }
        dir = d; frames = 0
        writer = FileOutputStream(File(d, SessionLog.RESULTS_FILE)).bufferedWriter()
        recording = true
        postStartMs = nowMs
        eventPostS = postS
        postEndMs = nowMs + eventPostS * 1000L
        // lewati frame basi: pra-buffer dijeda saat CRITICAL / replay
        val oldest = System.currentTimeMillis() - (preFor + 2) * 1000L
        frames = pre?.saveTo(d, oldest) { file, t, v, w -> writeLine(file, t, v, w) } ?: 0
        writer?.flush()
        Log.i(TAG, "Kejadian $name: pra-buffer $frames frame")
    }

    private fun writeFrame(jpeg: EventPreBuffer.JpegBuf, epochMs: Long, v: Float, w: WorldState) {
        val d = dir ?: return
        frames++
        val name = EventPreBuffer.frameName(frames)
        FileOutputStream(File(d, name)).use { it.write(jpeg.bytes(), 0, jpeg.size()) }
        writeLine(name, epochMs, v, w)
        if (frames % FPS == 0) writer?.flush()   // HP mati mendadak: hasil tetap bisa diputar
    }

    private fun writeLine(name: String, epochMs: Long, v: Float, w: WorldState) {
        line.setLength(0)
        SessionLog.appendResult(line, name, epochMs, v, w).append('\n')
        writer?.write(line.toString())
    }

    private fun endEvent() {
        pre?.movePending { true }
        try { writer?.close() } catch (_: Exception) {}
        writer = null
        recording = false
        val d = dir
        dir = null
        if (frames == 0) {                       // DEMO / kamera mati: tidak ada gambar → jangan tinggalkan folder kosong
            d?.deleteRecursively()
            Log.i(TAG, "Kejadian tanpa frame dibuang: $d")
            return
        }
        lastDir = d
        savedEvents++
        Log.i(TAG, "Kejadian selesai: $lastDir ($frames frame)")
        try {
            val names = rootDir.list()?.toList() ?: emptyList()
            val maxFrames = (EventWindow.MAX_TOTAL_BYTES / EventWindow.FRAME_BYTES).toInt()
            for (n in EventRetention.toDelete(names, keep, maxFrames) { File(rootDir, it).list()?.size ?: 0 })
                File(rootDir, n).deleteRecursively()
        } catch (e: Exception) { Log.w(TAG, "retensi gagal: $e") }
    }

    /** Di volume yang sama dengan [rootDir] agar file bisa dipindah, bukan disalin; berawalan titik = tidak masuk galeri. */
    private val bufferDir = File(rootDir.parentFile, ".event_buffer")

    private fun freeBytes(): Long = try {
        rootDir.mkdirs()
        StatFs(rootDir.path).availableBytes
    } catch (_: Exception) {
        Long.MAX_VALUE
    }

    companion object {
        private const val TAG = "EventRecorder"
        private const val W = 1280
        private const val H = 720
        private const val JPEG_QUALITY = 70
        const val FPS = EventWindow.FPS
        private const val PERIOD_MS = 1000L / FPS
        private const val MIN_FREE_BYTES = 500L * 1024 * 1024

        @Suppress("DEPRECATION") // targetSdk 29 + requestLegacyExternalStorage
        fun defaultRoot(): File = File(Environment.getExternalStorageDirectory(), "CustomAdas/events")
    }
}
