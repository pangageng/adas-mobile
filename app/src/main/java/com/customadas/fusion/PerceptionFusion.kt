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

    fun fuse(
        adas: AdasResult?,
        detections: List<Detection>,
        egoSpeedKmh: Float,
        nowNs: Long = System.nanoTime()
    ): WorldState {
        val ldw = adas?.ldw
        val left = lanePointsToGround(ldw?.left)
        val right = lanePointsToGround(ldw?.right)
        feedHorizon(ldw?.left, ldw?.right, egoSpeedKmh)

        val nObs = buildObservations(adas, detections)
        val objects = track(nObs, nowNs)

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
    private fun track(nObs: Int, nowNs: Long): List<FusedObject> {
        for (t in 0 until MAX_TRACKS) {
            trUsed[t] = false
            if (trActive[t] && nowNs - trSeenNs[t] > TRACK_TIMEOUT_NS) trActive[t] = false
        }
        val out = ArrayList<FusedObject>(nObs)
        for (i in 0 until nObs) {
            // cari track sefamili terdekat terhadap posisi PREDIKSI (bukan posisi terakhir)
            var best = -1
            var bestD = Float.MAX_VALUE
            for (t in 0 until MAX_TRACKS) {
                if (!trActive[t] || trUsed[t] || family(trClass[t]) != family(obClass[i])) continue
                val dt = (nowNs - trSeenNs[t]) / 1e9f
                val px = kx.pos[t] + kx.vel[t] * dt
                val py = ky.pos[t] + ky.vel[t] * dt
                val d = abs(px - obX[i]) + abs(py - obY[i]) * 0.5f
                val gate = GATE_M + GATE_PER_M * obY[i]
                if (d < gate && d < bestD) {
                    bestD = d; best = t
                }
            }
            val t = if (best >= 0) best else allocTrack(obClass[i], obX[i], obY[i], obSource[i], nowNs)
            if (t < 0) continue
            trUsed[t] = true
            if (best >= 0) {
                val dt = ((nowNs - trSeenNs[t]) / 1e9f).coerceIn(0f, 1f)
                kx.predict(t, dt)
                ky.predict(t, dt)
                kx.update(t, obX[i], lateralSigma(obY[i]))
                ky.update(t, obY[i], rangeSigma(obSource[i], obY[i]))
                trHits[t]++
                trSeenNs[t] = nowNs
                trClass[t] = obClass[i]
            }
            val o = i * 4
            val cls = trClass[t]
            val y = ky.pos[t]
            out.add(
                FusedObject(
                    id = trId[t],
                    classId = cls,
                    className = CLASS_NAMES.getOrElse(cls) { "object" },
                    confidence = obConf[i],
                    bbox = BBox(obBox[o], obBox[o + 1], obBox[o + 2], obBox[o + 3]),
                    position = PointF(kx.pos[t], y),
                    distanceM = y,
                    relativeSpeedKmh = if (trHits[t] >= MIN_HITS_VEL) ky.vel[t] * 3.6f else 0f,
                    source = obSource[i],
                    isValid = y > 0f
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
    private fun ttcAlert(objects: List<FusedObject>, egoSpeedKmh: Float): Int {
        if (egoSpeedKmh < FCW_MIN_SPEED_KMH) return 0
        // Koridor jalur mobil sendiri (bukan selebar lajur): motor/mobil parkir di samping tidak memicu.
        val half = min(cal.laneWidthM / 2f, cal.vehicleWidthM / 2f + CORRIDOR_MARGIN_M)
        val ttcWarn = when (fcwSensitivity) { 2 -> 3.2f; 1 -> TTC_WARN_S; else -> 2.2f }
        val ttcCrit = when (fcwSensitivity) { 2 -> 1.8f; 1 -> TTC_CRITICAL_S; else -> 1.3f }
        var level = 0
        for (o in objects) {
            if (!o.isValid || abs(o.position.x) > half || o.confidence < FCW_MIN_CONF) continue
            if (!isVehicle(o.classId) && o.classId != CLASS_PERSON) continue
            val closingMs = -o.relativeSpeedKmh / 3.6f
            if (o.distanceM < CRITICAL_DIST_M) {
                // Sangat dekat: kritis hanya bila benar-benar MENDEKAT; kalau sekadar beriringan (motor di depan
                // saat macet) cukup waspada.
                level = if (closingMs > CRITICAL_CLOSING_MS) 2 else max(level, 1)
            } else if (egoSpeedKmh >= HEADWAY_MIN_KMH && isVehicle(o.classId) &&
                o.distanceM / (egoSpeedKmh / 3.6f) < HEADWAY_WARN_S) {
                // ADAS Mobile: pemantau jarak (headway) — terlalu menempel walau tidak sedang mendekat
                level = max(level, 1)
            }
            if (level < 2 && closingMs > 0.5f) {
                val ttc = o.distanceM / closingMs
                if (ttc < ttcCrit && closingMs >= CRITICAL_CLOSING_MS) level = 2
                else if (ttc < ttcWarn) level = max(level, 1)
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
        private const val LON_ACCEL_SIGMA = 4f
        private const val LAT_ACCEL_SIGMA = 1.5f
        /** Jumlah update minimal sebelum kecepatan relatif dipercaya (TTC/HUD). */
        const val MIN_HITS_VEL = 3
        private const val TRACK_TIMEOUT_NS = 800_000_000L
        private const val FCW_IOU_MIN = 0.3f
        private const val MAX_LANE_RANGE_M = 80f
        private const val FCW_MIN_SPEED_KMH = 15f
        private const val TTC_WARN_S = 2.7f
        /** Jarak waktu ke kendaraan depan di bawah ini (≥ [HEADWAY_MIN_KMH]) = waspada "jaga jarak". */
        private const val HEADWAY_WARN_S = 0.8f
        private const val HEADWAY_MIN_KMH = 40f
        private const val TTC_CRITICAL_S = 1.5f
        private const val CRITICAL_DIST_M = 4f
        /** Kecepatan mendekat minimum (m/s, ±5 km/h) untuk "REM!"; di bawah ini paling tinggi waspada. */
        private const val CRITICAL_CLOSING_MS = 1.5f
        /** Setengah lebar mobil + ini = setengah koridor FCW (m). */
        private const val CORRIDOR_MARGIN_M = 0.4f
        /** Deteksi YOLO yang ragu tidak boleh memicu peringatan. */
        private const val FCW_MIN_CONF = 0.45f

        private val EMPTY = FloatArray(0)
        private val NO_CARS = emptyArray<CarInfo>()

        val CLASS_NAMES = arrayOf(
            "person", "car", "truck", "bus", "motorcycle", "bicycle", "traffic_light", "stop_sign"
        )

        /** Deviasi ukur jarak maju (m): monokular YOLO ~6%, radar-like vendor FCW/fused lebih baik. */
        fun rangeSigma(source: Int, y: Float): Float = when (source) {
            SOURCE_FUSED -> 0.3f + 0.03f * y
            SOURCE_FCW -> 0.4f + 0.04f * y
            else -> 0.5f + 0.06f * y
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
