package com.customadas.fusion

import android.graphics.PointF
import com.customadas.adas.AdasResult
import com.customadas.adas.CarInfo
import com.customadas.adas.LaneInfo
import com.customadas.util.Calibration
import com.customadas.util.DistanceEstimator
import com.customadas.util.GroundProjector
import com.customadas.yolo.Detection
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Sensor fusion (Agent 4): ADAS vendor (LDW/FCW) + YOLO -> [WorldState] immutable.
 *
 * 1. Lajur: titik lajur ADAS (piksel frame) -> bird's-eye (meter) via
 *    [GroundProjector] (inverse perspective / ground-plane homography).
 * 2. Objek: tiap deteksi YOLO -> jarak & posisi via [DistanceEstimator].
 *    Mobil FCW vendor dicocokkan ke deteksi YOLO (IoU >= 0.3):
 *      cocok    -> source=2 (Fused), jarak = 0.6·vendor + 0.4·YOLO
 *      tidak    -> source=1 (FCW saja)
 *    Deteksi YOLO tanpa pasangan -> source=0.
 * 3. Tracking (Fase 4): asosiasi nearest-neighbour terhadap posisi PREDIKSI, lalu filter
 *    Kalman kecepatan-konstan per track (sumbu maju & lateral terpisah, [KalmanCvBank]).
 *    Noise ukur tumbuh dengan jarak & bergantung sumber (FCW/fused lebih akurat dari YOLO).
 *    Kecepatan relatif (km/h, negatif = mendekat) baru dilaporkan setelah [MIN_HITS_VEL] update.
 *    Satu hasil deteksi = SATU pengukuran, dicatat pada waktu gambarnya diambil ([fuse] detNs). Worker memanggil
 *    fuse tiap frame kamera (~15 Hz) padahal YOLO hanya 3–7 Hz; di antaranya track hanya diprediksi. (Sampai build 35
 *    deteksi yang sama dihitung ulang tiap frame seolah objek diam → kecepatan mendekat terlalu kecil → "REM!" terlambat.)
 * 4. FCW = max(state vendor, state dari TTC objek di lajur ego).
 *
 * Dipanggil dari SATU thread (worker pipeline). Tabel track pre-allocated.
 * Alokasi yang tersisa hanyalah pembuatan WorldState immutable itu sendiri
 * (kontrak AGENTS.md §3.1), ~10–15 Hz di thread worker — bukan di callback
 * kamera maupun onDrawFrame.
 */
class PerceptionFusion {
    /** Peringatan bertingkat: level mentah harus bertahan dulu ([FcwGate]). */
    private val fcwGate = FcwGate()
    /** Jalan rusak / HP terguncang (dari [com.customadas.assist.RoughRoad]) → "REM!" butuh konfirmasi lebih lama. */
    @Volatile var roadShake = false
    /** AdasConfig.fcwSensitivity: 0 rendah (bawaan) · 1 sedang · 2 tinggi → ambang TTC. */
    @Volatile var fcwSensitivity = 0
    /** Ada objek di jalur sendiri yang mendekat (TTC < [HAZARD_TTC_S]) → pipeline menjalankan YOLO secepat mungkin. */
    @Volatile var hazard = false
        private set

    private val projector = GroundProjector()
    private val estimator = DistanceEstimator(GroundProjector())
    private val tmp = FloatArray(2)
    private var cal = Calibration()

    // --- tabel track (pre-allocated) ---
    private val trId = IntArray(MAX_TRACKS)
    private val trClass = IntArray(MAX_TRACKS)
    private val kx = KalmanCvBank(MAX_TRACKS, LAT_ACCEL_SIGMA)   // lateral (m, m/s)
    private val ky = KalmanCvBank(MAX_TRACKS, LON_ACCEL_SIGMA)   // maju (m, m/s; + = menjauh)
    private val trHits = IntArray(MAX_TRACKS)
    private val trSeenNs = LongArray(MAX_TRACKS)
    private val trActive = BooleanArray(MAX_TRACKS)
    private val trUsed = BooleanArray(MAX_TRACKS)
    private var nextId = 1
    // pengamatan terakhir per track: track tetap tampil (diprediksi) di antara dua hasil YOLO
    private val trMiss = IntArray(MAX_TRACKS)
    private val trConf = FloatArray(MAX_TRACKS)
    private val trSource = IntArray(MAX_TRACKS)
    private val trBox = FloatArray(MAX_TRACKS * 4)
    private var lastDetNs = Long.MIN_VALUE
    private var lastAdasNs = Long.MIN_VALUE

    // --- buffer observasi per siklus ---
    private val obClass = IntArray(MAX_OBS)
    private val obConf = FloatArray(MAX_OBS)
    private val obX = FloatArray(MAX_OBS)
    private val obY = FloatArray(MAX_OBS)
    private val obSource = IntArray(MAX_OBS)
    private val obBox = FloatArray(MAX_OBS * 4)
    private val fcwMatched = BooleanArray(64)

    /** Estimasi horizon otomatis dari lajur (Fase 5) — dibaca UI lewat [AutoHorizon.estimate]. */
    val autoHorizon = AutoHorizon()
    private val hzLeft = FloatArray(MAX_LANE_FLOATS)
    private val hzRight = FloatArray(MAX_LANE_FLOATS)

    fun configure(calibration: Calibration) {
        val old = cal
        // Sampel titik hilang bergantung intrinsik (undistort); horizon/tinggi tidak memengaruhi
        if (old.hfovDeg != calibration.hfovDeg || old.k1 != calibration.k1 || old.k2 != calibration.k2 ||
            old.principalX != calibration.principalX || old.principalY != calibration.principalY
        ) autoHorizon.reset()
        cal = calibration
        projector.configure(calibration)
        estimator.configure(calibration)
    }

    /**
     * @param detNs waktu gambar sumber [detections] diambil (System.nanoTime). Nilai yang sama dengan panggilan
     * sebelumnya = deteksi yang sama → tidak dihitung sebagai pengukuran baru.
     */
    fun fuse(
        adas: AdasResult?,
        detections: List<Detection>,
        egoSpeedKmh: Float,
        nowNs: Long = System.nanoTime(),
        detNs: Long = nowNs
    ): WorldState {
        val ldw = adas?.ldw
        val left = lanePointsToGround(ldw?.left)
        val right = lanePointsToGround(ldw?.right)
        feedHorizon(ldw?.left, ldw?.right, egoSpeedKmh)

        val detNew = detNs != lastDetNs
        val adasNew = adas != null && adas.timestampNs != lastAdasNs
        lastDetNs = detNs
        if (adas != null) lastAdasNs = adas.timestampNs
        updateEgoDecel(egoSpeedKmh / 3.6f, nowNs)
        val nObs = if (detNew || adasNew) buildObservations(adas, detections) else 0
        val objects = track(nObs, nowNs, minOf(detNs, nowNs), detNew, adasNew)

        val fcwVendor = adas?.fcw?.state ?: 0
        val fcwTtc = fcwGate.update(ttcAlert(objects, egoSpeedKmh), nowNs / 1_000_000L, roadShake)
        val ldwState = ldw?.state ?: 0

        return WorldState(
            timestampNs = nowNs,
            egoSpeedKmh = egoSpeedKmh,
            leftLanePoints = left,
            rightLanePoints = right,
            ldwAlertState = ldwState.coerceIn(0, 3),
            fcwAlertState = max(fcwVendor, fcwTtc).coerceIn(0, 2),
            objects = objects,
            ldwState = ldwState,
            fcwState = fcwVendor,
            verifyResult = adas?.verifyResult ?: 0,
            timestampEpochMs = System.currentTimeMillis()
        )
    }

    // ------------------------------------------------------------------
    // Lajur
    // ------------------------------------------------------------------
    private fun lanePointsToGround(lane: LaneInfo?): FloatArray {
        if (lane == null || lane.isCredible == 0 || lane.points.size < 4) return EMPTY
        val src = lane.points
        val out = FloatArray(src.size)
        var j = 0
        var i = 0
        while (i + 1 < src.size) {
            if (projector.pixelToGround(src[i], src[i + 1], tmp) && tmp[1] <= MAX_LANE_RANGE_M) {
                out[j++] = tmp[0]
                out[j++] = tmp[1]
            }
            i += 2
        }
        return if (j < 4) EMPTY else out.copyOf(j)
    }

    private fun feedHorizon(l: LaneInfo?, r: LaneInfo?, egoKmh: Float) {
        if (egoKmh < AutoHorizon.MIN_SPEED_KMH || l == null || r == null) return
        if (l.isCredible == 0 || r.isCredible == 0) return
        val nl = undistortLane(l.points, hzLeft)
        val nr = undistortLane(r.points, hzRight)
        autoHorizon.add(hzLeft, nl, hzRight, nr, egoKmh)
    }

    /** @return jumlah titik (pasangan) yang ditulis ke [dst]. */
    private fun undistortLane(src: FloatArray, dst: FloatArray): Int {
        var n = 0
        var i = 0
        while (i + 1 < src.size && 2 * n + 1 < dst.size) {
            if (projector.undistortPixel(src[i], src[i + 1], tmp)) {
                dst[2 * n] = tmp[0]; dst[2 * n + 1] = tmp[1]; n++
            }
            i += 2
        }
        return n
    }

    // ------------------------------------------------------------------
    // Observasi (YOLO + FCW vendor)
    // ------------------------------------------------------------------
    private fun buildObservations(adas: AdasResult?, detections: List<Detection>): Int {
        var n = 0
        val cars: Array<CarInfo> = adas?.fcw?.car ?: NO_CARS
        val nCars = min(cars.size, fcwMatched.size)
        for (k in 0 until nCars) fcwMatched[k] = false
        val fw = cal.frameWidth.toFloat()
        val fh = cal.frameHeight.toFloat()

        for (d in detections) {
            if (n >= MAX_OBS) break
            val b = d.bbox
            val z = estimator.estimate(d.classId, b.left, b.top, b.right, b.bottom)
            if (z <= 0f) continue
            var x = estimator.lastX
            var y = estimator.lastY
            var source = SOURCE_YOLO
            if (isVehicle(d.classId)) {
                var bestK = -1
                var bestIou = FCW_IOU_MIN
                for (k in 0 until nCars) {
                    if (fcwMatched[k]) continue
                    val c = cars[k]
                    if (c.distance <= 0f) continue
                    val iou = iou(
                        b.left, b.top, b.right, b.bottom,
                        c.rectLeft / fw, c.rectTop / fh,
                        (c.rectLeft + c.width) / fw, (c.rectTop + c.height) / fh
                    )
                    if (iou > bestIou) {
                        bestIou = iou; bestK = k
                    }
                }
                if (bestK >= 0) {
                    fcwMatched[bestK] = true
                    val fused = 0.6f * cars[bestK].distance + 0.4f * y
                    x *= fused / y
                    y = fused
                    source = SOURCE_FUSED
                }
            }
            putObs(n++, d.classId, d.confidence, x, y, source, b.left, b.top, b.right, b.bottom)
        }

        // Mobil FCW vendor yang tidak terlihat YOLO (mis. model YOLO tidak ada)
        for (k in 0 until nCars) {
            if (n >= MAX_OBS) break
            if (fcwMatched[k]) continue
            val c = cars[k]
            if (c.distance <= 0f || c.width <= 0f) continue
            val cxPx = c.rectLeft + c.width / 2f
            val bottomPx = c.rectTop + c.height
            val x = if (projector.pixelToGround(cxPx, bottomPx, tmp)) tmp[0] * (c.distance / tmp[1])
            else (cxPx - fw / 2f) / cal.focalPx * c.distance
            putObs(
                n++, CLASS_CAR, 0.9f, x, c.distance, SOURCE_FCW,
                c.rectLeft / fw, c.rectTop / fh, (c.rectLeft + c.width) / fw, bottomPx / fh
            )
        }
        return n
    }

    private fun putObs(
        i: Int, cls: Int, conf: Float, x: Float, y: Float, src: Int,
        l: Float, t: Float, r: Float, b: Float
    ) {
        obClass[i] = cls; obConf[i] = conf; obX[i] = x; obY[i] = y; obSource[i] = src
        val o = i * 4
        obBox[o] = l; obBox[o + 1] = t; obBox[o + 2] = r; obBox[o + 3] = b
    }

    // ------------------------------------------------------------------
    // Tracking
    // ------------------------------------------------------------------
    private fun track(nObs: Int, nowNs: Long, detNs: Long, detNew: Boolean, adasNew: Boolean): List<FusedObject> {
        for (t in 0 until MAX_TRACKS) {
            trUsed[t] = false
            if (trActive[t] && nowNs - trSeenNs[t] > TRACK_TIMEOUT_NS) trActive[t] = false
        }
        for (i in 0 until nObs) {
            val src = obSource[i]
            // pengamatan lama (sumbernya tidak punya hasil baru) bukan pengukuran baru
            val fresh = when (src) { SOURCE_YOLO -> detNew; SOURCE_FCW -> adasNew; else -> true }
            if (!fresh) continue
            val obsNs = if (src == SOURCE_YOLO) detNs else nowNs
            // cari track sefamili terdekat terhadap posisi PREDIKSI (bukan posisi terakhir)
            var best = -1
            var bestD = Float.MAX_VALUE
            for (t in 0 until MAX_TRACKS) {
                if (!trActive[t] || trUsed[t] || family(trClass[t]) != family(obClass[i])) continue
                val dt = (obsNs - trSeenNs[t]) / 1e9f
                val px = kx.pos[t] + kx.vel[t] * dt
                val py = ky.pos[t] + ky.vel[t] * dt
                val d = abs(px - obX[i]) + abs(py - obY[i]) * 0.5f
                val gate = GATE_M + GATE_PER_M * obY[i]
                if (d < gate && d < bestD) {
                    bestD = d; best = t
                }
            }
            val t = if (best >= 0) best else allocTrack(obClass[i], obX[i], obY[i], src, obsNs)
            if (t < 0) continue
            trUsed[t] = true
            if (best >= 0) {
                val dt = ((obsNs - trSeenNs[t]) / 1e9f).coerceIn(0f, 1f)
                kx.predict(t, dt)
                // mobil sendiri mengerem → semua objek "menjauh" lebih cepat; hanya bila track sudah punya kecepatan
                ky.predict(t, dt, if (egoDecel >= BRAKING_MS2 && trHits[t] >= MIN_HITS_VEL) min(egoDecel, MAX_EGO_DECEL) else 0f)
                kx.update(t, obX[i], lateralSigma(obY[i]))
                ky.update(t, obY[i], rangeSigma(src, obY[i]))
                trHits[t]++
                if (obsNs > trSeenNs[t]) trSeenNs[t] = obsNs
                trClass[t] = obClass[i]
            }
            trMiss[t] = 0
            trConf[t] = obConf[i]
            trSource[t] = src
            System.arraycopy(obBox, i * 4, trBox, t * 4, 4)
        }
        val out = ArrayList<FusedObject>(8)
        for (t in 0 until MAX_TRACKS) {
            if (!trActive[t]) continue
            if (!trUsed[t] && (if (trSource[t] == SOURCE_FCW) adasNew else detNew)) trMiss[t]++
            // satu hasil YOLO yang meleset tidak menghapus objek yang sudah mantap (kedip di 3D, peringatan terputus)
            val maxMiss = if (trHits[t] >= MIN_HITS_VEL) 1 else 0
            if (trMiss[t] > maxMiss || nowNs - trSeenNs[t] > COAST_NS) continue
            val velOk = trHits[t] >= MIN_HITS_VEL
            // posisi SEKARANG: gambar yang diolah YOLO sudah berumur 0,1–0,4 s
            val dt = if (velOk) ((nowNs - trSeenNs[t]) / 1e9f).coerceIn(0f, 1f) else 0f
            val y = (ky.pos[t] + ky.vel[t] * dt).coerceAtLeast(MIN_RANGE_M)
            val x = kx.pos[t] + kx.vel[t] * dt
            val o = t * 4
            val cls = trClass[t]
            out.add(
                FusedObject(
                    id = trId[t],
                    classId = cls,
                    className = CLASS_NAMES.getOrElse(cls) { "object" },
                    confidence = trConf[t],
                    bbox = BBox(trBox[o], trBox[o + 1], trBox[o + 2], trBox[o + 3]),
                    position = PointF(x, y),
                    distanceM = y,
                    relativeSpeedKmh = if (velOk) ky.vel[t] * 3.6f else 0f,
                    source = trSource[t],
                    isValid = ky.pos[t] > 0f
                )
            )
        }
        return out
    }

    private fun allocTrack(cls: Int, x: Float, y: Float, src: Int, nowNs: Long): Int {
        var slot = -1
        var oldest = Long.MAX_VALUE
        for (t in 0 until MAX_TRACKS) {
            if (!trActive[t]) {
                slot = t; break
            }
            if (!trUsed[t] && trSeenNs[t] < oldest) {
                oldest = trSeenNs[t]; slot = t
            }
        }
        if (slot < 0) return -1
        trActive[slot] = true
        trId[slot] = nextId++
        trClass[slot] = cls
        kx.init(slot, x, lateralSigma(y))
        ky.init(slot, y, rangeSigma(src, y))
        trHits[slot] = 1
        trSeenNs[slot] = nowNs
        return slot
    }

    // ------------------------------------------------------------------
    // FCW berbasis TTC
    // ------------------------------------------------------------------
    private var egoDecel = 0f       // m/s², + = melambat
    private var egoRefMs = 0f
    private var egoRefNs = 0L

    /** Perlambatan mobil sendiri dari kecepatan GPS/OBD (selisih ≥ 0,9 s: GPS HP hanya 1 Hz). */
    private fun updateEgoDecel(vMs: Float, nowNs: Long) {
        val dt = (nowNs - egoRefNs) / 1e9f
        if (dt < 0.9f) return
        egoDecel = if (egoRefNs == 0L || dt > 3f) 0f else (egoRefMs - vMs) / dt
        egoRefMs = vMs
        egoRefNs = nowNs
    }

    private fun ttcAlert(objects: List<FusedObject>, egoSpeedKmh: Float): Int {
        hazard = false
        if (egoSpeedKmh < FCW_MIN_SPEED_KMH) return 0
        // Koridor jalur mobil sendiri (bukan selebar lajur): motor/mobil parkir di samping tidak memicu.
        val half = min(cal.laneWidthM / 2f, cal.vehicleWidthM / 2f + CORRIDOR_MARGIN_M)
        val ttcWarn = when (fcwSensitivity) { 2 -> 4.0f; 1 -> 3.6f; else -> 3.2f }
        val ttcCrit = when (fcwSensitivity) { 2 -> 2.1f; 1 -> 1.9f; else -> 1.7f }
        val needWarn = when (fcwSensitivity) { 2 -> 2.2f; 1 -> 2.6f; else -> 3.0f }
        val needCrit = when (fcwSensitivity) { 2 -> 4.0f; 1 -> 4.5f; else -> 5.0f }
        var level = 0
        for (o in objects) {
            if (!o.isValid || abs(o.position.x) > half || o.confidence < FCW_MIN_CONF) continue
            if (!isVehicle(o.classId) && o.classId != CLASS_PERSON) continue
            val closingMs = -o.relativeSpeedKmh / 3.6f
            if (closingMs > 1f && o.distanceM < HAZARD_TTC_S * closingMs) hazard = true
            if (o.distanceM < CRITICAL_DIST_M) {
                // Sangat dekat = minimal waspada; kritis tetap ditentukan perlambatan yang dibutuhkan (di bawah), supaya
                // merayap berhenti di belakang mobil atau beriringan saat macet tidak berbunyi "REM!".
                level = max(level, 1)
            } else if (egoSpeedKmh >= HEADWAY_MIN_KMH && isVehicle(o.classId) &&
                o.distanceM / (egoSpeedKmh / 3.6f) < HEADWAY_WARN_S) {
                // ADAS Mobile: pemantau jarak (headway) — terlalu menempel walau tidak sedang mendekat
                level = max(level, 1)
            }
            if (level < 2 && closingMs > 0.5f) {
                val ttc = o.distanceM / closingMs
                // Perlambatan yang dibutuhkan setelah waktu reaksi: berhenti normal di belakang mobil lain (±1,5–2 m/s²)
                // punya TTC pendek juga, tetapi tidak perlu diperingatkan. Pengemudi yang sudah mengerem tidak lagi
                // butuh waktu reaksi.
                val room = o.distanceM - STOP_GAP_M - closingMs * (if (egoDecel >= BRAKING_MS2) 0f else REACTION_S)
                val need = if (room > 0.1f) closingMs * closingMs / (2f * room) else Float.MAX_VALUE
                if (ttc < ttcCrit && need > needCrit && closingMs >= CRITICAL_CLOSING_MS) level = 2
                else if (ttc < ttcWarn && need > needWarn) level = max(level, 1)
            }
            if (level == 2) break
        }
        return level
    }

    private fun iou(
        al: Float, at: Float, ar: Float, ab: Float,
        bl: Float, bt: Float, br: Float, bb: Float
    ): Float {
        val iw = min(ar, br) - max(al, bl)
        val ih = min(ab, bb) - max(at, bt)
        if (iw <= 0f || ih <= 0f) return 0f
        val inter = iw * ih
        val union = (ar - al) * (ab - at) + (br - bl) * (bb - bt) - inter
        return if (union <= 0f) 0f else inter / union
    }

    companion object {
        const val SOURCE_YOLO = 0
        const val SOURCE_FCW = 1
        const val SOURCE_FUSED = 2

        private const val CLASS_PERSON = 0
        private const val CLASS_CAR = 1
        private const val MAX_TRACKS = 32
        private const val MAX_OBS = 64
        private const val MAX_LANE_FLOATS = 256
        private const val GATE_M = 3.0f
        /** Gerbang asosiasi melebar dengan jarak (estimasi jauh lebih bergetar). */
        private const val GATE_PER_M = 0.05f
        /** Deviasi percepatan relatif (m/s²): pengereman keras ~6, lateral (pindah lajur) lebih kecil. */
        private const val LON_ACCEL_SIGMA = 5f
        private const val LAT_ACCEL_SIGMA = 1.5f
        /** Jumlah update minimal sebelum kecepatan relatif dipercaya (TTC/HUD). */
        const val MIN_HITS_VEL = 3
        private const val TRACK_TIMEOUT_NS = 1_200_000_000L
        /** Umur maksimum pengukuran terakhir untuk objek yang masih ditampilkan / dinilai. */
        private const val COAST_NS = 1_000_000_000L
        private const val MIN_RANGE_M = 0.3f
        private const val HAZARD_TTC_S = 6f
        /** Jarak henti yang wajar di belakang kendaraan lain & waktu reaksi pengemudi. */
        private const val STOP_GAP_M = 1.5f
        private const val REACTION_S = 0.7f
        private const val BRAKING_MS2 = 1f
        private const val MAX_EGO_DECEL = 6f
        private const val FCW_IOU_MIN = 0.3f
        private const val MAX_LANE_RANGE_M = 80f
        private const val FCW_MIN_SPEED_KMH = 15f
        /** Jarak waktu ke kendaraan depan di bawah ini (≥ [HEADWAY_MIN_KMH]) = waspada "jaga jarak". */
        private const val HEADWAY_WARN_S = 0.8f
        private const val HEADWAY_MIN_KMH = 40f
        private const val CRITICAL_DIST_M = 4f
        /** Kecepatan mendekat minimum (m/s, 9 km/h) untuk "REM!"; di bawah ini paling tinggi waspada. */
        private const val CRITICAL_CLOSING_MS = 2.5f
        /** Setengah lebar mobil + ini = setengah koridor FCW (m). */
        private const val CORRIDOR_MARGIN_M = 0.4f
        /** Deteksi YOLO yang ragu tidak boleh memicu peringatan. */
        private const val FCW_MIN_CONF = 0.45f

        private val EMPTY = FloatArray(0)
        private val NO_CARS = emptyArray<CarInfo>()

        val CLASS_NAMES = arrayOf(
            "person", "car", "truck", "bus", "motorcycle", "bicycle", "traffic_light", "stop_sign"
        )

        /** Deviasi ukur jarak maju (m): YOLO ±3,5 % antar-hasil (galat tetap kalibrasi tidak memengaruhi kecepatan), vendor FCW. */
        fun rangeSigma(source: Int, y: Float): Float = when (source) {
            SOURCE_FUSED -> 0.3f + 0.03f * y
            SOURCE_FCW -> 0.4f + 0.04f * y
            else -> 0.3f + 0.035f * y
        }

        fun lateralSigma(y: Float): Float = 0.15f + 0.02f * y

        fun isVehicle(cls: Int) = cls == 1 || cls == 2 || cls == 3 || cls == 4

        /** Famili kelas untuk tracking: kendaraan roda-4 saling boleh ditukar. */
        private fun family(cls: Int) = when (cls) {
            1, 2, 3 -> 1
            else -> cls + 10
        }
    }
}
