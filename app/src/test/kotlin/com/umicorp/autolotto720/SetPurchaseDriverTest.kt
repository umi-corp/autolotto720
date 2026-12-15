package com.umicorp.autolotto720

import com.umicorp.autolotto720.data.BudgetGuard
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SecureKeys
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.SpendEntry
import com.umicorp.autolotto720.data.Ticket720
import com.umicorp.autolotto720.dhlottery.AuthService
import com.umicorp.autolotto720.dhlottery.Crypto720
import com.umicorp.autolotto720.dhlottery.DhlotteryException
import com.umicorp.autolotto720.dhlottery.DhlotterySession
import com.umicorp.autolotto720.dhlottery.PurchaseResult720
import com.umicorp.autolotto720.dhlottery.PurchaseService720
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.dhlottery.SetStop
import com.umicorp.autolotto720.scheduler.AutoPurchaseWorker
import com.umicorp.autolotto720.scheduler.AutoReEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 여러 세트 구매 드라이버 — 세트마다 기존 단일 세트 계약(makeAutoNo → makeOrderNo → connPro 1회)을 부르고
 * 세트마다 회차 가드·원장·PENDING을 기록한다. 서버는 MockWebServer, 저장소는 맵 기반 SecureStore다.
 */
class SetPurchaseDriverTest {

    private lateinit var server: MockWebServer
    private lateinit var session: DhlotterySession
    private val site = SetSite()
    private val jses = "TESTSESSION0123456789ABCDEFGHIJKLMNOP"
    private val fixed: Clock = Clock.fixed(Instant.parse("2026-07-16T14:00:00Z"), Round720.KST)   // 목 23:00 KST, 판매 중
    private val clock = MutableClock(fixed.instant())
    private val round = Round720.getUpcomingDrawRound(ZonedDateTime.now(fixed))
    private val disk = HashMap<String, Any?>()
    private var commitOk = true
    private val store: SecureStore = mapStore(disk) { commitOk }
    private var balanceCalls = 0

    @Before fun setUp() {
        server = MockWebServer(); server.start()
        val base = server.url("/").toString().trimEnd('/')
        session = DhlotterySession(baseUrl = base, olottoUrl = base, elUrl = base)
        server.dispatcher = site
    }

    @After fun tearDown() = server.shutdown()

    private suspend fun buy(
        count: Int,
        on: SecureStore = store,
        round: Int = this.round,
        writeProgress: Boolean = false,
        balance: suspend () -> Int? = { 50_000 },
        onSetStart: (Int, Int) -> Unit = { _, _ -> },
    ): PurchaseResult720 {
        val service = service()
        return buySets(
            count, round, DAY, OWNER, on, clock,
            purchase = { config, r -> service.purchase(config, r) },
            balance = { balanceCalls++; balance() },
            writeProgress = writeProgress,
            onSetStart = onSetStart,
        )
    }

    private fun service() = PurchaseService720(AuthService(session), session, fixed)

    private fun ledgerInRound(s: SecureStore = store) = BudgetGuard.spentInRound(BudgetGuard.parseLedger(s.getSpendLedger()), round)

    // ---------- 세트 수만큼 산다 ----------

    @Test fun `saved set count 2 buys two sets with different numbers, ten tickets, two payments`() = runBlocking {
        val saved = NumberConfig720.fromJson(NumberConfig720.empty().copy(setMode = true, setCount = 2).toJson())!!

        val r = buy(saved.setCount)

        assertEquals(10, r.tickets.size)
        assertEquals(listOf(NUMBERS[0], NUMBERS[1]), r.tickets.map { it.number }.distinct())
        assertEquals(10_000, r.amount)
        assertEquals(2, r.requestedSets)
        assertNull(r.stop)
        assertEquals(2, site.connPro)
        assertEquals(10_000, ledgerInRound())
        assertEquals(round, store.getLastPurchasedRound())
        assertEquals(OWNER, store.getLastPurchaseOwner())
        assertNull(store.getPendingPurchase())
        assertEquals(1, balanceCalls)   // 세트 2 직전에만
    }

    @Test fun `one set keeps the single-set result and never reads the balance`() = runBlocking {
        val r = buy(1)

        assertEquals(PurchaseResult720(round, r.tickets, 5000), r)
        assertEquals(5, r.tickets.size)
        assertEquals(1, site.connPro)
        assertEquals(5000, ledgerInRound())
        assertNull(store.getPendingPurchase())
        assertEquals(0, balanceCalls)
    }

    @Test fun `extra purchase buys one set even when the saved set count is five`() = runBlocking {
        store.setNumberConfig(NumberConfig720.empty().copy(setMode = true, setCount = 5).toJson())

        val r = buy(count = 1)   // 추가 구매는 세트 수와 무관하게 1세트

        assertEquals(5, r.tickets.size)
        assertEquals(1, site.connPro)
        assertEquals(5000, ledgerInRound())
        assertEquals(5000, extraAttemptAmount(extraSet = true, autoGames = 5))
    }

    @Test fun `set count outside 1 to 5 is refused before anything is written or sent`() = runBlocking {
        for (bad in listOf(0, 6)) {
            assertTrue("count=$bad", runCatching { buy(bad) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals(0, server.requestCount)
        assertTrue(disk.isEmpty())
    }

    // ---------- 세트 1 실패는 지금과 같은 예외로 ----------

    @Test fun `set 1 rejected before payment throws the original exception and records nothing`() = runBlocking {
        site.orderRejected += 1

        val e = runCatching { buy(2) }.exceptionOrNull()

        assertTrue(e is DhlotteryException && e.message!!.startsWith("세트 주문 생성 실패"))
        assertTrue(classifyPurchaseFailure(e!!) is PurchaseFailure.Rejected)
        assertEquals(0, site.connPro)
        assertNull(store.getPendingPurchase())
        assertEquals(0, ledgerInRound())
        assertEquals(0, store.getLastPurchasedRound())
    }

    @Test fun `set 1 PENDING write failure throws a prepare failure and sends nothing`() = runBlocking {
        commitOk = false

        val e = runCatching { buy(2) }.exceptionOrNull()

        assertTrue(e is PendingWriteFailedException)
        assertEquals(0, server.requestCount)
    }

    @Test fun `set 1 unknown throws an unknown-classified exception with the original message after recording`() = runBlocking {
        site.connProReply[1] = { html() }

        val e = runCatching { buy(2) }.exceptionOrNull()

        assertTrue(e is SetResultUnknownException)
        e as SetResultUnknownException
        assertTrue(classifyPurchaseFailure(e) is PurchaseFailure.Unknown)
        assertTrue(e.cause is DhlotteryException)
        assertEquals(e.cause!!.message, e.message)
        assertTrue(e.recorded)
        assertEquals(1, site.connPro)
        assertEquals(round, store.getLastPurchasedRound())
        assertEquals(5000, ledgerInRound())
        assertEquals(SpendEntry(round, DAY, 5000), parsePending(store.getPendingPurchase()))
        assertTrue(parsePendingLedgerOk(store.getPendingPurchase()))
    }

    @Test fun `set 1 unknown whose record commit fails says so and keeps the unmarked PENDING`() = runBlocking {
        site.connProReply[1] = { commitOk = false; html() }

        val e = runCatching { buy(1) }.exceptionOrNull() as SetResultUnknownException

        assertFalse(e.recorded)
        assertEquals(0, store.getLastPurchasedRound())
        assertEquals(0, ledgerInRound())
        assertEquals(SpendEntry(round, DAY, 5000), parsePending(store.getPendingPurchase()))
        assertFalse(parsePendingLedgerOk(store.getPendingPurchase()))
    }

    @Test fun `set 1 partial (3 tickets) returns them, stops, and keeps PENDING marked in the ledger`() = runBlocking {
        site.connProReply[1] = { n -> enc(setResponse(n, rows = 3)) }

        val r = buy(2)

        assertEquals(3, r.tickets.size)
        assertEquals(SetStop.InSetPartial(1), r.stop)
        assertEquals(2, r.partialFailure?.failedGames)
        assertEquals(1, site.autoNo)
        assertEquals(5000, ledgerInRound())
        assertTrue(parsePendingLedgerOk(store.getPendingPurchase()))
    }

    // ---------- 세트 1 뒤 멈춤: 산 세트는 기록하고 뒤 세트는 사지 않는다 ----------

    @Test fun `set 2 rejected before payment returns set 1 with the rejection`() = runBlocking {
        site.orderRejected += 2

        val r = buy(3)

        assertEquals(5, r.tickets.size)
        val stop = r.stop as SetStop.Rejected
        assertTrue(stop.cause.message!!.startsWith("세트 주문 생성 실패"))
        assertEquals(1, site.connPro)
        assertEquals(2, site.autoNo)
        assertEquals(round, store.getLastPurchasedRound())
        assertEquals(5000, ledgerInRound())
        assertNull(store.getPendingPurchase())
    }

    @Test fun `set 2 unknown returns set 1, stops, and leaves PENDING marked in the ledger`() = runBlocking {
        site.connProReply[2] = { html() }

        val r = buy(3)

        assertEquals(5, r.tickets.size)
        val stop = r.stop as SetStop.Unknown
        assertEquals(2, stop.set)
        assertTrue(isUnknownResultMessage(stop.cause.message))
        assertFalse(r.recordFailed)
        assertEquals(2, site.connPro)
        assertEquals(2, site.autoNo)   // 세트 3 미시도
        assertEquals(10_000, ledgerInRound())
        assertEquals(SpendEntry(round, DAY, 5000), parsePending(store.getPendingPurchase()))
        assertTrue(parsePendingLedgerOk(store.getPendingPurchase()))
    }

    @Test fun `set 2 partial (3 tickets) returns the confirmed 8 and stops`() = runBlocking {
        site.connProReply[2] = { n -> enc(setResponse(n, rows = 3)) }

        val r = buy(3)

        assertEquals(8, r.tickets.size)
        assertEquals(SetStop.InSetPartial(2), r.stop)
        assertEquals(2, site.connPro)
        assertEquals(10_000, ledgerInRound())
        assertTrue(parsePendingLedgerOk(store.getPendingPurchase()))
    }

    @Test fun `sales close between sets sends nothing for later sets`() = runBlocking {
        clock.now = ZonedDateTime.of(2026, 7, 16, 16, 58, 0, 0, Round720.KST).toInstant()
        val thisRound = Round720.getUpcomingDrawRound(ZonedDateTime.now(clock))
        site.onRequest = { path, _ -> if (path == "/connPro.do") clock.now = clock.now.plusSeconds(120) }   // 17:00 넘김

        val r = buy(3, round = thisRound)

        assertEquals(5, r.tickets.size)
        assertEquals(SetStop.SalesClosed, r.stop)
        assertEquals(1, site.autoNo)
        assertEquals(0, balanceCalls)
        assertNull(store.getPendingPurchase())
    }

    @Test fun `round boundary between sets sends nothing for later sets`() = runBlocking {
        site.onRequest = { path, _ -> if (path == "/connPro.do") clock.now = clock.now.plusSeconds(7 * 24 * 3600) }

        val r = buy(2)

        assertEquals(5, r.tickets.size)
        assertEquals(SetStop.SalesClosed, r.stop)
        assertEquals(1, site.autoNo)
        assertNull(store.getPendingPurchase())
    }

    // ---------- 세트 2부터는 직전 잔액을 확인한다 ----------

    @Test fun `balance of exactly 5,000 before set 2 lets set 2 proceed`() = runBlocking {
        val r = buy(2, balance = { 5000 })

        assertEquals(10, r.tickets.size)
        assertNull(r.stop)
        assertEquals(2, site.connPro)
    }

    @Test fun `balance 4,999 before set 2 stops as a rejection without sending`() = runBlocking {
        val r = buy(2, balance = { 4999 })

        assertEquals(5, r.tickets.size)
        assertEquals(SetStop.BalanceLow, r.stop)
        assertEquals(1, site.autoNo)
        assertEquals(5000, ledgerInRound())
        assertNull(store.getPendingPurchase())
    }

    @Test fun `unreadable balance before set 2 stops before payment without sending`() = runBlocking {
        for (read in listOf<suspend () -> Int?>({ null }, { throw IOException("timeout") })) {
            disk.clear(); site.autoNo = 0; site.connPro = 0

            val r = buy(2, balance = read)

            assertEquals(5, r.tickets.size)
            assertEquals(SetStop.BalanceUnknown, r.stop)
            assertEquals(1, site.autoNo)
            assertEquals(5000, ledgerInRound())
            assertNull(store.getPendingPurchase())
        }
    }

    @Test fun `charged but still short - 7,000 then 2,000 stops set 3 as a rejection, not unknown`() = runBlocking {
        val seen = ArrayDeque(listOf(7000, 2000))   // 세트 2 직전, 세트 3 직전

        val r = buy(3, balance = { seen.removeFirst() })

        assertEquals(10, r.tickets.size)
        assertEquals(SetStop.BalanceLow, r.stop)
        assertEquals(2, site.connPro)
        assertEquals(2, balanceCalls)
        assertEquals(10_000, ledgerInRound())
        assertNull(store.getPendingPurchase())
    }

    // ---------- 세트 사이 취소(WorkManager 중단 신호) ----------

    /** [path] 요청을 세트 [set]에서 받는 순간 구매 코루틴을 취소하고 끝까지 기다린다. */
    private fun cancelAt(path: String, set: Int, block: suspend () -> PurchaseResult720): Pair<PurchaseResult720?, Throwable?> {
        val buyer = CompletableDeferred<Job>()
        site.onRequest = { p, k -> if (p == path && k == set) runBlocking { buyer.await().cancel() } }
        return inJob(buyer, block)
    }

    /** [block]을 별도 Job에서 돌려 결과나 예외를 받는다(그 Job이 취소돼도 테스트 스레드는 취소되지 않는다). */
    private fun inJob(
        buyer: CompletableDeferred<Job> = CompletableDeferred(),
        block: suspend () -> PurchaseResult720,
    ): Pair<PurchaseResult720?, Throwable?> = runBlocking {
        var result: PurchaseResult720? = null
        var thrown: Throwable? = null
        val job = launch(Dispatchers.Default) {
            try { result = block() } catch (e: Throwable) { thrown = e }
        }
        buyer.complete(job)
        job.join()
        result to thrown
    }

    @Test fun `cancel during set 1 payment keeps set 1 and never starts set 2`() {
        val (r, thrown) = cancelAt("/connPro.do", 1) { buy(2) }

        assertNull(thrown)
        assertEquals(5, r!!.tickets.size)
        assertEquals(SetStop.Interrupted, r.stop)
        assertEquals(1, site.autoNo)
        assertEquals(1, site.connPro)
        assertEquals(0, balanceCalls)
        assertEquals(round, store.getLastPurchasedRound())
        assertEquals(5000, ledgerInRound())
        assertNull(store.getPendingPurchase())
    }

    @Test fun `cancel inside set 2 before payment clears that set's PENDING and returns set 1`() {
        val (r, thrown) = cancelAt("/makeAutoNo.do", 2) { buy(3) }

        assertNull(thrown)
        assertEquals(5, r!!.tickets.size)
        assertEquals(SetStop.Interrupted, r.stop)
        assertEquals(1, site.orders)
        assertEquals(1, site.connPro)
        assertEquals(5000, ledgerInRound())
        assertNull(store.getPendingPurchase())
    }

    @Test fun `cancel while reading the balance before set 2 is an interruption, not an unknown balance`() {
        val (r, thrown) = inJob { buy(2, balance = { currentCoroutineContext().job.cancel(); yield(); 50_000 }) }

        assertNull(thrown)
        assertEquals(SetStop.Interrupted, r!!.stop)
        assertEquals(1, site.autoNo)
        assertNull(store.getPendingPurchase())
    }

    @Test fun `cancel inside set 1 before payment rethrows and clears PENDING`() {
        val (r, thrown) = cancelAt("/makeAutoNo.do", 1) { buy(2) }

        assertNull(r)
        assertTrue(thrown is CancellationException)
        assertEquals(0, site.connPro)
        assertNull(store.getPendingPurchase())
        assertEquals(0, ledgerInRound())
    }

    // ---------- 기록 실패 ----------

    @Test fun `record failure on a paid set stops with record-failed and keeps PENDING as the backup guard`() = runBlocking {
        site.connProReply[1] = { n -> commitOk = false; enc(setResponse(n, rows = 5)) }

        val r = buy(2)

        assertEquals(5, r.tickets.size)
        assertEquals(SetStop.RecordFailed, r.stop)
        assertTrue(r.recordFailed)
        assertEquals(1, site.autoNo)
        assertEquals(0, store.getLastPurchasedRound())
        assertEquals(SpendEntry(round, DAY, 5000), parsePending(store.getPendingPurchase()))
    }

    @Test fun `PENDING write failure before set 2 stops without sending`() = runBlocking {
        val r = buy(2, onSetStart = { set, _ -> if (set == 2) commitOk = false })

        assertEquals(5, r.tickets.size)
        assertEquals(SetStop.PendingWriteFailed, r.stop)
        assertEquals(1, site.autoNo)
        assertEquals(5000, ledgerInRound())
        assertNull(store.getPendingPurchase())
    }

    @Test fun `set 2 unknown with a failed record commit is flagged`() = runBlocking {
        site.connProReply[2] = { commitOk = false; html() }

        val r = buy(2)

        assertTrue(r.stop is SetStop.Unknown)
        assertTrue(r.recordFailed)
        assertEquals(5000, ledgerInRound())
        assertFalse(parsePendingLedgerOk(store.getPendingPurchase()))
    }

    // ---------- 진행 기록(예약 구매, 세트 수 2 이상) ----------

    @Test fun `progress is written with each confirmed set`() = runBlocking {
        val seen = mutableListOf<SetProgress?>()
        site.onRequest = { path, _ -> if (path == "/makeAutoNo.do") seen += parseSetProgress(store.getSetProgress()) }

        buy(3, writeProgress = true)

        assertEquals(
            listOf(null, SetProgress(round, OWNER, 3, 1, NUMBERS.take(1)), SetProgress(round, OWNER, 3, 2, NUMBERS.take(2))),
            seen,
        )
        assertEquals(SetProgress(round, OWNER, 3, 3, NUMBERS.take(3)), parseSetProgress(store.getSetProgress()))
    }

    @Test fun `progress counts confirmed sets only - an unknown set 2 leaves it at one`() = runBlocking {
        site.connProReply[2] = { html() }

        buy(3, writeProgress = true)

        assertEquals(SetProgress(round, OWNER, 3, 1, NUMBERS.take(1)), parseSetProgress(store.getSetProgress()))
    }

    @Test fun `no progress for a single set or when not asked`() = runBlocking {
        buy(1, writeProgress = true)
        assertNull(store.getSetProgress())
        disk.clear()
        buy(2, writeProgress = false)
        assertNull(store.getSetProgress())
    }

    // ---------- 프로세스 사망: 요청을 받는 순간의 디스크 사본으로 재실행한다(예외로 흉내 내지 않는다) ----------

    /** (a) 세트 1 connPro (b) 세트 2 makeAutoNo (c) 세트 2 connPro를 받는 순간의 디스크 사본. */
    private fun twoSetsWithDeathSnapshots(): Map<String, HashMap<String, Any?>> = runBlocking {
        val copies = mutableMapOf<String, HashMap<String, Any?>>()
        site.onRequest = { path, set ->
            when {
                path == "/connPro.do" && set == 1 -> copies["a"] = HashMap(disk)
                path == "/makeAutoNo.do" && set == 2 -> copies["b"] = HashMap(disk)
                path == "/connPro.do" && set == 2 -> copies["c"] = HashMap(disk)
            }
        }
        buy(2, writeProgress = true)
        site.onRequest = { _, _ -> }
        copies
    }

    /** 사본으로 새 프로세스처럼 예약 구매 재진입 판단을 돌리고, 통과하면 실제로 다시 산다. 더 나간 connPro 수를 돌려준다. */
    private fun rerunOn(copy: HashMap<String, Any?>): Pair<AutoReEntry, Int> = runBlocking {
        val reopened = mapStore(copy)
        val gate = AutoPurchaseWorker.reEntry(
            ZonedDateTime.now(clock),
            scopedRound = { accountScopedRound(reopened.getLastPurchasedRound(), reopened.getLastPurchaseOwner(), OWNER) },
            pendingRaw = { reopened.getPendingPurchase() },
        )
        val before = site.connPro
        if (gate is AutoReEntry.Proceed) buy(2, on = reopened, writeProgress = true)
        gate to site.connPro - before
    }

    @Test fun `rerun after process death at any point between sets sends no further payment`() {
        val copies = twoSetsWithDeathSnapshots()
        assertEquals(2, site.connPro)

        assertEquals(AutoReEntry.PendingUnresolved to 0, rerunOn(copies.getValue("a")))   // PENDING 가드
        assertEquals(AutoReEntry.AlreadyPurchased to 0, rerunOn(copies.getValue("b")))   // 회차 가드
        assertEquals(AutoReEntry.AlreadyPurchased to 0, rerunOn(copies.getValue("c")))   // 회차 가드
        assertEquals(2, rerunOn(HashMap()).second)   // 빈 디스크면 실제로 다시 산다 — 위 0회가 공허하지 않다
    }

    @Test fun `death states hold PENDING for the set in flight and guard plus ledger for paid sets`() {
        val copies = twoSetsWithDeathSnapshots()

        val a = mapStore(copies.getValue("a"))
        assertEquals(SpendEntry(round, DAY, 5000), parsePending(a.getPendingPurchase()))
        assertEquals(0, a.getLastPurchasedRound())
        assertEquals(0, ledgerInRound(a))

        for (key in listOf("b", "c")) {
            val s = mapStore(copies.getValue(key))
            assertEquals(round, s.getLastPurchasedRound())
            assertEquals(5000, ledgerInRound(s))
            assertEquals(SpendEntry(round, DAY, 5000), parsePending(s.getPendingPurchase()))
            assertEquals(SetProgress(round, OWNER, 2, 1, NUMBERS.take(1)), parseSetProgress(s.getSetProgress()))
        }
    }

    @Test fun `history with 10 tickets confirms set 2 from the death copy, 5 tickets do not`() {
        val c = mapStore(twoSetsWithDeathSnapshots().getValue("c"))
        val raw = c.getPendingPurchase()
        val expected = expectedRoundAmount(ledgerInRound(c), parsePending(raw)!!.amount, parsePendingLedgerOk(raw))

        assertEquals(10_000, expected)
        assertTrue(isRoundCoveredByHistory(round, expected, historyTickets(10)))
        assertFalse(isRoundCoveredByHistory(round, expected, historyTickets(5)))
    }

    @Test fun `a broken or discarded progress record does not change the re-entry decision`() {
        for ((key, copy) in twoSetsWithDeathSnapshots()) {
            val decision = rerunOn(HashMap(copy))

            val broken = HashMap(copy).apply { put(SecureKeys.SET_PROGRESS, """{"round":$round,"owner":"$OWNER","sets":2,"done":3,"numbers":[]}""") }
            assertNull(key, parseSetProgress(mapStore(broken).getSetProgress()))
            assertEquals(key, decision, rerunOn(broken))

            val discarded = HashMap(copy).also { mapStore(it).clearSetProgress() }
            assertNull(key, mapStore(discarded).getSetProgress())
            assertEquals(key, decision, rerunOn(discarded))
        }
    }

    private fun historyTickets(n: Int) = List(n) {
        Ticket720(round = round, jo = it % 5 + 1, number = NUMBERS[it / 5], purchaseDate = LocalDateTime.of(2026, 7, 16, 23, 0))
    }

    // ---------- 테스트 서버 ----------

    /** 세트 k = 지금까지 받은 makeAutoNo 수. 세트마다 다른 번호를 배정하고 connPro는 그 번호로 답한다. */
    inner class SetSite : Dispatcher() {
        @Volatile var autoNo = 0
        @Volatile var orders = 0
        @Volatile var connPro = 0
        val orderRejected = mutableSetOf<Int>()
        val connProReply = mutableMapOf<Int, (String) -> MockResponse>()
        var onRequest: (path: String, set: Int) -> Unit = { _, _ -> }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            when (path) {
                "/makeAutoNo.do" -> autoNo++
                "/makeOrderNo.do" -> orders++
                "/connPro.do" -> connPro++
            }
            onRequest(path, autoNo)
            return when {
                path.startsWith("/game/TotalGame.jsp") -> MockResponse().setBody("ok")
                path == "/game/pension720/game.jsp" ->
                    MockResponse().setBody("""<input name="USER_ID" value="t"/>""").addHeader("Set-Cookie", "JSESSIONID=$jses; Path=/")
                path == "/makeAutoNo.do" ->
                    enc("""{"resultCode":"100","selClsNo":"1,2,3,4,5","selLotNo":"${NUMBERS[autoNo - 1]}","round":"$round"}""")
                path == "/makeOrderNo.do" ->
                    if (autoNo in orderRejected) enc("""{"resultCode":"302","resultMsg":"판매 마감"}""")
                    else enc("""{"resultCode":"100","orderNo":"$autoNo","orderDate":"2026-07-16 23:03:23"}""")
                path == "/connPro.do" -> connProReply[autoNo]?.invoke(NUMBERS[autoNo - 1]) ?: enc(setResponse(NUMBERS[autoNo - 1], rows = 5))
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private fun html() = MockResponse().setBody("<html><body>error ocurred!</body></html>")

    private fun enc(json: String) = MockResponse().setBody(JSONObject().put("q", Crypto720.encrypt(json, jses)).toString())

    /** 실측 connPro 응답 형식 — payload를 resultMsg에 JSON 문자열로 중첩, 행은 콤마 구분. */
    private fun setResponse(number: String, rows: Int): String {
        val info = (1..rows).joinToString(",") { "$number|202607180312725|100$it|$round|$it" }
        val inner = JSONObject().put("resultCode", "100").put("resultMessage", JSONObject.NULL)
            .put("data", JSONObject().put("ltPrchsQty", rows).put("prchsLtNoInfoLstCn", info))
        return JSONObject().put("resultCode", "100").put("resultMsg", inner.toString()).toString()
    }

    class MutableClock(@Volatile var now: Instant) : Clock() {
        override fun getZone(): ZoneId = Round720.KST
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = now
    }

    private companion object {
        const val OWNER = "umi"
        const val DAY = 20_650L
        val NUMBERS = listOf("574067", "012345", "998877", "246810", "135791")
    }
}
