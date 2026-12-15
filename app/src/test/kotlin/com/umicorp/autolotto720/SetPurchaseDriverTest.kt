package com.umicorp.autolotto720

import com.umicorp.autolotto720.data.BudgetGuard
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.SpendEntry
import com.umicorp.autolotto720.dhlottery.AuthService
import com.umicorp.autolotto720.dhlottery.Crypto720
import com.umicorp.autolotto720.dhlottery.DhlotteryException
import com.umicorp.autolotto720.dhlottery.DhlotterySession
import com.umicorp.autolotto720.dhlottery.PurchaseResult720
import com.umicorp.autolotto720.dhlottery.PurchaseService720
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.dhlottery.SetStop
import kotlinx.coroutines.runBlocking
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
import java.time.Clock
import java.time.Instant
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
        writeProgress: Boolean = false,
        balance: suspend () -> Int? = { 50_000 },
        onSetStart: (Int, Int) -> Unit = { _, _ -> },
    ): PurchaseResult720 {
        val service = PurchaseService720(AuthService(session), session, fixed)
        return buySets(
            count, round, DAY, OWNER, on, clock,
            purchase = { config, r -> service.purchase(config, r) },
            balance = { balanceCalls++; balance() },
            writeProgress = writeProgress,
            onSetStart = onSetStart,
        )
    }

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
