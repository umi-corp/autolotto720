package com.umicorp.autolotto720.scheduler

import com.umicorp.autolotto720.data.SpendEntry
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.pendingJson
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** 예약 구매가 결제 전에 거치는 재진입 판단: 판매 마감 → 회차 가드 → PENDING 가드 순서. */
class AutoPurchaseReEntryTest {

    private val tuesday = ZonedDateTime.of(2026, 7, 14, 10, 0, 0, 0, ZoneId.of("Asia/Seoul"))
    private val round = Round720.getUpcomingDrawRound(tuesday)
    private val unread: () -> Nothing = { error("must not be read") }

    @Test fun `sales close is decided before any stored value is read`() {
        val thursdayEvening = ZonedDateTime.of(2026, 7, 16, 17, 30, 0, 0, ZoneId.of("Asia/Seoul"))
        assertEquals(AutoReEntry.SalesClosed, AutoPurchaseWorker.reEntry(thursdayEvening, unread, unread))
    }

    @Test fun `round guard stops before PENDING is read`() {
        assertEquals(AutoReEntry.AlreadyPurchased, AutoPurchaseWorker.reEntry(tuesday, { round }, unread))
    }

    @Test fun `PENDING for this round stops the run`() {
        val gate = AutoPurchaseWorker.reEntry(tuesday, { round - 1 }, { pendingJson(round, 100, 5000, owner = "umi") })
        assertEquals(AutoReEntry.PendingUnresolved, gate)
    }

    @Test fun `PENDING for another round proceeds and is handed to the budget check`() {
        val gate = AutoPurchaseWorker.reEntry(tuesday, { 0 }, { pendingJson(round - 1, 100, 5000) })
        assertEquals(AutoReEntry.Proceed(round, SpendEntry(round - 1, 100, 5000)), gate)
    }

    @Test fun `nothing stored proceeds with the upcoming round`() {
        assertEquals(AutoReEntry.Proceed(round, null), AutoPurchaseWorker.reEntry(tuesday, { 0 }, { null }))
    }
}
