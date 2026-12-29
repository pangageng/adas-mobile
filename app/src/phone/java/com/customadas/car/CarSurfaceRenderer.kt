package com.customadas.car

import android.content.Context
import android.graphics.Rect
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import com.customadas.CustomAdasApplication
import com.customadas.render.BirdEyeRenderer
import com.customadas.render.RenderPalette
import com.customadas.util.AppPrefs
import com.customadas.util.HeatPolicy
import com.customadas.util.SunCalc
import com.customadas.util.ThermalMonitor

/**
 * Menggambar tampilan jalan 3D Lajur ([BirdEyeRenderer], renderer yang sama dengan layar HP) ke surface
 * Android Auto. GLSurfaceView tidak bisa dipakai di sini, jadi thread ini membuat konteks EGL (GLES 3.0)
 * sendiri di atas [Surface] dari mobil dan memanggil siklus Renderer secara manual.
 *
 * Area yang terlihat ([onVisibleAreaChanged]: host menaruh kartu belokan & tombol di kiri) dipakai sebagai
 * lens shift, persis seperti panel peta di HP, sehingga mobil ego tetap di tengah area bebas.
 */
class CarSurfaceRenderer(
    private val context: Context,
    private val app: CustomAdasApplication
) : SurfaceCallback {

    @Volatile private var thread: RenderThread? = null
    @Volatile private var visible: Rect? = null
    @Volatile var viewMode = 0

    override fun onSurfaceAvailable(container: SurfaceContainer) {
        val s = container.surface ?: return
        thread?.quit()
        thread = RenderThread(s, container.width, container.height).also { it.start() }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) { visible = Rect(visibleArea) }

    override fun onSurfaceDestroyed(container: SurfaceContainer) = release()

    fun release() {
        thread?.quit()
        thread = null
    }

    private inner class RenderThread(
        private val surface: Surface,
        private val width: Int,
        private val height: Int
    ) : Thread("CarRender") {

        @Volatile private var running = true
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        fun quit() {
            running = false
            join(1500)
        }

        override fun run() {
            try {
                if (!initEgl()) return
                val r = BirdEyeRenderer(context, app.pipeline.latestWorld)
                r.navSource = app.nav
                r.onSurfaceCreated(null, null)
                r.onSurfaceChanged(null, width, height)
                var lastProps = 0L
                var n = 0
                while (running) {
                    val t0 = SystemClock.elapsedRealtime()
                    if (t0 - lastProps >= PROPS_MS) {
                        lastProps = t0
                        updateProps(r, n++ % 20 == 0)
                    }
                    r.onDrawFrame(null)
                    forceOpaque()
                    if (!EGL14.eglSwapBuffers(display, eglSurface)) {
                        Log.w(TAG, "eglSwapBuffers gagal: 0x" + Integer.toHexString(EGL14.eglGetError()))
                        break
                    }
                    val level = app.thermal.level
                    val period = 1000L / HeatPolicy.renderFps(level, true, app.settings.current.coolMode).coerceIn(5, 30)
                    val rest = period - (SystemClock.elapsedRealtime() - t0)
                    if (rest > 0) Thread.sleep(rest)
                }
            } catch (_: InterruptedException) {
            } catch (t: Throwable) {
                Log.e(TAG, "render mobil berhenti", t)
            } finally {
                releaseEgl()
            }
        }

        private fun updateProps(r: BirdEyeRenderer, slow: Boolean) {
            val sp = app.speed
            val prefs = app.settings.current
            r.viewMode = viewMode
            r.lowPoly = app.thermal.level == ThermalMonitor.Level.CRITICAL   // sama dengan layar HP (Level.lowPoly)
            r.setEgoPose(sp.lat, sp.lon, sp.bearingDeg, sp.gpsSpeedMs, sp.fixRealtimeNs, sp.yawDegS)
            r.trafficLightColor = app.pipeline.let {
                if (System.nanoTime() - it.lightNs < 1_000_000_000L && !it.replay.isRunning) it.lightColor else 0
            }
            val v = visible
            r.lensShiftX = if (v != null && width > 0) (v.left.toFloat() / width).coerceIn(0f, 0.5f) else 0f
            r.lensShiftY = BirdEyeRenderer.LENS_SHIFT_Y
            if (slow) {
                val now = System.currentTimeMillis()
                val day = when (prefs.themeMode) {
                    AppPrefs.THEME_DAY -> true
                    AppPrefs.THEME_NIGHT -> false
                    else -> SunCalc.isDay(now, sp.lat, sp.lon)
                }
                r.palette = if (day) RenderPalette.DAY else RenderPalette.NIGHT
                r.headlightsOn = !SunCalc.isDay(now, sp.lat, sp.lon)
                r.mapSource = if (prefs.mapEnabled) app.mapRoads.latest else null
                r.roadSource = app.mapRoads.limits
                val cal = app.calibration.current()
                r.laneWidthM = cal.laneWidthM
                r.hfovDeg = cal.hfovDeg
                r.tollSource = if (prefs.tollGates) app.mapRoads.tolls else null
            }
        }

        /**
         * Kanal alpha framebuffer = 1. Renderer menulis alpha < 1 untuk efek tembus pandang (kerucut, sorot, kabut);
         * di HP itu aman (GLSurfaceView buram), tetapi surface mobil bisa dikomposisi dengan alpha → area pucat/bolong.
         * Uji emulator (aa-test) menunjukkan kerucut putih tanpa ini.
         */
        private fun forceOpaque() {
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            GLES30.glColorMask(false, false, false, true)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            GLES30.glColorMask(true, true, true, true)
        }

        private fun initEgl(): Boolean {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val ver = IntArray(2)
            if (!EGL14.eglInitialize(display, ver, 0, ver, 1)) return fail("eglInitialize")
            val attr = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_NONE
            )
            val cfgs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            if (!EGL14.eglChooseConfig(display, attr, 0, cfgs, 0, 1, num, 0) || num[0] == 0) return fail("eglChooseConfig")
            val cfg = cfgs[0]!!
            ctx = EGL14.eglCreateContext(display, cfg, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            if (ctx == EGL14.EGL_NO_CONTEXT) return fail("eglCreateContext")
            eglSurface = EGL14.eglCreateWindowSurface(display, cfg, surface, intArrayOf(EGL14.EGL_NONE), 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) return fail("eglCreateWindowSurface")
            if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, ctx)) return fail("eglMakeCurrent")
            return true
        }

        private fun fail(what: String): Boolean {
            Log.e(TAG, "$what gagal: 0x" + Integer.toHexString(EGL14.eglGetError()))
            return false
        }

        private fun releaseEgl() {
            if (display == EGL14.EGL_NO_DISPLAY) return
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
            if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, ctx)
            EGL14.eglTerminate(display)
            display = EGL14.EGL_NO_DISPLAY
        }
    }

    companion object {
        private const val TAG = "CarRender"
        private const val PROPS_MS = 100L
    }
}
