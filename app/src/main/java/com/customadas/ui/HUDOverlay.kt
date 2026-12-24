package com.customadas.ui

import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import com.customadas.util.fmt
import com.customadas.util.tr

import android.content.Context
import android.media.AudioManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.Typeface
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.customadas.adas.AdasEngine
import com.customadas.assist.AssistState
import com.customadas.camera.FVisionCamera
import com.customadas.util.AppPrefs
import com.customadas.util.ThermalMonitor
import java.util.Locale
import kotlin.math.roundToInt

/**
 * HUD transparan di atas bird's-eye view (Agent 5).
 *
 * Prinsip head unit (pedoman HMI: satu lirikan ≤ 2 s): informasi penting besar & tanpa bingkai, peringatan di tepi
 * pandangan + di objek 3D-nya sendiri, tombol ≥ 52 dp dengan umpan balik tekan + bunyi klik, menu dikunci saat
 * berkendara, perubahan dianimasikan (tidak melompat).
 */

private val HudWhite = Color(0xFFF2F5F8)
private val HudDim = Color(0xFF9AA4AE)
private val HudPanel = Color(0xB3101418)
private val HudGreen = Color(0xFF34D27B)
private val HudAmber = Color(0xFFFFB020)
private val HudRed = Color(0xFFFF3B30)
private val HudBlue = Color(0xFF3FA9FF)

/** v1.3.1: menu lengkap & Pengaturan hanya saat kecepatan ≤ ini (km/h). */
const val DRIVE_LOCK_KMH = 5f
private const val THEME_FADE_MS = 2000
private const val CLICK_VOLUME = 0.6f

data class HudActions(
    val onSettings: () -> Unit,
    val onToggleDemo: () -> Unit,
    val onToggleCamera: () -> Unit,
    val onToggleYolo: () -> Unit,
    val onToggleAdas: () -> Unit,
    /** v0.9: AppPrefs.VIEW_REAR / VIEW_TOP */
    val onViewMode: (Int) -> Unit = {},
    val onToggleMap: () -> Unit = {},
    /** v1.0: buka lembar navigasi */
    val onNavigate: () -> Unit = {},
    /** v1.1: mode kartu → buka layar penuh */
    val onFullscreen: () -> Unit = {},
    /** v1.2: simpan kejadian sekarang (rekam sebelum & sesudah, durasi di Pengaturan) */
    val onSaveEvent: () -> Unit = {},
    /** v1.4 (F5): akhiri navigasi dari dock (ketuk dua kali: tr("End", "Akhiri") → tr("Sure?", "Yakin?")) */
    val onStopNav: () -> Unit = {}
)

/** Warna HUD per tema (v0.9; v1.3: kaca + kartu navigasi biru + scrim atas + glow angka). */
data class HudPalette(
    val card: Color,
    val cardBorder: Color,
    val text: Color,
    val dim: Color,
    val accent: Color,
    val segment: Color,
    val navCard: Color,
    val navCardNear: Color,
    /** gradien atas area 3D: angka kecepatan tetap terbaca walau objek lewat di belakangnya */
    val scrim: Color,
    val speedGlow: Color
) {
    companion object {
        val DAY = HudPalette(
            card = Color(0xF2FFFFFF), cardBorder = Color(0x1A000000), text = Color(0xFF12161C),
            dim = Color(0xFF646C78), accent = Color(0xFF1A73FF), segment = Color(0xFFE9EDF2),
            navCard = Color(0xF0125CDC), navCardNear = Color(0xFF1A6BFF),
            scrim = Color(0xE6EDF1F6), speedGlow = Color(0xB3FFFFFF)
        )
        val NIGHT = HudPalette(
            card = Color(0xE6141A24), cardBorder = Color(0x2EFFFFFF), text = HudWhite,
            dim = HudDim, accent = Color(0xFF5AA5FF), segment = Color(0xFF242B37),
            navCard = Color(0xF01A4AA0), navCardNear = Color(0xFF2563D0),
            scrim = Color(0xD90B0F17), speedGlow = Color(0xA6000000)
        )
    }
}

/** v1.3: angka tabular (lebar digit sama) → angka yang berubah tidak membuat teks bergoyang. */
val HudNumberStyle = TextStyle(fontFeatureSettings = "tnum")
/** v1.3: huruf angka kecepatan — sans-serif-condensed tebal (bawaan Android). */
private val SpeedFont = FontFamily(Typeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)))

/** Nilai tetap 1 (tanpa animasi berjalan). */
private object SteadyAlpha : State<Float> {
    override val value: Float get() = 1f
}

/**
 * Animasi kedip — HANYA dibuat saat peringatan aktif (v0.8). Nilainya dibaca di fase graphicsLayer,
 * jadi HUD tidak di-recompose tiap frame animasi (sebelumnya ~60 Hz recomposition di main thread).
 */
@Composable
private fun rememberBlink(): State<Float> =
    rememberInfiniteTransition(label = "blink").animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(350, easing = LinearEasing), RepeatMode.Reverse),
        label = "blinkAlpha"
    )

/** v1.3.1: palet HUD dipudarkan ±2 s saat siang ↔ malam (bersamaan dengan renderer 3D). */
@Composable
fun animatedHudPalette(day: Boolean): HudPalette {
    val t = if (day) HudPalette.DAY else HudPalette.NIGHT
    val spec = tween<Color>(THEME_FADE_MS)
    return HudPalette(
        card = animateColorAsState(t.card, spec, label = "card").value,
        cardBorder = animateColorAsState(t.cardBorder, spec, label = "border").value,
        text = animateColorAsState(t.text, spec, label = "text").value,
        dim = animateColorAsState(t.dim, spec, label = "dim").value,
        accent = animateColorAsState(t.accent, spec, label = "accent").value,
        segment = animateColorAsState(t.segment, spec, label = "segment").value,
        navCard = animateColorAsState(t.navCard, spec, label = "navCard").value,
        navCardNear = animateColorAsState(t.navCardNear, spec, label = "navNear").value,
        scrim = animateColorAsState(t.scrim, spec, label = "scrim").value,
        speedGlow = animateColorAsState(t.speedGlow, spec, label = "glow").value
    )
}

/** v1.3.1: bunyi klik sistem (head unit tanpa getaran → bunyi = konfirmasi sentuhan). */
@Composable
fun rememberClickSound(): () -> Unit {
    val ctx = LocalContext.current
    return remember(ctx) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val f: () -> Unit = { am?.playSoundEffect(AudioManager.FX_KEY_CLICK, CLICK_VOLUME) }
        f
    }
}

/** v1.3.1: tombol dengan efek tekan (mengecil 10 %) + bunyi klik. Letakkan SEBELUM background agar ikut mengecil. */
@Composable
fun Modifier.pressable(label: String? = null, state: String? = null, onClick: () -> Unit): Modifier {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sc by animateFloatAsState(if (pressed) 0.9f else 1f, tween(90), label = "press")
    val click = rememberClickSound()
    // v1.9 (audit a11y): tombol ikon tanpa teks tetap punya nama & peran untuk TalkBack
    return this
        .graphicsLayer { scaleX = sc; scaleY = sc }
        .semantics(mergeDescendants = true) {
            role = Role.Button
            if (label != null) contentDescription = label
            if (state != null) stateDescription = state
        }
        .clickable(interactionSource = src, indication = null) { click(); onClick() }
}

/**
 * Tata letak berkendara v1.3 / v1.3.1 (pratinjau docs/preview/v13_*):
 *   tengah atas = angka kecepatan melayang (bergulir halus) + rambu batas; status teknis hanya bila bermasalah ·
 *   kiri atas = kartu belokan biru · tag jarak di atas mobil depan · tepi area 3D menyala saat FCW/LDW ·
 *   bawah = dock mengambang (label tampil 4 s pertama) · ⋯ = lembar menu (terkunci saat berkendara) ·
 *   gestur di area 3D: ketuk 2× = ganti tampak, geser ke atas = navigasi, tahan = simpan kejadian.
 * [contentStartPadding] = lebar panel peta di kiri supaya HUD berada di area 3D.
 */
@Composable
fun HUDOverlay(
    state: HudState,
    actions: HudActions,
    modifier: Modifier = Modifier,
    contentStartPadding: Dp = 0.dp,
    compact: Boolean = false
) {
    val pal = animatedHudPalette(state.dayTheme)
    val alertActive = state.ldwState != 0 || state.fcwState == 2
    val blink: State<Float> = if (alertActive) rememberBlink() else SteadyAlpha
    if (compact) { CompactHud(state, pal, blink, actions, modifier); return }
    var menuOpen by remember { mutableStateOf(false) }
    var stepsOpen by remember { mutableStateOf(false) }
    var showLabels by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(4000); showLabels = false }
    val ready = isPipelineReady(state)
    var splashDone by rememberSaveable { mutableStateOf(ready) }
    LaunchedEffect(ready) { if (ready) splashDone = true }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(SPLASH_MAX_MS); splashDone = true }

    Box(modifier.fillMaxSize()) {
        // ---- scrim atas area 3D ----
        Box(Modifier.padding(start = contentStartPadding).fillMaxWidth().height(160.dp).background(scrimBrush(pal)))

        // ---- tag mobil depan (koordinat = pecahan seluruh view 3D) ----
        LeadTag(state, pal, small = false)

        BoxWithConstraints(Modifier.fillMaxSize().padding(start = contentStartPadding)) {
            val navMaxW = NavCardLayout.maxWidthDp(maxWidth.value).dp
            // ---- gestur area 3D (lapisan paling bawah: tombol di atasnya tetap menang) ----
            val viewNow by rememberUpdatedState(state.viewMode)
            GestureLayer(
                onTap = { if (menuOpen) menuOpen = false },
                onDoubleTap = { actions.onViewMode(if (viewNow == AppPrefs.VIEW_TOP) AppPrefs.VIEW_REAR else AppPrefs.VIEW_TOP) },
                onLongPress = actions.onSaveEvent,
                onSwipeUp = actions.onNavigate
            )

            // ---- tepi menyala: FCW (semua sisi) / LDW (sisi lajur) ----
            AlertEdges(state, blink, edge = 56.dp)

            // ---- Kiri atas: kartu belokan / daftar belokan ----
            // v1.5: digambar SEBELUM blok tengah → banner FCW (tr("BRAKE!", "REM!") / tr("KEEP DISTANCE", "JAGA JARAK")) selalu di atas kartu
            // (v1.4: kartu yang lebih lebar menutupi sebagian banner).
            val nav = state.nav
            val canList = nav != null && nav.upcoming.isNotEmpty()
            LaunchedEffect(stepsOpen) { if (stepsOpen) { kotlinx.coroutines.delay(STEPS_AUTO_CLOSE_MS); stepsOpen = false } }
            if (nav != null) {
                // v1.9: peringatan asisten saat navigasi = kartu kedua tepat di bawah kartu belokan, selebar kartu itu
                // (sumbu tengah kecepatan tetap bersih, tidak ada banner yang menimpa kartu).
                CardStack(Modifier.align(Alignment.TopStart).padding(start = 16.dp, top = 16.dp), gap = 10.dp) {
                    if (stepsOpen && canList) {
                        StepList(nav, pal, onClose = { stepsOpen = false }, onStop = { stepsOpen = false; actions.onStopNav() },
                            maxWidth = navMaxW)
                    } else {
                        NavCard(nav, pal, maxWidth = navMaxW, onClick = if (canList) ({ stepsOpen = true }) else null)
                    }
                    AlertCard(state, pal)
                }
            }

            // ---- v1.5 (G3): jam kanan atas (status bar Android disembunyikan di layar penuh); di bawah PiP kamera ----
            val pipBottom = if (state.showCamera)
                PipLayout.compute(maxWidth.value + contentStartPadding.value, maxHeight.value, contentStartPadding.value).bottom + 6f
            else 0f
            HudClock(pal, state.weatherLabel, Modifier.align(Alignment.TopEnd).padding(end = 24.dp, top = (16f + pipBottom).dp))

            // ---- Tengah atas: kecepatan + rambu + status bermasalah + FCW / info ----
            Column(
                Modifier.align(Alignment.TopCenter).padding(top = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box {
                    SpeedFloating(state, pal, Modifier.align(Alignment.Center), compact = false)
                    if (state.assist.limitKmh > 0) {
                        LimitSign(state.assist.limitKmh, state.assist.overspeed, 56.dp,
                            Modifier.align(Alignment.CenterEnd).offset(x = 80.dp))
                    }
                }
                ProblemChips(state, pal)
                FcwBanner(state, blink, Modifier.padding(top = 6.dp), compact = false)
                // saat navigasi banner tampil sebagai AlertCard di bawah kartu belokan
                if (nav == null) InfoBanner(state, pal, compact = false, modifier = Modifier.padding(top = 6.dp))
            }

            // ---- Bawah: dock mengambang ----
            Dock(state, pal, actions, menuOpen, showLabels, onMenu = { menuOpen = !menuOpen }, hideEnd = stepsOpen,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))

            // ---- Lembar menu ⋯ ----
            AnimatedVisibility(
                visible = menuOpen,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 104.dp),
                enter = slideInVertically(tween(220)) { it / 3 } + fadeIn(tween(220)),
                exit = slideOutVertically(tween(160)) { it / 3 } + fadeOut(tween(160))
            ) {
                MenuSheet(state, pal, actions, onClose = { menuOpen = false })
            }
        }

        // ---- Layar pembuka (sekali per proses; hilang saat kamera/DEMO siap, diketuk, atau 30 s) ----
        AnimatedVisibility(visible = !splashDone, enter = fadeIn(snap()), exit = fadeOut(tween(600))) {
            Splash(state, pal, onSkip = { splashDone = true })
        }
    }
}

private const val SPLASH_MAX_MS = 30_000L
/** v1.5 (G1): daftar belokan menutup sendiri (kembali ke kartu ringkas). */
private const val STEPS_AUTO_CLOSE_MS = 15_000L

/** v1.5 (G4): pil info di atas dock (mis. "Pengaturan dijeda saat berkendara"). */
@Composable
fun PausedPill(title: String, sub: String, pal: HudPalette, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier
            .shadow(10.dp, shape, ambientColor = Color(0x40000000), spotColor = Color(0x55000000))
            .background(pal.card, shape)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(Modifier.size(24.dp)) { drawHudIcon(HudIcon.MORE, pal.dim) }
        Column(Modifier.padding(start = 14.dp)) {
            Text(title, color = pal.text, fontSize = HudType.Body, fontWeight = FontWeight.Bold)
            Text(sub, color = pal.dim, fontSize = HudType.Caption)
        }
    }
}

/** v1.5 (G3): jam "HH.mm", diperbarui tepat di pergantian menit. */
@Composable
private fun HudClock(pal: HudPalette, weather: String, modifier: Modifier) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(60_000L - System.currentTimeMillis() % 60_000L + 50L)
            now = System.currentTimeMillis()
        }
    }
    // v1.7: label hujan di bawah jam (tanpa glyph cuaca: tidak ada di semua font ROM)
    Column(modifier, horizontalAlignment = Alignment.End) {
        Text(ClockText.format(now), color = pal.text, fontSize = HudType.Title, fontWeight = FontWeight.Bold, style = HudNumberStyle)
        if (weather.isNotEmpty()) Text(weather, color = pal.dim, fontSize = HudType.Caption, fontWeight = FontWeight.SemiBold)
    }
}


private fun isPipelineReady(s: HudState): Boolean =
    s.cameraStatus == FVisionCamera.Status.STREAMING || s.demoMode || s.replayInfo.isNotEmpty()

private fun scrimBrush(pal: HudPalette, strong: Float = 1f): Brush = Brush.verticalGradient(
    0f to pal.scrim.copy(alpha = pal.scrim.alpha * strong),
    0.45f to pal.scrim.copy(alpha = pal.scrim.alpha * 0.4f * strong),
    1f to Color.Transparent
)

/** Lapisan gestur penuh. Geser ke atas ≥ 90 dp = [onSwipeUp]. */
@Composable
private fun GestureLayer(
    onTap: () -> Unit,
    onDoubleTap: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    onSwipeUp: (() -> Unit)? = null
) {
    val tap by rememberUpdatedState(onTap)
    val dbl by rememberUpdatedState(onDoubleTap)
    val lp by rememberUpdatedState(onLongPress)
    val up by rememberUpdatedState(onSwipeUp)
    val click = rememberClickSound()
    val threshold = with(LocalDensity.current) { 90.dp.toPx() }
    val dblCb: ((Offset) -> Unit)? = if (onDoubleTap != null) ({ _ -> click(); dbl?.invoke() }) else null
    val lpCb: ((Offset) -> Unit)? = if (onLongPress != null) ({ _ -> click(); lp?.invoke() }) else null
    var m: Modifier = Modifier
        .fillMaxSize()
        .pointerInput(Unit) {
            detectTapGestures(onTap = { tap() }, onDoubleTap = dblCb, onLongPress = lpCb)
        }
    if (onSwipeUp != null) {
        m = m.pointerInput(Unit) {
            var acc = 0f
            detectVerticalDragGestures(
                onDragStart = { acc = 0f },
                onDragEnd = { if (acc < -threshold) { click(); up?.invoke() } }
            ) { change, dy -> acc += dy; change.consume() }
        }
    }
    Box(m)
}

/**
 * v1.1 mode kartu homescreen — gaya v1.3: kecepatan melayang + rambu kiri atas, kartu belokan mini di tengah atas
 * (atau di samping kecepatan bila sempit), ⛶ kaca kanan atas, tag mobil depan kecil, tepi kartu menyala saat
 * FCW/LDW. v1.3.1: ketuk di mana saja = layar penuh.
 */
@Composable
private fun CompactHud(state: HudState, pal: HudPalette, blink: State<Float>, actions: HudActions, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth >= 560.dp
        GestureLayer(onTap = actions.onFullscreen)
        Box(Modifier.fillMaxWidth().height(90.dp).background(scrimBrush(pal, 0.9f)))
        AlertEdges(state, blink, edge = 28.dp)

        LeadTag(state, pal, small = true)

        Row(
            Modifier.align(Alignment.TopStart).padding(start = 16.dp, top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SpeedFloating(state, pal, compact = true)
            if (state.assist.limitKmh > 0) LimitSign(state.assist.limitKmh, state.assist.overspeed, 38.dp)
            val pc = problemColor(state)
            if (pc != null) Box(Modifier.size(10.dp).background(pc, CircleShape))
            if (!wide) state.nav?.let { NavCard(it, pal, mini = true) }
        }
        if (wide) state.nav?.let { NavCard(it, pal, Modifier.align(Alignment.TopCenter).padding(top = 8.dp), mini = true) }
        if (state.assist.recording) RecDot(pal, Modifier.align(Alignment.TopEnd).padding(top = 64.dp, end = 12.dp))

        GlassIconButton(HudIcon.FULLSCREEN, pal, 44.dp, Modifier.align(Alignment.TopEnd).padding(12.dp),
            tr("Full screen", "Layar penuh"), actions.onFullscreen)

        FcwBanner(state, blink, Modifier.align(Alignment.Center), compact = true)
        InfoBanner(state, pal, compact = true, modifier = Modifier.align(Alignment.Center))
    }
}

/**
 * v1.3.1: tepi area menyala — FCW kritis = merah berkedip di keempat sisi, FCW waspada = kuning tipis tetap,
 * LDW = merah berkedip di sisi lajur yang dilanggar (garis lajurnya juga berkedip di 3D).
 */
@Composable
private fun AlertEdges(state: HudState, blink: State<Float>, edge: Dp) {
    val fcw = state.fcwState
    val ldwL = state.ldwState == 1 || state.ldwState == 3
    val ldwR = state.ldwState == 2 || state.ldwState == 3
    if (fcw == 0 && !ldwL && !ldwR) return
    Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = if (fcw == 1) 1f else blink.value }) {
        val w = edge.toPx()
        if (fcw > 0) {
            val c = if (fcw == 2) HudRed else HudAmber.copy(alpha = 0.6f)
            edgeFrame(c, w)
        } else {
            if (ldwL) edgeLeft(HudRed, w * 1.4f)
            if (ldwR) edgeRight(HudRed, w * 1.4f)
        }
    }
}

private fun DrawScope.edgeLeft(c: Color, w: Float) =
    drawRect(Brush.horizontalGradient(listOf(c, Color.Transparent), startX = 0f, endX = w), size = Size(w, size.height))
private fun DrawScope.edgeRight(c: Color, w: Float) =
    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, c), startX = size.width - w, endX = size.width),
        topLeft = Offset(size.width - w, 0f), size = Size(w, size.height))
/**
 * v1.9.2: bingkai cahaya di keempat sisi tanpa sudut bertumpuk. Pita sisi hanya di antara sudut; tiap sudut w×w diisi
 * gradasi melingkar berpusat di titik dalam (w, w) dengan radius w → di garis batas sudut/pita intensitasnya sama
 * persis (1 − jarak/w), jadi cahaya membelok mulus mengikuti sudut, tidak ada kotak lebih terang di pojok.
 */
private fun DrawScope.edgeFrame(c: Color, w0: Float) {
    val wd = size.width; val ht = size.height
    val w = minOf(w0, wd / 2f, ht / 2f)
    val t = Color.Transparent
    // sisi
    drawRect(Brush.horizontalGradient(listOf(c, t), startX = 0f, endX = w),
        topLeft = Offset(0f, w), size = Size(w, ht - 2f * w))
    drawRect(Brush.horizontalGradient(listOf(t, c), startX = wd - w, endX = wd),
        topLeft = Offset(wd - w, w), size = Size(w, ht - 2f * w))
    drawRect(Brush.verticalGradient(listOf(c, t), startY = 0f, endY = w),
        topLeft = Offset(w, 0f), size = Size(wd - 2f * w, w))
    drawRect(Brush.verticalGradient(listOf(t, c), startY = ht - w, endY = ht),
        topLeft = Offset(w, ht - w), size = Size(wd - 2f * w, w))
    // sudut: pusat gradasi = titik dalam, transparan di pusat → warna penuh di radius w (dan lebih jauh, Clamp)
    val cs = Size(w, w)
    drawRect(Brush.radialGradient(listOf(t, c), center = Offset(w, w), radius = w), topLeft = Offset(0f, 0f), size = cs)
    drawRect(Brush.radialGradient(listOf(t, c), center = Offset(wd - w, w), radius = w), topLeft = Offset(wd - w, 0f), size = cs)
    drawRect(Brush.radialGradient(listOf(t, c), center = Offset(w, ht - w), radius = w), topLeft = Offset(0f, ht - w), size = cs)
    drawRect(Brush.radialGradient(listOf(t, c), center = Offset(wd - w, ht - w), radius = w),
        topLeft = Offset(wd - w, ht - w), size = cs)
}

/** v1.2: rambu batas kecepatan; v1.3.1: berdenyut pelan saat lewat batas. */
@Composable
private fun LimitSign(kmh: Int, over: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val pulse: State<Float> = if (over) rememberInfiniteTransition(label = "limit").animateFloat(
        1f, 1.1f, infiniteRepeatable(tween(500), RepeatMode.Reverse), label = "limitScale") else SteadyAlpha
    val ring by animateFloatAsState(if (over) 0.16f else 0.11f, tween(300), label = "ring")
    Box(
        modifier
            .graphicsLayer { scaleX = pulse.value; scaleY = pulse.value }
            .size(size)
            .shadow(4.dp, CircleShape)
            .background(Color.White, CircleShape)
            .border(size * ring, HudRed, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(kmh.toString(), color = Color.Black, fontWeight = FontWeight.ExtraBold, style = HudNumberStyle,
            fontSize = (size.value * if (kmh >= 100) 0.30f else 0.38f).sp)
    }
}

/** v1.9: warna aksen banner asisten per jenis. */
private fun bannerAccent(kind: Int): Color = when (kind) {
    AssistState.BANNER_LEAD, AssistState.BANNER_LIGHT -> HudGreen
    AssistState.BANNER_REST, AssistState.BANNER_CAMERA, AssistState.BANNER_ENGINE -> HudAmber
    else -> HudBlue
}

/** v1.2: banner info asisten (mobil depan jalan / istirahat / kejadian disimpan); v1.3.1: pudar masuk/keluar. */
@Composable
private fun InfoBanner(state: HudState, pal: HudPalette, compact: Boolean, modifier: Modifier) {
    val a = state.assist
    val visible = a.banner.isNotEmpty() && state.fcwState == 0
    val last = remember { arrayOf<Any>("", 0) }
    if (visible) { last[0] = a.banner; last[1] = a.bannerKind }
    AnimatedVisibility(visible, modifier, enter = fadeIn(tween(200)) + scaleIn(tween(200), 0.92f),
        exit = fadeOut(tween(250))) {
        val accent = bannerAccent(last[1] as Int)
        Row(
            Modifier
                .shadow(6.dp, RoundedCornerShape(16.dp))
                .background(pal.card, RoundedCornerShape(16.dp))
                .border(2.dp, accent, RoundedCornerShape(16.dp))
                .padding(horizontal = if (compact) 12.dp else 20.dp, vertical = if (compact) 6.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(if (compact) 10.dp else 14.dp).background(accent, CircleShape))
            Text(last[0] as String, color = pal.text, fontSize = if (compact) HudType.Body else HudType.H4, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 10.dp))
        }
    }
}

/**
 * v1.9: kartu belokan + kartu di bawahnya. Anak pertama menentukan lebar; anak berikutnya diukur PERSIS selebar
 * itu (bukan selebar teksnya sendiri), jadi kartu peringatan selalu sejajar dengan kartu belokan.
 */
@Composable
private fun CardStack(modifier: Modifier, gap: Dp, content: @Composable () -> Unit) {
    Layout(content, modifier) { ms, c ->
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val first = ms.first().measure(loose)
        val rest = ms.drop(1).map { it.measure(Constraints.fixedWidth(first.width).copy(maxHeight = loose.maxHeight)) }
        val g = gap.roundToPx()
        val h = first.height + rest.sumOf { if (it.height > 0) it.height + g else 0 }
        layout(first.width, h) {
            first.place(0, 0)
            var y = first.height
            for (p in rest) if (p.height > 0) { y += g; p.place(0, y); y += p.height }
        }
    }
}

/**
 * v1.9: peringatan asisten saat navigasi — kartu sewarna kartu belokan, ikon bulat ber-tint di kolom ikon manuver
 * (56 dp) dan teks di kolom teks, maks 2 baris seimbang. Sudut 20 dp sama dengan kartu belokan.
 */
@Composable
private fun AlertCard(state: HudState, pal: HudPalette) {
    val a = state.assist
    val visible = a.banner.isNotEmpty() && state.fcwState == 0
    val last = remember { arrayOf<Any>("", 0) }
    if (visible) { last[0] = a.banner; last[1] = a.bannerKind }
    AnimatedVisibility(visible, enter = fadeIn(tween(200)) + slideInVertically(tween(220)) { -it / 4 },
        exit = fadeOut(tween(150))) {
        val accent = bannerAccent(last[1] as Int)
        val shape = RoundedCornerShape(20.dp)
        Row(
            Modifier
                .fillMaxWidth()
                .shadow(6.dp, shape, ambientColor = Color(0x55000000), spotColor = Color(0x66000000))
                .background(pal.card, shape)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.width(56.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(40.dp).background(accent.copy(alpha = 0.18f), CircleShape), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(16.dp).background(accent, CircleShape))
                }
            }
            Text(last[0] as String, color = pal.text, fontSize = HudType.Title, fontWeight = FontWeight.SemiBold,
                lineHeight = 24.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = TextStyle(lineBreak = LineBreak.Heading),
                modifier = Modifier.padding(start = 14.dp))
        }
    }
}

@Composable
private fun RecDot(pal: HudPalette, modifier: Modifier) {
    Row(
        modifier.background(pal.card, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(10.dp).background(HudRed, CircleShape))
        Text("REC", color = pal.text, fontSize = HudType.Caption, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp))
    }
}

/**
 * v1.3: angka kecepatan besar tanpa kartu + glow. v1.3.1: angka "bergulir" (dianimasikan 280 ms antar update) dan
 * warna merah lewat batas dipudarkan.
 */
@Composable
private fun SpeedFloating(state: HudState, pal: HudPalette, modifier: Modifier = Modifier, compact: Boolean) {
    val v by animateFloatAsState(state.speedKmh.coerceAtLeast(0f), tween(280, easing = LinearEasing), label = "speed")
    val col by animateColorAsState(if (state.assist.overspeed) HudRed else pal.text, tween(300), label = "speedCol")
    if (compact) {
        Row(modifier, verticalAlignment = Alignment.Bottom) {
            Text(v.roundToInt().toString(), color = col, fontSize = HudType.H1, lineHeight = 46.sp, fontFamily = SpeedFont,
                style = HudNumberStyle.copy(shadow = Shadow(pal.speedGlow, Offset(0f, 2f), 12f)))
            Text("km/h", color = pal.dim, fontSize = HudType.Caption, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        }
    } else {
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(v.roundToInt().toString(), color = col, fontSize = 84.sp, lineHeight = 84.sp, fontFamily = SpeedFont,
                style = HudNumberStyle.copy(shadow = Shadow(pal.speedGlow, Offset(0f, 3f), 18f)))
            Text("km/h", color = pal.dim, fontSize = HudType.Body, fontWeight = FontWeight.Medium,
                modifier = Modifier.offset(y = (-6).dp))
        }
    }
}

/**
 * v1.3: titik status hanya untuk yang BERMASALAH. DEMO/REPLAY & REC tetap ditandai. v1.3.1: pudar masuk/keluar.
 */
@Composable
private fun ProblemChips(state: HudState, pal: HudPalette) {
    val items = problems(state)
    val last = remember { mutableStateOf(items) }
    if (items.isNotEmpty()) last.value = items
    AnimatedVisibility(items.isNotEmpty(), enter = fadeIn(tween(250)) + expandVertically(), exit = fadeOut(tween(250)) + shrinkVertically()) {
        Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((label, color) in last.value) {
                Row(
                    Modifier.background(pal.card, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(8.dp).background(color, CircleShape))
                    Text(label, color = pal.text, fontSize = HudType.Caption, fontWeight = FontWeight.Medium, style = HudNumberStyle,
                        modifier = Modifier.padding(start = 5.dp))
                }
            }
        }
    }
}

private fun problems(s: HudState): List<Pair<String, Color>> {
    val out = ArrayList<Pair<String, Color>>(6)
    if (s.demoMode) out += "DEMO" to HudBlue
    else if (s.replayInfo.isNotEmpty()) out += "REPLAY" to HudBlue
    // ADAS Mobile: tanpa pustaka vendor, lajur berasal dari LaneDetector sendiri → bukan masalah
    if (s.adasEnabled && s.adasState != AdasEngine.State.READY && !com.customadas.BuildConfig.PHONE) out += "ADAS" to adasColor(s)
    if (!s.demoMode && s.replayInfo.isEmpty() && s.cameraStatus != FVisionCamera.Status.STREAMING) out += tr("Camera", "Kamera") to cameraColor(s)
    if (s.assist.cameraDark) out += tr("Too dark", "Terlalu gelap") to HudAmber
    if (!s.demoMode && s.replayInfo.isEmpty() && s.speedSource != "OBD" && !s.gpsFix) out += "GPS" to HudAmber
    if (s.thermalLevel != ThermalMonitor.Level.NORMAL) {
        out += (if (s.tempC.isNaN()) tr("Hot", "Panas") else String.format(Locale.US, "%.0f°C", s.tempC)) to thermalColor(s)
    }
    if (s.assist.recording) out += "REC" to HudRed
    return out
}

/** Warna masalah terparah (mode kartu: satu titik), null = normal. */
private fun problemColor(s: HudState): Color? {
    val p = problems(s)
    if (p.isEmpty()) return null
    return if (p.any { it.second == HudRed }) HudRed else if (p.any { it.second == HudAmber }) HudAmber else HudBlue
}

/**
 * v1.3: tag jarak + kecepatan relatif melayang di atas mobil depan (posisi layar dari renderer, dianimasikan
 * 120 ms antar update HUD 10 Hz). Disembunyikan saat FCW (tepi & banner yang bicara). v1.3.1: pudar masuk/keluar.
 */
@Composable
private fun LeadTag(state: HudState, pal: HudPalette, small: Boolean) {
    val show = state.leadDistanceM > 0f && !state.leadFx.isNaN() && !state.leadFy.isNaN() && state.fcwState == 0
    val last = remember { floatArrayOf(0.5f, 0.5f, 0f, 0f) }
    val wasShown = remember { booleanArrayOf(false) }
    if (show) { last[0] = state.leadFx; last[1] = state.leadFy; last[2] = state.leadDistanceM; last[3] = state.leadRelSpeedKmh }
    val follow = wasShown[0]
    wasShown[0] = show
    val fx by animateFloatAsState(last[0], if (follow) tween(120, easing = LinearEasing) else snap(), label = "leadFx")
    val fy by animateFloatAsState(last[1], if (follow) tween(120, easing = LinearEasing) else snap(), label = "leadFy")
    val gap = with(LocalDensity.current) { 4.dp.roundToPx() }
    AnimatedVisibility(
        visible = show,
        modifier = Modifier.layout { m, c ->
            val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
            layout(c.maxWidth, c.maxHeight) {
                p.place((fx * c.maxWidth - p.width / 2f).roundToInt(), (fy * c.maxHeight - p.height - gap).roundToInt())
            }
        },
        enter = fadeIn(tween(200)) + scaleIn(tween(200), 0.9f),
        exit = fadeOut(tween(200))
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val shape = RoundedCornerShape(if (small) 10.dp else 12.dp)
            Column(
                Modifier.shadow(4.dp, shape).background(pal.card, shape)
                    .padding(horizontal = if (small) 8.dp else 10.dp, vertical = if (small) 2.dp else 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(String.format(Locale.US, "%.0f m", last[2]), color = pal.text,
                    fontSize = if (small) HudType.Body else HudType.Title, fontWeight = FontWeight.Bold, style = HudNumberStyle,
                    lineHeight = if (small) 18.sp else 20.sp)
                if (kotlin.math.abs(last[3]) >= 1f) {
                    Text(String.format(Locale.US, "%+.0f km/h", last[3]).replace('-', '−'), color = pal.dim,
                        fontSize = HudType.Caption, style = HudNumberStyle, lineHeight = 16.sp)
                }
            }
            Canvas(Modifier.size(width = 12.dp, height = 6.dp)) {
                drawPath(Path().apply { moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width / 2f, size.height); close() }, pal.card)
            }
        }
    }
}

private fun adasColor(s: HudState): Color = when {
    !s.adasEnabled -> HudDim
    s.adasState == AdasEngine.State.READY -> HudGreen
    s.adasState == AdasEngine.State.NOT_INITIALIZED -> HudAmber
    else -> HudRed
}

private fun cameraColor(s: HudState): Color = when {
    s.demoMode || s.replayInfo.isNotEmpty() -> HudBlue
    s.cameraStatus == FVisionCamera.Status.STREAMING -> HudGreen
    s.cameraStatus == FVisionCamera.Status.NOT_FOUND || s.cameraStatus == FVisionCamera.Status.OPEN_FAILED ||
        s.cameraStatus == FVisionCamera.Status.LIB_LOAD_FAILED -> HudRed
    else -> HudAmber
}

private fun thermalColor(s: HudState): Color = when (s.thermalLevel) {
    ThermalMonitor.Level.NORMAL -> HudGreen
    ThermalMonitor.Level.WARM -> HudAmber
    ThermalMonitor.Level.HOT, ThermalMonitor.Level.CRITICAL -> HudRed
}

/**
 * v1.3.1: banner FCW = SATU kata besar (terbaca < 1 s; angka jarak/TTC tidak). Kritis tr("BRAKE!", "REM!") merah berkedip,
 * waspada tr("KEEP DISTANCE", "JAGA JARAK") kuning. Pudar masuk/keluar.
 */
@Composable
private fun FcwBanner(state: HudState, blink: State<Float>, modifier: Modifier, compact: Boolean) {
    val last = remember { intArrayOf(1) }
    if (state.fcwState != 0) last[0] = state.fcwState
    AnimatedVisibility(state.fcwState != 0, modifier, enter = fadeIn(tween(120)) + scaleIn(tween(120), 0.85f),
        exit = fadeOut(tween(300))) {
        val crit = last[0] == 2
        Box(
            Modifier
                .graphicsLayer { alpha = if (crit) blink.value.coerceAtLeast(0.6f) else 1f }
                .shadow(8.dp, RoundedCornerShape(18.dp))
                .background(if (crit) HudRed else HudAmber, RoundedCornerShape(18.dp))
                .padding(horizontal = if (compact) 18.dp else 32.dp, vertical = if (compact) 4.dp else 8.dp)
        ) {
            Text(if (crit) tr("BRAKE!", "REM!") else tr("KEEP DISTANCE", "JAGA JARAK"), color = if (crit) Color.White else Color.Black,
                fontSize = if (crit) (if (compact) HudType.H3 else HudType.H1) else (if (compact) HudType.Title else HudType.H3),
                fontWeight = FontWeight.Black)
        }
    }
}

/** v1.3: dock bawah mengambang — info rute (bila navigasi) + tombol ikon bulat; v1.3.1: label 4 s pertama. */
@Composable
private fun Dock(state: HudState, pal: HudPalette, actions: HudActions, menuOpen: Boolean, showLabels: Boolean,
                 onMenu: () -> Unit, modifier: Modifier, hideEnd: Boolean = false) {
    val shape = RoundedCornerShape(36.dp)
    Row(
        modifier
            .shadow(10.dp, shape, ambientColor = Color(0x40000000), spotColor = Color(0x55000000))
            .background(pal.card, shape)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val nav = state.nav
        var info = false
        if (nav != null && nav.routeActive) {
            DockStat(formatEta(nav.etaEpochMs), tr("arrive", "tiba"), pal)
            DockStat(formatDistance(nav.remainingM), tr("left", "sisa"), pal)
            if (nav.etaEpochMs > 0L) {
                val min = ((nav.etaEpochMs - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0L)
                DockStat(tr("$min min", "$min mnt"), tr("to go", "lagi"), pal)
            }
            info = true
        } else if (nav != null && nav.etaText.isNotEmpty()) {
            DockStat(nav.etaText.substringBefore('·').trim().take(10), "ETA", pal)
            info = true
        }
        if (nav != null && !hideEnd) EndNavPill(actions.onStopNav)   // v1.5: daftar belokan punya Akhiri sendiri
        if (info || nav != null) Box(Modifier.padding(horizontal = 2.dp).width(1.dp).height(36.dp).background(pal.cardBorder))
        Row(Modifier.background(pal.segment, RoundedCornerShape(30.dp)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            DockButton(HudIcon.VIEW_REAR, tr("Rear", "Belakang"), state.viewMode == AppPrefs.VIEW_REAR, showLabels, pal, 52.dp, Color.Transparent) { actions.onViewMode(AppPrefs.VIEW_REAR) }
            DockButton(HudIcon.VIEW_TOP, tr("Top", "Atas"), state.viewMode == AppPrefs.VIEW_TOP, showLabels, pal, 52.dp, Color.Transparent) { actions.onViewMode(AppPrefs.VIEW_TOP) }
        }
        DockButton(HudIcon.NAVIGATE, tr("Navigate", "Navigasi"), state.nav != null, showLabels, pal, 60.dp, pal.segment, actions.onNavigate)
        DockButton(HudIcon.CAMERA, tr("Camera", "Kamera"), state.showCamera, showLabels, pal, 60.dp, pal.segment, actions.onToggleCamera)
        if (!state.mapVisible) DockButton(HudIcon.MAP, tr("Map", "Peta"), false, showLabels, pal, 60.dp, pal.segment, actions.onToggleMap)
        DockButton(HudIcon.MORE, "Menu", menuOpen, showLabels, pal, 60.dp, pal.segment, onMenu)
    }
}

/**
 * v1.4 (F5, pola Figma "End Trip"): akhiri navigasi langsung dari dock. Ketuk pertama → tr("Sure?", "Yakin?") (3 s),
 * ketuk kedua → [onStop]. Dua ketukan mencegah rute terhapus karena tersenggol saat berkendara.
 */
@Composable
internal fun EndNavPill(onStop: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(confirm) { if (confirm) { kotlinx.coroutines.delay(EndNav.CONFIRM_MS); confirm = false } }
    val bg by animateColorAsState(if (confirm) EndNav.RED else EndNav.RED_SOFT, tween(150), label = "endBg")
    val fg = if (confirm) Color.White else EndNav.RED
    Row(
        Modifier
            .height(48.dp)
            .pressable { if (confirm) { confirm = false; onStop() } else confirm = true }
            .background(bg, RoundedCornerShape(24.dp))
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(Modifier.size(16.dp)) { drawHudIcon(HudIcon.CLOSE, fg) }
        Text(if (confirm) tr("Sure?", "Yakin?") else tr("End", "Akhiri"), color = fg, fontSize = HudType.Body, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 8.dp))
    }
}

object EndNav {
    const val CONFIRM_MS = 3000L
    val RED = Color(0xFFE5484D)
    val RED_SOFT = Color(0x26E5484D)
}

@Composable
private fun DockStat(value: String, label: String, pal: HudPalette) {
    Column(Modifier.widthIn(min = 56.dp).padding(horizontal = 8.dp)) {
        Text(value, color = pal.text, fontSize = HudType.H4, fontWeight = FontWeight.Bold, style = HudNumberStyle, lineHeight = 24.sp)
        Text(label, color = pal.dim, fontSize = HudType.Caption, lineHeight = 16.sp)
    }
}

/** Tombol ikon bulat; aktif = isi aksen + ikon putih; label di bawah ikon saat [showLabel]. */
@Composable
private fun DockButton(icon: HudIcon, label: String, active: Boolean, showLabel: Boolean, pal: HudPalette, size: Dp,
                       idle: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(size)
                .pressable(label, if (active) tr("on", "aktif") else null, onClick)
                .background(if (active) pal.accent else idle, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            val c = if (active) Color.White else pal.text
            Canvas(Modifier.size(size * 0.42f)) { drawHudIcon(icon, c) }
        }
        AnimatedVisibility(showLabel, enter = fadeIn() + expandVertically(), exit = fadeOut(tween(400)) + shrinkVertically(tween(400))) {
            Text(label, color = pal.dim, fontSize = HudType.Caption, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** Tombol ikon kaca (mode kartu: ⛶). */
@Composable
private fun GlassIconButton(icon: HudIcon, pal: HudPalette, size: Dp, modifier: Modifier, label: String, onClick: () -> Unit) {
    Box(
        modifier
            .size(size)
            .pressable(label, onClick = onClick)
            .shadow(4.dp, CircleShape)
            .background(pal.card, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(size * 0.45f)) { drawHudIcon(icon, pal.text) }
    }
}

/**
 * v1.9 (audit): sakelar menu — status ditulis ("Nyala"/"Mati") + titik, bukan hanya warna isi (WCAG 1.4.1);
 * lebar sama dengan [SheetTile] supaya grid menu rapi.
 */
@Composable
private fun ToggleTile(label: String, on: Boolean, pal: HudPalette, onClick: () -> Unit) {
    val stateText = if (on) tr("On", "Nyala") else tr("Off", "Mati")
    Row(
        Modifier
            .width(200.dp)
            .height(64.dp)
            .pressable(label, stateText, onClick)
            .background(pal.segment, RoundedCornerShape(20.dp))
            .padding(start = 16.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = pal.text, fontSize = HudType.Title, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Row(
            Modifier
                .height(36.dp)
                .background(if (on) pal.accent else Color.Transparent, RoundedCornerShape(18.dp))
                .border(1.5.dp, if (on) pal.accent else pal.dim.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(8.dp).background(if (on) Color.White else pal.dim, CircleShape))
            Text(stateText, color = if (on) Color.White else pal.dim, fontSize = HudType.Caption, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 6.dp))
        }
    }
}

/**
 * v1.3.1: lembar menu (naik dari dock). Saat berkendara (> [DRIVE_LOCK_KMH]) hanya tombol besar yang aman
 * (Simpan kejadian, DEMO bila sedang aktif); Pengaturan, sakelar YOLO/ADAS/Peta & Diagnostik hanya saat berhenti.
 */
@Composable
private fun MenuSheet(state: HudState, pal: HudPalette, actions: HudActions, onClose: () -> Unit) {
    val driving = state.speedKmh > DRIVE_LOCK_KMH
    var diag by remember { mutableStateOf(false) }
    Column(
        Modifier
            .widthIn(max = 680.dp)
            .shadow(16.dp, RoundedCornerShape(28.dp))
            .background(pal.card, RoundedCornerShape(28.dp))
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(Modifier.align(Alignment.CenterHorizontally).size(width = 44.dp, height = 5.dp)
            .background(pal.dim.copy(alpha = 0.4f), RoundedCornerShape(3.dp)))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SheetTile(tr("Save event", "Simpan kejadian"), tr("Before & after now", "Sebelum & sesudah ini"), state.assist.recording, pal) { actions.onSaveEvent(); onClose() }
            if (!driving || state.demoMode) {
                SheetTile(if (state.demoMode) tr("DEMO on", "DEMO aktif") else "DEMO", if (state.demoMode) tr("tap to turn off", "ketuk untuk mematikan") else tr("30-second scenario", "skenario 30 detik"),
                    state.demoMode, pal, actions.onToggleDemo)
            }
            if (!driving) SheetTile(tr("Settings", "Pengaturan"), tr("calibration & options", "kalibrasi & opsi"), false, pal) { onClose(); actions.onSettings() }
        }
        if (driving) {
            Text(tr("Full menu is available when the car is stopped", "Menu lengkap tersedia saat mobil berhenti"), color = pal.dim, fontSize = HudType.Body)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ToggleTile("YOLO", state.yoloEnabled, pal, actions.onToggleYolo)
                ToggleTile("ADAS", state.adasEnabled, pal, actions.onToggleAdas)
                ToggleTile(tr("Map", "Peta"), state.mapVisible, pal, actions.onToggleMap)
            }
        }
        val a = state.assist
        if (a.tripKm >= 0f) Text(
            fmt(tr("This trip: %.1f km · %d min driving", "Perjalanan ini: %.1f km · menyetir %d mnt"), a.tripKm, a.tripMin),
            color = pal.dim, fontSize = HudType.Body
        )
        if (!driving) {
            Text(if (diag) tr("Hide diagnostics", "Sembunyikan diagnostik") else tr("Diagnostics ›", "Diagnostik ›"), color = pal.text, fontSize = HudType.Body, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.pressable { diag = !diag }.padding(vertical = 6.dp))
            AnimatedVisibility(diag) { StatusPanel(state, Modifier) }
        }
    }
}

@Composable
private fun SheetTile(title: String, sub: String, active: Boolean, pal: HudPalette, onClick: () -> Unit) {
    Column(
        Modifier
            .width(200.dp)
            .height(92.dp)
            .pressable(onClick = onClick)
            .background(if (active) pal.accent else pal.segment, RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, color = if (active) Color.White else pal.text, fontSize = HudType.Title, fontWeight = FontWeight.Bold)
        Text(sub, color = if (active) Color(0xD9FFFFFF) else pal.dim, fontSize = HudType.Caption)
    }
}

/**
 * v1.3.1: layar pembuka saat app baru dibuka & kamera/YOLO belum siap — mobil ego (tampak atas) berputar pelan +
 * status persiapan. Ketuk untuk lewati.
 */
@Composable
private fun Splash(state: HudState, pal: HudPalette, onSkip: () -> Unit) {
    val rot by rememberInfiniteTransition(label = "splash").animateFloat(
        0f, 360f, infiniteRepeatable(tween(6000, easing = LinearEasing)), label = "splashRot")
    val skip by rememberUpdatedState(onSkip)
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(pal.scrim.copy(alpha = 1f), pal.segment)))
            .pointerInput(Unit) { detectTapGestures { skip() } },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Canvas(Modifier.size(160.dp).graphicsLayer { rotationZ = rot }) { drawEgoTop(pal) }
            Text(com.customadas.BuildConfig.APP_NAME, color = pal.text, fontSize = HudType.H2, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp))
            Text(splashStatus(state), color = pal.dim, fontSize = HudType.Title, modifier = Modifier.padding(top = 6.dp))
            Text(tr("Tap to skip", "Ketuk untuk lewati"), color = pal.dim.copy(alpha = 0.7f), fontSize = HudType.Caption, modifier = Modifier.padding(top = 28.dp))
        }
    }
}

private fun splashStatus(s: HudState): String = when {
    s.cameraStatus == FVisionCamera.Status.USB_PERMISSION -> s.cameraMessage.ifEmpty { tr("Allow USB access to the dashcam", "Izinkan akses USB dashcam") }
    s.cameraStatus == FVisionCamera.Status.NOT_FOUND -> tr("Dashcam not found — tap to continue", "Dashcam tidak ditemukan — ketuk untuk lanjut")
    s.cameraStatus == FVisionCamera.Status.OPEN_FAILED -> tr("Dashcam failed to open — retrying…", "Dashcam gagal dibuka — mencoba lagi…")
    s.cameraStatus == FVisionCamera.Status.LIB_LOAD_FAILED -> tr("Camera library failed to load", "Pustaka kamera gagal dimuat")
    s.yoloEnabled && s.yoloBackend == "NONE" -> tr("Preparing object detection (GPU)…", "Menyiapkan deteksi objek (GPU)…")
    s.adasState == AdasEngine.State.NOT_INITIALIZED -> tr("Preparing ADAS…", "Menyiapkan ADAS…")
    else -> tr("Preparing camera…", "Menyiapkan kamera…")
}

/** Mazda 2 putih tampak atas (sederhana) dengan bayangan lembut. */
private fun DrawScope.drawEgoTop(pal: HudPalette) {
    val w = size.width; val h = size.height
    val bw = w * 0.36f; val bh = h * 0.80f
    val x0 = (w - bw) / 2f; val y0 = (h - bh) / 2f
    drawOval(Color(0x33000000), Offset(x0 - bw * 0.15f, y0 - bh * 0.04f), Size(bw * 1.3f, bh * 1.08f))
    drawRoundRect(Color(0xFFF5F5F7), Offset(x0, y0), Size(bw, bh), CornerRadius(bw * 0.32f))
    drawRoundRect(Color(0xFF1C2128), Offset(x0 + bw * 0.12f, y0 + bh * 0.26f), Size(bw * 0.76f, bh * 0.15f), CornerRadius(bw * 0.12f))
    drawRoundRect(Color(0xFFE6E7EA), Offset(x0 + bw * 0.14f, y0 + bh * 0.42f), Size(bw * 0.72f, bh * 0.28f), CornerRadius(bw * 0.1f))
    drawRoundRect(Color(0xFF1C2128), Offset(x0 + bw * 0.16f, y0 + bh * 0.71f), Size(bw * 0.68f, bh * 0.09f), CornerRadius(bw * 0.08f))
    drawRect(Color(0xFFE02828), Offset(x0 + bw * 0.06f, y0 + bh * 0.95f), Size(bw * 0.22f, bh * 0.03f))
    drawRect(Color(0xFFE02828), Offset(x0 + bw * 0.72f, y0 + bh * 0.95f), Size(bw * 0.22f, bh * 0.03f))
    drawCircle(pal.accent, w * 0.03f, Offset(w / 2f, y0 - h * 0.05f))
}

@Composable
private fun StatusPanel(state: HudState, modifier: Modifier) {
    Column(
        modifier
            .widthIn(min = 230.dp)
            .background(HudPanel, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        val (licTxt, licColor) = when (state.adasState) {
            AdasEngine.State.READY -> tr("LICENSE OK (verify=1)", "LISENSI OK (verify=1)") to HudGreen
            AdasEngine.State.UNLICENSED -> tr("LICENSE REJECTED", "LISENSI DITOLAK") + " (verify=${state.verifyResult})" to HudRed
            AdasEngine.State.NO_LICENSE_DATA -> tr("LICENSE NOT SET", "LISENSI BELUM DISET") to HudRed
            AdasEngine.State.LIB_LOAD_FAILED ->
                if (com.customadas.BuildConfig.PHONE) tr("LANES: built-in detector", "LAJUR: detektor bawaan") to HudGreen
                else tr("libAdasLib FAILED TO LOAD", "libAdasLib GAGAL LOAD") to HudRed
            AdasEngine.State.INIT_FAILED -> tr("ADAS INIT FAILED", "ADAS INIT GAGAL") to HudRed
            AdasEngine.State.NOT_INITIALIZED -> tr("ADAS starting…", "ADAS memulai…") to HudAmber
        }
        StatusLine(licTxt, licColor)

        val (camTxt, camColor) = when (state.cameraStatus) {
            FVisionCamera.Status.STREAMING -> tr("CAMERA", "KAMERA") + String.format(Locale.US, " %.0f fps", state.cameraFps) to HudGreen
            FVisionCamera.Status.USB_PERMISSION -> tr("CAMERA: allow USB access", "KAMERA: izinkan akses USB") to HudAmber
            FVisionCamera.Status.SEARCHING, FVisionCamera.Status.IDLE -> tr("CAMERA searching…", "KAMERA mencari…") to HudAmber
            FVisionCamera.Status.NOT_FOUND -> tr("CAMERA not found", "KAMERA tidak ditemukan") to HudRed
            FVisionCamera.Status.OPEN_FAILED -> tr("CAMERA failed to open", "KAMERA gagal dibuka") to HudRed
            FVisionCamera.Status.LIB_LOAD_FAILED -> tr("libuvccamera FAILED TO LOAD", "libuvccamera GAGAL LOAD") to HudRed
            FVisionCamera.Status.STOPPED -> tr("CAMERA stopped", "KAMERA berhenti") to HudDim
        }
        when {
            state.demoMode -> StatusLine(tr("CAMERA (demo)", "KAMERA (demo)"), HudBlue)
            state.replayInfo.isNotEmpty() -> StatusLine("REPLAY ${state.replayInfo}", HudBlue)
            else -> StatusLine(camTxt, camColor)
        }

        StatusLine(
            String.format(Locale.US, "YOLO %s %.0f ms · %.0f fps · 1/%d", state.yoloBackend, state.yoloMs, state.yoloFps, state.yoloEvery),
            if (state.yoloBackend == "NONE") HudDim else HudWhite
        )
        StatusLine(String.format(Locale.US, "ADAS %.0f ms · %.0f fps", state.adasMs, state.adasFps), HudWhite)
        StatusLine(
            String.format(Locale.US, "Render %.0f · Pipe %.0f fps", state.renderFps, state.pipelineFps),
            HudWhite
        )

        val tempColor = when (state.thermalLevel) {
            ThermalMonitor.Level.NORMAL -> HudGreen
            ThermalMonitor.Level.WARM -> HudAmber
            ThermalMonitor.Level.HOT, ThermalMonitor.Level.CRITICAL -> HudRed
        }
        val tempTxt = tr("TEMP", "SUHU") + if (state.tempC.isNaN()) " -" else String.format(Locale.US, " %.0f°C", state.tempC)
        StatusLine("$tempTxt · ${state.thermalLevel}", tempColor)
        if (state.heatInfo.isNotEmpty()) StatusLine(state.heatInfo, HudWhite)
        if (state.recCount >= 0) {
            if (state.recError.isNotEmpty()) StatusLine("● REC ${state.recError}", HudRed)
            else StatusLine("● REC ${state.recCount} frame", HudRed)
        }
        if (state.sessionFrames >= 0) {
            StatusLine(tr("● SESSION ", "● SESI ") + "${state.sessionFrames} frame", HudRed)
        }
    }
}

@Composable
private fun StatusLine(text: String, color: Color) {
    Text(text, color = color, fontSize = HudType.Body, fontFamily = FontFamily.Monospace)
}

@Composable
fun HudButton(label: String, active: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .height(64.dp)
            .widthIn(min = 150.dp)
            .background(if (active) Color(0xCC1E4E7A) else HudPanel, RoundedCornerShape(14.dp))
            .border(2.dp, if (active) HudBlue else Color(0x55FFFFFF), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = HudWhite, fontSize = HudType.Title, fontWeight = FontWeight.Bold)
    }
}
