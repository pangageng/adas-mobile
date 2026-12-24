package com.customadas.yolo

import com.customadas.util.tr

import android.content.Context
import android.util.Log
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.gpu.GpuDelegateFactory
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * YOLOv8n TFLite engine (Agent 3).
 *
 * - Model: lihat [MODEL_CANDIDATES]; input persegi (416x416) atau persegi panjang (v0.8: 256x416, 384x640 —
 *   tanpa ~44% padding letterbox). Geometri: [YoloGeometry].
 *   -> versi float (bila ada). Export: scripts/export_yolo.py
 * - Delegate: GPU (Mali-G52) bila didukung -> fallback CPU XNNPACK 4 thread.
 * - Output YOLOv8: [1, 4+nc, N] atau [1, N, 4+nc]; box xywh (ternormalisasi
 *   atau piksel input — dideteksi otomatis). nc=8 (custom jalan) atau nc=80
 *   (COCO, dipetakan ke 8 kelas jalan).
 * - NMS per-kelas IoU 0.45, conf > 0.25. Buffer kandidat pre-allocated.
 *
 * WAJIB dipakai dari SATU thread (GPU delegate terikat ke thread pembuatnya).
 */
class YoloEngine(private val context: Context) {

    enum class Backend { NONE, GPU, CPU_XNNPACK }

    @Volatile var backend = Backend.NONE
        private set
    @Volatile var modelName = ""
        private set
    @Volatile var lastInferenceMs = 0f
        private set
    @Volatile var lastPreprocessMs = 0f
        private set
    @Volatile var error = ""
        private set
    /** Lama pembuatan interpreter GPU terakhir (ms) — besar bila cache kernel belum ada. */
    @Volatile var lastInitMs = 0f
        private set

    val isReady: Boolean get() = interpreter != null

    /** Jalur preprocess aktif: "NEON" (native-bridge) atau "KOTLIN". */
    val preprocessBackend: String get() = pre.backendName

    var confThreshold = 0.25f
    var iouThreshold = 0.45f

    private var interpreter: Interpreter? = null
    private var gpuDelegate: GpuDelegate? = null
    private val pre = YoloPreprocessor()

    private lateinit var inputBuffer: ByteBuffer
    private lateinit var outputBuffer: ByteBuffer
    /** View float atas [outputBuffer] (dibuat sekali) — baca per indeks tanpa getFloat(byteOffset). */
    private lateinit var outputFloats: FloatBuffer
    private var outFloat = false
    private var outScale = 1f
    private var outZero = 0
    private var channels = 0      // 4 + nc
    private var anchors = 0       // N
    private var channelsFirst = true
    private var numClasses = 0
    private var coordsNormalized = true
    /** Indeks kanal kelas sumber untuk tiap kelas jalan (0..7), -1 = tidak ada. */
    private val srcClassOfRoad = IntArray(8) { -1 }

    // Kandidat (pre-allocated)
    private val candBox = FloatArray(MAX_CAND * 4)
    private val candScore = FloatArray(MAX_CAND)
    private val candClass = IntArray(MAX_CAND)
    private val order = IntArray(MAX_CAND)
    private val suppressed = BooleanArray(MAX_CAND)
    private var candCount = 0

    /** Inisialisasi interpreter. @return true jika model berhasil dimuat. */
    fun init(frameW: Int = 1280, frameH: Int = 720, preferredModel: String? = null): Boolean {
        if (interpreter != null) return true
        val model = preferredModel?.takeIf { it in MODEL_CANDIDATES && assetExists(it) }
            ?: MODEL_CANDIDATES.firstOrNull { assetExists(it) }
        if (model == null) {
            error = tr("YOLO model missing from assets (run scripts/export_yolo.py)", "Model YOLO tidak ada di assets (jalankan scripts/export_yolo.py)")
            Log.w(TAG, error)
            return false
        }
        val buffer = try {
            loadModel(model)
        } catch (e: Exception) {
            error = tr("Failed to load $model: ${e.message}", "Gagal memuat $model: ${e.message}")
            Log.e(TAG, error, e)
            return false
        }
        interpreter = createInterpreter(buffer, cacheToken(model, buffer.capacity()))
        val interp = interpreter ?: return false
        modelName = model

        val inT = interp.getInputTensor(0)
        val inShape = inT.shape() // [1, H, W, 3]
        val inH = inShape[1]
        val inW = inShape[2]
        val inType = when (inT.dataType()) {
            DataType.UINT8 -> YoloPreprocessor.InputType.UINT8
            DataType.INT8 -> YoloPreprocessor.InputType.INT8
            else -> YoloPreprocessor.InputType.FLOAT32
        }
        val inQ = inT.quantizationParams()
        pre.configure(inW, inH, frameW, frameH, inType, inQ.scale, inQ.zeroPoint)
        val bpp = if (inType == YoloPreprocessor.InputType.FLOAT32) 4 else 1
        inputBuffer = ByteBuffer.allocateDirect(inW * inH * 3 * bpp).order(ByteOrder.nativeOrder())

        val outT = interp.getOutputTensor(0)
        val outShape = outT.shape() // [1, C, N] atau [1, N, C]
        channelsFirst = outShape[1] < outShape[2]
        channels = if (channelsFirst) outShape[1] else outShape[2]
        anchors = if (channelsFirst) outShape[2] else outShape[1]
        numClasses = channels - 4
        outFloat = outT.dataType() == DataType.FLOAT32
        val outQ = outT.quantizationParams()
        outScale = if (outQ.scale > 0f) outQ.scale else 1f
        outZero = outQ.zeroPoint
        outputBuffer = ByteBuffer.allocateDirect(outT.numBytes()).order(ByteOrder.nativeOrder())
        outputFloats = outputBuffer.asFloatBuffer()

        for (r in 0 until 8) {
            srcClassOfRoad[r] = when (numClasses) {
                80 -> COCO_OF_ROAD[r]
                else -> if (r < numClasses) r else -1
            }
        }
        if (numClasses != 8 && numClasses != 80) {
            Log.w(TAG, "nc=$numClasses tidak dikenal — hanya kelas 0..7 dipakai")
        }
        Log.i(TAG, "YOLO siap: $model input=${inShape.contentToString()} ${inT.dataType()} " +
            "output=${outShape.contentToString()} ${outT.dataType()} backend=$backend pre=${pre.backendName}")
        error = ""
        return true
    }

    private fun createInterpreter(model: MappedByteBuffer, token: String): Interpreter? {
        if (com.customadas.BuildConfig.PHONE) createPhoneGpu(model, token)?.let { return it }
        // 1) GPU delegate — satu-satunya backend layak di TS10s (benchmark v0.7: GPU 64 ms vs XNNPACK ≥ 220 ms,
        //    NNAPI = CPU referensi 325 ms). SUSTAINED_SPEED ~6% lebih cepat dari FAST_SINGLE_ANSWER.
        //    Kernel GPU diserialisasi ke codeCacheDir: init pertama ~18 s, berikutnya jauh lebih cepat
        //    (codeCacheDir dikosongkan sistem saat app di-update -> cache tidak basi).
        try {
            val compat = CompatibilityList()
            if (!com.customadas.BuildConfig.PHONE && compat.isDelegateSupportedOnThisDevice) {
                val gpuOpts = compat.bestOptionsForThisDevice
                    .setInferencePreference(GpuDelegateFactory.Options.INFERENCE_PREFERENCE_SUSTAINED_SPEED)
                    .setPrecisionLossAllowed(true)
                    .setSerializationParams(context.codeCacheDir.absolutePath, token)
                val delegate = GpuDelegate(gpuOpts)
                val opts = Interpreter.Options().addDelegate(delegate)
                val t0 = System.nanoTime()
                val interp = Interpreter(model, opts)
                lastInitMs = (System.nanoTime() - t0) / 1e6f
                gpuDelegate = delegate
                backend = Backend.GPU
                return interp
            }
        } catch (t: Throwable) {
            Log.w(TAG, "GPU delegate gagal (umum di 32-bit), fallback CPU: $t")
            gpuDelegate?.close()
            gpuDelegate = null
        }
        // 2) CPU XNNPACK 4 thread (HP: 2 — lebih lambat sedikit, jauh lebih dingin)
        return try {
            val opts = Interpreter.Options().setNumThreads(if (com.customadas.BuildConfig.PHONE) 2 else 4).setUseXNNPACK(true)
            backend = Backend.CPU_XNNPACK
            Interpreter(model, opts)
        } catch (t: Throwable) {
            error = tr("Interpreter failed: $t", "Interpreter gagal: $t")
            Log.e(TAG, error, t)
            backend = Backend.NONE
            null
        }
    }

    /** HP: GPU dicoba tanpa melihat CompatibilityList, dipakai hanya bila keluarannya cocok dengan CPU ([GpuGuard]). */
    private fun createPhoneGpu(model: MappedByteBuffer, token: String): Interpreter? {
        val sp = context.getSharedPreferences("yolo_gpu", Context.MODE_PRIVATE)
        val guard = GpuGuard(com.customadas.BuildConfig.VERSION_CODE, { sp.getInt(it, 0) }, { k, v -> sp.edit().putInt(k, v).commit() })
        if (!guard.mayTry()) {
            Log.w(TAG, "GPU dilewati: percobaan sebelumnya mematikan app")
            return null
        }
        guard.begin()
        var delegate: GpuDelegate? = null
        var gpu: Interpreter? = null
        try {
            val t0 = System.nanoTime()
            delegate = GpuDelegate(GpuDelegateFactory.Options()
                .setInferencePreference(GpuDelegateFactory.Options.INFERENCE_PREFERENCE_SUSTAINED_SPEED)
                .setPrecisionLossAllowed(true)
                .setSerializationParams(context.codeCacheDir.absolutePath, token))
            gpu = Interpreter(model, Interpreter.Options().addDelegate(delegate))
            val got = runTestImage(gpu)
            lastInitMs = (System.nanoTime() - t0) / 1e6f
            val cpu = Interpreter(model, Interpreter.Options().setNumThreads(2).setUseXNNPACK(true))
            val ref = try { runTestImage(cpu) } finally { cpu.close() }
            val err = GpuGuard.relativeError(ref, got)
            Log.i(TAG, "GPU HP: init %.0f ms, beda dari CPU %.3f".format(lastInitMs, err))
            if (GpuGuard.accept(err)) {
                gpuDelegate = delegate
                backend = Backend.GPU
                return gpu
            }
        } catch (t: Throwable) {
            Log.w(TAG, "GPU HP gagal, memakai CPU: $t")
        } finally {
            guard.done()
        }
        runCatching { gpu?.close() }
        runCatching { delegate?.close() }
        return null
    }

    /** Satu inferensi pada gambar uji tetap (pola halus); keluaran sebagai float. Hanya saat init. */
    private fun runTestImage(interp: Interpreter): FloatArray {
        val inT = interp.getInputTensor(0)
        val shape = inT.shape()
        val h = shape[1]; val w = shape[2]
        val type = inT.dataType()
        val input = ByteBuffer.allocateDirect(inT.numBytes()).order(ByteOrder.nativeOrder())
        for (y in 0 until h) for (x in 0 until w) for (c in 0 until 3) {
            val v = (0.5 + 0.25 * kotlin.math.sin(x * 0.05 + c) + 0.25 * kotlin.math.cos(y * 0.08)).toFloat()
            when (type) {
                DataType.FLOAT32 -> input.putFloat(v)
                DataType.INT8 -> input.put((v * 255f - 128f).toInt().toByte())
                else -> input.put((v * 255f).toInt().toByte())
            }
        }
        input.rewind()
        val outT = interp.getOutputTensor(0)
        val output = ByteBuffer.allocateDirect(outT.numBytes()).order(ByteOrder.nativeOrder())
        interp.run(input, output)
        if (outT.dataType() == DataType.FLOAT32) {
            val fb = output.apply { rewind() }.asFloatBuffer()
            return FloatArray(fb.remaining()).also { fb.get(it) }
        }
        val q = outT.quantizationParams()
        val signed = outT.dataType() == DataType.INT8
        return FloatArray(outT.numBytes()) {
            val b = output.get(it).toInt()
            ((if (signed) b else b and 0xFF) - q.zeroPoint) * q.scale
        }
    }

    /**
     * Deteksi objek pada frame I420.
     * @return daftar deteksi (koordinat ternormalisasi frame asli 0..1), kosong bila tidak siap.
     */
    fun detect(i420: ByteArray): List<Detection> {
        val interp = interpreter ?: return emptyList()
        val t0 = System.nanoTime()
        pre.fill(i420, inputBuffer)
        val t1 = System.nanoTime()
        inputBuffer.rewind()
        outputBuffer.rewind()
        interp.run(inputBuffer, outputBuffer)
        val t2 = System.nanoTime()
        lastPreprocessMs = (t1 - t0) / 1e6f
        lastInferenceMs = (t2 - t1) / 1e6f
        decode()
        return nms()
    }

    private fun outAt(channel: Int, anchor: Int): Float {
        val idx = if (channelsFirst) channel * anchors + anchor else anchor * channels + channel
        return if (outFloat) outputFloats.get(idx)
        else (outputBuffer.get(idx).toInt() - outZero) * outScale
    }

    private fun decode() {
        candCount = 0
        // Deteksi skala koordinat sekali per frame (sampel beberapa anchor)
        var maxCoord = 0f
        val step = (anchors / 32).coerceAtLeast(1)
        var a = 0
        while (a < anchors) {
            val v = outAt(2, a)
            if (v > maxCoord) maxCoord = v
            a += step
        }
        coordsNormalized = maxCoord <= 2f
        val nrm = coordsNormalized
        val inW = pre.width
        val inH = pre.height

        for (i in 0 until anchors) {
            var best = -1
            var bestScore = confThreshold
            for (road in 0 until 8) {
                val c = srcClassOfRoad[road]
                if (c < 0) continue
                val sc = outAt(4 + c, i)
                if (sc > bestScore) {
                    bestScore = sc
                    best = road
                }
            }
            if (best < 0) continue
            if (candCount >= MAX_CAND) break
            val cx = YoloGeometry.normX(outAt(0, i), nrm, inW)
            val cy = YoloGeometry.normY(outAt(1, i), nrm, inH)
            val w = YoloGeometry.normX(outAt(2, i), nrm, inW)
            val h = YoloGeometry.normY(outAt(3, i), nrm, inH)
            val o = candCount * 4
            candBox[o] = cx - w / 2f
            candBox[o + 1] = cy - h / 2f
            candBox[o + 2] = cx + w / 2f
            candBox[o + 3] = cy + h / 2f
            candScore[candCount] = bestScore
            candClass[candCount] = best
            candCount++
        }
    }

    private fun nms(): List<Detection> {
        val n = candCount
        if (n == 0) return emptyList()
        for (i in 0 until n) {
            order[i] = i
            suppressed[i] = false
        }
        // insertion sort menurun berdasarkan skor (n kecil, tanpa alokasi)
        for (i in 1 until n) {
            val key = order[i]
            var j = i - 1
            while (j >= 0 && candScore[order[j]] < candScore[key]) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = key
        }
        val result = ArrayList<Detection>(MAX_DET)
        for (ii in 0 until n) {
            val i = order[ii]
            if (suppressed[i]) continue
            result.add(toDetection(i))
            if (result.size >= MAX_DET) break
            for (jj in ii + 1 until n) {
                val j = order[jj]
                if (suppressed[j] || candClass[j] != candClass[i]) continue
                if (iou(i, j) > iouThreshold) suppressed[j] = true
            }
        }
        return result
    }

    private fun iou(a: Int, b: Int): Float {
        val ao = a * 4
        val bo = b * 4
        val x1 = maxOf(candBox[ao], candBox[bo])
        val y1 = maxOf(candBox[ao + 1], candBox[bo + 1])
        val x2 = minOf(candBox[ao + 2], candBox[bo + 2])
        val y2 = minOf(candBox[ao + 3], candBox[bo + 3])
        val inter = maxOf(0f, x2 - x1) * maxOf(0f, y2 - y1)
        val areaA = (candBox[ao + 2] - candBox[ao]) * (candBox[ao + 3] - candBox[ao + 1])
        val areaB = (candBox[bo + 2] - candBox[bo]) * (candBox[bo + 3] - candBox[bo + 1])
        val union = areaA + areaB - inter
        return if (union <= 0f) 0f else inter / union
    }

    /** Ubah koordinat input-letterbox (0..1 dari W/H) -> ternormalisasi frame asli. */
    private fun toDetection(i: Int): Detection {
        val o = i * 4
        // Letterbox hanya vertikal: x input (0..1) = x frame (0..1)
        val left = candBox[o].coerceIn(0f, 1f)
        val right = candBox[o + 2].coerceIn(0f, 1f)
        val top = YoloGeometry.frameY(candBox[o + 1], pre.height, pre.padTop, pre.contentH)
        val bottom = YoloGeometry.frameY(candBox[o + 3], pre.height, pre.padTop, pre.contentH)
        val cls = candClass[i]
        return Detection(
            classId = cls,
            className = CLASS_NAMES[cls],
            confidence = candScore[i],
            bbox = BBox(left, top, right, bottom)
        )
    }

    fun close() {
        interpreter?.close()
        interpreter = null
        gpuDelegate?.close()
        gpuDelegate = null
        backend = Backend.NONE
    }

    private fun assetExists(name: String): Boolean =
        try {
            context.assets.open(name).close(); true
        } catch (e: Exception) {
            false
        }

    private fun loadModel(name: String): MappedByteBuffer {
        context.assets.openFd(name).use { fd ->
            FileInputStream(fd.fileDescriptor).use { fis ->
                return fis.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }
    }

    companion object {
        private const val TAG = "YoloEngine"
        private const val MAX_CAND = 512
        private const val MAX_DET = 50

        val MODEL_CANDIDATES = listOf(
            "yolov8n_int8_416.tflite",
            // v0.8: 384x640 = F1 640 persegi pada frame 16:9 (A/B road8), ~30% lebih cepat -> cadangan sebelum 640.
            "yolov8n_int8_384x640.tflite",
            "yolov8n_int8_640.tflite",
            "yolov8n_float16_416.tflite",
            "yolov8n_float32_416.tflite",
            // Pembanding (Fase 3): lebih akurat sedikit, ~2-4x lebih lambat di CPU. Hanya bila dipilih.
            "yolo11n_int8_416.tflite",
            // v0.8: ~20-25% lebih cepat dari 416 tapi F1 -0,016 pada frame 16:9 -> hanya bila dipilih.
            "yolov8n_int8_256x416.tflite"
        )

        /** Token cache kernel GPU: nama model + ukuran file (model diganti -> token baru). Hanya [A-Za-z0-9_]. */
        fun cacheToken(model: String, bytes: Int): String =
            model.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_]"), "_") + "_" + bytes

        val CLASS_NAMES = arrayOf(
            "person", "car", "truck", "bus", "motorcycle", "bicycle", "traffic_light", "stop_sign"
        )

        /**
         * id kelas jalan (AGENTS.md §3.3) -> id COCO-80:
         * person(0)<-0, car(1)<-2, truck(2)<-7, bus(3)<-5,
         * motorcycle(4)<-3, bicycle(5)<-1, traffic_light(6)<-9, stop_sign(7)<-11
         */
        private val COCO_OF_ROAD = intArrayOf(0, 2, 7, 5, 3, 1, 9, 11)
    }
}
