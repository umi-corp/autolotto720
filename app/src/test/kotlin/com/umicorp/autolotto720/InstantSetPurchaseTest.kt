package com.umicorp.autolotto720

import com.umicorp.autolotto720.data.BudgetGuard
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.SpendEntry
import com.umicorp.autolotto720.data.Ticket720
import com.umicorp.autolotto720.dhlottery.DhlotteryException
import com.umicorp.autolotto720.dhlottery.PaymentDiagnosis
import com.umicorp.autolotto720.dhlottery.PaymentUnknownException
import com.umicorp.autolotto720.dhlottery.PurchaseResult720
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.dhlottery.SetStop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZonedDateTime

/** 지금 바로 구매의 세트 모드: 살 세트 수, 합계 예산 검사, 드라이버 결과 처리. */
class InstantSetPurchaseTest {

    private val clock: Clock = Clock.fixed(Instant.parse("2026-07-16T14:00:00Z"), Round720.KST)   // 목 23:00 KST, 판매 중
    private val round = Round720.getUpcomingDrawRound(ZonedDateTime.now(clock))
    private val today = 20_650L
    private val owner = "umi"
    private val disk = HashMap<String, Any?>()
    private val commits = mutableListOf<Boolean>()
    private val store: SecureStore = mapStore(disk) { commits.removeFirstOrNull() ?: true }
    private var payments = 0
    private var historyReads = 0

    private fun sets(n: Int) = NumberConfig720.empty().copy(setMode = true, setCount = n)

    private fun tickets(n: Int, number: String = "574067") =
        List(n) { Ticket720(round, it % 5 + 1, number, purchaseDate = LocalDateTime.of(2026, 7, 16, 23, 0)) }

    private fun paid(number: String) = PurchaseResult720(round, tickets(5, number), 5_000)

    private fun spentInRound() = BudgetGuard.spentInRound(BudgetGuard.parseLedger(store.getSpendLedger()), round)

    /** [replies]의 k번째가 세트 k의 결제 결과다(예외면 던진다). [seen]은 즉시 대조가 읽는 서버 내역. */
    private fun buy(
        sets: Int,
        replies: List<() -> PurchaseResult720>,
        seen: List<Ticket720> = emptyList(),
        onSetStart: (Int, Int) -> Unit = { _, _ -> },
    ): PurchaseResult720 = runBlocking {
        instantBuySets(
            sets = sets, round = round, epochDay = today, owner = owner, store = store,
            ledgerSnapshot = BudgetGuard.parseLedger(store.getSpendLedger()), clock = clock,
            purchase = { _, _ -> replies[payments++]() },
            balance = { 50_000 },
            history = { historyReads++; seen },
            onSetStart = onSetStart,
        )
    }

    private val unknown: () -> PurchaseResult720 = { throw IOException("timeout") }

    @Test fun `extra purchase buys exactly one set even when five sets are saved`() {
        assertEquals(1, instantSetCount(extra = true, extraSet = true, config = null))
        assertEquals(5, instantSetCount(extra = false, extraSet = false, config = sets(5)))
    }

    @Test fun `slot mode first and extra purchases stay on the slot path`() {
        assertNull(instantSetCount(extra = false, extraSet = false, config = NumberConfig720.empty()))
        assertNull(instantSetCount(extra = true, extraSet = false, config = null))
    }

    private fun attempt(extraSet: Boolean = false, config: NumberConfig720? = null, ledger: List<SpendEntry> = emptyList(), daily: Int = 10_000) =
        instantAttempt(
            extra = extraSet, extraSet = extraSet, autoGames = 0, config = config,
            ledger = ledger, today = today, round = round, daily = daily, weekly = 10_000, pending = null,
        )

    @Test fun `budget exception carries the total of every set and both limits`() {
        val e = runCatching { attempt(config = sets(3)) }.exceptionOrNull() as BudgetExceededException

        assertEquals(15_000, e.attempt)
        assertEquals(10_000, e.daily)
        assertEquals(10_000, e.weekly)
    }

    @Test fun `extra set is checked at 5,000 against what was already spent`() {
        val spent = listOf(SpendEntry(round, today, 5_000))

        assertEquals(5_000, attempt(extraSet = true, ledger = spent))
        assertTrue(runCatching { attempt(extraSet = true, ledger = spent, daily = 5_000) }.exceptionOrNull() is BudgetExceededException)
    }

    @Test fun `set 1 unknown with three sets requested is confirmed by history against one set, not the total`() {
        val r = buy(3, listOf(unknown), seen = tickets(5))

        assertTrue(r.confirmedByHistory)
        assertEquals(5, r.tickets.size)
        assertEquals(3, r.requestedSets)
        assertFalse(r.recordFailed)
        assertEquals(1, payments)
        assertNull(store.getPendingPurchase())
        assertEquals(5_000, spentInRound())
        assertEquals(round, store.getLastPurchasedRound())
    }

    @Test fun `set 1 unknown expects the pre-run spend plus 5,000 - an earlier set alone does not confirm it`() {
        store.recordSpend(round, today, 5_000)

        val e = runCatching { buy(3, listOf(unknown), seen = tickets(5, "012345")) }.exceptionOrNull()

        assertTrue("$e", e is AppContainer.PurchaseResultUnknownException)
        assertEquals(SpendEntry(round, today, 5_000), parsePending(store.getPendingPurchase()))
        assertEquals(10_000, spentInRound())
        assertEquals(1, payments)
    }

    @Test fun `set 1 unknown is confirmed once history covers the earlier set and this one`() {
        store.recordSpend(round, today, 5_000)

        val r = buy(3, listOf(unknown), seen = tickets(5, "012345") + tickets(5))

        assertTrue(r.confirmedByHistory)
        assertEquals(10, r.tickets.size)
        assertNull(store.getPendingPurchase())
    }

    @Test fun `set 1 unknown confirmed by history but whose record commit failed is flagged and keeps PENDING`() {
        commits += listOf(true, false)   // PENDING 선기록 성공, 세트 기록 실패

        val r = buy(2, listOf(unknown), seen = tickets(5))

        assertTrue(r.confirmedByHistory)
        assertTrue(r.recordFailed)
        assertEquals(SpendEntry(round, today, 5_000), parsePending(store.getPendingPurchase()))
        assertFalse(parsePendingLedgerOk(store.getPendingPurchase()))
    }

    @Test fun `PENDING write failure before set 1 is today's retryable prepare failure, not an unknown result`() {
        commits += false

        val e = runCatching { buy(3, listOf { paid("574067") }) }.exceptionOrNull()

        assertTrue("$e", e is DhlotteryException)
        assertEquals("결제 준비에 실패했습니다. 다시 시도해주세요.", e!!.message)
        assertTrue(classifyPurchaseFailure(e) is PurchaseFailure.Rejected)
        assertEquals(0, payments)
        assertEquals(0, historyReads)
        assertNull(store.getPendingPurchase())
    }

    @Test fun `set 1 rejection before payment rethrows the server message and leaves no PENDING`() {
        val rejected = DhlotteryException("구매 실패(code=302): 판매 마감")

        val e = runCatching { buy(3, listOf { throw rejected }) }.exceptionOrNull()

        assertTrue(e === rejected)
        assertNull(store.getPendingPurchase())
        assertEquals(0, spentInRound())
        assertEquals(0, historyReads)
    }

    @Test fun `cancel before set 1 payment propagates and leaves no PENDING`() {
        val e = runCatching { buy(2, listOf { throw CancellationException("stop") }) }.exceptionOrNull()

        assertTrue("$e", e is CancellationException)
        assertNull(store.getPendingPurchase())
        assertEquals(0, historyReads)
    }

    @Test fun `set 2 unknown stops without a history check and leaves a PENDING that blocks the next extra purchase until history covers it`() {
        val r = buy(3, listOf({ paid("574067") }, unknown), seen = tickets(5))

        assertEquals(SetStop.Unknown::class, r.stop!!::class)
        assertEquals(5, r.tickets.size)
        assertFalse(r.recordFailed)
        assertEquals(2, payments)
        assertEquals(0, historyReads)

        val raw = store.getPendingPurchase()
        val pending = parsePending(raw)!!
        assertEquals(round, pending.round)   // 이 회차 PENDING — 추가 구매도 결제 전에 막힌다
        val expected = expectedRoundAmount(spentInRound(), pending.amount, parsePendingLedgerOk(raw))
        assertEquals(10_000, expected)
        assertFalse(isRoundCoveredByHistory(round, expected, tickets(5)))
        assertTrue(isRoundCoveredByHistory(round, expected, tickets(5) + tickets(5, "012345")))
    }

    @Test fun `progress is reported at the start of every set`() {
        val started = mutableListOf<Pair<Int, Int>>()

        buy(2, listOf({ paid("574067") }, { paid("012345") }), onSetStart = { set, sets -> started += set to sets })

        assertEquals(listOf(1 to 2, 2 to 2), started)
    }

    /** 매수별 5게임 중 첫 결제가 결과 불명으로 끝난 구매. */
    private fun buyFiveGames(seen: List<Ticket720>) = runBlocking {
        val firstUnknown = PaymentUnknownException(
            "결과 불명", null, tickets = listOf("1:574067"), diagnosis = PaymentDiagnosis(emptyList(), null, 1, null, false), notTriedGames = 4,
        )
        instantBuyGames(
            games = 5, round = round, epochDay = today, owner = owner, store = store,
            ledgerSnapshot = BudgetGuard.parseLedger(store.getSpendLedger()),
            purchase = { throw firstUnknown }, history = { seen },
        )
    }

    @Test fun `first of five games unknown is confirmed by its one ticket and the other four stay untried`() {
        val r = buyFiveGames(seen = tickets(1))

        assertTrue(r.confirmedByHistory)
        assertEquals(1, r.tickets.size)
        assertEquals(0, r.partialFailure?.unknownGames)
        assertEquals(4, r.partialFailure?.notTriedGames)
        assertNull(store.getPendingPurchase())
        assertEquals(1_000, spentInRound())
    }

    @Test fun `first of five games unknown without its ticket keeps blocking the round`() {
        val boughtOnTheWebsite = tickets(1, "012345")

        val e = runCatching { buyFiveGames(seen = boughtOnTheWebsite) }.exceptionOrNull()

        assertEquals(4, (e as AppContainer.PurchaseResultUnknownException).failure?.notTriedGames)
        assertEquals(SpendEntry(round, today, 1_000), parsePending(store.getPendingPurchase()))
    }

    /** 같은 번호 1~5조를 결제 한 번으로 산 구매가 결과 불명으로 끝났다. */
    private fun buySameNumber(seen: List<Ticket720>) = runBlocking {
        val unknown = PaymentUnknownException(
            "결과 불명", null, tickets = (1..5).map { "$it:574067" }, diagnosis = PaymentDiagnosis(emptyList(), null, 1, null, false),
        )
        instantBuyGames(
            games = 5, round = round, epochDay = today, owner = owner, store = store,
            ledgerSnapshot = BudgetGuard.parseLedger(store.getSpendLedger()),
            purchase = { throw unknown }, history = { seen },
        )
    }

    @Test fun `five same-number tickets unknown are confirmed when the history shows all five`() {
        val r = buySameNumber(seen = tickets(5))

        assertTrue(r.confirmedByHistory)
        assertEquals(5, r.tickets.size)
        assertEquals(5_000, r.amount)
        assertNull(r.partialFailure)
        assertNull(store.getPendingPurchase())
        assertEquals(5_000, spentInRound())
    }

    @Test fun `three of five same-number tickets in the history are told apart from the two still unknown`() {
        val r = buySameNumber(seen = tickets(3))

        assertTrue(r.confirmedByHistory)
        assertEquals(listOf(1, 2, 3), r.tickets.map { it.jo })
        assertEquals(3_000, r.amount)
        assertEquals(2, r.partialFailure?.unknownGames)
        assertEquals(listOf("4:574067", "5:574067"), r.partialFailure?.unknownTickets)
        assertEquals(SpendEntry(round, today, 2_000), parsePending(store.getPendingPurchase()))
        assertEquals(5_000, spentInRound())
        assertEquals(round, store.getLastPurchasedRound())
    }

    @Test fun `five same-number tickets unknown with none in the history keep blocking for 5,000`() {
        val e = runCatching { buySameNumber(seen = tickets(5, "012345")) }.exceptionOrNull()

        assertEquals(5, (e as AppContainer.PurchaseResultUnknownException).failure?.unknownGames)
        assertEquals(SpendEntry(round, today, 5_000), parsePending(store.getPendingPurchase()))
    }
}
