package com.customadas.util

import android.content.Context

/** Preferensi aplikasi umum (bukan kalibrasi). Snapshot immutable. */
data class AppPrefs(
    /** true = ADAS tetap jalan (foreground service + suara) saat app lain di depan. */
    val backgroundMode: Boolean = false,
    /** Bunyi peringatan FCW/LDW lewat speaker head unit. */
    val alertSound: Boolean = true,
    /** Rekam frame dashcam (JPEG) untuk dataset fine-tune (Fase 3). */
    val recordDataset: Boolean = false,
    val recordIntervalS: Float = 2f,
    val recordMinSpeedKmh: Float = 10f,
    /** File model YOLO di assets, atau [YOLO_AUTO] = urutan prioritas bawaan. */
    val yoloModel: String = YOLO_AUTO,
    /** Kecepatan dari adaptor OBD-II ELM327 Bluetooth (Fase 4). */
    val obdEnabled: Boolean = false,
    /** MAC adaptor OBD; kosong = pilih otomatis dari nama perangkat paired. */
    val obdAddress: String = "",
    /** Terapkan horizon otomatis bila estimasi lajur menyimpang terus > 5 menit (Fase 6). */
    val autoHorizonApply: Boolean = false,
    /** v0.9: tema tampilan [THEME_AUTO] (siang/malam dari matahari) / [THEME_DAY] / [THEME_NIGHT]. */
    val themeMode: String = THEME_AUTO,
    /** v0.9: kamera 3D [VIEW_REAR] (tampak belakang) / [VIEW_TOP] (tampak atas). */
    val viewMode: Int = VIEW_REAR,
    /** v0.9: panel peta OSM di kiri + jalan peta di 3D (butuh internet / cache). */
    val mapEnabled: Boolean = true,
    /** v1.3.1: lebar panel peta (pecahan layar), diatur dengan menyeret tepinya saat berhenti. */
    val mapWidthFrac: Float = MAP_W_DEFAULT,
    /** v1.5 (G2): panel peta utara-di-atas (false = mengikuti arah mobil). */
    val mapNorthUp: Boolean = false,
    /** v1.7: lampu mobil di tampilan 3D — 0 otomatis (malam / kamera gelap), 1 selalu nyala, 2 mati (Headlights.MODE_*). */
    val headlightMode: Int = 0,
    /** v1.7: efek cuaca — 0 otomatis (cuaca internet), 1 cerah (tanpa efek), 2 mendung, 3 kabut, 4 hujan, 5 badai (Weather.MODE_*). */
    val weatherMode: Int = 0,
    /** v1.7: cuaca dari Open-Meteo (koordinat dibulatkan ±11 km, tiap 10 menit). */
    val weatherEnabled: Boolean = true,
    /** v1.0: suara petunjuk navigasi OSM (bahasa Indonesia, TTS). */
    val navVoice: Boolean = true,
    /** v1.0: pakai petunjuk notifikasi Google Maps / Waze bila sedang menavigasi. */
    val navExternal: Boolean = true,
    /** v1.0: app untuk "Mulai + …": [NAV_APP_GMAPS] / [NAV_APP_WAZE]. */
    val navApp: String = NAV_APP_GMAPS,
    /** v1.1: app pernah tampil sebagai kartu homescreen → mode latar sudah dinyalakan otomatis sekali. */
    val compactSeen: Boolean = false,
    // ---- v1.2 asisten ----
    /** Peringatan FCW/LDW diucapkan (bahasa Indonesia) selain/menggantikan nada. */
    val alertVoice: Boolean = true,
    /** Batas kecepatan dari tag OSM `maxspeed` (rambu di HUD + peringatan lewat batas). */
    val speedLimit: Boolean = true,
    /** Toleransi lewat batas (km/h) sebelum diperingatkan. */
    val speedTolerance: Int = 5,
    /** "Mobil depan sudah jalan" saat berhenti. */
    val leadDeparture: Boolean = true,
    /** Pengingat istirahat (2 jam menyetir / sering keluar lajur). */
    val restReminder: Boolean = true,
    /** Rekam kejadian otomatis (FCW kritis, rem mendadak, tombol). */
    val eventRec: Boolean = true,
    /** HP: rekam juga saat sensor gerak merasakan benturan. */
    val crashRec: Boolean = true,
    /** Jumlah kejadian yang disimpan; yang tertua dihapus otomatis. */
    val eventKeep: Int = 100,
    /** Detik yang disimpan sebelum / sesudah pemicu ([EventWindow.OPTIONS_S]). */
    val eventPreS: Int = 10,
    val eventPostS: Int = 10,
    /** Rekam dataset "pintar": prioritaskan frame sulit (motor padat, deteksi ragu, FCW waspada). */
    val datasetSmart: Boolean = true,
    /** v1.8: bahasa tampilan + suara ("en" bawaan / "id"), lihat [AppLang]. */
    val language: String = LANG_EN,
    // ---- v1.9 ----
    /** "Lampu sudah hijau" saat berhenti di lampu merah (warna dari kotak YOLO traffic_light). */
    val greenLight: Boolean = true,
    /** Eksperimental: "Lampu merah di depan" saat melaju ≥ 30 km/h. */
    val redLightWarning: Boolean = false,
    /** v1.9.3: nada pelan "siap-siap jalan" bila lampu merah terlihat terus ≥ 60 s saat berhenti. */
    val longRedReminder: Boolean = true,
    /** ADAS Mobile: "jalan rusak" dari guncangan HP. */
    val roughRoad: Boolean = true,
    /** ADAS Mobile: hemat panas (YOLO & render lebih jarang, layar HP gelap saat tampil di mobil). */
    val coolMode: Boolean = true,
    /** ADAS Mobile: peringatan "Kamera terlalu gelap". */
    val darkWarning: Boolean = true,
    /** ADAS Mobile: waktu buka kamera lebih pendek saat berjalan di tempat gelap. */
    val nightCamera: Boolean = true,
    /** Peringatan kamera kecepatan dari OSM `highway=speed_camera`. */
    val speedCameras: Boolean = true,
    /** v1.10: gerbang tol OSM — suara ±500 m sebelumnya + gambar 3D. */
    val tollGates: Boolean = true,
    /** Peringatan mesin dari OBD: suhu tinggi, aki/pengisian lemah, kode kerusakan baru. */
    val engineAlerts: Boolean = true,
    /** Sumber kamera: [CAM_AUTO] (F-Vision bila pustakanya ada, selain itu kamera Android) / [CAM_FVISION] / [CAM_ANDROID]. */
    val cameraSource: String = CAM_AUTO
) {
    companion object {
        const val MAP_W_DEFAULT = 0.30f
        const val MAP_W_MIN = 0.22f
        const val MAP_W_MAX = 0.45f
        const val YOLO_AUTO = "auto"
        const val THEME_AUTO = "auto"
        const val THEME_DAY = "day"
        const val THEME_NIGHT = "night"
        const val VIEW_REAR = 0
        const val VIEW_TOP = 1
        const val NAV_APP_GMAPS = "gmaps"
        const val NAV_APP_WAZE = "waze"
        const val LANG_EN = "en"
        const val LANG_ID = "id"
        const val CAM_AUTO = "auto"
        const val CAM_FVISION = "fvision"
        const val CAM_ANDROID = "android"
    }
}

class AppSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("app", Context.MODE_PRIVATE)

    @Volatile var current: AppPrefs = AppPrefs().let { d ->
        AppPrefs(
            backgroundMode = prefs.getBoolean(K_BG, d.backgroundMode),
            alertSound = prefs.getBoolean(K_SOUND, d.alertSound),
            recordDataset = prefs.getBoolean(K_REC, d.recordDataset),
            recordIntervalS = prefs.getFloat(K_REC_INT, d.recordIntervalS),
            recordMinSpeedKmh = prefs.getFloat(K_REC_MINV, d.recordMinSpeedKmh),
            yoloModel = prefs.getString(K_YOLO, d.yoloModel) ?: d.yoloModel,
            obdEnabled = prefs.getBoolean(K_OBD, d.obdEnabled),
            obdAddress = prefs.getString(K_OBD_ADDR, d.obdAddress) ?: d.obdAddress,
            autoHorizonApply = prefs.getBoolean(K_AH, d.autoHorizonApply),
            themeMode = prefs.getString(K_THEME, d.themeMode) ?: d.themeMode,
            viewMode = prefs.getInt(K_VIEW, d.viewMode),
            mapEnabled = prefs.getBoolean(K_MAP, d.mapEnabled),
            mapWidthFrac = prefs.getFloat(K_MAP_W, d.mapWidthFrac).coerceIn(AppPrefs.MAP_W_MIN, AppPrefs.MAP_W_MAX),
            mapNorthUp = prefs.getBoolean(K_MAP_NORTH, d.mapNorthUp),
            headlightMode = prefs.getInt(K_HEADLIGHT, d.headlightMode).coerceIn(0, 2),
            weatherMode = prefs.getInt(K_WEATHER_MODE, d.weatherMode).coerceIn(0, 5),
            weatherEnabled = prefs.getBoolean(K_WEATHER, d.weatherEnabled),
            navVoice = prefs.getBoolean(K_NAV_VOICE, d.navVoice),
            navExternal = prefs.getBoolean(K_NAV_EXT, d.navExternal),
            navApp = prefs.getString(K_NAV_APP, d.navApp) ?: d.navApp,
            compactSeen = prefs.getBoolean(K_COMPACT_SEEN, d.compactSeen),
            alertVoice = prefs.getBoolean(K_ALERT_VOICE, d.alertVoice),
            speedLimit = prefs.getBoolean(K_SPEED_LIMIT, d.speedLimit),
            speedTolerance = prefs.getInt(K_SPEED_TOL, d.speedTolerance),
            leadDeparture = prefs.getBoolean(K_LEAD_DEP, d.leadDeparture),
            restReminder = prefs.getBoolean(K_REST, d.restReminder),
            eventRec = prefs.getBoolean(K_EVENT_REC, d.eventRec),
            crashRec = prefs.getBoolean(K_CRASH_REC, d.crashRec),
            eventKeep = prefs.getInt(K_EVENT_KEEP, d.eventKeep),
            eventPreS = EventWindow.snap(prefs.getInt(K_EVENT_PRE_S, d.eventPreS)),
            eventPostS = EventWindow.snap(prefs.getInt(K_EVENT_POST_S, d.eventPostS)),
            datasetSmart = prefs.getBoolean(K_DS_SMART, d.datasetSmart),
            language = prefs.getString(K_LANG, d.language) ?: d.language,
            greenLight = prefs.getBoolean(K_GREEN, d.greenLight),
            redLightWarning = prefs.getBoolean(K_RED, d.redLightWarning),
            longRedReminder = prefs.getBoolean(K_LONG_RED, d.longRedReminder),
            roughRoad = prefs.getBoolean(K_ROUGH_ROAD, d.roughRoad),
            coolMode = prefs.getBoolean(K_COOL, d.coolMode),
            darkWarning = prefs.getBoolean(K_DARK, d.darkWarning),
            nightCamera = prefs.getBoolean(K_NIGHT_CAM, d.nightCamera),
            speedCameras = prefs.getBoolean(K_SPEED_CAM, d.speedCameras),
            tollGates = prefs.getBoolean(K_TOLL, d.tollGates),
            engineAlerts = prefs.getBoolean(K_ENGINE, d.engineAlerts),
            cameraSource = prefs.getString(K_CAM_SRC, d.cameraSource) ?: d.cameraSource
        )
    }
        private set

    init {
        I18n.lang = AppLang.of(current.language)
    }

    fun update(p: AppPrefs) {
        current = p
        I18n.lang = AppLang.of(p.language)
        prefs.edit()
            .putBoolean(K_BG, p.backgroundMode)
            .putBoolean(K_SOUND, p.alertSound)
            .putBoolean(K_REC, p.recordDataset)
            .putFloat(K_REC_INT, p.recordIntervalS)
            .putFloat(K_REC_MINV, p.recordMinSpeedKmh)
            .putString(K_YOLO, p.yoloModel)
            .putBoolean(K_OBD, p.obdEnabled)
            .putString(K_OBD_ADDR, p.obdAddress)
            .putBoolean(K_AH, p.autoHorizonApply)
            .putString(K_THEME, p.themeMode)
            .putInt(K_VIEW, p.viewMode)
            .putBoolean(K_MAP, p.mapEnabled)
            .putFloat(K_MAP_W, p.mapWidthFrac)
            .putBoolean(K_MAP_NORTH, p.mapNorthUp)
            .putInt(K_HEADLIGHT, p.headlightMode)
            .putInt(K_WEATHER_MODE, p.weatherMode)
            .putBoolean(K_WEATHER, p.weatherEnabled)
            .putBoolean(K_NAV_VOICE, p.navVoice)
            .putBoolean(K_NAV_EXT, p.navExternal)
            .putString(K_NAV_APP, p.navApp)
            .putBoolean(K_COMPACT_SEEN, p.compactSeen)
            .putBoolean(K_ALERT_VOICE, p.alertVoice)
            .putBoolean(K_SPEED_LIMIT, p.speedLimit)
            .putInt(K_SPEED_TOL, p.speedTolerance)
            .putBoolean(K_LEAD_DEP, p.leadDeparture)
            .putBoolean(K_REST, p.restReminder)
            .putBoolean(K_EVENT_REC, p.eventRec)
            .putBoolean(K_CRASH_REC, p.crashRec)
            .putInt(K_EVENT_KEEP, p.eventKeep)
            .putInt(K_EVENT_PRE_S, p.eventPreS)
            .putInt(K_EVENT_POST_S, p.eventPostS)
            .putBoolean(K_DS_SMART, p.datasetSmart)
            .putString(K_LANG, p.language)
            .putBoolean(K_GREEN, p.greenLight)
            .putBoolean(K_RED, p.redLightWarning)
            .putBoolean(K_LONG_RED, p.longRedReminder)
            .putBoolean(K_ROUGH_ROAD, p.roughRoad)
            .putBoolean(K_COOL, p.coolMode)
            .putBoolean(K_DARK, p.darkWarning)
            .putBoolean(K_NIGHT_CAM, p.nightCamera)
            .putBoolean(K_SPEED_CAM, p.speedCameras)
            .putBoolean(K_TOLL, p.tollGates)
            .putBoolean(K_ENGINE, p.engineAlerts)
            .putString(K_CAM_SRC, p.cameraSource)
            .apply()
    }

    private companion object {
        const val K_BG = "background_mode"
        const val K_SOUND = "alert_sound"
        const val K_REC = "record_dataset"
        const val K_REC_INT = "record_interval_s"
        const val K_REC_MINV = "record_min_speed"
        const val K_YOLO = "yolo_model"
        const val K_OBD = "obd_enabled"
        const val K_OBD_ADDR = "obd_address"
        const val K_AH = "auto_horizon_apply"
        const val K_THEME = "theme_mode"
        const val K_VIEW = "view_mode"
        const val K_MAP = "map_enabled"
        const val K_MAP_W = "map_width_frac"
        const val K_MAP_NORTH = "map_north_up"
        const val K_HEADLIGHT = "headlight_mode"
        const val K_WEATHER_MODE = "weather_mode"
        const val K_WEATHER = "weather_enabled"
        const val K_NAV_VOICE = "nav_voice"
        const val K_NAV_EXT = "nav_external"
        const val K_NAV_APP = "nav_app"
        const val K_COMPACT_SEEN = "compact_seen"
        const val K_ALERT_VOICE = "alert_voice"
        const val K_SPEED_LIMIT = "speed_limit"
        const val K_SPEED_TOL = "speed_tolerance"
        const val K_LEAD_DEP = "lead_departure"
        const val K_REST = "rest_reminder"
        const val K_EVENT_REC = "event_rec"
        const val K_CRASH_REC = "crash_rec"
        const val K_EVENT_KEEP = "event_keep"
        const val K_EVENT_PRE_S = "event_pre_s"
        const val K_EVENT_POST_S = "event_post_s"
        const val K_DS_SMART = "dataset_smart"
        const val K_LANG = "language"
        const val K_GREEN = "green_light"
        const val K_RED = "red_light_warning"
        const val K_LONG_RED = "long_red_reminder"
        const val K_ROUGH_ROAD = "rough_road"
        const val K_COOL = "cool_mode"
        const val K_DARK = "dark_warning"
        const val K_NIGHT_CAM = "night_camera"
        const val K_SPEED_CAM = "speed_cameras"
        const val K_TOLL = "toll_gates"
        const val K_ENGINE = "engine_alerts"
        const val K_CAM_SRC = "camera_source"
    }
}
