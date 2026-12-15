package com.umicorp.autolotto720

import com.umicorp.autolotto720.charge.CHARGE_NOTICE_VERSION
import com.umicorp.autolotto720.charge.ChargeData
import com.umicorp.autolotto720.charge.ChargeGate
import com.umicorp.autolotto720.charge.chargeGate
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SpendEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class BudgetWiringTest {
    @Test fun `attemptAmount is 5000 for set and gameCount x 1000 for slots`() {
        assertEquals(5000, attemptAmount(NumberConfig720.empty().copy(setMode = true)))
        assertEquals(0, attemptAmount(NumberConfig720.empty()))
    }
    @Test fun `attemptAmount is set count x 5000 in set mode, extra set stays 5000`() {
        assertEquals(15000, attemptAmount(NumberConfig720.empty().copy(setMode = true, setCount = 3)))
        assertEquals(25000, attemptAmount(NumberConfig720.empty().copy(setMode = true, setCount = 5)))
        assertEquals(5000, extraAttemptAmount(extraSet = true, autoGames = 5))
    }
    @Test fun `parsePending round-trips round epochDay amount`() {
        val json = """{"round":325,"epochDay":100,"amount":5000}"""
        assertEquals(SpendEntry(325, 100, 5000), parsePending(json))
    }
    @Test fun `parsePending returns null for blank or corrupt`() {
        assertNull(parsePending(null)); assertNull(parsePending("")); assertNull(parsePending("{}"))
    }
    @Test fun `parsePending rejects negative amount or epochDay (money guard fail-closed)`() {
        // 손상 PENDING의 음수 amount/epochDay가 BudgetGuard.check를 완화하지 않도록 null(=거절) 반환.
        assertNull(parsePending("""{"round":325,"epochDay":100,"amount":-5000}"""))
        assertNull(parsePending("""{"round":325,"epochDay":-1,"amount":5000}"""))
    }
    @Test fun `auto charge judges the shortfall against the total of every set`() {
        val on = ChargeData.EMPTY.enable("135790", 10_000, CHARGE_NOTICE_VERSION, "x", "umi")
        val twoSets = attemptAmount(NumberConfig720.empty().copy(setMode = true, setCount = 2))

        assertEquals(ChargeGate.Check, chargeGate(on, "umi", 325, LocalDate.of(2026, 12, 6), balance = 7_000, cost = twoSets))
    }
}
