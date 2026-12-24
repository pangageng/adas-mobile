package com.customadas.render

import android.view.Choreographer

/**
 * Pembatas laju render untuk GLSurfaceView RENDERMODE_WHEN_DIRTY (v0.8).
 *
 * Callback Choreographer (vsync ~60 Hz) memanggil [request] hanya bila interval target sudah lewat
 * (toleransi 2 ms agar 20/30 fps tidak jatuh satu tingkat karena jitter vsync). Callback adalah satu
 * objek yang dipakai ulang -> tanpa alokasi per frame. Dipakai BirdEyeView (3D) dan CameraPreviewView
 * (pratinjau native) supaya GPU tidak menggambar lebih sering dari data baru (~15 Hz) — GPU Mali-G52
 * dipakai bersama YOLO.
 */
class FrameRateLimiter(fps: Int, private val request: () -> Unit) {

    @Volatile private var intervalNs = intervalOf(fps)
    private var lastNs = 0L
    private var ticking = false

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!ticking) return
            if (due(frameTimeNanos)) request()
            // Tidur sampai mendekati frame berikutnya: layar 120 Hz tidak perlu membangunkan CPU 120×/s untuk 15 fps
            val restMs = (intervalNs - (frameTimeNanos - lastNs)) / 1_000_000L - WAKE_EARLY_MS
            if (restMs > 0) Choreographer.getInstance().postFrameCallbackDelayed(this, restMs)
            else Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun setFps(fps: Int) {
        intervalNs = intervalOf(fps)
    }

    /** Logika murni (diuji unit): true bila frame pada [frameTimeNs] boleh digambar. */
    fun due(frameTimeNs: Long): Boolean {
        if (frameTimeNs - lastNs >= intervalNs - JITTER_NS) {
            lastNs = frameTimeNs
            return true
        }
        return false
    }

    /** Panggil dari main thread (onResume). */
    fun start() {
        if (ticking) return
        ticking = true
        Choreographer.getInstance().postFrameCallback(callback)
    }

    /** Panggil dari main thread (onPause). */
    fun stop() {
        ticking = false
        Choreographer.getInstance().removeFrameCallback(callback)
    }

    companion object {
        private const val WAKE_EARLY_MS = 18L   // > 1 vsync 60 Hz, supaya tidak melewatkan frame
        private const val JITTER_NS = 2_000_000L
        fun intervalOf(fps: Int): Long = 1_000_000_000L / fps.coerceIn(5, 60)
    }
}
