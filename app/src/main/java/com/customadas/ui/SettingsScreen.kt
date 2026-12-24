package com.customadas.ui

import com.customadas.fusion.HorizonAutoApplier
import com.customadas.camera.FrameRingBuffer
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberUpdatedState
import com.customadas.util.GroundProjector
import com.customadas.util.GroundFit
import androidx.compose.foundation.border
import com.customadas.util.I18n
import com.customadas.util.fmt
import com.customadas.util.tr

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.customadas.BuildConfig
import com.customadas.util.EventWindow
import com.customadas.adas.AdasConfig
import com.customadas.assist.Trip
import com.customadas.fusion.AutoHorizon
import com.customadas.util.AppPrefs
import com.customadas.util.Calibration
import com.customadas.util.CheckerboardCalibrator
import com.customadas.util.IntrinsicCalibrationSession
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pengaturan v1.4 (F6, pola Figma "Settings"): sidebar 8 grup ([SettingsCatalog]) + pencarian, isi berupa daftar
 * baris (sakelar + keterangan, pilihan bersegmen, slider). Kalibrasi 4 langkah ada di grup "Kalibrasi kamera".
 *
 *  1. Intrinsik  : HFOV manual ATAU kalibrasi papan catur OpenCV (fx -> HFOV, distorsi k1/k2).
 *  2. Ekstrinsik : tinggi kamera, garis horizon (=> pitch), titik hilang X, offset lateral.
 *  3. Jarak      : parkir di belakang mobil pada jarak yang diketahui → distanceScale dikoreksi.
 *  4. Lebar lajur: berkendara lurus di tengah lajur, tekan tr("Capture", "Ambil") -> lebar lajur dari ADAS.
 *
 * Semua perubahan disimpan ke draft; baru diterapkan saat SIMPAN.
 */
@Composable
fun SettingsScreen(
    initial: Calibration,
    initialAdas: AdasConfig,
    initialPrefs: AppPrefs,
    intrinsic: IntrinsicCalibrationSession,
    cameraStreaming: Boolean,
    obdDevices: List<Pair<String, String>>,   // (nama, MAC) perangkat Bluetooth paired
    obdStatus: String,
    /** v1.9: data mesin OBD sebagai kotak (label, nilai, peringatan). */
    obdStats: List<ObdStat> = emptyList(),
    autoHorizon: AutoHorizon.Estimate?,   // null = belum cukup sampel lurus
    autoHorizonSamples: Int,
    session: SessionUi,
    onToggleSessionRec: () -> Unit,
    onReplay: (String?) -> Unit,          // nama folder sesi, null = kembali ke kamera
    liveLeadDistanceM: Float,        // -1 bila tidak ada objek di depan
    liveLaneWidthM: Float,           // -1 bila lajur belum terdeteksi
    /** v1.10: objek acuan kalibrasi jarak ([GroundFit.targetIndex]), null bila tidak ada. */
    liveTarget: GroundFit.Target? = null,
    /** v1.10: sumber gambar dashcam untuk pratinjau kalibrasi ([CalibPreview]). */
    frameRing: FrameRingBuffer? = null,
    onSave: (Calibration, AdasConfig, AppPrefs) -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit,
    /** v1.2: riwayat perjalanan (terbaru dulu) + ringkasan folder kejadian. */
    trips: List<Trip> = emptyList(),
    eventsInfo: String = "",
    /** v1.4: tema layar Pengaturan mengikuti HUD. */
    day: Boolean = false,
    /** v1.4: tr("Test warnings (DEMO)", "Uji peringatan (DEMO)") — tutup Pengaturan & nyalakan skenario DEMO. */
    onDemo: () -> Unit = {},
    /** v1.4: teks status lisensi di kaki sidebar. */
    licenseText: String = ""
) {
    val c = if (day) SetColors.DAY else SetColors.NIGHT
    var group by remember { mutableIntStateOf(SettingsCatalog.ALERTS) }
    var query by remember { mutableStateOf("") }
    var calStep by remember { mutableIntStateOf(0) }
    var draft by remember { mutableStateOf(initial) }
    var adas by remember { mutableStateOf(initialAdas.copy()) }
    var prefs by remember { mutableStateOf(initialPrefs) }
    var info by remember { mutableStateOf("") }
    var dirty by remember { mutableStateOf(false) }

    val matches = SettingsCatalog.filter(query)
    val shown = SettingsCatalog.effective(group, matches)

    CompositionLocalProvider(LocalSet provides c) {
        Row(Modifier.fillMaxSize().background(c.bg)) {
            // ---- sidebar ----
            Column(Modifier.width(300.dp).fillMaxHeight().background(c.side).padding(vertical = 24.dp)) {
                Text(tr("Settings", "Pengaturan"), color = c.text, fontSize = HudType.H3, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 28.dp, bottom = 20.dp))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    SettingsCatalog.GROUPS.forEachIndexed { i, g ->
                        val visible = i in matches
                        if (visible) SideItem(i, g.title, i == shown) { group = i; info = "" }
                    }
                    if (matches.isEmpty()) Text(tr("No matches", "Tidak ada yang cocok"), color = c.dim, fontSize = HudType.Caption,
                        modifier = Modifier.padding(start = 28.dp, top = 8.dp))
                }
                Text(appVersionLabel() + if (licenseText.isNotEmpty()) " · $licenseText" else "",
                    color = c.dim, fontSize = HudType.Small, modifier = Modifier.padding(start = 28.dp, end = 12.dp))
            }

            // ---- isi ----
            Column(Modifier.weight(1f).fillMaxHeight().padding(start = 48.dp, end = 48.dp, top = 24.dp, bottom = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SearchField(query, { query = it }, Modifier.weight(1f))
                    Spacer(Modifier.width(16.dp))
                    PillButton2(tr("Close", "Tutup"), primary = false, onClick = onClose)
                    Spacer(Modifier.width(10.dp))
                    PillButton2(tr("Save", "Simpan"), primary = true, onClick = {
                        onSave(draft.copy(isCalibrated = true), adas, prefs)
                        dirty = false
                        info = tr("Saved.", "Tersimpan.")
                    })
                }
                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(SettingsCatalog.GROUPS[shown].title.uppercase(I18n.locale), color = c.dim,
                        fontSize = HudType.Caption, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (shown == SettingsCatalog.ALERTS) LinkText(tr("Test warnings (DEMO)", "Uji peringatan (DEMO)"), onDemo)
                }
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val setPrefs: (AppPrefs) -> Unit = { prefs = it; dirty = true }
                    val setAdas: (AdasConfig) -> Unit = { adas = it; dirty = true }
                    when (shown) {
                        SettingsCatalog.ALERTS -> AlertsGroup(adas, prefs, setAdas, setPrefs)
                        SettingsCatalog.ASSIST -> AssistGroup(prefs, trips, setPrefs)
                        SettingsCatalog.DISPLAY -> DisplayGroup(prefs, setPrefs)
                        SettingsCatalog.MAP_NAV -> MapNavGroup(prefs, setPrefs)
                        SettingsCatalog.SPEED -> SpeedGroup(prefs, obdDevices, obdStatus, obdStats, setPrefs)
                        SettingsCatalog.RECORD -> RecordGroup(prefs, session, eventsInfo, onToggleSessionRec, onReplay, setPrefs)
                        SettingsCatalog.CALIB -> {
                            Segmented(null, CAL_STEPS, calStep, null) { calStep = it; info = "" }
                            // v1.10: gambar dashcam + garis dari draft — slider langsung terlihat sebelum Simpan
                            if (calStep in 0..2) {
                                CalibPreview(frameRing, draft, liveTarget, if (calStep == 1) { d ->
                                    draft = draft.copy(horizonY = (draft.horizonY + d).coerceIn(HorizonAutoApplier.MIN_Y, HorizonAutoApplier.MAX_Y)); dirty = true
                                } else null)
                                Text(tr("Yellow = horizon · green = distance lines and lane edges · blue = object ahead with the distance these settings give.",
                                    "Kuning = horizon · hijau = garis jarak & tepi lajur · biru = objek di depan dengan jarak menurut setelan ini."),
                                    color = c.dim, fontSize = HudType.Caption)
                            }
                            CalibrationStep(
                                calStep, draft, { draft = it; dirty = true }, prefs, setPrefs, intrinsic, cameraStreaming,
                                autoHorizon, autoHorizonSamples, liveLeadDistanceM, liveLaneWidthM, liveTarget?.bottom ?: -1f
                            ) { info = it }
                            Spacer(Modifier.height(8.dp))
                            PillButton2(tr("Reset calibration to default", "Kembalikan kalibrasi default"), primary = false, onClick = {
                                onReset()
                                draft = Calibration()
                                info = tr("Calibration reset to default.", "Kalibrasi dikembalikan ke default.")
                            })
                        }
                        else -> SystemGroup(prefs, setPrefs)
                    }
                    Spacer(Modifier.height(24.dp))
                }
                if (info.isNotEmpty()) Text(info, color = c.accent, fontSize = HudType.Body, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 8.dp))
                else if (dirty) Text(tr("Unsaved changes", "Ada perubahan belum disimpan"), color = c.dim, fontSize = HudType.Caption,
                    modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Grup

@Composable
private fun AlertsGroup(adas: AdasConfig, prefs: AppPrefs, onAdas: (AdasConfig) -> Unit, onPrefs: (AppPrefs) -> Unit) {
    ToggleRow(tr("Forward collision warning (FCW)", "Peringatan tabrakan depan (FCW)"), tr("Tone + spoken \"Brake!\" when the gap to the car ahead is dangerous", "Nada + suara \"Awas, rem!\" bila jarak ke mobil depan berbahaya"),
        adas.isFcwEnable == 1) { onAdas(adas.copy(isFcwEnable = if (it) 1 else 0)) }
    ToggleRow(tr("Lane departure warning (LDW)", "Peringatan keluar lajur (LDW)"), tr("Lane edge flashes red + spoken \"Drifting left/right\"", "Sisi lajur berkedip merah + suara \"Keluar lajur kiri/kanan\""),
        adas.isLdwEnable == 1) { onAdas(adas.copy(isLdwEnable = if (it) 1 else 0)) }
    ToggleRow(tr("ADAS engine Stop & Go", "Stop & Go engine ADAS"), tr("Lead-car pull-away detection from the ADAS library", "Deteksi mobil depan mulai jalan dari pustaka ADAS"),
        adas.isStopgoEnable == 1) { onAdas(adas.copy(isStopgoEnable = if (it) 1 else 0)) }
    ToggleRow(tr("Warning tones", "Bunyi peringatan"), tr("FCW / LDW tones through the head unit speaker", "Nada FCW / LDW lewat speaker head unit"), prefs.alertSound) { onPrefs(prefs.copy(alertSound = it)) }
    ToggleRow(tr("Spoken warnings", "Suara peringatan"), tr("Spoken in the app language; off = tones only", "Diucapkan dalam bahasa Indonesia; mati = hanya nada"), prefs.alertVoice) {
        onPrefs(prefs.copy(alertVoice = it))
    }
    Divider()
    Segmented(tr("FCW sensitivity", "Sensitivitas FCW"), SENS, adas.fcwSensitivity.coerceIn(0, 2), tr("High = earlier, more frequent warnings", "Tinggi = peringatan lebih awal, lebih sering")) {
        onAdas(adas.copy(fcwSensitivity = it))
    }
    Segmented(tr("LDW sensitivity", "Sensitivitas LDW"), SENS, adas.ldwSensitivity.coerceIn(0, 2), null) { onAdas(adas.copy(ldwSensitivity = it)) }
    Segmented(tr("FCW active from", "FCW aktif mulai"), MIN_SPEED_LABELS, SettingsCatalog.nearestIndex(SettingsCatalog.MIN_SPEEDS, adas.fcwMinVelocity),
        tr("km/h — no collision warnings below this", "km/h — di bawah ini peringatan tabrakan diam")) { onAdas(adas.copy(fcwMinVelocity = SettingsCatalog.MIN_SPEEDS[it])) }
    Segmented(tr("LDW active from", "LDW aktif mulai"), MIN_SPEED_LABELS, SettingsCatalog.nearestIndex(SettingsCatalog.MIN_SPEEDS, adas.ldwMinVelocity),
        tr("km/h — no lane warnings below this (traffic jams, alleys)", "km/h — di bawah ini peringatan lajur diam (macet, gang)")) { onAdas(adas.copy(ldwMinVelocity = SettingsCatalog.MIN_SPEEDS[it])) }
    Divider()
    ToggleRow(tr("Keep running in the background", "Tetap jalan di latar belakang"), tr("Warnings keep sounding while another app is full screen", "Peringatan tetap berbunyi walau app lain dibuka layar penuh"), prefs.backgroundMode) {
        onPrefs(prefs.copy(backgroundMode = it))
    }
    if (prefs.compactSeen) Hint(tr("Turned on automatically when the app is used as a home-screen card. While the card shows, ADAS keeps running.", "Dinyalakan otomatis saat app dipakai sebagai kartu homescreen. Selama app tampil di kartu, ADAS tetap jalan."))
}

@Composable
private fun AssistGroup(prefs: AppPrefs, trips: List<Trip>, onChange: (AppPrefs) -> Unit) {
    ToggleRow(tr("Speed limits from OSM", "Batas kecepatan dari OSM"), tr("Sign next to the speed; warning above the limit + tolerance", "Rambu di samping kecepatan; peringatan bila lewat batas + toleransi"), prefs.speedLimit) {
        onChange(prefs.copy(speedLimit = it))
    }
    if (prefs.speedLimit) {
        Stepper(tr("Over-limit tolerance", "Toleransi lewat batas"), tr("km/h above the limit before warning", "km/h di atas batas sebelum peringatan"), prefs.speedTolerance,
            StepperSpec.TOLERANCE) { onChange(prefs.copy(speedTolerance = it)) }
        Hint(tr("Only on roads whose limit is in OpenStreetMap (not all yet). Road signs always come first.", "Hanya di jalan yang batasnya tercatat di OpenStreetMap (di Indonesia belum semua). Rambu di jalan tetap yang utama."))
    }
    ToggleRow(tr("\"Car ahead is moving\"", "\"Mobil depan sudah jalan\""), tr("When stopped behind another car", "Saat berhenti di belakang mobil lain"), prefs.leadDeparture) {
        onChange(prefs.copy(leadDeparture = it))
    }
    ToggleRow(tr("\"The light is green\"", "\"Lampu sudah hijau\""), tr("When stopped at a red traffic light and it turns green", "Saat berhenti di lampu merah lalu lampu berganti hijau"), prefs.greenLight) {
        onChange(prefs.copy(greenLight = it))
    }
    ToggleRow(tr("Long red light: get ready", "Lampu merah lama: siap-siap"), tr("A soft tone when stopped at the same red light for a minute", "Nada pelan bila sudah semenit berhenti di lampu merah yang sama"), prefs.longRedReminder) {
        onChange(prefs.copy(longRedReminder = it))
    }
    if (com.customadas.BuildConfig.PHONE) ToggleRow(tr("Camera too dark", "Kamera terlalu gelap"),
        tr("Warns when the camera image is too dark to recognise objects, so an empty 3D road is not mistaken for a clear one", "Memberi tahu saat gambar kamera terlalu gelap untuk mengenali objek, supaya jalan 3D yang kosong tidak dikira aman"), prefs.darkWarning) {
        onChange(prefs.copy(darkWarning = it))
    }
    if (com.customadas.BuildConfig.PHONE) ToggleRow(tr("Rough road", "Jalan rusak"), tr("A soft tone when the phone mount feels repeated bumps or potholes", "Nada pelan bila dudukan HP merasakan guncangan / lubang berulang"), prefs.roughRoad) {
        onChange(prefs.copy(roughRoad = it))
    }
    ToggleRow(tr("Red light ahead (experimental)", "Lampu merah di depan (eksperimental)"), tr("Above 30 km/h when a nearby traffic light is red. May be wrong — the road comes first", "Di atas 30 km/h bila lampu lalu lintas dekat berwarna merah. Bisa keliru — jalan tetap yang utama"), prefs.redLightWarning) {
        onChange(prefs.copy(redLightWarning = it))
    }
    ToggleRow(tr("Speed cameras from OSM", "Kamera kecepatan dari OSM"), tr("Spoken about 400 m before a speed camera recorded in OpenStreetMap", "Diucapkan ±400 m sebelum kamera kecepatan yang tercatat di OpenStreetMap"), prefs.speedCameras) {
        onChange(prefs.copy(speedCameras = it))
    }
    ToggleRow(tr("Toll gates from OSM", "Gerbang tol dari OSM"), tr("Drawn in 3D and spoken about 500 m before a toll gate recorded in OpenStreetMap", "Digambar di 3D dan diucapkan ±500 m sebelum gerbang tol yang tercatat di OpenStreetMap"), prefs.tollGates) {
        onChange(prefs.copy(tollGates = it))
    }
    ToggleRow(tr("Rest reminder", "Pengingat istirahat"), tr("After 2 hours of driving or frequent lane drifting", "Setelah 2 jam menyetir atau sering keluar lajur"), prefs.restReminder) {
        onChange(prefs.copy(restReminder = it))
    }
    Divider()
    SectionTitle(tr("Trips", "Perjalanan"))
    val c = LocalSet.current
    if (trips.isEmpty()) Hint(tr("No trips yet (start automatically above 10 km/h, end after 10 minutes stopped).", "Belum ada perjalanan tercatat (mulai otomatis di atas 10 km/h, selesai setelah diam 10 menit)."))
    val df = java.text.SimpleDateFormat(if (I18n.isId) "EEE d MMM HH.mm" else "EEE d MMM HH:mm", I18n.locale)
    trips.take(30).forEach { t ->
        Column(Modifier.fillMaxWidth().background(c.card, RoundedCornerShape(12.dp)).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(fmt(tr("%s · %.1f km · %d min", "%s · %.1f km · %d mnt"), df.format(java.util.Date(t.startEpochMs)),
                t.distanceM / 1000f, t.durationS / 60), color = c.text, fontSize = HudType.Body, fontWeight = FontWeight.SemiBold)
            Text(fmt(tr("average %.0f km/h · max %.0f · FCW critical %d · caution %d · lane drift %d · over limit %d s · incidents %d · rests %d",
                "rata-rata %.0f km/h · maks %.0f · FCW kritis %d · waspada %d · keluar lajur %d · lewat batas %d s · kejadian %d · istirahat %d"),
                t.avgKmh, t.maxKmh, t.fcwCritical, t.fcwCaution, t.ldw, t.overspeedS, t.events, t.rests),
                color = c.dim, fontSize = HudType.Caption)
        }
    }
}

@Composable
private fun DisplayGroup(prefs: AppPrefs, onChange: (AppPrefs) -> Unit) {
    // v1.8: bahasa (judul selalu dua bahasa supaya bisa ditemukan apa pun bahasa aktifnya)
    val langs = listOf(AppPrefs.LANG_EN, AppPrefs.LANG_ID)
    Segmented("Language / Bahasa", listOf("English", "Bahasa Indonesia"), langs.indexOf(prefs.language).coerceAtLeast(0),
        tr("Screens, spoken warnings and turn instructions. Applies after Save.",
            "Layar, suara peringatan, dan petunjuk belok. Berlaku setelah Simpan.")) {
        onChange(prefs.copy(language = langs[it]))
    }
    Divider()
    val modes = listOf(AppPrefs.THEME_AUTO, AppPrefs.THEME_DAY, AppPrefs.THEME_NIGHT)
    Segmented(tr("Theme", "Tema"), listOf(tr("Auto", "Otomatis"), tr("Light", "Terang"), tr("Dark", "Gelap")), modes.indexOf(prefs.themeMode).coerceAtLeast(0),
        tr("Auto = light by day, dark after sunset (from GPS; without GPS 06:00–18:00)", "Otomatis = terang saat siang, gelap setelah matahari terbenam (dari GPS; tanpa GPS 06.00–18.00)")) {
        onChange(prefs.copy(themeMode = modes[it]))
    }
    Divider()
    // v1.7: lampu mobil & hujan di tampilan 3D
    Segmented(tr("Car lights on screen", "Lampu mobil di layar"), listOf(tr("Auto", "Otomatis"), tr("On", "Nyala"), tr("Off", "Mati")), prefs.headlightMode.coerceIn(0, 2),
        tr("Auto = on at night or when the camera image is dark (tunnels, car parks). The head unit cannot read the car\'s light switch", "Otomatis = menyala saat malam atau gambar kamera gelap (terowongan, parkiran). Head unit tidak membaca saklar lampu mobil")) {
        onChange(prefs.copy(headlightMode = it))
    }
    Segmented(tr("Weather effects", "Efek cuaca"), listOf(tr("Auto", "Otomatis"), tr("Clear", "Cerah"), tr("Cloudy", "Mendung"), tr("Fog", "Kabut"), tr("Rain", "Hujan"), tr("Storm", "Badai")), prefs.weatherMode.coerceIn(0, 5),
        tr("Auto = follows the online weather around the car: cloud, fog/haze, drizzle, rain, thunderstorm (lightning), snow. ", "Otomatis = mengikuti cuaca internet di sekitar mobil: mendung, kabut/asap, gerimis, hujan, badai petir (kilat), salju. ") +
            tr("Clear = no effect", "Cerah = tanpa efek")) {
        onChange(prefs.copy(weatherMode = it))
    }
    ToggleRow(tr("Online weather (Open-Meteo)", "Cuaca internet (Open-Meteo)"),
        tr("Position rounded to ±11 km, sent every 10 minutes to get the local weather", "Posisi dibulatkan ±11 km, dikirim tiap 10 menit untuk mengetahui cuaca sekitar"), prefs.weatherEnabled) {
        onChange(prefs.copy(weatherEnabled = it))
    }
    Hint(tr("Weather data: Open-Meteo.com (CC BY 4.0)", "Data cuaca: Open-Meteo.com (CC BY 4.0)"))
    Divider()
    Hint(tr("Rear / top view and the map panel width are set on the main screen (dock, double-tap, drag the map edge).", "Tampak belakang / atas dan lebar panel peta diatur langsung di layar utama (dock, ketuk ganda, seret tepi peta)."))
}

@Composable
private fun MapNavGroup(prefs: AppPrefs, onChange: (AppPrefs) -> Unit) {
    ToggleRow(tr("OSM map", "Peta OSM"), tr("Map panel on the left + map roads in 3D. Your GPS position is sent to OpenStreetMap servers when fetching the map", "Panel peta di kiri + jalan dari peta di 3D. Posisi GPS terkirim ke server OpenStreetMap saat mengambil peta"),
        prefs.mapEnabled) { onChange(prefs.copy(mapEnabled = it)) }
    Divider()
    NavSettings(prefs, onChange)
}

@Composable
private fun SpeedGroup(prefs: AppPrefs, obdDevices: List<Pair<String, String>>, obdStatus: String, obdStats: List<ObdStat>,
                       onChange: (AppPrefs) -> Unit) {
    ToggleRow(tr("Speed from OBD-II (ELM327)", "Kecepatan dari OBD-II (ELM327)"), tr("More accurate than GPS (tunnels, low speed)", "Lebih akurat dari GPS (terowongan, kecepatan rendah)"), prefs.obdEnabled) {
        onChange(prefs.copy(obdEnabled = it))
    }
    ObdStatusChip(obdStatus)
    if (obdStats.isNotEmpty()) ObdStatGrid(obdStats)
    if (prefs.obdEnabled) {
        val opts = listOf(tr("Auto", "Otomatis") to "") + obdDevices.take(4).map { (name, mac) -> name.take(14) to mac }
        Segmented(tr("Adapter", "Adaptor"), opts.map { it.first }, opts.indexOfFirst { it.second == prefs.obdAddress }.coerceAtLeast(0), null) {
            onChange(prefs.copy(obdAddress = opts[it].second))
        }
    }
    if (prefs.obdEnabled) {
        ToggleRow(tr("Engine warnings", "Peringatan mesin"), tr("Engine hot (≥ 105 °C), weak charging / battery, new fault codes (check engine)", "Mesin panas (≥ 105 °C), pengisian / aki lemah, kode kerusakan baru (check engine)"), prefs.engineAlerts) {
            onChange(prefs.copy(engineAlerts = it))
        }
    }
    Hint(tr("Pair the ELM327 Bluetooth adapter in the head unit\'s Bluetooth settings (PIN 1234/0000), then turn this on. ", "Pair adaptor ELM327 Bluetooth di Pengaturan Bluetooth head unit (PIN 1234/0000), lalu aktifkan. ") +
        tr("Without OBD the speed comes from GPS.", "Tanpa OBD kecepatan diambil dari GPS."))
}

@Composable
private fun RecordGroup(prefs: AppPrefs, session: SessionUi, eventsInfo: String, onToggleSessionRec: () -> Unit,
                        onReplay: (String?) -> Unit, onChange: (AppPrefs) -> Unit) {
    ToggleRow(tr("Record incidents automatically", "Rekam kejadian otomatis"), tr("Critical FCW, hard braking, or long-press the 3D view", "FCW kritis, rem mendadak, atau tahan layar 3D"),
        prefs.eventRec) { onChange(prefs.copy(eventRec = it)) }
    if (prefs.eventRec) {
        if (BuildConfig.PHONE) ToggleRow(tr("Record on impact", "Rekam saat ada benturan"), tr("Uses the phone's motion sensor, also when the car is stopped", "Memakai sensor gerak HP, juga saat mobil berhenti"),
            prefs.crashRec) { onChange(prefs.copy(crashRec = it)) }
        val last = EventWindow.OPTIONS_S.lastIndex
        Stepper(tr("Before the incident", "Sebelum kejadian"), tr("Footage kept from before the trigger", "Rekaman yang disimpan dari sebelum pemicu"),
            EventWindow.indexOf(prefs.eventPreS), StepperSpec(0, last, 1), { EventWindow.label(EventWindow.OPTIONS_S[it]) }) {
            onChange(prefs.copy(eventPreS = EventWindow.OPTIONS_S[it])) }
        Stepper(tr("After the incident", "Sesudah kejadian"), tr("Recording continues this long after the trigger", "Rekaman berlanjut selama ini setelah pemicu"),
            EventWindow.indexOf(prefs.eventPostS), StepperSpec(0, last, 1), { EventWindow.label(EventWindow.OPTIONS_S[it]) }) {
            onChange(prefs.copy(eventPostS = EventWindow.OPTIONS_S[it])) }
        Stepper(tr("Keep latest incidents", "Simpan kejadian terakhir"), EventWindow.eventMb(prefs.eventPreS, prefs.eventPostS).let { mb ->
            tr("±$mb MB each. Oldest are deleted automatically, also when the total passes 4 GB", "±$mb MB per kejadian. Yang tertua dihapus otomatis, juga bila total lewat 4 GB") }, prefs.eventKeep,
            StepperSpec.EVENT_KEEP) { onChange(prefs.copy(eventKeep = it)) }
        Hint(tr("In /sdcard/CustomAdas/events (oldest deleted automatically). $eventsInfo", "Di /sdcard/CustomAdas/events (yang tertua dihapus otomatis). $eventsInfo"))
    }
    Divider()
    ToggleRow(tr("Record dataset", "Rekam dataset"), tr("Dashcam photos for fine-tuning YOLO on local roads (±200 KB each)", "Foto dashcam untuk fine-tune YOLO jalan Indonesia (±200 KB per foto)"), prefs.recordDataset) {
        onChange(prefs.copy(recordDataset = it))
    }
    if (prefs.recordDataset) {
        LabeledSlider(tr("Recording interval", "Interval rekam"), prefs.recordIntervalS, 0.5f..10f, "%.1f s") { onChange(prefs.copy(recordIntervalS = it)) }
        LabeledSlider(tr("Record only above", "Rekam hanya di atas"), prefs.recordMinSpeedKmh, 0f..60f, "%.0f km/h", steps = 11) {
            onChange(prefs.copy(recordMinSpeedKmh = it))
        }
        ToggleRow(tr("Smart dataset", "Dataset pintar"), tr("Extra hard frames: dense motorbikes, uncertain detections, FCW caution (suffix _h)", "Tambahan frame sulit: motor padat, deteksi ragu, FCW waspada (akhiran _h)"), prefs.datasetSmart) {
            onChange(prefs.copy(datasetSmart = it))
        }
    }
    Divider()
    SectionTitle(tr("Sessions & replay", "Sesi & putar ulang"))
    Hint(tr("Session recording: frames at ±10 fps + ADAS/YOLO results to /sdcard/CustomAdas/sessions (±1 MB/s). ", "Rekam sesi: frame ±10 fps + hasil ADAS/YOLO ke /sdcard/CustomAdas/sessions (±1 MB/detik). ") +
        tr("Replay here, or turn into a video on a PC: scripts/session_view.py.", "Putar ulang di sini atau jadikan video di PC: scripts/session_view.py."))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PillButton2(if (session.recording) tr("Stop session recording (${session.frames})", "Stop rekam sesi (${session.frames})") else tr("Start session recording", "Mulai rekam sesi"),
            primary = session.recording, onClick = onToggleSessionRec)
        if (session.replaying != null) PillButton2(tr("Stop replay", "Stop replay"), primary = true, onClick = { onReplay(null) })
    }
    if (session.error.isNotEmpty()) Value(tr("Session", "Sesi"), session.error)
    if (session.replaying != null) Value("Replay", "${session.replaying}  ${session.replayPos}/${session.replayTotal}")
    session.sessions.take(8).forEach { name ->
        ListRow(name, if (session.replaying == name) tr("playing", "sedang diputar") else tr("play", "putar"), active = session.replaying == name) { onReplay(name) }
    }
}

/** HP: nomor build saja, yaitu angka yang dipakai "Update aplikasi"; head unit: nomor versi. */
private fun appVersionLabel(): String =
    if (BuildConfig.PHONE) "${BuildConfig.APP_NAME} build ${BuildConfig.UPDATE_BUILD}"
    else "${BuildConfig.APP_NAME} ${BuildConfig.VERSION_NAME}"

@Composable
private fun SystemGroup(prefs: AppPrefs, onChange: (AppPrefs) -> Unit) {
    if (com.customadas.update.AppUpdater.enabled) { UpdateSection(); Divider() }
    if (BuildConfig.PHONE) {
        ToggleRow(tr("Keep the phone cool", "Hemat panas"),
            tr("Detection about 7×/s instead of 15, 3D at 15 fps, and the phone screen goes dark after 20 s while Android Auto shows ${BuildConfig.APP_NAME} (tap to wake). Turn off for the fastest detection.",
                "Deteksi ±7×/detik (bukan 15), 3D 15 fps, dan layar HP gelap setelah 20 detik selama Android Auto menampilkan ${BuildConfig.APP_NAME} (ketuk untuk menyalakan). Matikan untuk deteksi tercepat."),
            prefs.coolMode) { onChange(prefs.copy(coolMode = it)) }
        ToggleRow(tr("Night camera", "Kamera malam"),
            tr("On dark roads while moving: shorter exposure for less motion blur. The image can be a little darker and the phone a little warmer; off automatically when the phone is hot.",
                "Di jalan gelap saat mobil berjalan: waktu buka kamera lebih pendek supaya gambar tidak terlalu blur. Gambar bisa sedikit lebih gelap dan HP sedikit lebih hangat; mati sendiri saat HP panas."),
            prefs.nightCamera) { onChange(prefs.copy(nightCamera = it)) }
        Divider()
    }
    val srcs = listOf(AppPrefs.CAM_AUTO, AppPrefs.CAM_FVISION, AppPrefs.CAM_ANDROID)
    Segmented(tr("Camera source", "Sumber kamera"), listOf(tr("Auto", "Otomatis"), "F-Vision", tr("Android camera", "Kamera Android")),
        srcs.indexOf(prefs.cameraSource).coerceAtLeast(0),
        tr("Auto = F-Vision dashcam when its libraries are installed, otherwise any camera Android sees (USB UVC or built-in). ",
            "Otomatis = dashcam F-Vision bila pustakanya terpasang, selain itu kamera apa pun yang dikenali Android (USB UVC atau bawaan). ") +
            tr("The Android camera runs object detection; lane and collision warnings from the vendor ADAS need F-Vision.",
                "Kamera Android menjalankan deteksi objek; peringatan lajur & tabrakan dari ADAS vendor butuh F-Vision.")) {
        onChange(prefs.copy(cameraSource = srcs[it]))
    }
    Divider()
    SectionTitle(tr("YOLO model", "Model YOLO"))
    Hint(tr("Applies after Save. Auto = YOLOv8n 416. 256×416 is faster, slightly less accurate; 384×640 is as accurate as 640 ", "Berlaku setelah Simpan. Otomatis = YOLOv8n 416. 256×416 lebih cepat, sedikit kurang akurat; 384×640 seakurat 640 ") +
        tr("and faster. YOLO11n is slightly more accurate but slower — compare 'YOLO … ms' in Diagnostics.",
        "dan lebih cepat. YOLO11n sedikit lebih akurat tapi lebih lambat — bandingkan 'YOLO … ms' di Diagnostik."))
    YOLO_CHOICES.chunked(3).forEach { row ->
        Segmented(null, row.map { it.first }, row.indexOfFirst { it.second == prefs.yoloModel }, null) {
            onChange(prefs.copy(yoloModel = row[it].second))
        }
    }
}

@Composable
private fun CalibrationStep(
    step: Int,
    draft: Calibration,
    setDraft: (Calibration) -> Unit,
    prefs: AppPrefs,
    setPrefs: (AppPrefs) -> Unit,
    intrinsic: IntrinsicCalibrationSession,
    cameraStreaming: Boolean,
    autoHorizon: AutoHorizon.Estimate?,
    autoHorizonSamples: Int,
    liveLeadDistanceM: Float,
    liveLaneWidthM: Float,
    liveTargetBottomN: Float,
    setInfo: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var views by remember { mutableIntStateOf(intrinsic.viewCount) }
    var boardCols by remember { mutableIntStateOf(intrinsic.calibrator.cols) }
    var boardRows by remember { mutableIntStateOf(intrinsic.calibrator.rows) }
    var squareMm by remember { mutableFloatStateOf((intrinsic.calibrator.squareM * 1000).toFloat()) }
    var trueDistance by remember { mutableFloatStateOf(8f) }
    // v1.10: titik ukur kalibrasi jarak (baris bawah objek ternormalisasi + jarak meteran)
    var fitPoints by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
    val targetBottom by rememberUpdatedState(liveTargetBottomN)

    when (step) {
        0 -> {
            Hint(tr("Quick: set the HFOV by hand (F-Vision is usually 100–110°). Accurate: checkerboard calibration — print a ", "Cara cepat: atur HFOV manual (F-Vision umumnya 100–110°). Cara akurat: kalibrasi papan catur — cetak papan ") +
                tr("checkerboard, stick it on a FLAT board, show it to the dashcam from ${CheckerboardCalibrator.MIN_VIEWS}+ different positions ", "catur, tempel di papan RATA, tunjukkan ke dashcam dari ${CheckerboardCalibrator.MIN_VIEWS}+ posisi berbeda ") +
                tr("(centre, all four corners, tilted), press Capture at each, then Compute.", "(tengah, keempat pojok, miring), tekan Ambil tiap posisi, lalu Hitung."))
            LabeledSlider("HFOV", draft.hfovDeg, GroundFit.MIN_HFOV..GroundFit.MAX_HFOV, "%.1f°") { setDraft(draft.copy(hfovDeg = it)) }
            Value("Focal length", String.format(Locale.US, "%.0f px", draft.focalPx))
            Value(
                tr("Distortion k1 / k2", "Distorsi k1 / k2"),
                String.format(Locale.US, "%+.3f / %+.3f", draft.k1, draft.k2) +
                    if (draft.intrinsicRmsPx >= 0f) String.format(Locale.US, "  (RMS %.2f px)", draft.intrinsicRmsPx) else ""
            )
            LabeledSlider(tr("Board: inner corners across", "Papan: sudut dalam horizontal"), boardCols.toFloat(), 4f..12f, "%.0f", steps = 7) { boardCols = it.toInt() }
            LabeledSlider(tr("Board: inner corners down", "Papan: sudut dalam vertikal"), boardRows.toFloat(), 3f..10f, "%.0f", steps = 6) { boardRows = it.toInt() }
            LabeledSlider(tr("Square size", "Sisi kotak"), squareMm, 10f..100f, "%.0f mm") { squareMm = it }
            Value(tr("Images captured", "Gambar diambil"), "$views / min ${CheckerboardCalibrator.MIN_VIEWS}")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton2(if (busy) tr("Processing…", "Memproses…") else tr("Capture", "Ambil"), primary = false, onClick = {
                    if (busy) {
                        // abaikan
                    } else if (!cameraStreaming) {
                        setInfo(tr("Camera is not streaming yet.", "Kamera belum streaming."))
                    } else {
                        busy = true
                        scope.launch {
                            intrinsic.setPattern(boardCols, boardRows, squareMm)
                            val r = intrinsic.capture()
                            views = intrinsic.viewCount
                            setInfo(when (r) {
                                CheckerboardCalibrator.AddResult.OK -> tr("Board found ($views images).", "Papan terdeteksi ($views gambar).")
                                CheckerboardCalibrator.AddResult.NOT_FOUND -> tr("Board not found — make sure the whole board is visible and sharp.", "Papan tidak terdeteksi — pastikan seluruh papan terlihat & tidak blur.")
                                CheckerboardCalibrator.AddResult.TOO_SIMILAR -> tr("Too similar to an earlier image — move or tilt the board.", "Terlalu mirip gambar sebelumnya — pindahkan/miringkan papan.")
                                CheckerboardCalibrator.AddResult.NO_FRAME -> tr("No new camera frame yet.", "Belum ada frame baru dari kamera.")
                                CheckerboardCalibrator.AddResult.OPENCV_MISSING -> tr("OpenCV failed to load.", "OpenCV gagal dimuat.")
                            })
                            busy = false
                        }
                    }
                })
                PillButton2(tr("Compute", "Hitung"), primary = false, onClick = {
                    if (busy) {
                        // abaikan
                    } else if (views < CheckerboardCalibrator.MIN_VIEWS) {
                        setInfo(tr("Needs at least ${CheckerboardCalibrator.MIN_VIEWS} images.", "Butuh minimal ${CheckerboardCalibrator.MIN_VIEWS} gambar."))
                    } else {
                        busy = true
                        scope.launch {
                            val r = intrinsic.calibrate()
                            if (r == null) {
                                setInfo(tr("Calibration failed.", "Kalibrasi gagal."))
                            } else {
                                setDraft(draft.copy(
                                    hfovDeg = r.hfovDeg.toFloat().coerceIn(GroundFit.MIN_HFOV, GroundFit.MAX_HFOV),
                                    k1 = r.k1.toFloat(), k2 = r.k2.toFloat(),
                                    principalX = (r.cx / 1280.0).toFloat().coerceIn(0.3f, 0.7f),
                                    principalY = (r.cy / 720.0).toFloat().coerceIn(0.3f, 0.7f),
                                    intrinsicRmsPx = r.rmsPx.toFloat()
                                ))
                                setInfo(String.format(
                                    Locale.US, "fx=%.0f fy=%.0f cx=%.0f cy=%.0f HFOV=%.1f° k1=%+.3f k2=%+.3f RMS=%.2f px%s",
                                    r.fx, r.fy, r.cx, r.cy, r.hfovDeg, r.k1, r.k2, r.rmsPx,
                                    if (r.rmsPx > CheckerboardCalibrator.GOOD_RMS_PX) tr(" — high RMS, repeat with a flatter board", " — RMS tinggi, ulangi dgn papan lebih rata") else tr(" — press Save", " — tekan Simpan")
                                ))
                            }
                            busy = false
                        }
                    }
                })
                PillButton2(tr("Clear", "Hapus"), primary = false, onClick = {
                    if (!busy) scope.launch { intrinsic.clear(); views = 0; setInfo(tr("Images cleared.", "Gambar dihapus.")) }
                })
                PillButton2(tr("No distortion", "Tanpa distorsi"), primary = false, onClick = {
                    setDraft(draft.copy(k1 = 0f, k2 = 0f, intrinsicRmsPx = -1f, principalX = 0.5f, principalY = 0.5f))
                    setInfo(tr("Distortion reset (pinhole model).", "Distorsi direset (model pinhole)."))
                })
            }
        }
        1 -> {
            Hint(tr("Measure the lens height above the ground. Drag the yellow line in the picture (or the slider) onto the vanishing point of a straight road; ", "Ukur tinggi lensa dari tanah. Tarik garis kuning di gambar (atau slider) ke titik hilang jalan lurus; ") +
                tr("the green 5–30 m lines should then sit at the real distances.", "garis hijau 5–30 m lalu harus jatuh di jarak sebenarnya."))
            LabeledSlider(tr("Camera height", "Tinggi kamera"), draft.cameraHeightM, 0.8f..2.2f, "%.2f m") { setDraft(draft.copy(cameraHeightM = it)) }
            LabeledSlider(tr("Horizon (Y, 0 = top)", "Horizon (Y, 0 = atas)"), draft.horizonY, HorizonAutoApplier.MIN_Y..HorizonAutoApplier.MAX_Y, "%.3f") { setDraft(draft.copy(horizonY = it)) }
            Value(
                tr("Automatic horizon (from lanes)", "Horizon otomatis (dari lajur)"),
                if (autoHorizon != null) String.format(
                    Locale.US, tr("X %.3f  Y %.3f  (%d samples)", "X %.3f  Y %.3f  (%d sampel)"), autoHorizon.u, autoHorizon.v, autoHorizon.samples
                ) else tr("collecting… $autoHorizonSamples samples (straight road ≥ 40 km/h)", "mengumpulkan… $autoHorizonSamples sampel (jalan lurus ≥ 40 km/h)")
            )
            PillButton2(tr("Use automatic horizon", "Pakai horizon otomatis"), primary = false, onClick = {
                if (autoHorizon == null) {
                    setInfo(tr("No stable estimate yet — drive straight on a flat road for a few minutes.", "Belum ada estimasi stabil — berkendara lurus di jalan datar beberapa menit."))
                } else {
                    val nd = draft.copy(
                        horizonX = autoHorizon.u.coerceIn(0.35f, 0.65f),
                        horizonY = autoHorizon.v.coerceIn(HorizonAutoApplier.MIN_Y, HorizonAutoApplier.MAX_Y)
                    )
                    setDraft(nd)
                    setInfo(String.format(Locale.US, tr("Horizon -> X %.3f Y %.3f (press Save)", "Horizon -> X %.3f Y %.3f (tekan Simpan)"), nd.horizonX, nd.horizonY))
                }
            })
            ToggleRow(tr("Apply automatic horizon", "Terapkan horizon otomatis"), tr("When the estimate differs by > 1.5% for 5 minutes", "Bila estimasi menyimpang > 1,5% selama 5 menit"), prefs.autoHorizonApply) {
                setPrefs(prefs.copy(autoHorizonApply = it))
            }
            Value(tr("Camera pitch", "Pitch kamera"), String.format(Locale.US, "%.1f°", Math.toDegrees(draft.pitchRad.toDouble())))
            LabeledSlider(tr("Vanishing point (X)", "Titik hilang (X)"), draft.horizonX, 0.35f..0.65f, "%.3f") { setDraft(draft.copy(horizonX = it)) }
            LabeledSlider(tr("Camera lateral offset", "Offset lateral kamera"), draft.lateralOffsetM, -1f..1f, "%+.2f m") { setDraft(draft.copy(lateralOffsetM = it)) }
            LabeledSlider(tr("Vehicle width", "Lebar kendaraan"), draft.vehicleWidthM, 1.4f..2.2f, "%.2f m") { setDraft(draft.copy(vehicleWidthM = it)) }
        }
        2 -> {
            // v1.10: dulu hanya skala jarak (0,5–2) — tidak bisa membetulkan horizon/HFOV yang salah (21 m vs 8 m nyata).
            // Kini baris bawah objek + jarak meteran → horizon (1 titik) atau HFOV + horizon (≥ 2 titik). Lihat GroundFit.
            Hint(tr("Measure the camera height first (step 2). Park on flat asphalt with a car, motorbike or person straight ahead ", "Ukur tinggi kamera dulu (langkah 2). Parkir di aspal datar, taruh mobil, motor atau orang lurus di depan ") +
                tr("ON THE SAME GROUND as your car (not on a kerb or porch). Measure from the camera lens to the bottom-rear of the object, ", "DI ASPAL YANG SAMA dengan mobil (bukan di trotoar/teras). Ukur dari lensa kamera ke bagian bawah-belakang objek, ") +
                tr("set it, press Add point. Two points far apart (e.g. 5 m and 15 m) also compute the HFOV. Then Compute and Save.", "pilih di slider, tekan Tambah titik. Dua titik berjauhan (mis. 5 m dan 15 m) sekaligus menghitung HFOV. Lalu Hitung dan Simpan."))
            Value(tr("Object ahead", "Objek di depan"),
                if (liveTargetBottomN > 0f) String.format(Locale.US, tr("bottom at %.3f · now %s", "bawah di %.3f · sekarang %s"), liveTargetBottomN,
                    if (liveLeadDistanceM > 0f) String.format(Locale.US, "%.1f m", liveLeadDistanceM) else "–")
                else tr("no object in the centre", "tidak ada objek di tengah"))
            LabeledSlider(tr("Real distance", "Jarak sebenarnya"), trueDistance, 2f..40f, "%.0f m", steps = 37) { trueDistance = it }
            Value(tr("Measured points", "Titik ukur"),
                if (fitPoints.isEmpty()) tr("none yet", "belum ada")
                else fitPoints.joinToString("  ·  ") { String.format(Locale.US, "%.0f m (%.3f)", it.second, it.first) })
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton2(if (busy) "…" else tr("Add point", "Tambah titik"), primary = false, onClick = {
                    if (busy) return@PillButton2
                    if (targetBottom <= 0f) { setInfo(tr("No object detected in the centre yet.", "Belum ada objek terdeteksi di tengah.")); return@PillButton2 }
                    busy = true
                    scope.launch {
                        // median ±1,5 s supaya kotak YOLO yang bergoyang tidak menggeser titik
                        val samples = ArrayList<Float>()
                        repeat(15) { if (targetBottom > 0f) samples.add(targetBottom); delay(100) }
                        busy = false
                        if (samples.size < 5) { setInfo(tr("Object lost — try again.", "Objek hilang — coba lagi.")); return@launch }
                        samples.sort()
                        val v = samples[samples.size / 2]
                        fitPoints = fitPoints.filter { kotlin.math.abs(it.second - trueDistance) > 0.5f } + (v to trueDistance)
                        setInfo(String.format(Locale.US, tr("Point %.0f m added (bottom %.3f).", "Titik %.0f m ditambah (bawah %.3f)."), trueDistance, v))
                    }
                })
                PillButton2(tr("Compute", "Hitung"), primary = true, onClick = {
                    val proj = GroundProjector().also { it.configure(draft) }
                    val tmp = FloatArray(2)
                    val pts = fitPoints.mapNotNull { (vN, d) ->
                        if (proj.undistortPixel(0.5f * draft.frameWidth, vN * draft.frameHeight, tmp)) GroundFit.Point(tmp[1], d) else null
                    }
                    val r = GroundFit.fit(pts, draft.frameWidth, draft.frameHeight, draft.principalY, draft.cameraHeightM, draft.hfovDeg)
                    when {
                        pts.isEmpty() -> setInfo(tr("Add at least one point first.", "Tambah minimal satu titik dulu."))
                        r == null || r.horizonY !in HorizonAutoApplier.MIN_Y..HorizonAutoApplier.MAX_Y -> setInfo(tr("Result not plausible — check the camera height and the measured distances.", "Hasil tidak masuk akal — cek tinggi kamera dan jarak yang diukur."))
                        else -> {
                            setDraft(draft.copy(hfovDeg = r.hfovDeg, horizonY = r.horizonY, distanceScale = 1f, isCalibrated = true))
                            setInfo(String.format(Locale.US,
                                if (r.fittedFov) tr("HFOV %.1f° · horizon %.3f · pitch %.1f° · error %.1f px (press Save)", "HFOV %.1f° · horizon %.3f · pitch %.1f° · galat %.1f px (tekan Simpan)")
                                else tr("Horizon %.3f · pitch %.1f° (HFOV kept: add a 2nd point far from the 1st) — press Save", "Horizon %.3f · pitch %.1f° (HFOV tetap: tambah titik ke-2 yang jauh beda) — tekan Simpan"),
                                *(if (r.fittedFov) arrayOf<Any>(r.hfovDeg, r.horizonY, r.pitchDeg, r.rmsPx) else arrayOf<Any>(r.horizonY, r.pitchDeg))))
                        }
                    }
                })
                PillButton2(tr("Clear points", "Hapus titik"), primary = false, onClick = { fitPoints = emptyList(); setInfo("") })
            }
            Value(tr("Distance scale", "Skala jarak"), String.format(Locale.US, "%.3f", draft.distanceScale))
            PillButton2(tr("Scale = 1", "Skala = 1"), primary = false, onClick = {
                setDraft(draft.copy(distanceScale = 1f))
                setInfo(tr("Scale reset.", "Skala direset."))
            })
        }
        else -> {
            Hint(tr("Drive straight in the middle of the lane with ADAS on, then press Capture. ", "Berkendara lurus di tengah lajur dengan ADAS aktif, lalu tekan Ambil. ") +
                tr("Or set it by hand (motorways ±3.6 m, city roads ±3.0 m).", "Atau atur manual (tol Indonesia ±3,6 m, jalan kota ±3,0 m)."))
            Value(tr("Detected lane width", "Lebar lajur terdeteksi"),
                if (liveLaneWidthM > 0f) String.format(Locale.US, "%.2f m", liveLaneWidthM) else tr("not detected yet", "belum terdeteksi"))
            LabeledSlider(tr("Lane width", "Lebar lajur"), draft.laneWidthM, 2.5f..4.5f, "%.2f m") { setDraft(draft.copy(laneWidthM = it)) }
            PillButton2(tr("Capture", "Ambil"), primary = false, onClick = {
                if (liveLaneWidthM in 2.3f..4.8f) {
                    setDraft(draft.copy(laneWidthM = liveLaneWidthM))
                    setInfo(String.format(Locale.US, tr("Lane width -> %.2f m", "Lebar lajur -> %.2f m"), liveLaneWidthM))
                } else {
                    setInfo(tr("Lane width not valid yet (both lane lines must be detected).", "Lebar lajur belum valid (dua garis lajur harus terdeteksi)."))
                }
            })
        }
    }
}

/** v1.0: pengaturan navigasi (suara, Google Maps/Waze, akses notifikasi). */
@Composable
private fun NavSettings(prefs: AppPrefs, onChange: (AppPrefs) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val listenerOn = remember {
        android.provider.Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
            ?.contains(ctx.packageName) == true
    }
    ToggleRow(tr("Navigation voice", "Suara navigasi"), tr("Turn instructions are spoken (500 / 200 / 50 m)", "Petunjuk belokan diucapkan (500 / 200 / 50 m)"), prefs.navVoice) { onChange(prefs.copy(navVoice = it)) }
    ToggleRow(tr("Directions from Google Maps / Waze", "Petunjuk dari Google Maps / Waze"), tr("The turn card uses the directions of the navigation app that is guiding", "Kartu belokan memakai petunjuk app navigasi yang sedang memandu"),
        prefs.navExternal) { onChange(prefs.copy(navExternal = it)) }
    val apps = listOf(AppPrefs.NAV_APP_GMAPS, AppPrefs.NAV_APP_WAZE)
    Segmented(tr("App for \"Start + …\"", "App untuk \"Mulai + …\""), listOf("Google Maps", "Waze"), apps.indexOf(prefs.navApp).coerceAtLeast(0), null) {
        onChange(prefs.copy(navApp = apps[it]))
    }
    Value(tr("Notification access", "Akses notifikasi"), if (listenerOn) tr("on", "aktif") else tr("off", "belum aktif"))
    if (!listenerOn) {
        Hint(tr("Without notification access, Google Maps/Waze directions cannot be read. If the head unit has no such screen: ", "Tanpa akses notifikasi petunjuk Google Maps/Waze tidak terbaca. Bila layarnya tidak ada di head unit: ") +
            "adb shell cmd notification allow_listener com.customadas.teslakw/com.customadas.nav.NavNotificationListener")
        PillButton2(tr("Open notification access", "Buka akses notifikasi"), primary = false, onClick = {
            try {
                ctx.startActivity(android.content.Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                android.widget.Toast.makeText(ctx, tr("Notification access screen not available — use the adb command", "Layar akses notifikasi tidak tersedia — pakai perintah adb"), android.widget.Toast.LENGTH_LONG).show()
            }
        })
    }
    Hint(tr("Search text, position and destination are sent to OpenStreetMap servers (Nominatim/OSRM). The route line has no traffic info.", "Teks pencarian, posisi, dan tujuan dikirim ke server OpenStreetMap (Nominatim/OSRM). Garis rute tanpa info macet."))
}

private val YOLO_CHOICES get() = listOf(
    tr("Auto", "Otomatis") to AppPrefs.YOLO_AUTO,
    "v8n 416" to "yolov8n_int8_416.tflite",
    "v8n 256×416" to "yolov8n_int8_256x416.tflite",
    "v8n 640" to "yolov8n_int8_640.tflite",
    "v8n 384×640" to "yolov8n_int8_384x640.tflite",
    "YOLO11n 416" to "yolo11n_int8_416.tflite"
)

private val CAL_STEPS get() = listOf(tr("1 Intrinsics", "1 Intrinsik"), tr("2 Extrinsics", "2 Ekstrinsik"), tr("3 Distance", "3 Jarak"), tr("4 Lane width", "4 Lebar lajur"))
private val SENS get() = listOf(tr("Low", "Rendah"), tr("Medium", "Sedang"), tr("High", "Tinggi"))
private val MIN_SPEED_LABELS get() = SettingsCatalog.MIN_SPEEDS.map { if (it == 0) tr("Always", "Selalu") else "$it" }

/** Status rekam/replay sesi untuk grup Rekaman. */
data class SessionUi(
    val recording: Boolean = false,
    val frames: Int = 0,
    val error: String = "",
    val sessions: List<String> = emptyList(),   // terbaru dulu
    val replaying: String? = null,
    val replayPos: Int = 0,
    val replayTotal: Int = 0
)

// ---------------------------------------------------------------------------------------------------------------
// Komponen (pola kit Figma: baris sakelar + keterangan, segmen, tautan biru)

/** Warna layar Pengaturan (abu netral seperti kit Figma; aksen = biru HUD). */
data class SetColors(
    val bg: Color, val side: Color, val text: Color, val dim: Color, val line: Color,
    val seg: Color, val segOn: Color, val card: Color, val accent: Color
) {
    companion object {
        val DAY = SetColors(Color(0xFFF0F0F0), Color(0xFFFAFAFA), Color(0xFF171717), Color(0xFF6E6E6E), Color(0xFFE0E0E0),
            Color(0xFFE0E0E0), Color.White, Color.White, Color(0xFF1A6BFF))
        val NIGHT = SetColors(Color(0xFF171717), Color(0xFF212121), Color(0xFFF0F0F0), Color(0xFFA2A3A5), Color(0xFF414141),
            Color(0xFF373737), Color(0xFF6B6B6B), Color(0xFF262626), Color(0xFF4D8DFF))
    }
}

private val LocalSet = staticCompositionLocalOf { SetColors.NIGHT }

@Composable
private fun SideItem(index: Int, title: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalSet.current
    val bg by animateColorAsState(if (selected) c.accent else Color.Transparent, tween(150), label = "side")
    val fg = if (selected) Color.White else c.text
    Row(
        Modifier
            .padding(horizontal = 14.dp, vertical = 3.dp)
            .fillMaxWidth()
            .height(52.dp)
            .background(bg, RoundedCornerShape(12.dp))
            .pressable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(Modifier.size(24.dp)) { drawGroupIcon(index, if (selected) Color.White else c.dim) }
        Text(title, color = fg, fontSize = HudType.Title, fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 14.dp))
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier) {
    val c = LocalSet.current
    Row(
        modifier.height(52.dp).background(c.seg, RoundedCornerShape(12.dp)).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(Modifier.size(22.dp)) { drawSearch(c.dim) }
        Box(Modifier.weight(1f).padding(start = 12.dp), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(tr("Search settings", "Cari pengaturan"), color = c.dim, fontSize = HudType.Body)
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = TextStyle(color = c.text, fontSize = HudType.Body),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (value.isNotEmpty()) Box(Modifier.size(36.dp).pressable { onChange("") }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(16.dp)) { drawHudIcon(HudIcon.CLOSE, c.dim) }
        }
    }
}

@Composable
private fun ToggleRow(title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalSet.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).pressable(title, if (checked) tr("on", "nyala") else tr("off", "mati")) { onChange(!checked) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Toggle(checked)
        Column(Modifier.padding(start = 20.dp).weight(1f)) {
            Text(title, color = c.text, fontSize = HudType.Title, fontWeight = FontWeight.Bold)
            if (sub != null) Text(sub, color = c.dim, fontSize = HudType.Caption, lineHeight = 18.sp)
        }
    }
}

@Composable
private fun Toggle(on: Boolean) {
    val c = LocalSet.current
    val track by animateColorAsState(if (on) c.accent else c.seg, tween(150), label = "trk")
    val x by animateDpAsState(if (on) 28.dp else 4.dp, tween(150), label = "knob")
    Box(Modifier.size(width = 56.dp, height = 32.dp).background(track, RoundedCornerShape(16.dp))) {
        Box(Modifier.offset(x = x, y = 4.dp).size(24.dp).background(Color.White, CircleShape))
    }
}

/** Pilihan bersegmen; [selected] −1 = belum ada yang cocok. */
@Composable
private fun Segmented(title: String?, options: List<String>, selected: Int, sub: String?, onSelect: (Int) -> Unit) {
    val c = LocalSet.current
    Column(Modifier.padding(vertical = 6.dp)) {
        if (title != null) Text(title, color = c.text, fontSize = HudType.Title, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 8.dp))
        Row(Modifier.background(c.seg, RoundedCornerShape(12.dp)).padding(4.dp)) {
            options.forEachIndexed { i, o ->
                val on = i == selected
                Box(
                    Modifier
                        .widthIn(min = 112.dp)
                        .height(44.dp)
                        .background(if (on) c.accent else Color.Transparent, RoundedCornerShape(10.dp))
                        .pressable(o, if (on) tr("selected", "dipilih") else null) { onSelect(i) }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(o, color = if (on) Color.White else c.dim, fontSize = HudType.Body,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
        if (sub != null) Text(sub, color = c.dim, fontSize = HudType.Caption, modifier = Modifier.padding(top = 6.dp))
    }
}

/** ADAS Mobile: cek, unduh & pasang APK terbaru (tanpa uninstall — kunci tanda tangan sama). */
@Composable
private fun UpdateSection() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<com.customadas.update.AppUpdater.Release?>(null) }
    val viaPlay = remember { com.customadas.update.AppUpdater.installedFromPlay(ctx) }
    SectionTitle(tr("App update", "Update aplikasi"))
    Hint(tr("Installed: build ", "Terpasang: build ") + BuildConfig.UPDATE_BUILD +
        if (status.isNotEmpty()) " · $status" else "")
    if (viaPlay) Hint(tr(
        "Android Auto: this app is marked as installed from Google Play. Installing an update here would remove that mark " +
            "and the app would disappear from Android Auto. The update is downloaded in the browser instead; install it with KingInstaller.",
        "Android Auto: app ini tercatat dipasang dari Google Play. Memasang update di sini menghapus catatan itu dan app " +
            "hilang dari Android Auto. Jadi update diunduh lewat browser; pasang dengan KingInstaller."))
    Row(verticalAlignment = Alignment.CenterVertically) {
        val rel = found
        PillButton2(
            when {
                busy -> tr("Please wait…", "Tunggu…")
                rel != null && viaPlay -> tr("Download build ", "Unduh build ") + rel.build
                rel != null -> tr("Download & install build ", "Unduh & pasang build ") + rel.build
                else -> tr("Check for update", "Cek update")
            }, primary = rel != null
        ) {
            if (busy) return@PillButton2
            val up = com.customadas.update.AppUpdater
            if (rel == null) {
                busy = true; status = tr("checking…", "memeriksa…")
                scope.launch {
                    val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { up.check() }
                    busy = false
                    when (r) {
                        is com.customadas.update.AppUpdater.Check.Available -> { found = r.release; status = tr("build ", "build ") + r.release.build + tr(" is available", " tersedia") }
                        is com.customadas.update.AppUpdater.Check.UpToDate -> status = tr("already the newest", "sudah yang terbaru")
                        is com.customadas.update.AppUpdater.Check.Failed -> status = tr("check failed: ", "gagal cek: ") + r.reason
                    }
                }
            } else if (viaPlay) {
                status = tr("downloading in browser — then install with KingInstaller", "mengunduh di browser — lalu pasang dengan KingInstaller")
                up.openInBrowser(ctx, rel)
            } else if (!up.canInstall(ctx)) {
                status = tr("allow \"Install unknown apps\" for this app, then tap again", "izinkan \"Pasang app tak dikenal\" untuk app ini, lalu ketuk lagi")
                up.openInstallPermission(ctx)
            } else {
                busy = true; status = tr("downloading…", "mengunduh…")
                scope.launch {
                    val f = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        up.download(ctx, rel) { p -> scope.launch { status = tr("downloading ", "mengunduh ") + (p * 100).toInt() + " %" } }
                    }
                    busy = false
                    if (f == null) status = tr("download failed — try again", "unduhan gagal — coba lagi")
                    else { status = tr("opening installer…", "membuka pemasang…"); up.install(ctx, f) }
                }
            }
        }
    }
}

@Composable
private fun PillButton2(label: String, primary: Boolean, onClick: () -> Unit) {
    val c = LocalSet.current
    Box(
        Modifier
            .height(48.dp)
            .widthIn(min = 104.dp)
            .background(if (primary) c.accent else c.seg, RoundedCornerShape(24.dp))
            .pressable(onClick = onClick)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (primary) Color.White else c.text, fontSize = HudType.Body, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun ListRow(title: String, action: String, active: Boolean, onClick: () -> Unit) {
    val c = LocalSet.current
    Row(
        Modifier.fillMaxWidth().height(52.dp).background(c.card, RoundedCornerShape(12.dp)).pressable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = c.text, fontSize = HudType.Body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(action, color = if (active) c.accent else c.dim, fontSize = HudType.Caption, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * v1.5 (G5, pola Figma "Cruise Follow Distance"): − nilai + untuk angka kecil — lebih mudah disentuh tepat
 * daripada slider di head unit. Tombol mati di batas.
 */
@Composable
private fun Stepper(title: String, sub: String?, value: Int, spec: StepperSpec, label: (Int) -> String = { "$it" }, onChange: (Int) -> Unit) {
    val c = LocalSet.current
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = c.text, fontSize = HudType.Title, fontWeight = FontWeight.Bold)
            if (sub != null) Text(sub, color = c.dim, fontSize = HudType.Caption)
        }
        Row(Modifier.background(c.seg, RoundedCornerShape(12.dp)).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            val canDec = value > spec.min
            val canInc = value < spec.max
            Box(
                Modifier.size(width = 60.dp, height = 48.dp)
                    .background(if (canDec) c.segOn else Color.Transparent, RoundedCornerShape(10.dp))
                    .then(if (canDec) Modifier.pressable { onChange(spec.dec(value)) } else Modifier),
                contentAlignment = Alignment.Center
            ) { Text("−", color = if (canDec) c.text else c.dim, fontSize = HudType.H4, fontWeight = FontWeight.Bold) }
            Text(label(value), color = c.text, fontSize = HudType.Title, fontWeight = FontWeight.Bold, style = HudNumberStyle,
                modifier = Modifier.widthIn(min = 96.dp).padding(horizontal = 8.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Box(
                Modifier.size(width = 60.dp, height = 48.dp)
                    .background(if (canInc) c.segOn else Color.Transparent, RoundedCornerShape(10.dp))
                    .then(if (canInc) Modifier.pressable { onChange(spec.inc(value)) } else Modifier),
                contentAlignment = Alignment.Center
            ) { Text("+", color = if (canInc) c.text else c.dim, fontSize = HudType.H4, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun LinkText(text: String, onClick: () -> Unit) {
    Text(text, color = LocalSet.current.accent, fontSize = HudType.Body, fontWeight = FontWeight.Bold,
        modifier = Modifier.pressable(onClick = onClick).padding(vertical = 6.dp))
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, color = LocalSet.current.text, fontSize = HudType.H4, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
}

@Composable
private fun Divider() {
    Box(Modifier.padding(vertical = 10.dp).fillMaxWidth().height(1.dp).background(LocalSet.current.line))
}

@Composable
private fun Hint(text: String) {
    Text(text, color = LocalSet.current.dim, fontSize = HudType.Caption, lineHeight = 20.sp)
}

/** v1.9 (audit): satu data mesin OBD; [warn] = di luar batas (kuning). */
data class ObdStat(val label: String, val value: String, val warn: Boolean = false)

private val StatOk = Color(0xFF34D27B)
private val StatWarn = Color(0xFFFFB020)

/** v1.9 (audit): status sambungan OBD sebagai chip bertitik warna + teks (bukan kalimat kapital). */
@Composable
private fun ObdStatusChip(raw: String) {
    val c = LocalSet.current
    val code = raw.substringBefore(' ')
    val device = raw.substringAfter(' ', "").trim().removeSurrounding("(", ")")
    val (text, dot) = when (code) {
        "CONNECTED" -> tr("Connected", "Tersambung") to StatOk
        "CONNECTING" -> tr("Connecting…", "Menyambung…") to StatWarn
        "NO_DATA" -> tr("Connected, no data", "Tersambung, tanpa data") to StatWarn
        "NO_ADAPTER" -> tr("No Bluetooth adapter", "Tidak ada Bluetooth") to Color(0xFFFF3B30)
        "NOT_PAIRED" -> tr("Adapter not paired", "Adaptor belum di-pair") to Color(0xFFFF3B30)
        "ERROR" -> tr("Connection error", "Galat sambungan") to Color(0xFFFF3B30)
        else -> tr("Off", "Mati") to c.dim
    }
    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Status", color = c.dim, fontSize = HudType.Body, modifier = Modifier.width(220.dp))
        Row(
            Modifier.background(c.card, RoundedCornerShape(18.dp)).border(1.dp, c.line, RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(10.dp).background(dot, CircleShape))
            Text(text, color = c.text, fontSize = HudType.Body, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
            if (device.isNotEmpty()) Text(" · $device", color = c.dim, fontSize = HudType.Body)
        }
    }
}

/** v1.9 (audit): data mesin dalam kotak sejajar (label kecil di atas, angka besar), kuning bila di luar batas. */
@Composable
private fun ObdStatGrid(stats: List<ObdStat>) {
    val c = LocalSet.current
    Row(Modifier.padding(top = 4.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (st in stats) {
            Column(
                Modifier.width(150.dp).background(c.card, RoundedCornerShape(14.dp))
                    .border(if (st.warn) 2.dp else 1.dp, if (st.warn) StatWarn else c.line, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(st.label, color = c.dim, fontSize = HudType.Caption, maxLines = 1)
                Text(st.value, color = if (st.warn) StatWarn else c.text, fontSize = HudType.H4, fontWeight = FontWeight.Bold,
                    style = HudNumberStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun Value(label: String, value: String) {
    val c = LocalSet.current
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = c.dim, fontSize = HudType.Body, modifier = Modifier.width(220.dp))
        Text(value, color = c.text, fontSize = HudType.Title, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: String,
    steps: Int = 0,
    onChange: (Float) -> Unit
) {
    val c = LocalSet.current
    Column(Modifier.padding(top = 6.dp)) {
        Row {
            Text(label, color = c.text, fontSize = HudType.Title, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(String.format(Locale.US, format, value), color = c.text, fontSize = HudType.Title, fontWeight = FontWeight.Bold,
                style = HudNumberStyle)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = c.accent,
                activeTrackColor = c.accent,
                inactiveTrackColor = c.seg
            ),
            modifier = Modifier.fillMaxWidth().height(48.dp)
        )
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Ikon sidebar (garis sederhana, tanpa material-icons)

private fun DrawScope.drawSearch(col: Color) {
    val s = size.width
    val sw = s * 0.11f
    drawCircle(col, radius = s * 0.3f, center = Offset(s * 0.42f, s * 0.42f), style = Stroke(width = sw))
    drawLine(col, Offset(s * 0.64f, s * 0.64f), Offset(s * 0.92f, s * 0.92f), strokeWidth = sw, cap = StrokeCap.Round)
}

private fun DrawScope.drawGroupIcon(index: Int, col: Color) {
    val s = size.minDimension
    val cx = size.width / 2f
    val cy = size.height / 2f
    val sw = s * 0.09f
    val st = Stroke(width = sw, cap = StrokeCap.Round)
    when (index) {
        SettingsCatalog.ALERTS -> {        // segitiga + tanda seru
            drawPath(Path().apply {
                moveTo(cx, cy - s * 0.40f); lineTo(cx + s * 0.44f, cy + s * 0.36f); lineTo(cx - s * 0.44f, cy + s * 0.36f); close()
            }, col, style = st)
            drawLine(col, Offset(cx, cy - s * 0.12f), Offset(cx, cy + s * 0.10f), sw, StrokeCap.Round)
            drawCircle(col, sw * 0.6f, Offset(cx, cy + s * 0.24f))
        }
        SettingsCatalog.ASSIST -> {        // gelembung bicara
            drawRoundRect(col, Offset(cx - s * 0.42f, cy - s * 0.36f), androidx.compose.ui.geometry.Size(s * 0.84f, s * 0.56f),
                androidx.compose.ui.geometry.CornerRadius(s * 0.14f), style = st)
            drawLine(col, Offset(cx - s * 0.18f, cy + s * 0.20f), Offset(cx - s * 0.26f, cy + s * 0.40f), sw, StrokeCap.Round)
            for (k in -1..1) drawCircle(col, sw * 0.6f, Offset(cx + k * s * 0.18f, cy - s * 0.08f))
        }
        SettingsCatalog.DISPLAY -> {       // matahari setengah (tema)
            drawCircle(col, s * 0.22f, Offset(cx, cy), style = st)
            for (k in 0 until 8) {
                val a = k * Math.PI / 4
                val dx = kotlin.math.cos(a).toFloat(); val dy = kotlin.math.sin(a).toFloat()
                drawLine(col, Offset(cx + dx * s * 0.34f, cy + dy * s * 0.34f), Offset(cx + dx * s * 0.44f, cy + dy * s * 0.44f), sw, StrokeCap.Round)
            }
        }
        SettingsCatalog.MAP_NAV -> drawHudIcon(HudIcon.MAP, col)
        SettingsCatalog.SPEED -> {         // speedometer
            drawArc(col, 150f, 240f, false, Offset(cx - s * 0.40f, cy - s * 0.36f),
                androidx.compose.ui.geometry.Size(s * 0.80f, s * 0.80f), style = st)
            drawLine(col, Offset(cx, cy + s * 0.04f), Offset(cx + s * 0.20f, cy - s * 0.18f), sw, StrokeCap.Round)
        }
        SettingsCatalog.RECORD -> {        // tombol rekam
            drawCircle(col, s * 0.40f, Offset(cx, cy), style = st)
            drawCircle(col, s * 0.18f, Offset(cx, cy))
        }
        SettingsCatalog.CALIB -> drawHudIcon(HudIcon.CAMERA, col)
        else -> {                          // roda gigi
            drawCircle(col, s * 0.26f, Offset(cx, cy), style = st)
            drawCircle(col, s * 0.08f, Offset(cx, cy))
            for (k in 0 until 6) {
                val a = k * Math.PI / 3
                val dx = kotlin.math.cos(a).toFloat(); val dy = kotlin.math.sin(a).toFloat()
                drawLine(col, Offset(cx + dx * s * 0.30f, cy + dy * s * 0.30f), Offset(cx + dx * s * 0.44f, cy + dy * s * 0.44f), sw * 1.3f, StrokeCap.Round)
            }
        }
    }
}

/** v1.5 (G5): rentang + langkah stepper (murni, diuji JVM). Nilai lama di luar kisi dibulatkan ke kisi saat diubah. */
data class StepperSpec(val min: Int, val max: Int, val step: Int) {
    fun inc(v: Int): Int = snap(v + step)
    fun dec(v: Int): Int = snap(v - step)
    fun snap(v: Int): Int {
        val c = v.coerceIn(min, max)
        val k = Math.round((c - min).toFloat() / step)
        return (min + k * step).coerceIn(min, max)
    }

    companion object {
        val TOLERANCE = StepperSpec(0, 15, 1)
        val EVENT_KEEP = StepperSpec(20, 300, 10)
    }
}
