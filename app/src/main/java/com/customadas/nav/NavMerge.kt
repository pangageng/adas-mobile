package com.customadas.nav

import com.customadas.util.tr

import java.util.Locale
import kotlin.math.roundToInt

/** Hasil navigasi OSM bawaan per tick (sebelum digabung dengan sumber eksternal). */
data class InternalNav(
    val maneuver: Maneuver,
    val distToManeuverM: Float,
    val instruction: String,
    val roadName: String,
    val etaEpochMs: Long,
    val remainingM: Float,
    val offRoute: Boolean,
    val arrived: Boolean,
    val destination: String,
    val status: String,
    val then: NextStep? = null,
    val upcoming: List<UpcomingStep> = emptyList()
)

/**
 * Aturan penggabungan sumber (v1.0, murni & diuji):
 * - kartu belokan: eksternal (Google Maps/Waze) bila notifikasinya segar, selain itu OSM;
 * - ETA/sisa jarak: OSM bila rute aktif, selain itu teks ETA eksternal;
 * - garis rute: hanya OSM ([NavState.routeActive]).
 */
object NavMerge {
    const val EXTERNAL_FRESH_MS = 6000L

    /** Langkah ditampilkan sebagai baris "lalu …" hanya bila cukup dekat sesudah belokan berikutnya. */
    const val THEN_MAX_M = 3000f

    /**
     * v1.4 (F3): langkah sesudah langkah [k] di [route] (DEPART dilewati); null bila tidak ada atau lebih jauh dari
     * [THEN_MAX_M]. Judul = nama jalan ringkas, atau instruksi bila tanpa nama.
     */
    const val UPCOMING_MAX = 5

    /**
     * v1.5 (G1): langkah k, k+1, … (tanpa DEPART) maks [UPCOMING_MAX], jarak dari mobil = [distToStepM] + selisih
     * jarak-sepanjang-rute. Langkah terakhir (ARRIVE) bertajuk tr("Arrive at destination", "Tiba di tujuan").
     */
    fun upcoming(route: Route, k: Int, distToStepM: Float): List<UpcomingStep> {
        if (k < 0 || k >= route.steps.size) return emptyList()
        val base = route.steps[k].alongM
        val out = ArrayList<UpcomingStep>(UPCOMING_MAX)
        var j = k
        while (j < route.steps.size && out.size < UPCOMING_MAX) {
            val s = route.steps[j]
            if (s.maneuver != Maneuver.DEPART) {
                val d = distToStepM + (s.alongM - base).toFloat()
                if (s.maneuver == Maneuver.ARRIVE) {
                    out.add(UpcomingStep(s.maneuver, route.destName.ifEmpty { tr("Destination", "Tujuan") }, tr("Arrive at destination", "Tiba di tujuan"), d))
                } else {
                    out.add(UpcomingStep(s.maneuver, com.customadas.ui.NavText.title(s.instruction, s.name),
                        com.customadas.ui.NavText.subtitle(s.instruction, s.name), d))
                }
            }
            j++
        }
        return out
    }

    fun thenStep(route: Route, k: Int): NextStep? {
        if (k < 0) return null
        var j = k + 1
        while (j < route.steps.size && route.steps[j].maneuver == Maneuver.DEPART) j++
        if (j >= route.steps.size) return null
        val s = route.steps[j]
        val after = (s.alongM - route.steps[k].alongM).toFloat()
        if (after < 0f || after > THEN_MAX_M) return null
        val title = if (s.maneuver == Maneuver.ARRIVE) tr("arrive at destination", "tiba di tujuan") else com.customadas.ui.NavText.title(s.instruction, s.name)
        return NextStep(s.maneuver, title, after)
    }

    fun isFresh(ext: ExternalNav?, nowElapsedMs: Long) = ext != null && nowElapsedMs - ext.receivedMs < EXTERNAL_FRESH_MS

    fun merge(internal: InternalNav?, ext: ExternalNav?, diverged: Boolean): NavState? {
        if (ext != null) {
            return NavState(
                source = ext.source,
                maneuver = ext.maneuver,
                distToManeuverM = ext.distanceM,
                instruction = ext.instruction,
                roadName = ext.roadName,
                etaEpochMs = internal?.etaEpochMs ?: 0L,
                etaText = ext.etaText,
                remainingM = internal?.remainingM ?: Float.NaN,
                icon = ext.icon,
                routeActive = internal != null,
                offRoute = false,                 // keluar rute OSM tidak relevan: rute eksternal yang dipandu
                diverged = diverged && internal != null,
                arrived = internal?.arrived ?: false,
                destination = internal?.destination.orEmpty(),
                status = internal?.status.orEmpty()
            )
        }
        val i = internal ?: return null
        return NavState(
            source = NavSource.OSM,
            maneuver = i.maneuver,
            distToManeuverM = i.distToManeuverM,
            instruction = i.instruction,
            roadName = i.roadName,
            etaEpochMs = i.etaEpochMs,
            etaText = "",
            remainingM = i.remainingM,
            icon = null,
            routeActive = true,
            offRoute = i.offRoute,
            diverged = false,
            arrived = i.arrived,
            destination = i.destination,
            status = i.status,
            then = i.then,
            upcoming = i.upcoming
        )
    }

    /** Nama jalan dinormalisasi untuk perbandingan ("Jl. M.H. Thamrin" ≈ "jalan mh thamrin"). */
    fun normRoad(s: String): String {
        var r = s.lowercase(Locale.ROOT).replace(Regex("""[^\p{L}\p{N} ]"""), " ")
        r = r.replace(Regex("""\b(jl|jln|jalan|road|street|st)\b"""), " ")
        return r.replace(Regex("""\s+"""), "").trim()
    }

    fun sameRoad(a: String, b: String): Boolean {
        val x = normRoad(a); val y = normRoad(b)
        if (x.isEmpty() || y.isEmpty()) return true      // tidak bisa dibandingkan → anggap sama
        return x.contains(y) || y.contains(x)
    }

    /** Rute eksternal berbeda dari OSM bila nama jalan belokan berikutnya beda terus > [DIVERGE_MS]. */
    class Divergence {
        private var since = -1L
        fun update(internalRoad: String?, externalRoad: String?, nowMs: Long): Boolean {
            if (internalRoad == null || externalRoad == null || sameRoad(internalRoad, externalRoad)) { since = -1; return false }
            if (since < 0) since = nowMs
            return nowMs - since > DIVERGE_MS
        }
        fun reset() { since = -1 }
    }

    const val DIVERGE_MS = 30_000L
}

/**
 * Kapan suara navigasi berbicara (v1.0, murni): tahap 500 m (hanya ≥ 60 km/h), 200 m, 50 m, "sekarang"
 * (≤ max(25 m, 3 s perjalanan)). Tiap tahap sekali per langkah; bila beberapa terlewati sekaligus, hanya yang
 * terdekat yang diucapkan.
 */
class VoicePlanner {
    private var step = -1
    private var spoken = 0     // tahap tertinggi yang sudah diucapkan

    fun reset() { step = -1; spoken = 0 }

    /** @return tahap yang harus diucapkan sekarang (0 = diam, 1=500 m, 2=200 m, 3=50 m, 4=sekarang). */
    fun next(stepIdx: Int, distM: Float, speedKmh: Float): Int {
        if (stepIdx != step) { step = stepIdx; spoken = 0 }
        if (stepIdx < 0 || distM.isNaN()) return 0
        // Berdasar WAKTU, bukan jarak tetap: kalimatnya sendiri perlu ±2–3 s diucapkan
        val v = speedKmh / 3.6f
        val nowDist = maxOf(25f, v * 4f)
        val stage = when {
            distM <= nowDist -> STAGE_NOW
            distM <= maxOf(50f, v * 8f) -> STAGE_50
            distM <= maxOf(200f, v * 15f) -> STAGE_200
            distM <= maxOf(500f, v * 30f) && speedKmh >= 60f -> STAGE_500
            else -> 0
        }
        if (stage > spoken) { spoken = stage; return stage }
        return 0
    }

    companion object {
        const val STAGE_500 = 1
        const val STAGE_200 = 2
        const val STAGE_50 = 3
        const val STAGE_NOW = 4

        fun phrase(stage: Int, distM: Float, instruction: String): String {
            if (stage == STAGE_NOW) return instruction
            val m = ((distM / 50f).roundToInt() * 50).coerceAtLeast(50)
            return tr("In $m meters, ", "Dalam $m meter, ") + instruction.replaceFirstChar { it.lowercase(Locale.ROOT) }
        }
    }
}
