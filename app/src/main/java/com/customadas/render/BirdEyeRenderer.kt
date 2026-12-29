package com.customadas.render

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.Log
import android.os.SystemClock
import com.customadas.assist.LimitSegments
import com.customadas.assist.TollPoints
import com.customadas.fusion.FusedObject
import com.customadas.fusion.WorldState
import com.customadas.weather.WeatherFx
import com.customadas.map.MapRoads
import com.customadas.map.RoadGeometry
import com.customadas.map.RoadMesh
import com.customadas.map.RoadSnap
import com.customadas.nav.NavigationManager
import com.customadas.nav.RouteGeometry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Renderer bird's-eye 3D (Agent 4) — OpenGL ES 3.0.
 *
 * Dunia: x = kanan, y = maju, z = atas (meter). Ego di (0,0).
 * Kamera "chase" di belakang-atas ego, menatap ke depan.
 *
 * Isi scene:
 *   - permukaan jalan + garis panduan lajur putus-putus (bergulir sesuai kecepatan)
 *   - lajur hasil ADAS (pita) + "karpet" jalur ego (biru / oranye / merah sesuai FCW)
 *   - kerucut FOV kamera
 *   - kendaraan & objek sebagai kotak low-poly, INSTANCED (body + kabin)
 *   - mobil ego
 *
 * Aturan performa (AGENTS.md):
 *   - TANPA alokasi di onDrawFrame: semua FloatBuffer/array dibuat di onSurfaceCreated/konstruktor;
 *     iterasi List memakai indeks (tanpa Iterator)
 *   - instanced rendering untuk objek berulang, 1 VBO/IBO statis untuk mesh kotak
 *   - frustum culling per objek di clip-space
 *   - mode low-poly (tanpa kabin & fog) untuk throttling termal
 *
 * v0.9: palet siang/malam ([palette]), kamera Tampak belakang / Tampak atas ([viewMode], transisi halus), dan jalan
 * peta OSM ([mapSource]) di VBO statis — per frame hanya matriks model (posisi + arah ego) yang dihitung.
 */
class BirdEyeRenderer(
    private val context: Context,
    private val worldSource: AtomicReference<WorldState>
) : GLSurfaceView.Renderer {

    @Volatile var lowPoly = false
    /** v1.7: lampu mobil dianggap menyala (assist.Headlights) → sorot lampu di jalan + lampu depan/belakang bercahaya. */
    @Volatile var headlightsOn = false
    /**
     * v1.9.2: warna lampu lalu lintas terbaca kamera (assist.TrafficLightColor: 0 tidak diketahui, 1 merah, 2 kuning,
     * 3 hijau) — dinyalakan di lampu lalu lintas TERDEKAT di 3D. Diisi MainActivity (10 Hz, 0 bila basi).
     */
    @Volatile var trafficLightColor = 0
    /**
     * v1.7: efek cuaca target (weather.Weather): hujan = garis miring, salju = butiran, kabut = jarak pandang dekat +
     * selubung, mendung = langit kelabu, badai = hujan lebat + kilat. Semua dihaluskan per frame tanpa alokasi.
     */
    @Volatile var weatherFx: WeatherFx = WeatherFx.NONE
    private var lightAmt = 0f
    private var rainAmt = 0f
    private var snowAmt = 0f
    private var fogAmt = 0f
    private var cloudAmt = 0f
    private var stormAmt = 0f
    private var rainPh0 = 0f
    private var rainPh1 = 0f
    private var snowPh = 0f
    private var flash = 0f
    private var flashT = -1f            // waktu sejak kilat dimulai (detik), −1 = tidak ada
    private var nextFlashS = 6f
    private var rng = 0x2545F491        // LCG kecil untuk jeda kilat (tanpa alokasi Random)
    private var surfW = 1
    private var surfH = 1
    @Volatile var laneWidthM = 3.5f
    @Volatile var hfovDeg = 100f

    /** Palet tema (RenderPalette.DAY / NIGHT); tukar referensi saja. v1.3.1: dipudarkan ±2 s ([pal]). */
    @Volatile var palette: RenderPalette = RenderPalette.NIGHT
    /** Palet kerja yang digambar — mendekati [palette] tiap frame (transisi siang ↔ malam). */
    private val pal = RenderPalette.NIGHT.copyOf()
    private var palInit = false
    /** Waktu animasi (detik) untuk kedip LDW / denyut FCW. */
    private var animT = 0f
    /** 0 = Tampak belakang, 1 = Tampak atas (AppPrefs.VIEW_*). */
    @Volatile var viewMode = 0

    /**
     * Pergeseran lensa horizontal (NDC) agar ego berada di tengah area kanan panel peta: = lebar panel / lebar layar
     * (0,30 bila peta tampil, 0 bila tidak). Ditransisikan halus seperti kamera.
     */
    @Volatile var lensShiftX = 0f
    private var curShiftX = 0f
    /** v1.1: geser vertikal — [LENS_SHIFT_Y] layar penuh (di atas bar bawah), [LENS_SHIFT_Y_COMPACT] mode kartu. */
    @Volatile var lensShiftY = LENS_SHIFT_Y
    private var curShiftY = LENS_SHIFT_Y
    /** Sumber mesh jalan peta (MapRoads.latest); null / mesh null = jalan sintetis. */
    @Volatile var mapSource: AtomicReference<RoadMesh?>? = null
    /** ADAS Mobile: ruas jalan (MapRoads.limits) untuk menahan mobil di badan jalan ([RoadSnap]); null = tidak. */
    @Volatile var roadSource: AtomicReference<LimitSegments?>? = null
    /** v1.0: navigasi (garis rute biru + panah belokan berikutnya); null = tanpa navigasi. */
    @Volatile var navSource: NavigationManager? = null
    /** v1.10: gerbang tol OSM (MapRoads.tolls) digambar sebagai bangunan 3D; null = tidak. */
    @Volatile var tollSource: AtomicReference<TollPoints?>? = null
    private var posePresent = false
    private val tollUv = FloatArray(2)
    /** Diagnostik STATS `map=`: 0 tanpa pose GPS · 1 tanpa sumber · 4 mesh belum ada · 2 mesh kosong · 3 tergambar. */
    @Volatile var mapState = 0
        private set

    /**
     * v1.3: posisi layar (pecahan 0..1 lebar/tinggi view, origin kiri atas) titik di atas atap mobil depan — untuk tag
     * jarak HUD. NaN = tidak ada mobil depan / di luar layar. Pemilihan = [HudState.leadOf] (koridor ±1,6 m, terdekat).
     */
    @Volatile var leadFx = Float.NaN
        private set
    @Volatile var leadFy = Float.NaN
        private set
    private var leadFound = false
    private var leadX = 0f
    private var leadY = 0f
    private var leadW = 0f
    private var leadL = 0f
    private var leadH = 0f

    // v1.3: program layar penuh (langit + vinyet)
    private var screenProgram = 0
    private var uSMode = 0
    private var uSTop = 0
    private var uSHorizon = 0
    private var uSGround = 0
    private var uSHorizonY = 0
    private var uSVigCenter = 0
    private var uSVigStrength = 0
    private var uSRain = 0
    private var uSRainPhase = 0
    private var uSAspect = 0
    private var uSRainColor = 0
    private var uSSnow = 0
    private var uSFlash = 0
    private var uSHaze = 0
    private val ringCos = FloatArray(RING_SEG) { cos(2.0 * Math.PI * it / RING_SEG).toFloat() }
    private val ringSin = FloatArray(RING_SEG) { sin(2.0 * Math.PI * it / RING_SEG).toFloat() }

    // Pose ego dari GPS (ditulis main thread ~10 Hz)
    @Volatile private var poseLat = Double.NaN
    @Volatile private var poseLon = Double.NaN
    @Volatile private var poseBearing = 0f
    @Volatile private var poseSpeedMs = 0f
    @Volatile private var poseFixNs = 0L

    /** @param yawDegS laju putar mobil dari giroskop HP (searah jarum jam +), NaN = tidak ada. */
    fun setEgoPose(lat: Double, lon: Double, bearingDeg: Float, speedMs: Float, fixRealtimeNs: Long, yawDegS: Float = Float.NaN) {
        poseYaw = yawDegS
        poseLat = lat; poseLon = lon; poseBearing = bearingDeg; poseSpeedMs = speedMs; poseFixNs = fixRealtimeNs
    }

    /** FPS render (diisi tiap frame). */
    val fps = com.customadas.util.FpsCounter()

    private var program = 0
    private var uMvp = 0
    private var uFogColor = 0
    private var uFogRange = 0
    private var uFogAxis = 0
    private var uRound = 0

    // v1.6.1: 5 = kotak instanced objek jauh (LOD kubus), 6 = instance objek jauh
    // v1.9.1: 6 = mesh mobil ego (EgoMesh), vbo 7/8 = verteks/indeks ego
    private val vao = IntArray(7)       // 0 = kotak instanced, 1 = dinamis, 2 = jalan peta, 3 = rute, 4 = layar (kosong), 5 = kotak jauh, 6 = ego
    private val vbo = IntArray(9)       // 0 = mesh kotak, 1 = ibo kotak, 2 = instance, 3 = dinamis, 4 = jalan peta, 5 = rute, 6 = instance jauh, 7/8 = ego

    // v1.9.1: mesh ego dimuat sekali (aset); null → susunan kotak ObjectShapes.egoMazda2
    private var egoMesh: EgoMesh? = null
    private var egoLoaded = false
    private val egoColor = FloatArray(4)

    private val projBase = FloatArray(16)
    private val proj = FloatArray(16)   // projBase + lens shift (frustum oblik)
    private val view = FloatArray(16)
    private val mvp = FloatArray(16)

    // Kamera (eye xyz, target xyz) saat ini; menuju preset viewMode
    private val cam = FloatArray(6)
    private var camReady = false
    private var camAspect = 1f

    // Jalan peta: buffer upload pra-alokasi, versi terunggah, pose tampilan (dihaluskan)
    private val mapBuf: FloatBuffer = floatBuffer(MapRoads.MAX_VERTS * RoadGeometry.FLOATS_PER_VERT)
    private var mapVersion = -1
    private var mapVerts = 0
    private var mapEdgeVerts = 0
    private var mapOriginLat = 0.0
    private var mapOriginLon = 0.0
    // Pose tampilan (dihaluskan) dalam ENU relatif origin pose sendiri — dipakai bersama jalan peta & rute
    private var poseOriginLat = 0.0
    private var poseOriginLon = 0.0
    private var poseOriginSet = false
    private var dispE = 0.0
    private var dispN = 0.0
    private var dispHeading = 0f
    private val poseFilter = EgoPoseFilter()
    @Volatile private var poseYaw = Float.NaN
    // geseran jalan peta supaya mobil tetap di badan jalan (RoadSnap), dihaluskan
    private val snapOut = FloatArray(2)
    private var snapE = 0f
    private var snapN = 0f
    private var snapShiftE = 0f
    private var snapShiftN = 0f
    private var snapInS = 0f
    private val model = FloatArray(16)
    private val mvpMap = FloatArray(16)

    // Rute navigasi (v1.0): buffer upload pra-alokasi
    private val routeBuf: FloatBuffer = floatBuffer(RouteGeometry.MAX_VERTS * 4)
    private var routeSegs = 0
    private var routeArrowFirst = 0
    private var routeArrowCount = 0
    private var routeOriginLat = 0.0
    private var routeOriginLon = 0.0
    private var routeMeshRef: Any? = null
    private var routeShiftE = 0f
    private var routeShiftN = 0f

    // Instance: offset(3) scale(3) color(4) = 10 float
    private val instData: FloatBuffer = floatBuffer(MAX_INSTANCES * INST_FLOATS)
    // v1.6.1: instance objek jauh (> ObjectLod, kubus 24 verteks)
    private val instFar: FloatBuffer = floatBuffer(MAX_INSTANCES * INST_FLOATS)
    // Dinamis: pos(3) shade(1) = 4 float
    private val dynData: FloatBuffer = floatBuffer(MAX_DYN_VERTS * 4)
    private var dynCount = 0

    // Segmen gambar dinamis (start, count, mode, rgba)
    private val segStart = IntArray(MAX_SEGMENTS)
    private val segCount = IntArray(MAX_SEGMENTS)
    private val segMode = IntArray(MAX_SEGMENTS)
    private val segColor = FloatArray(MAX_SEGMENTS * 4)
    private val segBlend = BooleanArray(MAX_SEGMENTS)
    private var segN = 0

    // Smoothing posisi per ID track
    private val smId = IntArray(MAX_SMOOTH) { -1 }
    private val smX = FloatArray(MAX_SMOOTH)
    private val smY = FloatArray(MAX_SMOOTH)
    private val smFrame = LongArray(MAX_SMOOTH)
    private val smFar = BooleanArray(MAX_SMOOTH)
    /** v1.9.2: tipe lampu lalu lintas per track (true = lengan, rumah mendatar), dengan hysteresis. */
    private val smTlOver = BooleanArray(MAX_SMOOTH)
    private var frameNo = 0L

    // Resampling lajur
    private val sampleY = FloatArray(LANE_SAMPLES) { 2f + it * 2.5f }
    private val lanes = LaneSmoother(sampleY)
    // tepi jalur ego yang digambar: garis terdeteksi, atau perkiraan (garis sebelah ± lebar lajur) bila memudar
    private val leftX = FloatArray(LANE_SAMPLES)
    private val rightX = FloatArray(LANE_SAMPLES)

    private var odometerM = 0f
    private var lastNs = 0L
    private var smoothA = 1f

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = ShaderUtil.buildProgram(
            ShaderUtil.loadAsset(context, "shaders/vertex.glsl"),
            ShaderUtil.loadAsset(context, "shaders/fragment.glsl")
        )
        uMvp = GLES30.glGetUniformLocation(program, "uMVP")
        uFogColor = GLES30.glGetUniformLocation(program, "uFogColor")
        uFogRange = GLES30.glGetUniformLocation(program, "uFogRange")
        uFogAxis = GLES30.glGetUniformLocation(program, "uFogAxis")
        uRound = GLES30.glGetUniformLocation(program, "uRound")
        screenProgram = ShaderUtil.buildProgram(
            ShaderUtil.loadAsset(context, "shaders/screen_vertex.glsl"),
            ShaderUtil.loadAsset(context, "shaders/screen_fragment.glsl")
        )
        uSMode = GLES30.glGetUniformLocation(screenProgram, "uMode")
        uSTop = GLES30.glGetUniformLocation(screenProgram, "uTop")
        uSHorizon = GLES30.glGetUniformLocation(screenProgram, "uHorizon")
        uSGround = GLES30.glGetUniformLocation(screenProgram, "uGround")
        uSHorizonY = GLES30.glGetUniformLocation(screenProgram, "uHorizonY")
        uSVigCenter = GLES30.glGetUniformLocation(screenProgram, "uVigCenter")
        uSVigStrength = GLES30.glGetUniformLocation(screenProgram, "uVigStrength")
        uSRain = GLES30.glGetUniformLocation(screenProgram, "uRain")
        uSRainPhase = GLES30.glGetUniformLocation(screenProgram, "uRainPhase")
        uSAspect = GLES30.glGetUniformLocation(screenProgram, "uAspect")
        uSRainColor = GLES30.glGetUniformLocation(screenProgram, "uRainColor")
        uSSnow = GLES30.glGetUniformLocation(screenProgram, "uSnow")
        uSFlash = GLES30.glGetUniformLocation(screenProgram, "uFlash")
        uSHaze = GLES30.glGetUniformLocation(screenProgram, "uHaze")

        GLES30.glGenVertexArrays(7, vao, 0)
        GLES30.glGenBuffers(9, vbo, 0)

        // --- VAO 0 (dekat) & 5 (jauh): mesh kotak yang sama + atribut instance dari VBO masing-masing ---
        val mesh = boxMesh()
        val idx = boxIndices()
        setupBoxVao(0, 2, mesh, idx, upload = true)
        setupBoxVao(5, 6, mesh, idx, upload = false)

        // --- VAO 6 (v1.9.1): mesh mobil ego — aset pribadi ego_local.bin (gitignored) bila ada, selain itu
        // ego_mazda2.bin (dimodelkan sendiri); keduanya tidak ada/rusak → susunan kotak lama ---
        if (!egoLoaded) {
            egoLoaded = true
            egoMesh = loadEgoMesh(EgoMesh.ASSET_LOCAL) ?: loadEgoMesh(EgoMesh.ASSET)
            Log.i(TAG, "mesh ego: " + (egoMesh?.let { "${it.indices.size / 3} segitiga" } ?: "tidak ada → kotak"))
        }
        egoMesh?.let { setupEgoVao(it) }

        // --- VAO 1: geometri dinamis (jalan, lajur, FOV) ---
        GLES30.glBindVertexArray(vao[1])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[3])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, MAX_DYN_VERTS * 16, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(A_POS)
        GLES30.glVertexAttribPointer(A_POS, 3, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(A_SHADE)
        GLES30.glVertexAttribPointer(A_SHADE, 1, GLES30.GL_FLOAT, false, 16, 12)
        // atribut 1..3 sengaja tidak di-enable -> nilai konstan glVertexAttrib*

        // --- VAO 2: jalan peta (statis, diunggah ulang hanya saat mesh baru) ---
        GLES30.glBindVertexArray(vao[2])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[4])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, MapRoads.MAX_VERTS * 16, null, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(A_POS)
        GLES30.glVertexAttribPointer(A_POS, 3, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(A_SHADE)
        GLES30.glVertexAttribPointer(A_SHADE, 1, GLES30.GL_FLOAT, false, 16, 12)
        mapVersion = -1     // konteks GL baru -> unggah ulang

        // --- VAO 3: garis rute navigasi (diunggah hanya saat rute berganti) ---
        GLES30.glBindVertexArray(vao[3])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[5])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, RouteGeometry.MAX_VERTS * 16, null, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(A_POS)
        GLES30.glVertexAttribPointer(A_POS, 3, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(A_SHADE)
        GLES30.glVertexAttribPointer(A_SHADE, 1, GLES30.GL_FLOAT, false, 16, 12)
        routeMeshRef = null

        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        ShaderUtil.checkError("onSurfaceCreated")
        Log.i(TAG, "Renderer siap: ${GLES30.glGetString(GLES30.GL_RENDERER)}")
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        surfW = width; surfH = height
        camAspect = width.toFloat() / height.coerceAtLeast(1)
        Matrix.perspectiveM(projBase, 0, 50f, camAspect, 0.5f, 260f)
        camReady = false    // lompat langsung ke preset
        updateCamera(0f)
    }

    /**
     * Gerakkan kamera menuju preset [viewMode] (transisi ~0,5 s), lalu hitung mvp. Tanpa alokasi.
     * Divalidasi numerik (aspect 1920x720, CameraPresetTest): bumper belakang ego di dalam layar untuk kedua preset.
     */
    private fun updateCamera(dt: Float) {
        val pre = if (viewMode == 1) CAM_TOP else CAM_REAR
        val k = if (!camReady || dt <= 0f) 1f else (1f - exp(-dt * CAM_RATE))
        var moved = !camReady
        for (i in 0 until 6) {
            val d = pre[i] - cam[i]
            if (abs(d) > 1e-3f) { cam[i] += d * k; moved = true } else cam[i] = pre[i]
        }
        val ts = lensShiftX
        val ds = ts - curShiftX
        if (abs(ds) > 1e-4f) { curShiftX += ds * k; moved = true } else if (curShiftX != ts) { curShiftX = ts; moved = true }
        val ty = lensShiftY
        val dy = ty - curShiftY
        if (abs(dy) > 1e-4f) { curShiftY += dy * k; moved = true } else if (curShiftY != ty) { curShiftY = ty; moved = true }
        camReady = true
        if (!moved) return
        // Lens shift: x_ndc += sx, y_ndc += sy. Baris 3 perspektif = (0,0,-1,0) -> kolom 2 baris 0/1 = -sx/-sy.
        System.arraycopy(projBase, 0, proj, 0, 16)
        proj[8] = -curShiftX
        proj[9] = -curShiftY
        Matrix.setLookAtM(view, 0, cam[0], cam[1], cam[2], cam[3], cam[4], cam[5], 0f, 0f, 1f)
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0f else ((now - lastNs) / 1e9f).coerceAtMost(0.2f)
        lastNs = now
        smoothA = smoothAlpha(dt)
        frameNo++
        fps.tick(now)

        val world = worldSource.get()
        odometerM += world.egoSpeedKmh / 3.6f * dt
        if (odometerM > 1000f) odometerM -= 1000f
        updateCamera(dt)

        animT += dt
        if (animT > 1000f) animT -= 1000f
        val target = palette
        pal.blendToward(target, if (!palInit) 1f else 1f - exp(-dt * THEME_RATE))
        palInit = true
        // v1.7: lampu & hujan masuk/keluar halus (~0,5 s / ~3 s); fase garis hujan dua lapis
        val kl = 1f - exp(-dt * 6f)
        lightAmt += ((if (headlightsOn) 1f else 0f) - lightAmt) * kl
        val fx = weatherFx
        val kw = 1f - exp(-dt * 1.2f)
        rainAmt = approach(rainAmt, fx.rain, kw)
        snowAmt = approach(snowAmt, fx.snow, kw)
        fogAmt = approach(fogAmt, fx.fog, kw)
        cloudAmt = approach(cloudAmt, fx.cloud, kw)
        stormAmt = approach(stormAmt, fx.storm, kw)
        rainPh0 = (rainPh0 + dt * RAIN_SPEED0) % 1f
        rainPh1 = (rainPh1 + dt * RAIN_SPEED1) % 1f
        snowPh = (snowPh + dt * SNOW_SPEED) % 1f
        updateLightning(dt)
        GLES30.glClearColor(pal.bg[0], pal.bg[1], pal.bg[2], 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        drawSky(pal)
        GLES30.glUseProgram(program)
        GLES30.glUniform3f(uFogColor, pal.bg[0], pal.bg[1], pal.bg[2])
        // v1.7: hujan / salju / kabut → jarak pandang (kabut jarak) lebih dekat
        val fogK = (1f - RAIN_FOG * maxOf(rainAmt, snowAmt) - FOG_FOG * fogAmt).coerceAtLeast(0.25f)
        if (lowPoly) GLES30.glUniform2f(uFogRange, 0f, 0f) else GLES30.glUniform2f(uFogRange, pal.fogStart * fogK, pal.fogEnd * fogK)

        GLES30.glUniform3f(uFogAxis, 0f, 1f, 0f)
        val poseOk = updatePose(dt)
        val mapDrawn = poseOk && drawMap(pal, dt)
        if (!poseOk) mapState = 0
        if (poseOk) drawRoute(pal, dt)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES30.glUniform3f(uFogAxis, 0f, 1f, 0f)
        lanes.update(world.leftLanePoints, world.rightLanePoints, dt)
        buildDynamic(world, pal, mapDrawn)
        drawDynamic()
        posePresent = poseOk
        drawObjects(world, pal)
        drawLeadGlow(world, pal)
        if ((rainAmt > 0f || snowAmt > 0f || fogAmt > 0f || flash > 0f) && !lowPoly) drawWeather(pal)
        if (!lowPoly) drawVignette(pal)
        ShaderUtil.checkError("onDrawFrame")
    }

    // ------------------------------------------------------------------
    // v1.3: latar langit/tanah & vinyet (segitiga layar penuh, tanpa VBO)
    // ------------------------------------------------------------------
    private fun drawSky(pal: RenderPalette) {
        // NDC y cakrawala = proyeksi titik jauh di depan ego
        val m = mvp
        val cw = m[7] * HORIZON_FAR_M + m[15]
        val hy = if (cw > 1e-3f) (m[5] * HORIZON_FAR_M + m[13]) / cw else -1f
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(screenProgram)
        GLES30.glUniform1i(uSMode, 0)
        // v1.7: mendung → langit atas condong ke kelabu (kecerahan cakrawala); kabut → langit = warna kabut
        val gray = (pal.bg[0] + pal.bg[1] + pal.bg[2]) / 3f * 0.92f
        val kc = (cloudAmt * 0.8f + fogAmt * 0.6f).coerceAtMost(0.95f)
        GLES30.glUniform3f(uSTop, pal.skyTop[0] + (gray - pal.skyTop[0]) * kc, pal.skyTop[1] + (gray - pal.skyTop[1]) * kc,
            pal.skyTop[2] + (gray * 1.03f - pal.skyTop[2]) * kc)
        GLES30.glUniform3f(uSHorizon, pal.bg[0], pal.bg[1], pal.bg[2])
        val wet = 1f - 0.18f * rainAmt      // v1.7: tanah basah sedikit lebih gelap
        GLES30.glUniform3f(uSGround, pal.ground[0] * wet, pal.ground[1] * wet, pal.ground[2] * wet)
        GLES30.glUniform1f(uSHorizonY, hy)
        GLES30.glBindVertexArray(vao[4])
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun approach(v: Float, target: Float, k: Float): Float {
        val t = target.coerceIn(0f, 1f)
        val n = v + (t - v) * k
        return if (t == 0f && n < 0.004f) 0f else n
    }

    /** v1.7: kilat badai — jeda acak 4–14 s (lebih sering saat badai kuat), dua kilatan 80 ms berjarak 120 ms. */
    private fun updateLightning(dt: Float) {
        if (stormAmt < 0.05f) { flash = 0f; flashT = -1f; return }
        if (flashT < 0f) {
            nextFlashS -= dt
            if (nextFlashS <= 0f) {
                flashT = 0f
                rng = rng * 1103515245 + 12345
                val u = ((rng ushr 8) and 0xFFFF) / 65535f
                nextFlashS = 4f + 10f * u / (0.5f + stormAmt)
            }
            flash = 0f
            return
        }
        flashT += dt
        flash = when {
            flashT < 0.08f -> 1f
            flashT < 0.2f -> 0f
            flashT < 0.28f -> 0.7f
            flashT < 0.6f -> 0.7f * (1f - (flashT - 0.28f) / 0.32f)
            else -> { flashT = -1f; 0f }
        } * FLASH_ALPHA * stormAmt
    }

    /**
     * v1.7: cuaca layar penuh (sesudah objek): selubung kabut, garis hujan 2 lapis, butiran salju, kilat.
     */
    private fun drawWeather(pal: RenderPalette) {
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glUseProgram(screenProgram)
        GLES30.glUniform1i(uSMode, 2)
        GLES30.glUniform1f(uSRain, rainAmt)
        GLES30.glUniform2f(uSRainPhase, rainPh0, rainPh1)
        GLES30.glUniform2f(uSSnow, snowAmt, snowPh)
        GLES30.glUniform1f(uSFlash, flash)
        // selubung: kabut (warna kabut = latar) + sedikit saat hujan/salju
        GLES30.glUniform4f(uSHaze, pal.bg[0], pal.bg[1], pal.bg[2],
            (HAZE_FOG * fogAmt + HAZE_RAIN * rainAmt + HAZE_RAIN * snowAmt).coerceAtMost(0.6f))
        GLES30.glUniform1f(uSAspect, surfW.toFloat() / surfH.coerceAtLeast(1))
        // siang: garis putih kebiruan di atas latar terang perlu lebih gelap sedikit; malam: terang
        val day = pal.bg[0] + pal.bg[1] + pal.bg[2] > 1.5f
        if (day) GLES30.glUniform3f(uSRainColor, 0.55f, 0.62f, 0.72f) else GLES30.glUniform3f(uSRainColor, 0.78f, 0.85f, 0.95f)
        GLES30.glBindVertexArray(vao[4])
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun drawVignette(pal: RenderPalette) {
        if (pal.vignette <= 0f) return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glUseProgram(screenProgram)
        GLES30.glUniform1i(uSMode, 1)
        GLES30.glUniform2f(uSVigCenter, curShiftX, 0f)    // pusat area 3D (kanan panel peta)
        GLES30.glUniform1f(uSVigStrength, pal.vignette)
        GLES30.glBindVertexArray(vao[4])
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    /**
     * v1.3: cincin cahaya lembut di bawah mobil depan (digambar SESUDAH objek: bagian di bawah bodi tertutup depth).
     * Verteks ditambahkan setelah data dinamis frame ini (tanpa alokasi).
     */
    private fun drawLeadGlow(w: WorldState, pal: RenderPalette) {
        if (!leadFound || lowPoly) return
        val start = dynCount
        softEllipse(leadX, leadY, 0.018f, leadW * 0.5f + 0.35f, leadL * 0.5f + 0.6f, 0.9f,
            leadW * 0.5f + 1.2f, leadL * 0.5f + 2.0f, 1f)
        val tailStart = dynCount
        // v1.3.1: "ekor" jarak putus-putus dari moncong ego ke bemper belakang mobil depan
        val tailEnd = leadY - leadL * 0.5f - 0.4f
        if (tailEnd > EGO_FRONT_M + 1f) {
            var y = EGO_FRONT_M + 0.3f
            while (y < tailEnd) {
                val y1 = minOf(y + TAIL_DASH_M, tailEnd)
                val x0 = leadX * (y - EGO_FRONT_M) / (leadY - EGO_FRONT_M)
                val x1 = leadX * (y1 - EGO_FRONT_M) / (leadY - EGO_FRONT_M)
                val hw = 0.07f
                vertex(x0 - hw, y, 0.025f, 1f); vertex(x0 + hw, y, 0.025f, 1f); vertex(x1 + hw, y1, 0.025f, 1f)
                vertex(x0 - hw, y, 0.025f, 1f); vertex(x1 + hw, y1, 0.025f, 1f); vertex(x1 - hw, y1, 0.025f, 1f)
                y += TAIL_DASH_M + TAIL_GAP_M
            }
        }
        val tailN = dynCount - tailStart
        val n = dynCount - start
        if (n <= 0) return
        dynData.position(start * 4)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[3])
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, start * 16, n * 16, dynData)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        dynData.position(0)
        var r = pal.route[0]; var g = pal.route[1]; var b = pal.route[2]
        if (w.fcwAlertState == 2) { r = 1f; g = 0.2f; b = 0.2f } else if (w.fcwAlertState == 1) { r = 1f; g = 0.62f; b = 0.12f }
        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES30.glUniform3f(uFogAxis, 0f, 1f, 0f)
        GLES30.glBindVertexArray(vao[1])
        GLES30.glVertexAttrib3f(A_OFFSET, 0f, 0f, 0f)
        GLES30.glVertexAttrib3f(A_SCALE, 1f, 1f, 1f)
        // FCW kritis: cincin berdenyut
        val ga = if (w.fcwAlertState == 2) pal.glowAlpha * (0.6f + 0.4f * sin(animT * 3f * 2f * Math.PI.toFloat())) else pal.glowAlpha
        GLES30.glVertexAttrib4f(A_COLOR, r, g, b, ga)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glDepthMask(false)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, start, tailStart - start)
        if (tailN > 0) {
            GLES30.glVertexAttrib4f(A_COLOR, r, g, b, 0.85f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, tailStart, tailN)
        }
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glBindVertexArray(0)
    }

    /**
     * Elips lembut (GL_TRIANGLES, alpha per-verteks lewat shade negatif): kipas pusat [aCenter] → elips dalam
     * ([rxIn],[ryIn], alpha [aIn]) → cincin memudar ke 0 di elips luar.
     */
    private fun softEllipse(cx: Float, cy: Float, z: Float, rxIn: Float, ryIn: Float, aIn: Float,
                            rxOut: Float, ryOut: Float, aCenter: Float) {
        for (i in 0 until RING_SEG) {
            val j = if (i == RING_SEG - 1) 0 else i + 1
            val xi = cx + rxIn * ringCos[i]; val yi = cy + ryIn * ringSin[i]
            val xj = cx + rxIn * ringCos[j]; val yj = cy + ryIn * ringSin[j]
            val xo = cx + rxOut * ringCos[i]; val yo = cy + ryOut * ringSin[i]
            val xp = cx + rxOut * ringCos[j]; val yp = cy + ryOut * ringSin[j]
            vertex(cx, cy, z, -aCenter); vertex(xi, yi, z, -aIn); vertex(xj, yj, z, -aIn)
            vertex(xi, yi, z, -aIn); vertex(xo, yo, z, -ALPHA_ZERO); vertex(xp, yp, z, -ALPHA_ZERO)
            vertex(xi, yi, z, -aIn); vertex(xp, yp, z, -ALPHA_ZERO); vertex(xj, yj, z, -aIn)
        }
    }

    // ------------------------------------------------------------------
    // Geometri dinamis
    // ------------------------------------------------------------------
    private fun buildDynamic(w: WorldState, pal: RenderPalette, mapDrawn: Boolean) {
        dynCount = 0
        segN = 0
        val half = laneWidthM / 2f

        // 1. Permukaan jalan sintetis (3 lajur) — hanya bila tidak ada jalan peta
        if (!mapDrawn) {
            beginSeg(GLES30.GL_TRIANGLES, pal.road[0], pal.road[1], pal.road[2], 1f, false)
            quad(-half * 3.2f, -12f, half * 3.2f, 160f, 0f)
            endSeg()
        }

        val aL = lanes.left.alpha
        val aR = lanes.right.alpha
        for (i in 0 until LANE_SAMPLES) {
            val xl = lanes.left.x[i]; val xr = lanes.right.x[i]
            leftX[i] = aL * xl + (1f - aL) * (aR * (xr - laneWidthM) + (1f - aR) * -half)
            rightX[i] = aR * xr + (1f - aR) * (aL * (xl + laneWidthM) + (1f - aL) * half)
        }

        // 2. Panduan lajur putus-putus (lajur tetangga hanya di jalan sintetis; lajur ego jika ADAS kosong)
        val mk = pal.marking
        beginSeg(GLES30.GL_TRIANGLES, mk[0], mk[1], mk[2], mk[3], true)
        if (!mapDrawn) {
            dashes(-half * 3f)
            dashes(half * 3f)
        }
        endSeg()
        // garis perkiraan memudar berlawanan dengan garis terdeteksi (tidak hilang-timbul)
        if (aL < 0.97f) {
            beginSeg(GLES30.GL_TRIANGLES, mk[0], mk[1], mk[2], mk[3] * (1f - aL), true)
            dashesAlong(leftX); endSeg()
        }
        if (aR < 0.97f) {
            beginSeg(GLES30.GL_TRIANGLES, mk[0], mk[1], mk[2], mk[3] * (1f - aR), true)
            dashesAlong(rightX); endSeg()
        }

        // 3. Karpet jalur ego — v1.3: memudar ke depan + tepi lembut (alpha per-verteks)
        var cr = pal.carpet[0]
        var cg = pal.carpet[1]
        var cb = pal.carpet[2]
        if (w.fcwAlertState == 2) {
            cr = 1f; cg = 0.15f; cb = 0.15f
        } else if (w.fcwAlertState == 1) {
            cr = 1f; cg = 0.6f; cb = 0.1f
        }
        beginSeg(GLES30.GL_TRIANGLES, cr, cg, cb, if (w.fcwAlertState > 0) 0.45f else (pal.carpetAlpha * 1.35f).coerceAtMost(1f), true)
        var pc = 0f; var phw = 0f; var pf = 0f; var py = 0f
        for (i in 0 until LANE_SAMPLES) {
            val y = sampleY[i]
            if (y > CARPET_LEN_M) break
            val l = leftX[i]
            val r = rightX[i]
            val c = (l + r) / 2f
            val hw = ((r - l) / 2f).coerceIn(0.8f, 2.5f) * 0.8f
            val f = carpetFade(y)
            if (i > 0) {
                carpetBand(pc - phw - CARPET_FEATHER_M, pc - phw, py, 0f, pf, c - hw - CARPET_FEATHER_M, c - hw, y, 0f, f)
                carpetBand(pc - phw, pc + phw, py, pf, pf, c - hw, c + hw, y, f, f)
                carpetBand(pc + phw, pc + phw + CARPET_FEATHER_M, py, pf, 0f, c + hw, c + hw + CARPET_FEATHER_M, y, f, 0f)
            }
            pc = c; phw = hw; pf = f; py = y
        }
        endSeg()

        // 3b. Bayangan lembut mobil ego (v1.3)
        beginSeg(GLES30.GL_TRIANGLES, 0f, 0f, 0f, pal.shadowAlpha, true)
        softEllipse(0f, -0.05f, 0.02f, 0.95f, 2.05f, 0.85f, 1.35f, 2.65f, 1f)
        endSeg()

        // 3c. v1.7: sorot lampu depan di jalan + pantulan merah lampu belakang (lampu menyala)
        if (lightAmt > 0.01f && !lowPoly) {
            val lum = (pal.bg[0] + pal.bg[1] + pal.bg[2]) / 3f
            beginSeg(GLES30.GL_TRIANGLES, 1f, 0.93f, 0.76f, lightAmt * (BEAM_ALPHA_NIGHT - (BEAM_ALPHA_NIGHT - BEAM_ALPHA_DAY) * lum), true)
            headBeam(-1f)
            headBeam(1f)
            endSeg()
            // v1.9.2: pantulan menempel di belakang bemper (bemper ego ±−1,94 m), memanjang ke belakang & lebih redup;
            // bagian depannya tertutup bodi (depth) sehingga cahaya tampak keluar dari bawah lampu, bukan bulatan lepas
            beginSeg(GLES30.GL_TRIANGLES, 1f, 0.1f, 0.08f, lightAmt * (0.3f - 0.18f * lum), true)
            softEllipse(-0.6f, TAIL_GLOW_Y, 0.022f, 0.12f, 0.35f, 0.5f, 0.3f, 0.95f, 0.7f)
            softEllipse(0.6f, TAIL_GLOW_Y, 0.022f, 0.12f, 0.35f, 0.5f, 0.3f, 0.95f, 0.7f)
            endSeg()
        }

        // 4. Pita lajur ADAS — v1.3.1: sisi LDW menebal & berkedip merah (arah bahaya terlihat di 3D)
        val pulse = 0.55f + 0.45f * sin(animT * LDW_BLINK_HZ * 2f * Math.PI.toFloat())
        if (aL > 0f) {
            val warn = w.ldwAlertState == 1 || w.ldwAlertState == 3
            beginSeg(GLES30.GL_TRIANGLE_STRIP, if (warn) 1f else pal.lane[0], if (warn) 0.2f else pal.lane[1], if (warn) 0.2f else pal.lane[2], (if (warn) pulse else 0.95f) * aL, true)
            ribbon(lanes.left.x, if (warn) 0.45f else 0.18f)
            endSeg()
        }
        if (aR > 0f) {
            val warn = w.ldwAlertState == 2 || w.ldwAlertState == 3
            beginSeg(GLES30.GL_TRIANGLE_STRIP, if (warn) 1f else pal.lane[0], if (warn) 0.2f else pal.lane[1], if (warn) 0.2f else pal.lane[2], (if (warn) pulse else 0.95f) * aR, true)
            ribbon(lanes.right.x, if (warn) 0.45f else 0.18f)
            endSeg()
        }

        // 5. Kerucut FOV kamera
        val t = tan(Math.toRadians(hfovDeg / 2.0)).toFloat()
        beginSeg(GLES30.GL_TRIANGLES, pal.fov[0], pal.fov[1], pal.fov[2], pal.fov[3], true)
        vertex(0f, 0.6f, 0.01f, 1f)
        vertex(-t * 45f, 45f, 0.01f, 1f)
        vertex(t * 45f, 45f, 0.01f, 1f)
        endSeg()

        dynData.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[3])
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, dynCount * 16, dynData)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun ribbon(xs: FloatArray, width: Float) {
        val hw = width / 2f
        for (i in 0 until LANE_SAMPLES) {
            val y = sampleY[i]
            // arah tangen untuk lebar konstan saat menikung
            val i0 = if (i == 0) 0 else i - 1
            val i1 = if (i == LANE_SAMPLES - 1) i else i + 1
            val tx = xs[i1] - xs[i0]
            val ty = sampleY[i1] - sampleY[i0]
            val len = sqrt(tx * tx + ty * ty).coerceAtLeast(1e-3f)
            val nx = ty / len * hw
            val ny = -tx / len * hw
            // v1.3: memudar ke depan (alpha per-verteks)
            val f = -(1f - y / RIBBON_FADE_M).coerceIn(0.06f, 1f)
            vertex(xs[i] - nx, y - ny, 0.03f, f)
            vertex(xs[i] + nx, y + ny, 0.03f, f)
        }
    }

    private fun dashes(x: Float) {
        val period = DASH_LEN + DASH_GAP
        var y = -10f - (odometerM % period)
        while (y < 90f) {
            quad(x - 0.07f, y, x + 0.07f, y + DASH_LEN, 0.02f)
            y += period
        }
    }

    /** Garis putus-putus sepanjang [xs] (x pada [sampleY]); bergulir seperti [dashes]. */
    private fun dashesAlong(xs: FloatArray) {
        val period = DASH_LEN + DASH_GAP
        var y = -10f - (odometerM % period)
        while (y < 90f) {
            val x0 = laneAt(xs, y); val x1 = laneAt(xs, y + DASH_LEN)
            vertex(x0 - 0.07f, y, 0.02f, 1f); vertex(x0 + 0.07f, y, 0.02f, 1f); vertex(x1 + 0.07f, y + DASH_LEN, 0.02f, 1f)
            vertex(x0 - 0.07f, y, 0.02f, 1f); vertex(x1 + 0.07f, y + DASH_LEN, 0.02f, 1f); vertex(x1 - 0.07f, y + DASH_LEN, 0.02f, 1f)
            y += period
        }
    }

    /** x garis pada jarak [y] (sampel berjarak tetap; di luar jangkauan diteruskan lurus). */
    private fun laneAt(xs: FloatArray, y: Float): Float {
        val step = sampleY[1] - sampleY[0]
        val f = (y - sampleY[0]) / step
        val i = f.toInt().coerceIn(0, LANE_SAMPLES - 2)
        return xs[i] + (f - i) * (xs[i + 1] - xs[i])
    }

    /**
     * v1.7: satu sorot lampu depan di jalan (sisi [side] −1 kiri / +1 kanan): kipas melebar dari lampu (moncong ego)
     * ke [BEAM_LEN_M], alpha naik cepat lalu memudar ke depan, tepi samping lembut. 12 langkah × 3 pita × 6 verteks.
     */
    private fun headBeam(side: Float) {
        val x0 = side * 0.55f
        val y0 = EGO_FRONT_M + 0.05f
        var py = y0; var pc = x0; var phw = 0.25f; var pa = 0f
        for (i in 1..BEAM_STEPS) {
            val t = i.toFloat() / BEAM_STEPS
            val y = y0 + BEAM_LEN_M * t
            val c = x0 + side * 0.06f * (y - y0)
            val hw = 0.25f + 0.13f * (y - y0)
            val a = ((1f - t).let { Math.pow(it.toDouble(), 1.3).toFloat() } * (t * 6f).coerceAtMost(1f)).coerceAtLeast(ALPHA_ZERO)
            val pf = phw * 0.45f; val f = hw * 0.45f
            carpetBand(pc - phw - pf, pc - phw, py, 0f, pa, c - hw - f, c - hw, y, 0f, a)
            carpetBand(pc - phw, pc + phw, py, pa, pa, c - hw, c + hw, y, a, a)
            carpetBand(pc + phw, pc + phw + pf, py, pa, 0f, c + hw, c + hw + f, y, a, 0f)
            py = y; pc = c; phw = hw; pa = a
        }
    }

    /** Pudar karpet: 1 di dekat ego → 0 di [CARPET_LEN_M] (pangkat 1,4 seperti pratinjau v1.3). */
    private fun carpetFade(y: Float): Float {
        val t = (1f - (y - 2f) / (CARPET_LEN_M - 2f)).coerceIn(0f, 1f)
        return Math.pow(t.toDouble(), 1.4).toFloat().coerceAtLeast(ALPHA_ZERO)
    }

    /** Satu pita karpet antar dua baris sampel: (x0,x1)@y0 alpha (a0,a1) → (x2,x3)@y1 alpha (a2,a3). */
    private fun carpetBand(x0: Float, x1: Float, y0: Float, a0: Float, a1: Float,
                           x2: Float, x3: Float, y1: Float, a2: Float, a3: Float) {
        val z = 0.015f
        val b0 = -a0.coerceAtLeast(ALPHA_ZERO); val b1 = -a1.coerceAtLeast(ALPHA_ZERO)
        val b2 = -a2.coerceAtLeast(ALPHA_ZERO); val b3 = -a3.coerceAtLeast(ALPHA_ZERO)
        vertex(x0, y0, z, b0); vertex(x1, y0, z, b1); vertex(x3, y1, z, b3)
        vertex(x0, y0, z, b0); vertex(x3, y1, z, b3); vertex(x2, y1, z, b2)
    }

    private fun quad(x0: Float, y0: Float, x1: Float, y1: Float, z: Float) {
        vertex(x0, y0, z, 1f); vertex(x1, y0, z, 1f); vertex(x1, y1, z, 1f)
        vertex(x0, y0, z, 1f); vertex(x1, y1, z, 1f); vertex(x0, y1, z, 1f)
    }

    private fun vertex(x: Float, y: Float, z: Float, shade: Float) {
        if (dynCount >= MAX_DYN_VERTS) return
        val o = dynCount * 4
        dynData.put(o, x); dynData.put(o + 1, y); dynData.put(o + 2, z); dynData.put(o + 3, shade)
        dynCount++
    }

    private fun beginSeg(mode: Int, r: Float, g: Float, b: Float, a: Float, blend: Boolean) {
        if (segN >= MAX_SEGMENTS) return
        segStart[segN] = dynCount
        segMode[segN] = mode
        val o = segN * 4
        segColor[o] = r; segColor[o + 1] = g; segColor[o + 2] = b; segColor[o + 3] = a
        segBlend[segN] = blend
    }

    private fun endSeg() {
        if (segN >= MAX_SEGMENTS) return
        segCount[segN] = dynCount - segStart[segN]
        segN++
    }

    private fun drawDynamic() {
        GLES30.glBindVertexArray(vao[1])
        GLES30.glVertexAttrib3f(A_OFFSET, 0f, 0f, 0f)
        GLES30.glVertexAttrib3f(A_SCALE, 1f, 1f, 1f)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        for (s in 0 until segN) {
            if (segCount[s] <= 0) continue
            val o = s * 4
            GLES30.glVertexAttrib4f(A_COLOR, segColor[o], segColor[o + 1], segColor[o + 2], segColor[o + 3])
            if (segBlend[s]) {
                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glDepthMask(false)
            }
            GLES30.glDrawArrays(segMode[s], segStart[s], segCount[s])
            if (segBlend[s]) {
                GLES30.glDisable(GLES30.GL_BLEND)
                GLES30.glDepthMask(true)
            }
        }
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glBindVertexArray(0)
    }

    // ------------------------------------------------------------------
    // Jalan peta OSM (v0.9)
    // ------------------------------------------------------------------
    /**
     * Perbarui pose tampilan ego ([EgoPoseFilter]: GPS + kecepatan + giroskop) dalam ENU relatif origin pose.
     * @return false bila belum ada lokasi.
     */
    private fun updatePose(dt: Float): Boolean {
        val lat = poseLat; val lon = poseLon
        if (lat.isNaN() || lon.isNaN()) return false
        if (!poseOriginSet || abs(RoadGeometry.northM(lat, poseOriginLat)) > POSE_REANCHOR_M ||
            abs(RoadGeometry.eastM(lon, poseOriginLon, poseOriginLat)) > POSE_REANCHOR_M) {
            poseOriginLat = lat; poseOriginLon = lon; poseOriginSet = true; poseFilter.reset()
        }
        poseFilter.update(RoadGeometry.eastM(lon, poseOriginLon, poseOriginLat), RoadGeometry.northM(lat, poseOriginLat),
            poseBearing, poseSpeedMs, poseFixNs, (SystemClock.elapsedRealtimeNanos() - poseFixNs) / 1e9f, poseYaw, dt)
        dispE = poseFilter.e; dispN = poseFilter.n; dispHeading = poseFilter.headingDeg
        return true
    }

    /** mvpMap = mvp · model, model: ENU mesh (origin [oLat],[oLon]) → frame ego (x kanan, y maju). Tanpa alokasi. */
    private fun egoModel(oLat: Double, oLon: Double, shiftE: Float = 0f, shiftN: Float = 0f) {
        val oE = RoadGeometry.eastM(oLon, poseOriginLon, poseOriginLat) + shiftE
        val oN = RoadGeometry.northM(oLat, poseOriginLat) + shiftN
        val h = Math.toRadians(dispHeading.toDouble())
        val c = cos(h).toFloat(); val s = sin(h).toFloat()
        val e = (dispE - oE).toFloat(); val n = (dispN - oN).toFloat()
        Matrix.setIdentityM(model, 0)
        model[0] = c; model[4] = -s; model[12] = -(e * c - n * s)
        model[1] = s; model[5] = c; model[13] = -(e * s + n * c)
        Matrix.multiplyMM(mvpMap, 0, mvp, 0, model, 0)
        // kabut: kedalaman = koordinat y frame ego (baris kedua model)
        GLES30.glUniform3f(uFogAxis, model[1], model[5], model[13])
    }

    /** ±3×/detik cari ruas jalan di bawah mobil; geserannya dihaluskan tiap frame. */
    private fun updateRoadSnap(dt: Float) {
        snapInS -= dt
        if (snapInS <= 0f) {
            snapInS = SNAP_PERIOD_S
            val seg = roadSource?.get()
            if (seg != null && poseSpeedMs >= EgoPoseFilter.STOP_MS) {
                val x = (dispE - RoadGeometry.eastM(seg.originLon, poseOriginLon, poseOriginLat)).toFloat()
                val y = (dispN - RoadGeometry.northM(seg.originLat, poseOriginLat)).toFloat()
                if (RoadSnap.shift(seg, x, y, dispHeading, snapOut)) { snapE = snapOut[0]; snapN = snapOut[1] }
                else { snapE *= 0.9f; snapN *= 0.9f }
            }
        }
        val k = 1f - exp(-dt * SNAP_RATE)
        snapShiftE += (snapE - snapShiftE) * k
        snapShiftN += (snapN - snapShiftN) * k
    }

    /** Unggah mesh baru bila ada, gambar tepi + permukaan jalan. @return true bila jalan peta tergambar. */
    private fun drawMap(pal: RenderPalette, dt: Float): Boolean {
        val src = mapSource
        val mesh = src?.get()
        if (mesh == null) { mapState = if (src == null) 1 else 4; return false }
        if (mesh.version != mapVersion) uploadMap(mesh)
        if (mapVerts <= 0) { mapState = 2; return false }
        mapState = 3
        updateRoadSnap(dt)
        egoModel(mapOriginLat, mapOriginLon, snapShiftE, snapShiftN)

        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvpMap, 0)
        GLES30.glBindVertexArray(vao[2])
        GLES30.glVertexAttrib3f(A_OFFSET, 0f, 0f, 0f)
        GLES30.glVertexAttrib3f(A_SCALE, 1f, 1f, 1f)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        if (mapEdgeVerts > 0) {
            GLES30.glVertexAttrib4f(A_COLOR, pal.roadEdge[0], pal.roadEdge[1], pal.roadEdge[2], 1f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, mapEdgeVerts)
        }
        GLES30.glVertexAttrib4f(A_COLOR, pal.road[0], pal.road[1], pal.road[2], 1f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, mapEdgeVerts, mapVerts - mapEdgeVerts)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glBindVertexArray(0)
        return true
    }

    /** Garis rute biru (sisa rute s.d. ±800 m di depan) + panah putih belokan berikutnya. Tanpa alokasi. */
    private fun drawRoute(pal: RenderPalette, dt: Float) {
        val nav = navSource ?: return
        val mesh = nav.routeMesh.get() ?: return
        if (mesh !== routeMeshRef) uploadRoute(mesh)
        val from = nav.drawFromSeg.coerceIn(0, routeSegs)
        val to = nav.drawToSeg.coerceIn(from, routeSegs)
        val arrow = nav.nextArrow
        if (to <= from && arrow !in 0 until routeArrowCount) return
        // geser halus ke bawah ego (derau GPS / sumbu jalan OSM vs lajur)
        val ks = 1f - exp(-dt * SHIFT_RATE)
        routeShiftE += (nav.routeShiftE - routeShiftE) * ks
        routeShiftN += (nav.routeShiftN - routeShiftN) * ks
        egoModel(routeOriginLat, routeOriginLon, routeShiftE, routeShiftN)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvpMap, 0)
        GLES30.glBindVertexArray(vao[3])
        GLES30.glVertexAttrib3f(A_OFFSET, 0f, 0f, 0f)
        GLES30.glVertexAttrib3f(A_SCALE, 1f, 1f, 1f)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glDepthMask(false)
        if (to > from) {
            val a = if (nav.dimRoute) pal.route[3] * 0.4f else pal.route[3]
            GLES30.glVertexAttrib4f(A_COLOR, pal.route[0], pal.route[1], pal.route[2], a)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, from * RouteGeometry.VERTS_PER_SEG, (to - from) * RouteGeometry.VERTS_PER_SEG)
        }
        if (arrow in 0 until routeArrowCount) {
            GLES30.glVertexAttrib4f(A_COLOR, pal.lane[0], pal.lane[1], pal.lane[2], 0.95f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, routeArrowFirst + arrow * RouteGeometry.VERTS_PER_ARROW, RouteGeometry.VERTS_PER_ARROW)
        }
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glBindVertexArray(0)
    }

    private fun uploadRoute(mesh: com.customadas.nav.RouteMesh) {
        val n = mesh.vertCount.coerceAtMost(RouteGeometry.MAX_VERTS)
        routeBuf.position(0)
        routeBuf.put(mesh.verts, 0, n * 4)
        routeBuf.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[5])
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, n * 16, routeBuf)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        routeSegs = mesh.segCount
        routeArrowFirst = mesh.arrowFirst
        routeArrowCount = mesh.arrowCount
        routeOriginLat = mesh.originLat
        routeOriginLon = mesh.originLon
        routeMeshRef = mesh
    }

    /** Salin mesh ke buffer pra-alokasi lalu glBufferSubData (hanya saat versi berubah — jarang). */
    private fun uploadMap(mesh: RoadMesh) {
        val n = mesh.vertCount.coerceAtMost(MapRoads.MAX_VERTS)
        mapBuf.position(0)
        mapBuf.put(mesh.verts, 0, n * RoadGeometry.FLOATS_PER_VERT)
        mapBuf.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[4])
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, n * 16, mapBuf)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        mapVerts = n
        mapEdgeVerts = mesh.edgeVerts.coerceAtMost(n)
        mapOriginLat = mesh.originLat
        mapOriginLon = mesh.originLon
        mapVersion = mesh.version
    }

    // ------------------------------------------------------------------
    // Objek (instanced)
    // ------------------------------------------------------------------
    private fun drawObjects(w: WorldState, pal: RenderPalette) {
        var n = 0          // instance dekat (sudut tumpul)
        var nf = 0         // v1.6.1: instance jauh (kubus) — semua masuk sini saat lowPoly
        // Ego (selalu dekat; lowPoly → kubus)
        val lit = lightAmt > 0.5f
        val em = egoMesh
        if (lowPoly) nf = ObjectShapes.egoMazda2(instFar, nf, MAX_INSTANCES, 0f, 0f, EGO_R, EGO_G, EGO_B, true, lit)
        else if (em != null) drawEgoMesh(em, lit)
        else n = ObjectShapes.egoMazda2(instData, n, MAX_INSTANCES, 0f, 0f, EGO_R, EGO_G, EGO_B, false, lit)

        val objs = w.objects
        val halfLane = laneWidthM / 2f
        var bestD = -1f
        // v1.9.2: warna kamera dinyalakan di lampu lalu lintas terdekat (pipeline membaca lampu terbesar = terdekat)
        val tlColor = trafficLightColor
        var tlNearId = Int.MIN_VALUE
        var tlNearD = Float.MAX_VALUE
        if (tlColor != 0) for (i in 0 until objs.size) {
            val o = objs[i]
            if (o.isValid && o.classId == 6 && o.distanceM > 0f && o.distanceM < tlNearD) { tlNearD = o.distanceM; tlNearId = o.id }
        }
        for (i in 0 until objs.size) {
            if (n > MAX_INSTANCES - ObjectShapes.MAX_PARTS || nf > MAX_INSTANCES - ObjectShapes.MAX_PARTS) break
            val o: FusedObject = objs[i]
            if (!o.isValid) continue
            val slot = smoothSlot(o.id, o.position.x, o.position.y)
            val x = smX[slot]
            val y = smY[slot]
            val cls = o.classId
            val wM = DIM_W[cls.coerceIn(0, 7)]
            val lM = DIM_L[cls.coerceIn(0, 7)]
            val hM = DIM_H[cls.coerceIn(0, 7)]
            // rambu & lampu lalu lintas bukan "mobil depan" (lampu lengan menggantung tepat di atas lajur ego)
            if (cls != 6 && cls != 7 && o.distanceM > 0f && abs(o.position.x) <= LEAD_HALF_CORRIDOR_M &&
                (bestD < 0f || o.distanceM < bestD)) {
                bestD = o.distanceM; leadX = x; leadY = y; leadW = wM; leadL = lM; leadH = hM
            }
            var tlOver = false
            if (cls == 6) {
                tlOver = ObjectShapes.trafficLightOverhead(smTlOver[slot], o.bbox.right - o.bbox.left, o.bbox.bottom - o.bbox.top)
                smTlOver[slot] = tlOver
            }
            if (!inFrustum(x, y, if (tlOver) ObjectShapes.TL_ARM_Z else hM / 2f)) continue

            // warna: peringatan untuk objek di lajur ego
            val inLane = abs(x) < halfLane
            var r = pal.vehicle[0]; var g = pal.vehicle[1]; var b = pal.vehicle[2]
            when (cls) {
                0 -> { r = 0.98f; g = 0.82f; b = 0.25f }     // person
                4, 5 -> { r = 0.35f; g = 0.85f; b = 0.95f }  // motor/sepeda
                6, 7 -> { r = 0.4f; g = 0.9f; b = 0.45f }    // rambu
            }
            if (inLane && w.fcwAlertState == 2 && y < 30f) { r = 1f; g = 0.18f; b = 0.18f }
            else if (inLane && w.fcwAlertState == 1 && y < 40f) { r = 1f; g = 0.62f; b = 0.12f }
            else {
                // v1.3.1: objek jauh memudar ke latar → mata tertuju ke yang dekat
                val f = ((y - FAR_FADE_START_M) / FAR_FADE_LEN_M).coerceIn(0f, FAR_FADE_MAX)
                r += (pal.bg[0] - r) * f; g += (pal.bg[1] - g) * f; b += (pal.bg[2] - b) * f
            }

            // v1.6.1 LOD: jarak horizontal dari ego, hysteresis per track (ObjectLod 23/27 m)
            val far = ObjectLod.far(smFar[slot], sqrt(x * x + y * y))
            smFar[slot] = far
            // v1.7: saat lampu menyala (malam/gelap) lampu belakang kendaraan lain juga menyala
            val tlActive = if (cls == 6 && o.id == tlNearId) tlColor else 0
            if (lowPoly || far) nf = ObjectShapes.add(instFar, nf, MAX_INSTANCES, cls, x, y, wM, lM, hM, r, g, b, lowPoly, lit, tlOver, tlActive)
            else n = ObjectShapes.add(instData, n, MAX_INSTANCES, cls, x, y, wM, lM, hM, r, g, b, false, lit, tlOver, tlActive)
        }
        // v1.10: gerbang tol terdekat di depan (≤ TOLL_VIEW_M) sebagai bangunan
        val tp = if (posePresent) tollSource?.get() else null
        if (tp != null && tp.count > 0) {
            val oE = RoadGeometry.eastM(tp.originLon, poseOriginLon, poseOriginLat) - dispE
            val oN = RoadGeometry.northM(tp.originLat, poseOriginLat) - dispN
            val hr = Math.toRadians(dispHeading.toDouble())
            val c = cos(hr); val s = sin(hr)
            var best = -1; var bx = 0f; var by = Float.MAX_VALUE
            for (i in 0 until tp.count) {
                val e = oE + tp.x[i]; val nn = oN + tp.y[i]
                val gx = (e * c - nn * s).toFloat(); val gy = (e * s + nn * c).toFloat()
                if (gy < TOLL_BEHIND_M || gy > TOLL_VIEW_M || abs(gx) > TOLL_SIDE_M || gy >= by) continue
                best = i; bx = gx; by = gy
            }
            if (best >= 0 && ObjectShapes.tollCross(tp.roadDeg[best], dispHeading, tollUv) &&
                inFrustum(bx, by, ObjectShapes.TOLL_CANOPY_Z / 2f)) {
                val fade = ((by - FAR_FADE_START_M) / FAR_FADE_LEN_M).coerceIn(0f, FAR_FADE_MAX)
                if ((lowPoly || by > TOLL_NEAR_M) && nf + ObjectShapes.TOLL_PARTS <= MAX_INSTANCES) {
                    nf = ObjectShapes.tollGate(instFar, nf, MAX_INSTANCES, bx, by, tollUv[0], tollUv[1], lit, lowPoly,
                        fade, pal.bg[0], pal.bg[1], pal.bg[2])
                } else if (n + ObjectShapes.TOLL_PARTS <= MAX_INSTANCES) {
                    n = ObjectShapes.tollGate(instData, n, MAX_INSTANCES, bx, by, tollUv[0], tollUv[1], lit, false,
                        fade, pal.bg[0], pal.bg[1], pal.bg[2])
                }
            }
        }
        updateLeadScreen(bestD > 0f)
        // dekat: sudut tumpul (300 segitiga/bagian)
        if (n > 0) drawBoxes(0, 2, instData, n, true)
        // jauh & lowPoly: kubus 12 segitiga di ujung IBO yang sama (uRound 0)
        if (nf > 0) drawBoxes(5, 6, instFar, nf, false)
    }

    private fun drawBoxes(vaoIdx: Int, vboIdx: Int, data: FloatBuffer, count: Int, rounded: Boolean) {
        data.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[vboIdx])
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, count * INST_FLOATS * 4, data)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindVertexArray(vao[vaoIdx])
        if (rounded) {
            GLES30.glUniform1f(uRound, 1f)
            GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, RoundedBoxMesh.ROUND_INDICES, GLES30.GL_UNSIGNED_SHORT, 0, count)
        } else {
            GLES30.glUniform1f(uRound, 0f)
            GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, RoundedBoxMesh.CUBE_INDICES, GLES30.GL_UNSIGNED_SHORT,
                RoundedBoxMesh.ROUND_INDICES * 2, count)
        }
        GLES30.glBindVertexArray(0)
    }

    /** v1.9.1: baca & urai aset mesh ego; null bila tidak ada / rusak (bukan hot path). */
    private fun loadEgoMesh(asset: String): EgoMesh? = try {
        context.assets.open(asset).use { EgoMesh.parse(it.readBytes()) }
            .also { if (it == null) Log.w(TAG, "$asset rusak — diabaikan") }
    } catch (e: java.io.IOException) {
        null
    }

    /** VAO 6: verteks (pos, normal, shade — tata letak RoundedBoxMesh) + indeks ego; diunggah sekali per konteks GL. */
    private fun setupEgoVao(m: EgoMesh) {
        GLES30.glBindVertexArray(vao[6])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[7])
        val vb = floatBuffer(m.vertices.size).apply { put(m.vertices); position(0) }
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, m.vertices.size * 4, vb, GLES30.GL_STATIC_DRAW)
        val s = EgoMesh.FLOATS * 4
        GLES30.glEnableVertexAttribArray(A_POS)
        GLES30.glVertexAttribPointer(A_POS, 3, GLES30.GL_FLOAT, false, s, 0)
        GLES30.glEnableVertexAttribArray(A_SHADE)
        GLES30.glVertexAttribPointer(A_SHADE, 1, GLES30.GL_FLOAT, false, s, 24)
        // atribut lain (warna, offset, skala, normal, radius, taper) konstan via glVertexAttrib* saat menggambar
        val ib = ByteBuffer.allocateDirect(m.indices.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
            .apply { put(m.indices); position(0) }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, vbo[8])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.indices.size * 2, ib, GLES30.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /** Ego = satu draw call per material (≤ 8), tanpa alokasi; tanpa back-face culling (mesh pihak ketiga bisa satu sisi). */
    private fun drawEgoMesh(m: EgoMesh, lit: Boolean) {
        GLES30.glBindVertexArray(vao[6])
        GLES30.glUniform1f(uRound, 0f)
        GLES30.glVertexAttrib3f(A_OFFSET, 0f, 0f, 0f)
        GLES30.glVertexAttrib3f(A_SCALE, 1f, 1f, 1f)
        GLES30.glVertexAttrib3f(A_NORMAL, 0f, 0f, 0f)
        GLES30.glVertexAttrib3f(A_ROUND, 0f, 0f, 0f)
        GLES30.glVertexAttrib3f(A_TAPER, 0f, 0f, 0f)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        val r = m.ranges
        for (i in 0 until m.rangeCount) {
            EgoMesh.color(r[i * 3], lit, EGO_R, EGO_G, EGO_B, egoColor)
            GLES30.glVertexAttrib4f(A_COLOR, egoColor[0], egoColor[1], egoColor[2], egoColor[3])
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, r[i * 3 + 2], GLES30.GL_UNSIGNED_SHORT, r[i * 3 + 1] * 2)
        }
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glBindVertexArray(0)
    }

    /** v1.3: proyeksikan titik di atas atap mobil depan ke pecahan layar untuk tag jarak HUD. */
    private fun updateLeadScreen(found: Boolean) {
        leadFound = found
        if (!found) { leadFx = Float.NaN; leadFy = Float.NaN; return }
        val m = mvp
        val z = leadH + 0.3f
        val cw = m[3] * leadX + m[7] * leadY + m[11] * z + m[15]
        if (cw <= 0.1f) { leadFx = Float.NaN; leadFy = Float.NaN; return }
        val fx = ((m[0] * leadX + m[4] * leadY + m[8] * z + m[12]) / cw + 1f) / 2f
        val fy = (1f - (m[1] * leadX + m[5] * leadY + m[9] * z + m[13]) / cw) / 2f
        if (fx < -0.05f || fx > 1.05f || fy < -0.05f || fy > 1.05f) { leadFx = Float.NaN; leadFy = Float.NaN; return }
        leadFx = fx; leadFy = fy
    }

    /** Frustum culling di clip-space (matrix column-major Android). */
    private fun inFrustum(x: Float, y: Float, z: Float): Boolean {
        val m = mvp
        val cw = m[3] * x + m[7] * y + m[11] * z + m[15]
        if (cw <= 0.1f) return false
        val cx = m[0] * x + m[4] * y + m[8] * z + m[12]
        val cy = m[1] * x + m[5] * y + m[9] * z + m[13]
        val lim = cw * 1.25f
        return cx > -lim && cx < lim && cy > -lim && cy < lim
    }

    private fun smoothSlot(id: Int, x: Float, y: Float): Int {
        var free = -1
        var oldest = Long.MAX_VALUE
        for (s in 0 until MAX_SMOOTH) {
            if (smId[s] == id) {
                smX[s] += (x - smX[s]) * smoothA
                smY[s] += (y - smY[s]) * smoothA
                smFrame[s] = frameNo
                return s
            }
            if (smFrame[s] < oldest) {
                oldest = smFrame[s]; free = s
            }
        }
        smId[free] = id
        smX[free] = x
        smY[free] = y
        smFar[free] = ObjectLod.far(false, sqrt(x * x + y * y))
        smTlOver[free] = false
        smFrame[free] = frameNo
        return free
    }

    // ------------------------------------------------------------------
    // Mesh statis kotak: x,y ∈ [-0.5,0.5], z ∈ [0,1]; shade dipanggang per muka
    // ------------------------------------------------------------------
    /** VAO kotak instanced: mesh statis vbo[0]/ibo vbo[1] (diunggah sekali, [upload]) + instance dari vbo[[instVbo]]. */
    private fun setupBoxVao(vaoIdx: Int, instVbo: Int, mesh: FloatBuffer, idx: ShortBuffer, upload: Boolean) {
        GLES30.glBindVertexArray(vao[vaoIdx])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        if (upload) GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.capacity() * 4, mesh, GLES30.GL_STATIC_DRAW)
        val mStride = RoundedBoxMesh.FLOATS * 4
        GLES30.glEnableVertexAttribArray(A_POS)
        GLES30.glVertexAttribPointer(A_POS, 3, GLES30.GL_FLOAT, false, mStride, 0)
        GLES30.glEnableVertexAttribArray(A_NORMAL)
        GLES30.glVertexAttribPointer(A_NORMAL, 3, GLES30.GL_FLOAT, false, mStride, 12)
        GLES30.glEnableVertexAttribArray(A_SHADE)
        GLES30.glVertexAttribPointer(A_SHADE, 1, GLES30.GL_FLOAT, false, mStride, 24)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, vbo[1])
        if (upload) GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, idx.capacity() * 2, idx, GLES30.GL_STATIC_DRAW)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[instVbo])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, MAX_INSTANCES * INST_FLOATS * 4, null, GLES30.GL_DYNAMIC_DRAW)
        val stride = INST_FLOATS * 4
        instAttr(A_OFFSET, 3, stride, 0); instAttr(A_SCALE, 3, stride, 12); instAttr(A_COLOR, 4, stride, 24)
        instAttr(A_ROUND, 3, stride, 40); instAttr(A_TAPER, 3, stride, 52)
    }

    private fun instAttr(loc: Int, size: Int, stride: Int, offset: Int) {
        GLES30.glEnableVertexAttribArray(loc)
        GLES30.glVertexAttribPointer(loc, size, GLES30.GL_FLOAT, false, stride, offset)
        GLES30.glVertexAttribDivisor(loc, 1)
    }

    /** v1.6: mesh kotak bersudut tumpul + kubus lowPoly ([RoundedBoxMesh]). */
    private fun boxMesh(): FloatBuffer {
        val v = RoundedBoxMesh.vertices()
        return floatBuffer(v.size).apply { put(v); position(0) }
    }

    private fun boxIndices(): ShortBuffer {
        val idx = RoundedBoxMesh.indices()
        return ByteBuffer.allocateDirect(idx.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
            .apply { put(idx); position(0) }
    }

    companion object {
        private const val TAG = "BirdEyeRenderer"
        private const val A_POS = 0
        private const val A_COLOR = 1
        private const val A_OFFSET = 2
        private const val A_SCALE = 3
        private const val A_SHADE = 4
        private const val A_NORMAL = 5
        private const val A_ROUND = 6
        private const val A_TAPER = 7

        // v0.8.1: objek tersusun dari beberapa kotak (maks ObjectShapes.MAX_PARTS) -> 512 instance (~32 KB, v1.6 16 float)
        private const val MAX_INSTANCES = 512
        private const val INST_FLOATS = ObjectShapes.INST_FLOATS
        private const val MAX_DYN_VERTS = 4096     // v1.7: + sorot lampu (432) & pantulan lampu belakang (576)
        private const val BEAM_STEPS = 12
        private const val BEAM_LEN_M = 28f
        private const val BEAM_ALPHA_NIGHT = 0.38f
        private const val BEAM_ALPHA_DAY = 0.12f
        private const val RAIN_SPEED0 = 1.6f      // putaran fase lapis dekat per detik
        private const val RAIN_SPEED1 = 1.05f
        private const val RAIN_FOG = 0.35f
        private const val FOG_FOG = 0.6f
        private const val SNOW_SPEED = 0.12f      // butiran salju turun pelan
        private const val FLASH_ALPHA = 0.55f
        private const val HAZE_FOG = 0.35f
        private const val HAZE_RAIN = 0.10f
        private const val MAX_SEGMENTS = 20
        private const val MAX_SMOOTH = 64
        private const val LANE_SAMPLES = 24
        private const val CARPET_LEN_M = 36f      // v1.3: karpet memudar habis di sini (dulu 45 m, tegas)
        private const val CARPET_FEATHER_M = 0.3f
        private const val RIBBON_FADE_M = 50f
        private const val RING_SEG = 32
        /** alpha ≈ 0 lewat shade negatif (−0,0 akan dibaca sebagai shade 0 = hitam opak). */
        private const val ALPHA_ZERO = 0.001f
        private const val HORIZON_FAR_M = 5000f
        private const val THEME_RATE = 1.5f        // 1−exp(−1,5·2 s) ≈ 95 % dalam 2 s
        private const val LDW_BLINK_HZ = 1.6f
        private const val EGO_FRONT_M = 1.95f      // moncong Mazda 2 (ObjectShapes.egoMazda2)
        private const val TAIL_DASH_M = 0.9f
        private const val TAIL_GAP_M = 0.6f
        private const val FAR_FADE_START_M = 25f
        private const val FAR_FADE_LEN_M = 60f
        private const val FAR_FADE_MAX = 0.5f
        /** v1.10 gerbang tol: tampil dari 600 m di depan sampai 20 m di belakang; > 60 m = kubus (LOD). */
        private const val TOLL_VIEW_M = 600f
        private const val TOLL_BEHIND_M = -20f
        private const val TOLL_SIDE_M = 60f
        private const val TOLL_NEAR_M = 60f
        /** Sama dengan HudState.leadOf: setengah koridor lajur ego untuk "mobil depan". */
        private const val LEAD_HALF_CORRIDOR_M = 1.6f
        /**
         * v1.9.2: pusat pantulan lampu belakang di jalan = garis bemper ego (−1,94 m): separuh depan elips tertutup
         * bodi (depth), separuh belakang memudar memanjang ke belakang → cahaya tampak keluar dari bawah lampu.
         */
        private const val TAIL_GLOW_Y = -1.75f
        private const val DASH_LEN = 3f
        private const val DASH_GAP = 5f
        private const val SMOOTH = 0.35f

        /**
         * Faktor penghalusan posisi per frame yang setara SMOOTH @30 fps untuk sembarang dt (v0.8: render 20/15/10
         * fps tanpa mengubah kecepatan objek "mengejar" posisi baru). dt = 0 -> 1 (langsung).
         */
        fun smoothAlpha(dt: Float): Float =
            if (dt <= 0f) 1f else (1.0 - Math.pow(1.0 - SMOOTH, dt * 30.0)).toFloat()

        // Warna mobil sendiri: Mazda 2 putih (Crystal White)
        private const val EGO_R = 0.96f
        private const val EGO_G = 0.96f
        private const val EGO_B = 0.97f

        // Kamera preset (eye xyz, target xyz) — v0.9 mengikuti tampilan referensi (lebih tinggi)
        val CAM_REAR = floatArrayOf(0f, -13f, 9f, 0f, 16f, 0f)
        val CAM_TOP = floatArrayOf(0f, -4f, 32f, 0f, 12f, 0f)
        /** Geser pemandangan ke atas (NDC) agar ego tidak tertutup bar bawah HUD (tinggi ±15% layar). */
        const val LENS_SHIFT_Y = 0.24f
        /** Mode kartu (v1.1): tanpa bar bawah → geser lebih kecil, sisa ruang untuk jalan di depan. */
        const val LENS_SHIFT_Y_COMPACT = 0.10f
        private const val POSE_REANCHOR_M = 20_000.0
        private const val SHIFT_RATE = 2f
        private const val CAM_RATE = 8f          // 1-exp(-8·0,5 s) ≈ 98% dalam 0,5 s
        private const val SNAP_PERIOD_S = 0.3f
        private const val SNAP_RATE = 1f

        // Dimensi per kelas (lebar, panjang, tinggi) meter — indeks = classId
        private val DIM_W = floatArrayOf(0.6f, 1.85f, 2.5f, 2.55f, 0.8f, 0.6f, 0.4f, 0.75f)
        private val DIM_L = floatArrayOf(0.6f, 4.5f, 8.0f, 11.0f, 2.0f, 1.8f, 0.4f, 0.15f)
        private val DIM_H = floatArrayOf(1.75f, 1.5f, 3.3f, 3.2f, 1.4f, 1.5f, 3.5f, 2.2f)

        private fun floatBuffer(n: Int): FloatBuffer =
            ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
}
