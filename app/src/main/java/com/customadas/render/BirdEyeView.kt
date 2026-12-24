package com.customadas.render

import android.content.Context
import android.opengl.GLSurfaceView
import com.customadas.fusion.WorldState
import java.util.concurrent.atomic.AtomicReference

/**
 * GLSurfaceView (OpenGL ES 3.0) yang membungkus [BirdEyeRenderer].
 *
 * Pembatasan FPS: RENDERMODE_WHEN_DIRTY + [FrameRateLimiter] (Choreographer, tanpa alokasi per frame).
 * Target FPS dari kebijakan termal ([setTargetFps]): 20 / 20 / 15 / 10 (v0.8; WorldState hanya ~15 Hz,
 * gerak objek dihaluskan berbasis waktu di renderer).
 *
 * Resolusi render (layar 2K): surface GL dibatasi lebarnya ke [MAX_RENDER_W] (low-poly:
 * [MAX_RENDER_W_LOW]) lewat holder.setFixedSize — compositor memperbesar ke layar penuh,
 * jadi beban fragment Mali-G52 MP2 turun ~2,8x di 2000x1200 sementara HUD Compose
 * (view terpisah) tetap tajam di resolusi asli.
 */
class BirdEyeView(
    context: Context,
    worldSource: AtomicReference<WorldState>
) : GLSurfaceView(context) {

    val renderer = BirdEyeRenderer(context, worldSource)

    private val limiter = FrameRateLimiter(DEFAULT_FPS) { requestRender() }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setTargetFps(fps: Int) = limiter.setFps(fps)

    /** ADAS Mobile: hentikan gambar 3D sementara (layar HP digelapkan) tanpa membuang konteks GL. */
    fun setPaused(p: Boolean) { if (p) limiter.stop() else limiter.start() }

    fun setLowPoly(enabled: Boolean) {
        renderer.lowPoly = enabled
        val cap = if (enabled) MAX_RENDER_W_LOW else MAX_RENDER_W
        if (cap != renderCapW) {
            renderCapW = cap
            applyRenderSize(width, height)
        }
    }

    private var renderCapW = MAX_RENDER_W

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyRenderSize(w, h)
    }

    private fun applyRenderSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (w <= renderCapW) {
            holder.setSizeFromLayout()
        } else {
            val sh = (h.toLong() * renderCapW / w).toInt().coerceAtLeast(1)
            holder.setFixedSize(renderCapW, sh)
        }
    }

    override fun onResume() {
        super.onResume()
        limiter.start()
    }

    override fun onPause() {
        limiter.stop()
        super.onPause()
    }

    companion object {
        /** Lebar maksimum surface GL (normal / termal HOT+). */
        const val MAX_RENDER_W = 1280
        const val MAX_RENDER_W_LOW = 960
        const val DEFAULT_FPS = 20
    }
}
