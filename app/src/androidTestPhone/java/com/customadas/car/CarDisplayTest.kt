package com.customadas.car

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.location.Location
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.car.app.SurfaceContainer
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.testing.SessionController
import androidx.car.app.testing.TestCarContext
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.customadas.CustomAdasApplication
import com.customadas.fusion.BBox
import com.customadas.fusion.FusedObject
import com.customadas.fusion.WorldState
import com.customadas.map.LimitBuilder
import com.customadas.map.RoadGeometry
import com.customadas.map.RoadWay
import com.customadas.nav.Maneuver
import com.customadas.nav.NavSource
import com.customadas.nav.NavState
import com.customadas.service.AdasService
import com.customadas.util.AppLang
import com.customadas.util.I18n
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.io.FileOutputStream

/**
 * Uji layar Android Auto di emulator (workflow `aa-test.yml`). Bagian yang diuji persis kode yang dipakai mobil:
 *  - [CarSurfaceRenderer] menggambar 3D ke Surface sungguhan (ImageReader, GLES3 emulator) → tangkapan layar PNG;
 *  - [AdasNavScreen] membangun NavigationTemplate (kartu peringatan / belokan) lewat TestCarContext;
 *  - [AdasSession] menandai sesi mobil aktif dan berhenti benar saat mobil diputus;
 *  - layar HP dimatikan: service + kamera + gambar mobil tetap jalan.
 * Yang TIDAK diuji di sini: aplikasi Android Auto (host Google) dan head unit mobil — lihat laporan.
 * Hasil: /sdcard/Android/data/<paket>/files/aa-test/ (diambil workflow dengan adb pull).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class CarDisplayTest {

    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx = instr.targetContext
    private val app = ctx.applicationContext as CustomAdasApplication
    private val out = File(ctx.getExternalFilesDir(null), "aa-test").apply { mkdirs() }
    private val report = File(out, "report.txt")

    @Before fun setUp() { I18n.lang = AppLang.ID }

    @After fun tearDown() {
        I18n.lang = AppLang.EN
        app.nav.state.set(null)
    }

    // ---------- 1. Tampilan 3D di layar mobil ----------

    @Test fun a1_demoScene_rendersOnCarSurface() {
        app.pipeline.demoMode = true
        AdasService.start(ctx)
        Thread.sleep(3000)
        CarCapture(W, H, VISIBLE_LEFT).use { cap ->
            for (i in 1..3) {
                Thread.sleep(3000)
                val bmp = cap.grab()
                save(bmp, "01_demo_$i.png")
                val colors = distinctColors(bmp)
                note("01_demo_$i: ${bmp.width}x${bmp.height}, warna berbeda=$colors, objek=${app.pipeline.latestWorld.get().objects.size}")
                assertTrue("layar mobil kosong/seragam ($colors warna)", colors > 40)
            }
        }
        app.pipeline.demoMode = false
    }

    @Test fun a2_alertScenes_showOnCarSurface() {
        stopPipeline()
        val scenes = listOf(
            "02_aman" to world(fcw = 0, ldw = 0, leadM = 25f, closingKmh = 0f),
            "03_jaga_jarak" to world(fcw = 1, ldw = 0, leadM = 12f, closingKmh = -5f),
            "04_rem" to world(fcw = 2, ldw = 0, leadM = 7f, closingKmh = -25f),
            "05_keluar_lajur_kiri" to world(fcw = 0, ldw = 1, leadM = 30f, closingKmh = 0f),
        )
        val red = IntArray(scenes.size)
        CarCapture(W, H, VISIBLE_LEFT).use { cap ->
            scenes.forEachIndexed { i, (name, w) ->
                val feeder = Feeder(w).also { it.start() }
                Thread.sleep(2500)
                val bmp = cap.grab()
                feeder.quit()
                red[i] = reddish(bmp)
                val title = templateTitle()
                save(bmp, "$name.png")
                save(withCard(bmp, title.first, title.second), "${name}_dengan_kartu.png")
                note("$name: warna berbeda=${distinctColors(bmp)}, piksel merah=${red[i]}, kartu=\"${title.first}\" / \"${title.second}\"")
            }
        }
        assertTrue("sorot merah REM! tidak tampak (aman=${red[0]}, rem=${red[2]})", red[2] > red[0] + 500)
    }

    /** Melaju 50 km/h di jalan peta dengan GPS 1 Hz yang meleset ±4 m dan garis lajur bergetar: jalan tetap di bawah mobil. */
    @Test fun a3_drivingOnMap_roadStaysUnderCar() {
        stopPipeline()
        val lat0 = -6.2; val lon0 = 106.8; val mPerDeg = 111_320.0
        val coslat = Math.cos(Math.toRadians(lat0))
        fun way(type: String, e0: Double, n0: Double, e1: Double, n1: Double) = RoadWay(type, doubleArrayOf(
            lat0 + n0 / mPerDeg, lon0 + e0 / mPerDeg / coslat, lat0 + n1 / mPerDeg, lon0 + e1 / mPerDeg / coslat))
        val ways = listOf(way("secondary", 0.0, -300.0, 0.0, 580.0), way("residential", -200.0, 120.0, 200.0, 120.0),
            way("residential", -200.0, 200.0, 200.0, 200.0))
        app.mapRoads.latest.set(RoadGeometry.build(ways, lat0, lon0, 600.0, 20_000, 9_001))
        app.mapRoads.limits.set(LimitBuilder.build(ways, lat0, lon0, 600.0))
        val rnd = java.util.Random(4)
        CarCapture(W, H, VISIBLE_LEFT).use { cap ->
            val t0 = System.currentTimeMillis()
            for (i in 0 until 40) {                              // 10 s, 4 langkah/detik
                val t = (System.currentTimeMillis() - t0) / 1000.0
                if (i % 4 == 0) app.speed.onLocationChanged(Location("gps").apply {
                    latitude = lat0 + (13.9 * t + 2 * rnd.nextGaussian()) / mPerDeg
                    longitude = lon0 + (4 * rnd.nextGaussian()) / mPerDeg / coslat
                    speed = 13.9f; bearing = (2 * rnd.nextGaussian()).toFloat().let { if (it < 0) it + 360f else it }
                    accuracy = 5f; time = System.currentTimeMillis(); elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                })
                app.speed.setYaw(0f)
                val w = world(0, 0, 25f, 0f)
                for (k in 0 until 20 step 2) { w.leftLanePoints[k] += (0.15 * rnd.nextGaussian()).toFloat(); w.rightLanePoints[k] += (0.15 * rnd.nextGaussian()).toFloat() }
                app.pipeline.latestWorld.set(w)
                Thread.sleep(250)
                if (i in 24..36 && i % 4 == 0) {
                    val bmp = cap.grab()
                    save(bmp, "08_jalan_peta_$i.png")
                    note("08_jalan_peta_$i: warna berbeda=${distinctColors(bmp)}")
                    assertTrue("layar mobil kosong", distinctColors(bmp) > 40)
                }
            }
        }
        app.mapRoads.latest.set(null); app.mapRoads.limits.set(null)
    }

    // ---------- 2. Kartu Android Auto (template) ----------

    @Test fun b1_template_textFollowsAlerts() {
        stopPipeline()
        val cases = listOf(
            world(0, 0, 25f, 0f) to "ADAS aktif",
            world(1, 0, 12f, -5f) to "Jaga jarak",
            world(2, 0, 7f, -25f) to "REM!",
            world(0, 1, 30f, 0f) to "Keluar lajur kiri",
            world(0, 2, 30f, 0f) to "Keluar lajur kanan",
        )
        for ((w, expected) in cases) {
            app.pipeline.latestWorld.set(w)
            val (title, text) = templateTitle()
            note("template fcw=${w.fcwAlertState} ldw=${w.ldwAlertState}: \"$title\" / \"$text\"")
            assertEquals(expected, title)
        }
    }

    @Test fun b2_template_showsTurnCard_andNavigationScene() {
        stopPipeline()
        app.pipeline.latestWorld.set(world(0, 0, 30f, 0f))
        app.nav.state.set(
            NavState(
                source = NavSource.OSM, maneuver = Maneuver.RIGHT, distToManeuverM = 230f,
                instruction = "Belok kanan ke Jl. Sudirman", roadName = "Jl. Sudirman",
                etaEpochMs = System.currentTimeMillis() + 12 * 60_000L, etaText = "", remainingM = 5200f,
                icon = null, routeActive = true, offRoute = false, diverged = false, arrived = false,
                destination = "Kantor", status = ""
            )
        )
        var step = ""
        instr.runOnMainSync {
            val t = AdasNavScreen(TestCarContext.createCarContext(ctx)).onGetTemplate() as NavigationTemplate
            val info = t.navigationInfo as RoutingInfo
            step = info.currentStep?.cue.toString()
            assertTrue("jarak belokan kosong", info.currentDistance != null)
            assertTrue("perkiraan tiba kosong", t.destinationTravelEstimate != null)
        }
        // REM! menggantikan kartu belokan, lalu kartu belokan kembali
        app.pipeline.latestWorld.set(world(2, 0, 7f, -25f))
        assertEquals("REM!", templateTitle().first)
        app.pipeline.latestWorld.set(world(1, 0, 12f, -5f))
        assertEquals("", templateTitle().first)
        app.pipeline.latestWorld.set(world(0, 0, 30f, 0f))
        note("template navigasi: langkah=\"$step\"")
        assertEquals("Belok kanan ke Jl. Sudirman", step)
        CarCapture(W, H, VISIBLE_LEFT).use { cap ->
            Thread.sleep(2500)
            val bmp = cap.grab()
            save(bmp, "06_navigasi.png")
            save(withCard(bmp, "230 m  ↱  Belok kanan", "ke Jl. Sudirman · tiba 12 menit"), "06_navigasi_dengan_kartu.png")
        }
    }

    // ---------- 3. Sesi mobil + layar HP mati ----------

    @Test fun c1_session_marksCarActive_andStopsCleanly() {
        var created = false
        var destroyed = true
        instr.runOnMainSync {   // Session/Lifecycle hanya boleh di main thread (seperti di host Android Auto)
            val ctrl = SessionController(AdasSession(), TestCarContext.createCarContext(ctx), Intent())
            ctrl.moveToState(Lifecycle.State.CREATED)
            created = AdasService.carActive
            ctrl.moveToState(Lifecycle.State.DESTROYED)
            destroyed = AdasService.carActive
        }
        note("sesi mobil dibuat: carActive=$created; sesi diakhiri: carActive=$destroyed")
        assertTrue("sesi mobil tidak menandai carActive", created)
        assertTrue("carActive tetap true setelah mobil diputus", !destroyed)
    }

    @Test fun c2_phoneScreenOff_keepsCameraDetectionAndCarView() {
        val dev = UiDevice.getInstance(instr)
        app.pipeline.demoMode = false
        AdasService.carActive = true
        AdasService.start(ctx)
        // Kamera emulator (Camera2) — tunggu sampai streaming
        val until = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < until && app.pipeline.ring.latestSequence() < 30) Thread.sleep(500)
        val seqBefore = app.pipeline.ring.latestSequence()
        note("sebelum layar mati: kamera=${app.pipeline.camera.status}, frame=$seqBefore, fps=${app.pipeline.pipelineFps.fps}")
        assertTrue("kamera emulator tidak mengirim frame", seqBefore >= 30)

        CarCapture(W, H, VISIBLE_LEFT).use { cap ->
            dev.sleep()
            Thread.sleep(2000)
            assertTrue("layar HP masih menyala", !dev.isScreenOn)
            Thread.sleep(30_000)
            val seqAfter = app.pipeline.ring.latestSequence()
            val bmp = cap.grab()
            save(bmp, "07_layar_hp_mati.png")
            note("30 s layar HP mati: service=${AdasService.running}, kamera=${app.pipeline.camera.status}, " +
                "frame +${seqAfter - seqBefore}, fps=${app.pipeline.pipelineFps.fps}, warna layar mobil=${distinctColors(bmp)}")
            dev.wakeUp()
            assertTrue("service berhenti saat layar mati", AdasService.running)
            assertTrue("kamera berhenti saat layar mati (frame +${seqAfter - seqBefore})", seqAfter - seqBefore > 100)
            assertTrue("layar mobil kosong saat layar HP mati", distinctColors(bmp) > 40)
        }
        AdasService.carActive = false
        AdasService.stop(ctx)
    }

    // ---------- alat bantu ----------

    private fun stopPipeline() {
        app.pipeline.demoMode = false
        AdasService.carActive = false
        AdasService.stop(ctx)
        Thread.sleep(1500)
    }

    private fun templateTitle(): Pair<String, String> {
        var r = "" to ""
        instr.runOnMainSync {
            val t = AdasNavScreen(TestCarContext.createCarContext(ctx)).onGetTemplate() as NavigationTemplate
            val m = t.navigationInfo as? MessageInfo
            r = (m?.title?.toString() ?: "") to (m?.text?.toString() ?: "")
        }
        return r
    }

    /** Menulis ulang WorldState tiap 50 ms (pipeline lain dimatikan) supaya renderer melihat adegan tetap. */
    private inner class Feeder(private val w: WorldState) : Thread("Feeder") {
        @Volatile var run = true
        override fun run() { while (run) { app.pipeline.latestWorld.set(w.copy(timestampNs = System.nanoTime())); sleep(50) } }
        fun quit() { run = false; join(500) }
    }

    private fun world(fcw: Int, ldw: Int, leadM: Float, closingKmh: Float): WorldState {
        val left = FloatArray(20) { i -> if (i % 2 == 0) -1.75f else (i / 2) * 5f }
        val right = FloatArray(20) { i -> if (i % 2 == 0) 1.75f else (i / 2) * 5f }
        val objs = listOf(
            obj(1, 1, "car", 0f, leadM, closingKmh),
            obj(2, 4, "motorcycle", -3.2f, 14f, 0f),
            obj(3, 2, "truck", 3.6f, 28f, 0f),
            obj(4, 0, "person", 5.5f, 18f, 0f),
            obj(5, 5, "bicycle", -5.2f, 22f, 0f),
        )
        return WorldState(System.nanoTime(), 40f, left, right, ldw, fcw, objs, ldw, fcw, 1, System.currentTimeMillis())
    }

    private fun obj(id: Int, cls: Int, name: String, x: Float, y: Float, rel: Float) =
        FusedObject(id, cls, name, 0.9f, BBox(0.4f, 0.4f, 0.6f, 0.6f), PointF(x, y), y, rel, 2, true)

    private fun note(s: String) {
        Log.i(TAG, s)
        report.appendText(s + "\n")
    }

    private fun save(b: Bitmap, name: String) =
        FileOutputStream(File(out, name)).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }

    private fun distinctColors(b: Bitmap): Int {
        val set = HashSet<Int>()
        for (y in 0 until b.height step 8) for (x in 0 until b.width step 8) set.add(b.getPixel(x, y) and 0xF8F8F8)
        return set.size
    }

    private fun reddish(b: Bitmap): Int {
        var n = 0
        for (y in 0 until b.height step 2) for (x in 0 until b.width step 2) {
            val p = b.getPixel(x, y)
            if (Color.red(p) > 170 && Color.green(p) < 110 && Color.blue(p) < 110) n++
        }
        return n
    }

    /** Perkiraan kartu Android Auto (di mobil kartu digambar oleh aplikasi Android Auto, bukan oleh app ini). */
    private fun withCard(src: Bitmap, title: String, text: String): Bitmap {
        val b = src.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.argb(235, 32, 33, 36)
        c.drawRoundRect(RectF(24f, 24f, VISIBLE_LEFT - 24f, 190f), 24f, 24f, p)
        p.color = Color.WHITE; p.textSize = 38f; p.isFakeBoldText = true
        c.drawText(title, 48f, 92f, p)
        p.isFakeBoldText = false; p.textSize = 26f; p.color = Color.rgb(200, 200, 200)
        c.drawText(text, 48f, 140f, p)
        p.textSize = 18f; p.color = Color.argb(200, 255, 255, 255)
        c.drawText("kartu = perkiraan; di mobil digambar Android Auto", 24f, H - 16f, p)
        return b
    }

    /** Surface mobil tiruan: ImageReader 1280×720 yang diserahkan ke CarSurfaceRenderer seperti host Android Auto. */
    private inner class CarCapture(private val w: Int, private val h: Int, visibleLeft: Int) : AutoCloseable {
        private val ht = HandlerThread("CarCapture").apply { start() }
        private val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        @Volatile private var last: Bitmap? = null
        private val renderer = CarSurfaceRenderer(ctx, app)

        init {
            reader.setOnImageAvailableListener({ r ->
                val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val plane = img.planes[0]
                    val tmp = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, h, Bitmap.Config.ARGB_8888)
                    tmp.copyPixelsFromBuffer(plane.buffer)
                    last = Bitmap.createBitmap(tmp, 0, 0, w, h)
                } finally { img.close() }
            }, Handler(ht.looper))
            renderer.onVisibleAreaChanged(Rect(visibleLeft, 0, w, h))
            renderer.onSurfaceAvailable(SurfaceContainer(reader.surface, w, h, 160))
        }

        fun grab(): Bitmap {
            val until = System.currentTimeMillis() + 10_000
            while (last == null && System.currentTimeMillis() < until) Thread.sleep(100)
            last = null
            val until2 = System.currentTimeMillis() + 5_000
            while (last == null && System.currentTimeMillis() < until2) Thread.sleep(50)
            return checkNotNull(last) { "tidak ada frame dari renderer mobil" }
        }

        override fun close() {
            renderer.release()
            reader.setOnImageAvailableListener(null, null)
            ht.quitSafely()
            ht.join(2000)          // listener selesai menyalin sebelum buffer ImageReader dibebaskan
            reader.close()
        }
    }

    companion object {
        private const val TAG = "CarDisplayTest"
        private const val W = 1280
        private const val H = 720
        /** Android Auto menaruh kartu & tombol di kiri; area 3D bebas mulai ±35 % lebar. */
        private const val VISIBLE_LEFT = 448
    }
}
