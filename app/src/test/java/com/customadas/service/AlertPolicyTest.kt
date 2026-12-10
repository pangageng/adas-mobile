package com.customadas.service

import com.customadas.service.AlertPolicy.Tone
import org.junit.Assert.assertEquals
import org.junit.Test

class AlertPolicyTest {

    @Test
    fun fcwCritical_repeatsAtInterval() {
        val p = AlertPolicy()
        assertEquals(Tone.FCW_CRITICAL, p.update(2, 0, 0))
        assertEquals(Tone.NONE, p.update(2, 0, 100))
        assertEquals(Tone.NONE, p.update(2, 0, AlertPolicy.FCW_CRITICAL_REPEAT_MS - 1))
        assertEquals(Tone.FCW_CRITICAL, p.update(2, 0, AlertPolicy.FCW_CRITICAL_REPEAT_MS))
    }

    @Test
    fun fcwCaution_onlyOnRisingEdge() {
        val p = AlertPolicy()
        assertEquals(Tone.FCW_CAUTION, p.update(1, 0, 0))
        assertEquals(Tone.NONE, p.update(1, 0, 5000))
        // turun dari kritis ke waspada: tidak bunyi waspada
        p.update(2, 0, 6000)
        assertEquals(Tone.NONE, p.update(1, 0, 6100))
    }

    @Test
    fun fcwCaution_flappingIsRateLimited() {
        val p = AlertPolicy()
        assertEquals(Tone.FCW_CAUTION, p.update(1, 0, 0))
        p.update(0, 0, 500)
        assertEquals(Tone.NONE, p.update(1, 0, 1000))                       // naik lagi < 8 s: diam
        p.update(0, 0, 2000)
        assertEquals(Tone.FCW_CAUTION, p.update(1, 0, AlertPolicy.FCW_CAUTION_COOLDOWN_MS))
    }

    @Test
    fun ldw_onStartWithCooldown_andSuppressedByFcw() {
        val p = AlertPolicy()
        assertEquals(Tone.LDW, p.update(0, 1, 0))
        assertEquals(Tone.NONE, p.update(0, 1, 100))      // masih keluar lajur
        p.update(0, 0, 200)
        assertEquals(Tone.NONE, p.update(0, 2, 300))      // cooldown
        p.update(0, 0, 400)
        assertEquals(Tone.LDW, p.update(0, 2, AlertPolicy.LDW_COOLDOWN_MS + 10))
        p.update(0, 0, 10_000)
        assertEquals(Tone.FCW_CRITICAL, p.update(2, 1, 20_000)) // FCW menang
    }

    @Test
    fun reset_clearsState() {
        val p = AlertPolicy()
        p.update(0, 1, 0)
        p.reset()
        assertEquals(Tone.LDW, p.update(0, 1, 1))
    }
}
