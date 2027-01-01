package com.umicorp.autolotto720

import com.umicorp.autolotto720.data.BudgetGuard
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.SpendEntry
import com.umicorp.autolotto720.data.Ticket720
import com.umicorp.autolotto720.dhlottery.DhlotteryException
import com.umicorp.autolotto720.dhlottery.PartialFailure
import com.umicorp.autolotto720.dhlottery.PaymentDiagnosis
import com.umicorp.autolotto720.dhlottery.PaymentUnknownException
import com.umicorp.autolotto720.dhlottery.PurchaseResult720
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** 매수별 구매 1회의 기록: 원장, 회차 가드, 미결 구매. 예약 구매와 지금 바로 구매가 같이 쓴다. */
class GamePurchaseTest {

    private val round = 348
    private val today = 20_811L
    private val owner = "umi"
    private val commits = mutableListOf<Boolean>()
    private val store: SecureStore = mapStore(HashMap()) { commits.removeFirstOrNull() ?: true }

    private fun ticket(jo: Int, number: String = "123456") = Ticket720(round, jo, number, purchaseDate = LocalDateTime.of(2026, 12, 24, 22, 0))

    private fun tickets(n: Int) = List(n) { ticket(it % 5 + 1) }

    private fun unknown(notTried: Int = 0) = PaymentUnknownException(
        "서버 응답 오류 (/connPro.do) — 결과 불명, 재시도 금지", null, tickets = listOf("2:123456"),
        diagnosis = PaymentDiagnosis(listOf("HTTP 503"), null, 2, 400, false), notTriedGames = notTried,
    )

    private fun bought(n: Int, failure: PartialFailure? = null) = PurchaseResult720(round, tickets(n), n * 1_000, failure)

    private fun buy(purchase: () -> PurchaseResult720) = runBlocking { buyGames(5, round, today, owner, store) { purchase() } }

    private fun spent() = BudgetGuard.spentInRound(BudgetGuard.parseLedger(store.getSpendLedger()), round)

    /** 내역 탭과 다음 구매가 쓰는 미결 구매 해소 조건. */
    private fun opensWith(history: List<Ticket720>): Boolean = isPendingCoveredByHistory(store.getPendingPurchase(), spent(), history)

    @Test fun `one bought and one unknown spend 2,000 and open once the history shows both`() {
        val r = buy { bought(1, PartialFailure(unknownGames = 1, notTriedGames = 3, cause = unknown())) }

        assertFalse(r.recordFailed)
        assertEquals(2_000, spent())
        assertEquals(round, store.getLastPurchasedRound())
        assertEquals(SpendEntry(round, today, 1_000), parsePending(store.getPendingPurchase()))
        assertFalse(opensWith(tickets(1)))
        assertFalse("another ticket of the same round is no proof", opensWith(listOf(ticket(1), ticket(3, "999999"))))
        assertTrue(opensWith(tickets(2)))
    }

    @Test fun `rejected and untried games spend nothing and leave no pending purchase`() {
        buy { bought(1, PartialFailure(unknownGames = 0, rejectedGames = 1, notTriedGames = 3, cause = DhlotteryException("판매 마감"))) }

        assertEquals(1_000, spent())
        assertNull(store.getPendingPurchase())
    }

    @Test fun `first payment unknown is returned as one unknown game and blocks the round for 1,000`() {
        val r = buy { throw unknown(notTried = 4) }

        assertTrue(r.tickets.isEmpty())
        assertEquals(1, r.partialFailure?.unknownGames)
        assertEquals(4, r.partialFailure?.notTriedGames)
        assertEquals(1_000, spent())
        assertEquals(round, store.getLastPurchasedRound())
        assertTrue(opensWith(listOf(ticket(2))))
    }

    @Test fun `unexpected failure keeps every requested game unknown`() {
        val r = buy { throw IllegalStateException("?") }

        assertEquals(5, r.partialFailure?.unknownGames)
        assertEquals(5_000, spent())
        assertFalse(opensWith(tickets(4)))
    }

    @Test fun `rejection or cancellation before the first payment leaves no trace`() {
        listOf(DhlotteryException("판매 마감"), CancellationException("stop")).forEach { cause ->
            assertTrue(runCatching { buy { throw cause } }.exceptionOrNull()!!::class == cause::class)
            assertNull(store.getPendingPurchase())
            assertEquals(0, spent())
            assertEquals(0, store.getLastPurchasedRound())
        }
    }

    @Test fun `failed record keeps the pending purchase written before the payment`() {
        commits += listOf(true, false)

        val r = buy { bought(5) }

        assertTrue(r.recordFailed)
        assertEquals(SpendEntry(round, today, 5_000), parsePending(store.getPendingPurchase()))
    }

    @Test fun `no payment is attempted when the pending purchase cannot be written`() {
        commits += false
        var called = false

        val e = runCatching { buy { called = true; bought(5) } }.exceptionOrNull()

        assertTrue(e is PendingWriteFailedException)
        assertFalse(called)
    }

    private fun sameNumber(vararg groups: Int) = groups.map { ticket(it) }

    private val allFive = (1..5).map { "$it:123456" }

    private fun setUnknown() = PaymentUnknownException(
        "서버 응답 오류 (/connPro.do, HTTP 200) — 결과 불명, 재시도 금지", null, tickets = allFive,
        diagnosis = PaymentDiagnosis(listOf("HTTP 200"), null, 1, null, false),
    )

    @Test fun `one unknown payment for five tickets blocks the round for 5,000 until the history shows all five`() {
        val r = buy { throw setUnknown() }

        assertEquals(5, r.partialFailure?.unknownGames)
        assertEquals(5_000, spent())
        assertEquals(round, store.getLastPurchasedRound())
        assertEquals(SpendEntry(round, today, 5_000), parsePending(store.getPendingPurchase()))
        assertFalse(opensWith(sameNumber(1, 2, 3, 4)))
        assertFalse("five other tickets are no proof", opensWith(List(5) { ticket(it + 1, "999999") }))
        assertTrue(opensWith(sameNumber(1, 2, 3, 4, 5)))
    }

    @Test fun `a receipt for three of five tickets leaves the other two pending`() {
        buy {
            PurchaseResult720(
                round, sameNumber(1, 4, 5), 3_000,
                PartialFailure(unknownGames = 2, cause = DhlotteryException("세트 부분완료 — 결과 불명"), unknownTickets = listOf("2:123456", "3:123456")),
            )
        }

        assertEquals(5_000, spent())
        assertEquals(SpendEntry(round, today, 2_000), parsePending(store.getPendingPurchase()))
        assertFalse("bought elsewhere", opensWith(sameNumber(1, 4, 5) + listOf(ticket(2, "999999"), ticket(3, "999999"))))
        assertTrue(opensWith(sameNumber(1, 2, 3, 4, 5)))
    }

    @Test fun `tickets seen in the history leave the pending purchase and the rest keep blocking`() {
        buy { throw setUnknown() }

        store.setPendingPurchase(pendingWithoutSeen(store.getPendingPurchase(), sameNumber(1, 2, 4))!!)

        assertEquals(SpendEntry(round, today, 2_000), parsePending(store.getPendingPurchase()))
        assertEquals(owner, parsePendingOwner(store.getPendingPurchase()))
        assertFalse(opensWith(sameNumber(1, 2, 4)))
        assertFalse(opensWith(sameNumber(1, 2, 3, 4)))
        assertTrue(opensWith(sameNumber(1, 2, 3, 4, 5)))
    }

    @Test fun `a pending purchase stays as it is when the history names none or all of it, or it names no ticket`() {
        buy { throw setUnknown() }
        val raw = store.getPendingPurchase()

        assertNull(pendingWithoutSeen(raw, sameNumber()))
        assertNull(pendingWithoutSeen(raw, sameNumber(1, 2, 3, 4, 5)))
        assertNull(pendingWithoutSeen(pendingJson(round, today, 5_000, ledgerOk = true, owner = owner), sameNumber(1)))
        assertNull(pendingWithoutSeen(null, sameNumber(1)))
    }
}
