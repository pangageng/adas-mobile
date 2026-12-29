package com.customadas.assist

/**
 * "Mobil depan sudah jalan" (v1.2, murni & diuji).
 * Siaga: ego < [STOP_KMH] terus ≥ [ARM_MS] dengan objek depan di koridor ≤ [ARM_DIST_M].
 * Picu sekali: jarak naik ≥ [GAP_M] dari jarak terdekat saat siaga (atau objek hilang setelah > [LOST_DIST_M]),
 * kondisi bertahan ≥ [CONFIRM_MS] sementara ego masih berhenti, dan FCW = 0. Lepas saat ego > [RESET_KMH].
 */
class LeadDeparture {
    private var stoppedSince = Long.MIN_VALUE
    private var armed = false
    private var fired = false
    private var refDist = Float.MAX_VALUE
    private var lastDist = -1f
    private var condSince = Long.MIN_VALUE

    fun reset() {
        stoppedSince = Long.MIN_VALUE; armed = false; fired = false
        refDist = Float.MAX_VALUE; lastDist = -1f; condSince = Long.MIN_VALUE
    }

    /** @param leadDistM jarak objek depan di koridor, ≤ 0 = tidak ada. @return true = umumkan sekarang. */
    fun update(egoKmh: Float, leadDistM: Float, fcwState: Int, nowMs: Long): Boolean {
        if (egoKmh > RESET_KMH) { reset(); return false }
        if (egoKmh >= STOP_KMH) { stoppedSince = Long.MIN_VALUE; condSince = Long.MIN_VALUE; return false }
        if (stoppedSince == Long.MIN_VALUE) stoppedSince = nowMs
        val has = leadDistM > 0f
        if (!armed) {
            if (has && leadDistM <= ARM_DIST_M && nowMs - stoppedSince >= ARM_MS && !fired) {
                armed = true; refDist = leadDistM
            }
            if (has) lastDist = leadDistM
            return false
        }
        if (has && leadDistM < refDist) refDist = leadDistM
        val departed = if (has) leadDistM >= refDist + GAP_M else lastDist > LOST_DIST_M
        if (has) lastDist = leadDistM
        if (!departed || fcwState != 0) { condSince = Long.MIN_VALUE; return false }
        if (condSince == Long.MIN_VALUE) condSince = nowMs
        if (nowMs - condSince >= CONFIRM_MS) { armed = false; fired = true; return true }
        return false
    }

    companion object {
        const val STOP_KMH = 3f
        const val RESET_KMH = 5f
        const val ARM_MS = 3000L
        const val ARM_DIST_M = 15f
        const val GAP_M = 2.5f
        const val LOST_DIST_M = 8f
        const val CONFIRM_MS = 800L
    }
}
