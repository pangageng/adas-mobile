package com.customadas.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import com.customadas.util.FpsCounter
import com.customadas.util.tr

/**
 * Kamera Android generik lewat Camera2 (v1.9) — untuk head unit / dashcam tanpa pustaka F-Vision.
 *
 * Memilih kamera eksternal (USB UVC yang dikenali sistem) lebih dulu, lalu kamera belakang, lalu kamera apa pun.
 * Frame YUV_420_888 diubah ke I420 1280×720 (skala nearest-neighbour bila ukuran sensor lain) ke buffer yang
 * dialokasikan sekali, lalu [FrameRingBuffer.write]. Laju tulis dibatasi ~[MAX_FPS] (ADAS & YOLO lebih lambat dari itu).
 * Tanpa pratinjau PiP (pratinjau native hanya untuk F-Vision); ADAS vendor tetap butuh pustakanya, YOLO jalan.
 */
class Camera2Source(private val ring: FrameRingBuffer, private val context: Context) : FrameSource {

    @Volatile override var status = FVisionCamera.Status.IDLE
        private set
    @Volatile override var message = ""
        private set
    @Volatile override var devicePath: String? = null
        private set
    override val fps = FpsCounter()
    override val hasNativePreview = false
    /** ADAS Mobile: HFOV lensa terpilih dari karakteristik Camera2 (NaN = tidak diketahui). */
    @Volatile var lensHfovDeg = Float.NaN
        private set

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    @Volatile private var opening = false

    private val out = ByteArray(FrameRingBuffer.I420_1280x720)
    private var mapX = IntArray(0)   // kolom sumber per kolom luma tujuan
    private var mapY = IntArray(0)
    private var srcW = 0
    private var srcH = 0
    private var lastWriteMs = 0L
    private var chromaRow = ByteArray(0)
    private var fpsRange: Range<Int>? = null

    // ADAS Mobile: kamera malam (lihat NightShutter). Permintaan hanya diganti di thread kamera.
    private var nightRange: Range<Int>? = null
    private var infinityFocus = false
    @Volatile private var exposureNs = 0L
    private val shutter = NightShutter()
    /** Mode malam sedang dipakai (diagnostik). */
    @Volatile var nightActive = false
        private set
    private val exposureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, r: TotalCaptureResult) {
            exposureNs = r.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
        }
    }

    @Synchronized
    override fun start(lastKnownPath: String?): Boolean {
        if (status == FVisionCamera.Status.STREAMING) return true
        if (opening) return false
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            status = FVisionCamera.Status.USB_PERMISSION
            message = tr("Allow the camera permission for ${com.customadas.BuildConfig.APP_NAME}", "Izinkan akses kamera untuk ${com.customadas.BuildConfig.APP_NAME}")
            return false
        }
        stop()
        val mgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = try { pickCamera(mgr) } catch (e: Exception) { null }
        if (id == null) {
            status = FVisionCamera.Status.NOT_FOUND
            message = tr("No Android camera found", "Kamera Android tidak ditemukan")
            return false
        }
        lensHfovDeg = try {
            val ch = mgr.getCameraCharacteristics(id)
            val sw = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: 0f
            val fl = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
            com.customadas.util.PhoneMount.hfovDeg(sw, fl)
        } catch (e: Exception) { Float.NaN }
        val size = try { pickSize(mgr, id) } catch (e: Exception) { null }
        if (size == null) {
            status = FVisionCamera.Status.OPEN_FAILED
            message = tr("Camera $id has no YUV output", "Kamera $id tanpa keluaran YUV")
            return false
        }
        fpsRange = if (com.customadas.BuildConfig.PHONE) try { pickFps(mgr, id) } catch (e: Exception) { null } else null
        nightRange = if (fpsRange == null) null else try { pickFps(mgr, id, NIGHT_FPS) } catch (e: Exception) { null }
        if (nightRange == fpsRange) nightRange = null
        infinityFocus = try { canFocusInfinity(mgr, id) } catch (e: Exception) { false }
        shutter.reset(); nightActive = false; exposureNs = 0L
        prepareMaps(size.width, size.height)
        val t = HandlerThread("Camera2").apply { start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
        r.setOnImageAvailableListener({ onImage(it) }, h)
        reader = r
        devicePath = "camera2:$id ${size.width}x${size.height}"
        status = FVisionCamera.Status.SEARCHING
        message = tr("Opening camera $id…", "Membuka kamera $id…")
        opening = true
        return try {
            openCamera(mgr, id, r, h)
            false   // STREAMING setelah frame pertama
        } catch (e: Exception) {
            opening = false
            fail(tr("Camera open failed: ${e.javaClass.simpleName}", "Gagal membuka kamera: ${e.javaClass.simpleName}"))
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCamera(mgr: CameraManager, id: String, r: ImageReader, h: Handler) {
        mgr.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(cam: CameraDevice) {
                device = cam
                try {
                    @Suppress("DEPRECATION")
                    cam.createCaptureSession(listOf(r.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            session = s
                            try {
                                s.setRepeatingRequest(request(cam, r, night = false), exposureCallback, h)
                            } catch (e: Exception) {
                                fail(tr("Camera request failed: ${e.javaClass.simpleName}", "Permintaan kamera gagal: ${e.javaClass.simpleName}"))
                            }
                            opening = false
                        }

                        override fun onConfigureFailed(s: CameraCaptureSession) {
                            opening = false
                            fail(tr("Camera session failed", "Sesi kamera gagal"))
                        }
                    }, h)
                } catch (e: Exception) {
                    opening = false
                    fail(tr("Camera session failed: ${e.javaClass.simpleName}", "Sesi kamera gagal: ${e.javaClass.simpleName}"))
                }
            }

            override fun onDisconnected(cam: CameraDevice) {
                opening = false
                fail(tr("Camera disconnected", "Kamera terputus"))
            }

            override fun onError(cam: CameraDevice, error: Int) {
                opening = false
                fail(tr("Camera error $error (used by another app?)", "Galat kamera $error (dipakai app lain?)"))
            }
        }, h)
    }

    private fun request(cam: CameraDevice, r: ImageReader, night: Boolean): CaptureRequest =
        cam.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            addTarget(r.surface)
            (if (night) nightRange else fpsRange)?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            if (night && infinityFocus) {
                // autofokus sering mencari-cari di tempat gelap; jalan selalu jauh → kunci di tak hingga
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
            }
        }.build()

    /** Dipanggil AdasWorker ±1×/s: pilih waktu buka pendek (malam, berjalan) atau normal. */
    fun updateNight(enabled: Boolean, speedKmh: Float, hot: Boolean, tooDark: Boolean, nowMs: Long) {
        if (nightRange == null) return
        val want = shutter.update(enabled, exposureNs, speedKmh, hot, tooDark, nowMs)
        if (want == nightActive) return
        nightActive = want
        handler?.post {
            val cam = device ?: return@post
            val s = session ?: return@post
            val r = reader ?: return@post
            try {
                s.setRepeatingRequest(request(cam, r, want), exposureCallback, handler)
                Log.i(TAG, "Kamera malam ${if (want) "aktif: $nightRange" else "selesai: $fpsRange"}")
            } catch (e: Exception) {
                Log.w(TAG, "ganti mode malam gagal: $e")
            }
        }
    }

    private fun canFocusInfinity(mgr: CameraManager, id: String): Boolean {
        val ch = mgr.getCameraCharacteristics(id)
        val cal = ch.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION) ?: return false
        val af = ch.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: return false
        return cal != CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED &&
            CaptureRequest.CONTROL_AF_MODE_OFF in af && (ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f
    }

    private fun fail(msg: String) {
        Log.w(TAG, msg)
        status = FVisionCamera.Status.OPEN_FAILED
        message = msg
        closeCamera()
    }

    private fun onImage(r: ImageReader) {
        val img = try { r.acquireLatestImage() } catch (e: Exception) { null } ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastWriteMs < MIN_INTERVAL_MS) return
            lastWriteMs = now
            toI420(img)
            ring.write(out)
            fps.tick()
            if (status != FVisionCamera.Status.STREAMING) {
                status = FVisionCamera.Status.STREAMING
                message = tr("Streaming from ${devicePath}", "Streaming dari ${devicePath}")
                Log.i(TAG, message)
            }
        } catch (e: Exception) {
            Log.w(TAG, "frame: $e")
        } finally {
            img.close()
        }
    }

    /** YUV_420_888 (stride apa pun) → I420 1280×720 di [out]; tanpa alokasi. */
    private fun toI420(img: Image) {
        val planes = img.planes
        val yP = planes[0]; val uP = planes[1]; val vP = planes[2]
        val yBuf = yP.buffer; val uBuf = uP.buffer; val vBuf = vP.buffer
        val yRow = yP.rowStride; val yPix = yP.pixelStride
        val cRow = uP.rowStride; val cPix = uP.pixelStride
        val vRow = vP.rowStride; val vPix = vP.pixelStride
        val same = srcW == OUT_W && srcH == OUT_H
        // Y
        if (same && yPix == 1) {
            for (y in 0 until OUT_H) { yBuf.position(y * yRow); yBuf.get(out, y * OUT_W, OUT_W) }
        } else {
            for (y in 0 until OUT_H) {
                val row = mapY[y] * yRow; val o = y * OUT_W
                for (x in 0 until OUT_W) out[o + x] = yBuf.get(row + mapX[x] * yPix)
            }
        }
        // U, V (setengah resolusi)
        val cw = OUT_W / 2; val ch = OUT_H / 2
        val uBase = OUT_W * OUT_H; val vBase = uBase + cw * ch
        if (same && cPix == 1 && vPix == 1) {
            for (y in 0 until ch) {
                uBuf.position(y * cRow); uBuf.get(out, uBase + y * cw, cw)
                vBuf.position(y * vRow); vBuf.get(out, vBase + y * cw, cw)
            }
        } else {
            // HP: U/V berselang (pixelStride 2) — salin per baris, jauh lebih murah dari ByteBuffer.get per piksel
            if (same && cPix == vPix && cRow == vRow) {
                val n = (cw - 1) * cPix + 1
                if (chromaRow.size < n) chromaRow = ByteArray(n)
                val tmp = chromaRow
                for (y in 0 until ch) {
                    var o = uBase + y * cw
                    uBuf.position(y * cRow); uBuf.get(tmp, 0, n)
                    var i = 0
                    while (i < n) { out[o++] = tmp[i]; i += cPix }
                    o = vBase + y * cw
                    vBuf.position(y * vRow); vBuf.get(tmp, 0, n)
                    i = 0
                    while (i < n) { out[o++] = tmp[i]; i += cPix }
                }
                return
            }
            for (y in 0 until ch) {
                val sy = mapY[y * 2] / 2
                val ur = sy * cRow; val vr = sy * vRow; val o = y * cw
                for (x in 0 until cw) {
                    val sx = mapX[x * 2] / 2
                    out[uBase + o + x] = uBuf.get(ur + sx * cPix)
                    out[vBase + o + x] = vBuf.get(vr + sx * vPix)
                }
            }
        }
    }

    private fun prepareMaps(w: Int, h: Int) {
        srcW = w; srcH = h
        mapX = IntArray(OUT_W) { (it.toLong() * w / OUT_W).toInt().coerceIn(0, w - 1) }
        mapY = IntArray(OUT_H) { (it.toLong() * h / OUT_H).toInt().coerceIn(0, h - 1) }
    }

    private fun pickCamera(mgr: CameraManager): String? {
        val ids = mgr.cameraIdList
        if (ids.isEmpty()) return null
        fun facing(id: String) = mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
        return ids.firstOrNull { facing(it) == CameraCharacteristics.LENS_FACING_EXTERNAL }
            ?: ids.firstOrNull { facing(it) == CameraCharacteristics.LENS_FACING_BACK }
            ?: ids.first()
    }

    /** 1280×720 bila ada; selain itu ukuran 16:9 terdekat (atau terdekat apa pun) — diskalakan ke 1280×720. */
    private fun pickSize(mgr: CameraManager, id: String): Size? {
        val map = mgr.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val sizes = map.getOutputSizes(ImageFormat.YUV_420_888) ?: return null
        if (sizes.isEmpty()) return null
        sizes.firstOrNull { it.width == OUT_W && it.height == OUT_H }?.let { return it }
        val wide = sizes.filter { kotlin.math.abs(it.width * 9 - it.height * 16) <= it.height }
        val pool = if (wide.isNotEmpty()) wide else sizes.toList()
        return pool.minByOrNull { kotlin.math.abs(it.width * it.height - OUT_W * OUT_H) }
    }

    /** HP: sensor & ISP cukup jalan secepat frame yang dipakai ([MAX_FPS]), bukan 30 fps → lebih dingin. */
    private fun pickFps(mgr: CameraManager, id: String, want: Int = MAX_FPS): Range<Int>? {
        val r = mgr.getCameraCharacteristics(id).get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
        val i = com.customadas.util.HeatPolicy.pickFpsRange(IntArray(r.size) { r[it].lower }, IntArray(r.size) { r[it].upper }, want)
        return r.getOrNull(i)?.also { Log.i(TAG, "Rentang fps kamera: $it") }
    }

    private fun closeCamera() {
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { device?.close() } catch (_: Exception) {}
        device = null
        try { reader?.close() } catch (_: Exception) {}
        reader = null
        thread?.quitSafely()
        thread = null
        handler = null
    }

    @Synchronized
    override fun stop() {
        opening = false
        closeCamera()
        if (status != FVisionCamera.Status.IDLE) status = FVisionCamera.Status.STOPPED
    }

    companion object {
        private const val TAG = "Camera2Source"
        private const val OUT_W = 1280
        private const val OUT_H = 720
        private const val MAX_FPS = 15
        private const val NIGHT_FPS = 30
        private const val MIN_INTERVAL_MS = 1000L / MAX_FPS - 5
    }
}
