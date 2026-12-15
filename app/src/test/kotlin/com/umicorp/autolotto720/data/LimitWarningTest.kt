package com.umicorp.autolotto720.data

import com.umicorp.autolotto720.attemptAmount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LimitWarningTest {

    private fun sets(n: Int) = NumberConfig720.empty().copy(setMode = true, setCount = n)
    private fun slotGames(n: Int) = NumberConfig720.empty().copy(slots = List(n) { Slot720.FullAuto } + List(5 - n) { Slot720.Unset })

    private fun over(total: Int, daily: Int, round: Int) = limitWarning(total, daily, round)?.let { it.overDaily to it.overRound }

    @Test fun `one set within the default limits shows no warning`() {
        assertNull(limitWarning(attemptAmount(sets(1)), dailyLimit = 5_000, roundLimit = 5_000))
    }

    @Test fun `two sets over both default limits warn about both`() {
        assertEquals(true to true, over(attemptAmount(sets(2)), daily = 5_000, round = 5_000))
    }

    @Test fun `raising only the per-draw limit leaves the daily warning`() {
        assertEquals(true to false, over(attemptAmount(sets(2)), daily = 5_000, round = 10_000))
    }

    @Test fun `raising only the daily limit leaves the per-draw warning`() {
        assertEquals(false to true, over(attemptAmount(sets(3)), daily = 20_000, round = 10_000))
    }

    @Test fun `a total equal to both limits is allowed`() {
        assertNull(limitWarning(attemptAmount(sets(2)), dailyLimit = 10_000, roundLimit = 10_000))
    }

    @Test fun `five slot games over a 3000 limit warn`() {
        assertEquals(true to true, over(attemptAmount(slotGames(5)), daily = 3_000, round = 3_000))
        assertEquals(false to true, over(attemptAmount(slotGames(5)), daily = 5_000, round = 3_000))
    }

    @Test fun `no slot games never warn`() {
        assertNull(limitWarning(attemptAmount(slotGames(0)), dailyLimit = 1_000, roundLimit = 1_000))
    }
}
