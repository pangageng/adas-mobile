package com.customadas.pipeline

import android.content.Context
import android.os.Process
import android.util.Log
import com.customadas.adas.AdasConfig
import com.customadas.adas.AdasEngine
import com.customadas.adas.AdasResult
import com.customadas.camera.Camera2Source
import com.customadas.camera.FVisionCamera
import com.customadas.camera.FrameSource
import com.customadas.camera.FrameRingBuffer
import com.customadas.camera.ReplaySource
import com.customadas.fusion.PerceptionFusion
import com.customadas.fusion.WorldState
import com.customadas.util.CalibrationManager
import com.customadas.util.FpsCounter
import com.customadas.util.SpeedProvider
import com.customadas.util.ThermalMonitor
import com.customadas.yolo.Detection
import com.customadas.yolo.YoloEngine
import java.util.concurrent.atomic.AtomicReference

/**
 * Orkestrator (Agent 1): kamera -> ring buffer -> [ADAS vendor + YOLO] -> fusion -> WorldState.
 *
 * Threading:
 *   - Thread native kamera : hanya menyalin frame ke [FrameRingBuffer]
 *   - Thread "AdasWorker"  : SEMUA panggilan JNI ADAS + fusion (state native tidak thread-safe)
 *   - Thread "YoloWorker"  : SEMUA panggilan TFLite (GPU delegate terikat thread). Asinkron (v0.7):
 *                            menyalin frame terbaru (copyLatest) lalu inferensi; hasil diterbitkan lewat
 *                            [latestDets]. YOLO (~65-130 ms di Mali-G52) tidak lagi menahan ADAS/fusi,
 *                            dan init GPU yang lama tidak menunda start kamera.
 *   - GL thread renderer   : membaca [latestWorld] (AtomicReference, lock-free)
 *   - Main thread          : HUD Compose (polling [stats] + world ~10 Hz)
 *
 * Throttling: YOLO jalan berurutan secepat latensinya; jarak minimum = N_termal periode frame (CRITICAL = mati).
 */
class AdasPipeline(
    context: Context,
    private val calibration: CalibrationManager,
    private val speed: SpeedProvider
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("pipeline", Context.MODE_PRIVATE)

    val ring = FrameRingBuffer()
    /** Dashcam F-Vision (pustaka vendor). */
    val fvision = FVisionCamera(ring, appContext)
    /** v1.9: kamera Android generik (Camera2), dipakai bila pustaka F-Vision tidak ada atau dipilih di Pengaturan. */
    val androidCamera by lazy { Camera2Source(ring, appContext) }
    /** Sumber kamera pilihan: "auto" / "fvision" / "android" ([com.customadas.util.AppPrefs.CAM_AUTO] dst.). */
    @Volatile var cameraSource: String = "auto"
    @Volatile private var activeCamera: FrameSource = fvision
    /** Sumber kamera yang sedang dipakai (dibaca HUD). */
    val camera: FrameSource get() = activeCamera

    private fun wantedCamera(): FrameSource = when (cameraSource) {
        "fvision" -> fvision
        "android" -> androidCamera
        else -> if (com.customadas.util.VendorLibs.cameraAvailable(appContext)) fvision else androidCamera
    }
    /** Pemutar ulang sesi rekaman sebagai pengganti kamera (Fase 5). */
    val replay = ReplaySource(ring)
    @Volatile private var replayTarget: java.io.File? = null
    @Volatile private var replayChange = false

    /** Mulai replay folder sesi ([dir] != null) atau kembali ke kamera ([dir] == null). Diterapkan di worker. */
    fun setReplay(dir: java.io.File?) {
        replayTarget = dir
        replayChange = true
    }

    /** Kecepatan ego efektif: dari log sesi saat replay, selain itu SpeedProvider. */
    val egoSpeedKmh: Float get() = if (replay.isRunning) replay.speedKmh else speed.currentKmh
    val adas = AdasEngine(appContext, calibration)
    val yolo = YoloEngine(appContext)
    private val fusion = PerceptionFusion()
    /** ADAS Mobile: jalan rusak / HP terguncang → FCW kritis butuh konfirmasi lebih lama. */
    fun setRoadShake(shaky: Boolean) { fusion.roadShake = shaky }
    /** Estimasi horizon otomatis (dibaca wizard kalibrasi). */
    val autoHorizon get() = fusion.autoHorizon
    private val demo = DemoScenario()

    /** WorldState terbaru — dibaca renderer & HUD. Tidak pernah null. */
    val latestWorld = AtomicReference(emptyWorld())

    @Volatile var demoMode: Boolean = prefs.getBoolean(K_DEMO, false)
        set(value) {
            field = value
            prefs.edit().putBoolean(K_DEMO, value).apply()
        }
    @Volatile var yoloEnabled = true
    @Volatile var adasEnabled = true
    @Volatile var thermalLevel = ThermalMonitor.Level.NORMAL
    /** ADAS Mobile: hemat panas (AppPrefs.coolMode). */
    @Volatile var coolMode = true
    private val heatEvery: Int
        get() = com.customadas.util.HeatPolicy.yoloEvery(thermalLevel, com.customadas.BuildConfig.PHONE, coolMode, fusion.hazard)

    /** Model YOLO pilihan (nama file assets atau "auto"); diganti di thread worker. */
    @Volatile var yoloModel: String = "auto"
        private set
    @Volatile private var yoloReload = false

    fun setYoloModel(model: String) {
        if (model == yoloModel) return
        yoloModel = model
        yoloReload = true
    }

    /** YOLO tiap N frame (latensi + termal), Fase 6. duty 1.0: YOLO asinkron tidak memakan waktu worker. */
    val yoloScheduler = YoloScheduler(duty = 1.0f)

    /** Deteksi YOLO terbaru (diterbitkan YoloWorker, dibaca AdasWorker). */
    private val latestDets = AtomicReference<List<Detection>>(emptyList())
    @Volatile private var latestDetsNs = 0L
    /** Waktu gambar sumber [latestDets] diambil (≠ waktu hasil jadi); fusi memakainya sebagai waktu pengukuran. */
    @Volatile private var latestDetsFrameNs = 0L
    /** fps sumber frame (kamera / replay 10) — ditulis worker, dibaca YoloWorker. */
    @Volatile private var sourceFps = 30f
    /**
     * true setelah init YOLO pertama selesai (berhasil/gagal). Kamera baru dibuka setelahnya: kompilasi kernel
     * GPU (~20 s tanpa cache) membuat pembacaan USB di startPreview native gagal, dan jalur error
     * libuvccamera-lib memanggil DetachCurrentThread pada thread Java -> abort ("attempting to detach while
     * still running code"). Terverifikasi di TS10s (v0.7.0).
     */
    @Volatile private var yoloInitDone = false
    private var yoloThread: Thread? = null

    val pipelineFps = FpsCounter()
    val adasFps = FpsCounter()
    val yoloFps = FpsCounter()

    @Volatile var lastAdasMs = 0f
    /** v1.9: warna lampu lalu lintas terbaru ([com.customadas.assist.TrafficLightColor]), tinggi kotaknya & waktunya (YoloWorker). */
    @Volatile var lightColor = 0
        private set
    @Volatile var lightHeight = 0f
        private set
    @Volatile var lightNs = 0L
        private set
    /** v1.7: rata-rata kecerahan gambar kamera 0..255 (tiap ~1 s; NaN tanpa kamera/DEMO) → lampu mobil otomatis. */
    @Volatile var frameLuma = Float.NaN
    private var lumaMs = 0L
        private set
    /** ADAS Mobile: gambar kamera terlalu gelap untuk mengenali objek ([com.customadas.assist.DarkView]). */
    @Volatile var cameraDark = false
        private set
    private val darkView = com.customadas.assist.DarkView()
    /** ADAS Mobile: AppPrefs.nightCamera. */
    @Volatile var nightCamera = true

    private fun noFrameLight() { frameLuma = Float.NaN; darkView.reset(); cameraDark = false }

    @Volatile private var running = false
    @Volatile private var calibDirty = true
    @Volatile private var configDirty: AdasConfig? = null

    /** Konfigurasi ADAS terakhir yang diminta UI (dipakai ulang saat kalibrasi berubah). */
    @Volatile var adasConfig: AdasConfig = loadAdasConfig()
        private set
    private var worker: Thread? = null

    private val calibListener = CalibrationManager.Listener { calibDirty = true }

    /** Diinginkan berjalan (start tanpa stop sesudahnya) — dipakai start tertunda. */
    @Volatile private var wanted = false

    @Synchronized
    fun start() {
        wanted = true
        if (running) return
        // Worker lama (stop() timeout, mis. YOLO masih kompilasi kernel GPU 20 s) harus benar-benar selesai:
        // JNI ADAS/kamera tidak boleh dobel. Uji TS10s v1.2.1: dulu start "ditunda" tanpa coba lagi → pipeline mati.
        val old = listOfNotNull(worker, yoloThread).filter { it.isAlive }
        if (old.isNotEmpty()) {
            Log.w(TAG, old.joinToString { it.name } + " lama belum berhenti; start ditunda sampai selesai")
            Thread({
                for (t in old) t.join(DEFERRED_START_MAX_MS)
                if (old.any { it.isAlive }) Log.e(TAG, "worker lama macet; pipeline tidak dimulai")
                else if (wanted) start()
            }, "PipelineStart").apply { isDaemon = true; start() }
            return
        }
        launch()
    }

    private fun launch() {
        running = true
        yoloInitDone = false
        calibration.addListener(calibListener)
        worker = Thread({ loop() }, "AdasWorker").apply { start() }
        yoloThread = Thread({ yoloLoop() }, "YoloWorker").apply { start() }
    }

    @Synchronized
    fun stop() {
        wanted = false
        running = false
        calibration.removeListener(calibListener)
        worker?.join(1500)
        if (worker?.isAlive != true) worker = null
        yoloThread?.join(1500)
        if (yoloThread?.isAlive != true) yoloThread = null
    }

    /** Ubah konfigurasi ADAS (diterapkan di thread worker). */
    fun updateAdasConfig(cfg: AdasConfig) {
        adasConfig = cfg
        configDirty = cfg
        prefs.edit()
            .putInt("ldw_en", cfg.isLdwEnable)
            .putInt("fcw_en", cfg.isFcwEnable)
            .putInt("stopgo_en", cfg.isStopgoEnable)
            .putInt("ldw_minv", cfg.ldwMinVelocity)
            .putInt("fcw_minv", cfg.fcwMinVelocity)
            .putInt("ldw_sens", cfg.ldwSensitivity)
            .putInt("fcw_sens", cfg.fcwSensitivity)
            .apply()
    }

    private fun loadAdasConfig(): AdasConfig {
        val d = AdasConfig()
        return AdasConfig(
            isLdwEnable = prefs.getInt("ldw_en", d.isLdwEnable),
            isFcwEnable = prefs.getInt("fcw_en", d.isFcwEnable),
            isStopgoEnable = prefs.getInt("stopgo_en", d.isStopgoEnable),
            ldwMinVelocity = prefs.getInt("ldw_minv", d.ldwMinVelocity),
            fcwMinVelocity = prefs.getInt("fcw_minv", d.fcwMinVelocity),
            ldwSensitivity = prefs.getInt("ldw_sens", d.ldwSensitivity),
            fcwSensitivity = prefs.getInt("fcw_sens", d.fcwSensitivity)
        )
    }

    /** ADAS Mobile: deteksi lajur + LDW sendiri bila pustaka vendor tidak ada (kamera HP / USB biasa). */
    val visionLanes = com.customadas.adas.VisionLaneAdas()
    @Volatile var ownLanes = true

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        Log.i(TAG, "Worker mulai")

        // Init ADAS di thread ini (state native terikat thread worker). YOLO di-init oleh YoloWorker.
        val adasOk = adas.init()
        Log.i(TAG, "ADAS init=$adasOk state=${adas.state} ${adas.lastError}")

        var lastSeq = 0L
        var lastCameraTryMs = 0L
        var lastAdasResult: AdasResult? = null
        var lastAdasNs = 0L
        val yoloWaitDeadline = System.currentTimeMillis() + YOLO_INIT_WAIT_MS

        while (running) {
            if (calibDirty) {
                calibDirty = false
                val c = calibration.current()
                fusion.configure(c)
                demo.configure(c)
                if (adasOk) runCatching { adas.applyConfig(adasConfig) }
                visionLanes.configure(c)
            }
            configDirty?.let { cfg ->
                configDirty = null
                if (adasOk) runCatching { adas.applyConfig(cfg) }
            }

            if (replayChange) {
                replayChange = false
                val target = replayTarget
                if (target != null) {
                    camera.stop()          // satu produsen ring buffer saja
                    replay.start(target)
                } else {
                    replay.stop()
                }
            }

            if (demoMode) {
                noFrameLight()
                val ego = demo.egoSpeedKmh
                val world = fusion.fuse(demo.adasResult(), demo.detections(), ego)
                latestWorld.set(world)
                pipelineFps.tick()
                sleepQuietly(DEMO_PERIOD_MS)
                continue
            }

            // v1.9: ganti sumber kamera bila pilihan berubah (satu produsen ring buffer saja)
            val wanted = wantedCamera()
            if (wanted !== activeCamera) {
                activeCamera.stop()
                activeCamera = wanted
                lastCameraTryMs = 0L
            }

            // Kamera: (re)connect bila belum streaming
            val replaying = replay.isRunning
            if (!replaying && camera.status != FVisionCamera.Status.STREAMING) {
                noFrameLight()
                val now = System.currentTimeMillis()
                if (!yoloInitDone && now < yoloWaitDeadline) {   // lihat [yoloInitDone]
                    sleepQuietly(50)
                    continue
                }
                if (now - lastCameraTryMs > CAMERA_RETRY_MS && camera.status != FVisionCamera.Status.LIB_LOAD_FAILED) {
                    lastCameraTryMs = now
                    if (camera.start(prefs.getString(K_USB_PATH, null))) {
                        prefs.edit().putString(K_USB_PATH, camera.devicePath).apply()
                    }
                }
                sleepQuietly(50)
                continue
            }

            val slot = ring.acquireLatest(lastSeq)
            if (slot < 0) {
                ring.awaitNewer(lastSeq, FRAME_WAIT_MS)   // tidur sampai kamera menulis frame (bukan polling)
                continue
            }
            lastSeq = ring.sequence(slot)
            val frame = ring.buffer(slot)
            val egoKmh = if (replaying) replay.speedKmh else speed.currentKmh
            try {
                if (adasEnabled) {
                    // ADAS Mobile: tanpa libAdasLib vendor → deteksi lajur sendiri (format hasil sama)
                    val r = if (adasOk) adas.process(frame, 1280, 720, egoKmh)
                    else if (ownLanes) visionLanes.process(frame, egoKmh, adasConfig)
                    else null
                    if (r != null) {
                        lastAdasResult = r
                        lastAdasNs = r.timestampNs
                        lastAdasMs = r.processTimeMs
                        adasFps.tick()
                    }
                }
                sourceFps = if (replaying) REPLAY_FPS else camera.fps.fps
                val nowMs = System.currentTimeMillis()
                if (nowMs - lumaMs >= 1000L) {
                    lumaMs = nowMs
                    frameLuma = com.customadas.assist.Headlights.meanLuma(frame, 1280, 720)
                    if (com.customadas.BuildConfig.PHONE) {
                        val mono = android.os.SystemClock.elapsedRealtime()
                        cameraDark = darkView.update(frame, 1280, 720, mono)
                        if (!replaying && camera === androidCamera) androidCamera.updateNight(nightCamera, egoKmh,
                            thermalLevel >= ThermalMonitor.Level.HOT, cameraDark, mono)
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Error proses frame", t)
            } finally {
                ring.release(slot)
            }

            val adasFresh = if (System.nanoTime() - lastAdasNs < ADAS_STALE_NS) lastAdasResult else null
            val detFrameNs = latestDetsFrameNs      // dibaca SEBELUM daftarnya (YoloWorker menulis daftar dulu)
            val dets = if (yoloEnabled && System.nanoTime() - latestDetsNs < YOLO_STALE_NS) latestDets.get()
            else emptyList()
            fusion.fcwSensitivity = adasConfig.fcwSensitivity
            latestWorld.set(fusion.fuse(adasFresh, dets, egoKmh, detNs = detFrameNs))
            pipelineFps.tick()
        }

        replay.stop()
        camera.stop()
        adas.release()
        Log.i(TAG, "Worker berhenti")
    }

    /**
     * YoloWorker: init (cache kernel GPU) -> loop salin frame terbaru -> deteksi -> terbitkan.
     * Jarak antar-awal inferensi >= N_termal × periode frame (latensi membatasi sendiri); tanpa alokasi selain
     * daftar hasil NMS (sama seperti sebelumnya).
     */
    private fun yoloLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
        yoloReload = false   // init pertama sudah memakai yoloModel terbaru
        val ok = try {
            yolo.init(preferredModel = yoloModel.takeIf { it != "auto" })
        } finally {
            yoloInitDone = true
        }
        Log.i(TAG, "YOLO init=$ok backend=${yolo.backend} initMs=${yolo.lastInitMs.toInt()} ${yolo.error}")
        val frame = ByteArray(ring.frameSize)
        var lastSeq = 0L        // latestSequence() = 0 bila belum ada frame
        var lastStartNs = 0L
        while (running) {
            if (yoloReload) {
                yoloReload = false
                yolo.close()
                yoloScheduler.reset()
                val r = yolo.init(preferredModel = yoloModel.takeIf { it != "auto" })
                Log.i(TAG, "YOLO ganti model -> ${yolo.modelName} ok=$r backend=${yolo.backend} initMs=${yolo.lastInitMs.toInt()}")
            }
            if (demoMode || !yoloEnabled || !yolo.isReady) {
                if (!yoloEnabled) latestDets.set(emptyList())
                sleepQuietly(50)
                continue
            }
            val fps = sourceFps
            val every = yoloScheduler.update(heatEvery, fps)
            if (every == 0) {           // termal CRITICAL: YOLO mati
                latestDets.set(emptyList())
                sleepQuietly(100)
                continue
            }
            // Asinkron: latensi sudah membatasi laju sendiri -> jarak minimum hanya dari termal.
            // [every] (latensi + termal) tetap dihitung untuk HUD "1/N".
            val periodNs = (1e9f / (if (fps > 1f) fps else 30f)).toLong()
            val waitMs = (lastStartNs + heatEvery * periodNs - System.nanoTime()) / 1_000_000L
            if (waitMs > 0) {
                sleepQuietly(minOf(waitMs, 50L))
                continue
            }
            // Cek nomor urut DULU: copyLatest menyalin 1,38 MB sambil memegang lock produsen.
            if (ring.latestSequence() <= lastSeq) {
                ring.awaitNewer(lastSeq, FRAME_WAIT_MS)
                continue
            }
            val seq = ring.copyLatest(frame)
            if (seq < 0 || seq == lastSeq) continue
            lastSeq = seq
            lastStartNs = System.nanoTime()
            try {
                val dets = yolo.detect(frame)
                yoloScheduler.onInference(yolo.lastInferenceMs + yolo.lastPreprocessMs)
                val li = com.customadas.assist.TrafficLightColor.pick(dets)
                if (li >= 0) {
                    val b = dets[li].bbox
                    lightColor = com.customadas.assist.TrafficLightColor.classify(frame, 1280, 720, b.left, b.top, b.right, b.bottom)
                    lightHeight = b.height()
                } else { lightColor = 0; lightHeight = 0f }
                lightNs = System.nanoTime()
                latestDets.set(dets)
                latestDetsNs = System.nanoTime()
                latestDetsFrameNs = lastStartNs
                yoloFps.tick()
            } catch (t: Throwable) {
                Log.e(TAG, "Error YOLO", t)
            }
        }
        yolo.close()
        latestDets.set(emptyList())
        Log.i(TAG, "YoloWorker berhenti")
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }

    companion object {
        private const val DEFERRED_START_MAX_MS = 60_000L
        private const val TAG = "AdasPipeline"
        private const val K_DEMO = "demo_mode"
        private const val K_USB_PATH = "usb_path"
        private const val CAMERA_RETRY_MS = 3000L
        private const val DEMO_PERIOD_MS = 66L
        private const val ADAS_STALE_NS = 500_000_000L
        /** Deteksi YOLO lebih tua dari ini tidak dipakai fusi (YOLO macet / kamera putus). */
        private const val YOLO_STALE_NS = 1_000_000_000L
        private const val REPLAY_FPS = 10f
        /** Batas tunggu frame baru — tetap bangun berkala untuk cek running/flag. */
        private const val FRAME_WAIT_MS = 50L
        private const val YOLO_INIT_WAIT_MS = 45_000L

        fun emptyWorld() = WorldState(
            timestampNs = 0L,
            egoSpeedKmh = 0f,
            leftLanePoints = FloatArray(0),
            rightLanePoints = FloatArray(0),
            ldwAlertState = 0,
            fcwAlertState = 0,
            objects = emptyList(),
            ldwState = 0,
            fcwState = 0,
            verifyResult = 0,
            timestampEpochMs = 0L
        )
    }
}
