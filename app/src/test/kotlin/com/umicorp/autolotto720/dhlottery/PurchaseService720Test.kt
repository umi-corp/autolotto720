package com.umicorp.autolotto720.dhlottery

import com.umicorp.autolotto720.PurchaseFailure
import com.umicorp.autolotto720.classifyPurchaseFailure
import com.umicorp.autolotto720.data.FallbackPolicy
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.Slot720
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.Instant

/**
 * PurchaseService720 테스트 — 라이브 계약(makeAutoNo→makeOrderNo→connPro, AES q 왕복)을 MockWebServer로
 * 재현한다. 서버 응답은 [Crypto720]로 실제 암호화(같은 JSESSIONID passphrase)해 서비스의 복호화·파싱을
 * 실경로로 검증한다. 핵심 불변식: 게임 수 검증이 네트워크보다 먼저, connPro는 단발(재시도 없음),
 * 결제 단계(connPro) 이전 실패는 connPro에 닿지 않는다.
 */
class PurchaseService720Test {

    private lateinit var server: MockWebServer
    private lateinit var auth: AuthService
    private lateinit var session: DhlotterySession
    private lateinit var clock: Clock

    // 32자 이상 — passphrase = substring(0,32).
    private val jses = "TESTSESSION0123456789ABCDEFGHIJKLMNOP"

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val baseUrl = server.url("/").toString().trimEnd('/')
        session = DhlotterySession(baseUrl = baseUrl, olottoUrl = baseUrl, elUrl = baseUrl)
        auth = AuthService(session)
        clock = Clock.fixed(Instant.parse("2026-07-16T14:00:00Z"), Round720.KST) // 목 23시 KST → 판매회차
    }

    @After
    fun tearDown() = server.shutdown()

    private fun enc(json: String) = MockResponse().setBody(JSONObject().put("q", Crypto720.encrypt(json, jses)).toString())

    // 성공 응답: data.prchsLtNoInfoLstCn = "번호|주문번호|일련번호|회차|조" (라이브 실측).
    private fun prchsInfo(number: String, jo: Int) = """{"resultCode":"100","data":{"ltPrchsQty":1,"prchsLtNoInfoLstCn":"$number|202607170194572|100000920543794|325|$jo"}}"""

    /** 정상 4단계 디스패처. */
    private fun happyDispatcher(number: String = "574067", jo: Int = 1) = object : Dispatcher() {
        override fun dispatch(req: RecordedRequest): MockResponse = when {
            req.path?.startsWith("/game/TotalGame.jsp") == true -> MockResponse().setBody("ok")
            req.path == "/game/pension720/game.jsp" ->
                MockResponse().setBody("""<input type="hidden" name="USER_ID" value="tester"/>""")
                    .addHeader("Set-Cookie", "JSESSIONID=$jses; Path=/")
            req.path == "/makeAutoNo.do" ->
                enc("""{"resultCode":"100","selClsNo":"$jo","selLotNo":"$number","autoSelSet":"S","round":"325"}""")
            req.path == "/makeOrderNo.do" ->
                enc("""{"resultCode":"100","orderNo":"202607160181144","orderDate":"2026-07-16 23:03:23"}""")
            req.path == "/connPro.do" -> enc(prchsInfo(number, jo))
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun service() = PurchaseService720(auth, session, clock)

    // round는 이제 호출부 주입(TOCTOU 제거) — 테스트도 고정 clock 기준 회차를 넘긴다.
    private fun theRound() = Round720.getUpcomingDrawRound(java.time.ZonedDateTime.now(clock))

    @Test
    fun `rejects zero games before any network call`() = runBlocking {
        val ex = runCatching { service().purchase(0, theRound()) }.exceptionOrNull()
        assertTrue(ex is DhlotteryException && ex.message!!.contains("게임 수"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `rejects six games before any network call`() = runBlocking {
        val ex = runCatching { service().purchase(6, theRound()) }.exceptionOrNull()
        assertTrue(ex is DhlotteryException && ex.message!!.contains("게임 수"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `single game happy path parses sold ticket`() = runBlocking {
        server.dispatcher = happyDispatcher(number = "574067", jo = 1)
        val result = service().purchase(1, theRound())
        assertEquals(Round720.getUpcomingDrawRound(java.time.ZonedDateTime.now(clock)), result.round)
        assertEquals(1, result.tickets.size)
        assertEquals(1000, result.amount)
        assertEquals(1, result.tickets[0].jo)
        assertEquals("574067", result.tickets[0].number)
    }

    @Test
    fun `connPro failure throws and is not retried`() = runBlocking {
        var connProCount = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse = when {
                req.path?.startsWith("/game/TotalGame.jsp") == true -> MockResponse().setBody("ok")
                req.path == "/game/pension720/game.jsp" ->
                    MockResponse().setBody("ok").addHeader("Set-Cookie", "JSESSIONID=$jses; Path=/")
                req.path == "/makeAutoNo.do" ->
                    enc("""{"resultCode":"100","selClsNo":"1","selLotNo":"574067","round":"325"}""")
                req.path == "/makeOrderNo.do" ->
                    enc("""{"resultCode":"100","orderNo":"1","orderDate":"2026-07-16 23:03:23"}""")
                req.path == "/connPro.do" -> { connProCount++; enc("""{"resultCode":"E002","resultMsg":"구매 진행중인 복권 존재"}""") }
                else -> MockResponse().setResponseCode(404)
            }
        }
        val ex = runCatching { service().purchase(1, theRound()) }.exceptionOrNull()
        assertTrue(ex is DhlotteryException && ex.message!!.contains("구매 실패"))
        assertEquals(1, connProCount) // 단발 — 재시도 없음
    }

    @Test
    fun `makeOrderNo failure does not reach connPro (no charge)`() = runBlocking {
        var connProCount = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse = when {
                req.path?.startsWith("/game/TotalGame.jsp") == true -> MockResponse().setBody("ok")
                req.path == "/game/pension720/game.jsp" ->
                    MockResponse().setBody("ok").addHeader("Set-Cookie", "JSESSIONID=$jses; Path=/")
                req.path == "/makeAutoNo.do" ->
                    enc("""{"resultCode":"100","selClsNo":"1","selLotNo":"574067","round":"325"}""")
                req.path == "/makeOrderNo.do" -> enc("""{"resultCode":"302","resultMsg":"판매 마감"}""")
                req.path == "/connPro.do" -> { connProCount++; enc("""{"resultCode":"100"}""") }
                else -> MockResponse().setResponseCode(404)
            }
        }
        val ex = runCatching { service().purchase(1, theRound()) }.exceptionOrNull()
        assertTrue(ex is DhlotteryException && ex.message!!.contains("주문 생성"))
        assertEquals(0, connProCount) // 결제 단계 미도달
    }

    @Test
    fun `second game failure keeps first ticket as partial success`() = runBlocking {
        var connProCount = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse = when {
                req.path?.startsWith("/game/TotalGame.jsp") == true -> MockResponse().setBody("ok")
                req.path == "/game/pension720/game.jsp" ->
                    MockResponse().setBody("ok").addHeader("Set-Cookie", "JSESSIONID=$jses; Path=/")
                req.path == "/makeAutoNo.do" ->
                    enc("""{"resultCode":"100","selClsNo":"1","selLotNo":"574067","round":"325"}""")
                req.path == "/makeOrderNo.do" ->
                    enc("""{"resultCode":"100","orderNo":"1","orderDate":"2026-07-16 23:03:23"}""")
                req.path == "/connPro.do" -> {
                    connProCount++
                    if (connProCount == 1) enc(prchsInfo("574067", 1))
                    else enc("""{"resultCode":"E110","resultMsg":"구매 한도 초과"}""")   // 한도 소진(실측 시나리오)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        val result = service().purchase(5, theRound())
        assertEquals(1, result.tickets.size)                     // 성공분 보존
        assertEquals(1000, result.amount)
        assertEquals(1, result.partialFailure?.unknownGames)    // connPro의 비-100 코드는 결과 불명
        assertEquals(3, result.partialFailure?.notTriedGames)
        assertTrue(result.partialFailure?.cause is DhlotteryException)
        assertEquals(2, connProCount)                            // 실패 후 잔여 게임 미진행(추가 결제 없음)
    }

    private fun cfg(vararg slots: Slot720, fallback: FallbackPolicy = FallbackPolicy.REASSIGN_ALL) =
        NumberConfig720(
            (slots.toList() + List(5) { Slot720.Unset }).take(5),
            fallback, NumberConfig720.CURRENT_SCHEMA, 1L,
        )

    /** 수동 지정번호 디스패처. checkVerifyNo가 [available]에 따라 비점유/점유(추천) 응답. */
    private fun manualDispatcher(available: Boolean, number: String, jo: Int, autoNumber: String = "999999", autoJo: Int = 4) =
        object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse = when {
                req.path?.startsWith("/game/TotalGame.jsp") == true -> MockResponse().setBody("ok")
                req.path == "/game/pension720/game.jsp" ->
                    MockResponse().setBody("""<input type="hidden" name="USER_ID" value="tester99"/>""")
                        .addHeader("Set-Cookie", "JSESSIONID=$jses; Path=/")
                // 실측 형식: resultMsg=resultCode/verifyYn/recommendYN/회차/셋트/조/번호/타입 (N=가능, Y=점유)
                req.path == "/checkVerifyNo.do" ->
                    enc("""{"resultCode":"100","resultMsg":"100/Y/${if (available) "N" else "Y"}/325/S/$jo/$number/M"}""")
                req.path == "/makeAutoNo.do" ->  // 폴백 자동 배정용
                    enc("""{"resultCode":"100","selClsNo":"$autoJo","selLotNo":"$autoNumber","round":"325"}""")
                req.path == "/makeOrderNo.do" ->
                    enc("""{"resultCode":"100","orderNo":"1","orderDate":"2026-07-16 23:03:23"}""")
                // 수동 가능 → 지정번호 구매, 점유(폴백) → 자동 재배정 번호 구매. (q는 암호문이라 available로 결정)
                req.path == "/connPro.do" ->
                    enc(if (available) prchsInfo(number, jo) else prchsInfo(autoNumber, autoJo))
                else -> MockResponse().setResponseCode(404)
            }
        }

    @Test
    fun `config semiauto buys assigned number in chosen group`() = runBlocking {
        server.dispatcher = happyDispatcher(number = "123456", jo = 2)
        val r = service().purchase(cfg(Slot720.SemiAuto(2)), theRound())
        assertEquals(1, r.tickets.size)
        assertEquals(2, r.tickets[0].jo)
        assertEquals("123456", r.tickets[0].number)
    }

    @Test
    fun `config empty throws before network`() = runBlocking {
        val ex = runCatching { service().purchase(cfg(), theRound()) }.exceptionOrNull()
        assertTrue(ex is DhlotteryException && ex.message!!.contains("구매할 게임이 없습니다"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `config manual available buys exact number`() = runBlocking {
        server.dispatcher = manualDispatcher(available = true, number = "111111", jo = 3)
        val r = service().purchase(cfg(Slot720.Manual(3, listOf(1, 1, 1, 1, 1, 1))), theRound())
        assertEquals(1, r.tickets.size)
        assertEquals(3, r.tickets[0].jo)
        assertEquals("111111", r.tickets[0].number)
    }

    @Test
    fun `config manual taken with GIVE_UP skips returns empty result (not error)`() = runBlocking {
        server.dispatcher = manualDispatcher(available = false, number = "111111", jo = 3)
        // 점유 + 구매 포기 = 정책상 정상 결과(오류 아님) → 빈 티켓/0원.
        val r = service().purchase(cfg(Slot720.Manual(3, listOf(1, 1, 1, 1, 1, 1)), fallback = FallbackPolicy.GIVE_UP), theRound())
        assertTrue(r.tickets.isEmpty())
        assertEquals(0, r.amount)
    }

    @Test
    fun `config manual taken with KEEP_GROUP reassigns auto number`() = runBlocking {
        server.dispatcher = manualDispatcher(available = false, number = "111111", jo = 3, autoNumber = "888888", autoJo = 3)
        val r = service().purchase(cfg(Slot720.Manual(3, listOf(1, 1, 1, 1, 1, 1)), fallback = FallbackPolicy.KEEP_GROUP_RANDOM), theRound())
        assertEquals(1, r.tickets.size)
        assertEquals("888888", r.tickets[0].number)   // 지정번호 대신 자동 재배정
    }

    @Test
    fun `html error response treated as unknown result (no crash)`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(req: RecordedRequest): MockResponse = when {
                req.path?.startsWith("/game/TotalGame.jsp") == true -> MockResponse().setBody("ok")
                req.path == "/game/pension720/game.jsp" ->
                    MockResponse().setBody("ok").addHeader("Set-Cookie", "JSESSIONID=$jses; Path=/")
                req.path == "/makeAutoNo.do" ->
                    enc("""{"resultCode":"100","selClsNo":"1","selLotNo":"574067","round":"325"}""")
                req.path == "/makeOrderNo.do" ->
                    enc("""{"resultCode":"100","orderNo":"1","orderDate":"2026-07-16 23:03:23"}""")
                req.path == "/connPro.do" -> MockResponse().setBody("<html><body>error ocurred!</body></html>")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val ex = runCatching { service().purchase(1, theRound()) }.exceptionOrNull()
        assertTrue(ex is DhlotteryException && ex.message!!.contains("결과 불명"))
    }

    /** [cancelAt] 경로 요청을 처리하는 동안 구매 코루틴을 취소한다 — WorkManager 중단과 같은 신호. */
    private class CancellingDispatcher(private val cancelAt: String, private val happy: Dispatcher) : Dispatcher() {
        val buyer = CompletableDeferred<Job>()
        var connProCount = 0
        override fun dispatch(req: RecordedRequest): MockResponse {
            if (req.path == cancelAt) runBlocking { buyer.await().cancel() }
            if (req.path == "/connPro.do") connProCount++
            return happy.dispatch(req)
        }
    }

    @Test
    fun `cancellation during a payment stops later games and keeps the paid ticket`() = runBlocking {
        val dispatcher = CancellingDispatcher("/connPro.do", happyDispatcher())
        server.dispatcher = dispatcher
        var result: PurchaseResult720? = null
        val job = launch(Dispatchers.Default) { result = service().purchase(3, theRound()) }
        dispatcher.buyer.complete(job)
        job.join()
        assertEquals(1, dispatcher.connProCount)
        assertEquals(1, result?.tickets?.size)
        assertEquals(1000, result?.amount)
        assertEquals(PartialFailure(unknownGames = 0, notTriedGames = 2, cause = result!!.partialFailure!!.cause), result!!.partialFailure)
    }

    @Test
    fun `cancellation before the first payment sends no connPro`() = runBlocking {
        val dispatcher = CancellingDispatcher("/game/pension720/game.jsp", happyDispatcher())
        server.dispatcher = dispatcher
        var thrown: Throwable? = null
        val job = launch(Dispatchers.Default) {
            try { service().purchase(3, theRound()) } catch (e: Throwable) { thrown = e }
        }
        dispatcher.buyer.complete(job)
        job.join()
        assertEquals(0, dispatcher.connProCount)
        assertTrue(thrown is CancellationException)
    }

    private val html = MockResponse().setBody("<html><body>error ocurred!</body></html>").addHeader("Content-Type", "text/html;charset=UTF-8")

    /** 정상 서버에서 [path]의 [nth]번째 응답만 [reply]로 바꾼다. 받은 요청 경로는 [paths]에 쌓인다. */
    private fun replyOn(path: String, nth: Int, reply: MockResponse) = object : Dispatcher() {
        val paths = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val normal = happyDispatcher()
        override fun dispatch(req: RecordedRequest): MockResponse {
            paths += req.path!!
            return if (req.path == path && paths.count { it == path } == nth) reply else normal.dispatch(req)
        }
    }

    @Test
    fun `payment request is never sent twice for one game`() = runBlocking {
        val broken = mapOf(
            "dropped connection" to MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST),
            "408" to MockResponse().setResponseCode(408),
            "503 retry now" to MockResponse().setResponseCode(503).addHeader("Retry-After", "0"),
        )
        val sent = broken.mapValues { (_, reply) ->
            val fake = replyOn("/connPro.do", 2, reply)
            server.dispatcher = fake
            service().purchase(2, theRound())
            fake.paths.count { it == "/connPro.do" }
        }
        assertEquals(mapOf("dropped connection" to 2, "408" to 2, "503 retry now" to 2), sent)
    }

    @Test
    fun `order request still recovers from a dropped connection`() = runBlocking {
        val fake = replyOn("/makeOrderNo.do", 1, MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.dispatcher = fake
        assertEquals(1, service().purchase(1, theRound()).tickets.size)
        assertEquals(2, fake.paths.count { it == "/makeOrderNo.do" })
    }

    private fun counts(r: PurchaseResult720) = r.partialFailure!!.let { listOf(r.tickets.size, it.unknownGames, it.rejectedGames, it.notTriedGames) }

    @Test
    fun `unreadable payment reply leaves one game unknown and the rest not tried`() = runBlocking {
        val fake = replyOn("/connPro.do", 2, html)
        server.dispatcher = fake
        val r = service().purchase(5, theRound())
        assertEquals(listOf(1, 1, 0, 3), counts(r))
        assertEquals("서버 응답 오류 (/connPro.do, HTTP 200) — 결과 불명, 재시도 금지", r.partialFailure?.cause?.message)
        assertEquals(2, fake.paths.count { it == "/connPro.do" })
    }

    @Test
    fun `every failure after the payment request was sent is unknown`() = runBlocking {
        val replies = mapOf(
            "dropped" to MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST),
            "cut json" to MockResponse().setBody("""{"q":"ab"""),
            "other key" to MockResponse().setBody(JSONObject().put("q", Crypto720.encrypt("""{"resultCode":"100"}""", "X$jses")).toString()),
        )
        replies.forEach { (name, reply) ->
            server.dispatcher = replyOn("/connPro.do", 2, reply)
            val r = service().purchase(3, theRound())
            assertEquals(name, listOf(1, 1, 0, 1), counts(r))
            assertTrue(name, classifyPurchaseFailure(r.partialFailure!!.cause) is PurchaseFailure.Unknown)
        }
    }

    @Test
    fun `failure before the payment request is a rejected game, never an unknown one`() = runBlocking {
        val replies = mapOf(
            "html" to html,
            "dropped twice" to MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START),
            "sold out" to enc("""{"resultCode":"302","resultMsg":"판매 마감"}"""),
            "no order number" to enc("""{"resultCode":"100"}"""),
        )
        replies.forEach { (name, reply) ->
            var orders = 0
            val normal = happyDispatcher()
            var payments = 0
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(req: RecordedRequest): MockResponse {
                    if (req.path == "/connPro.do") payments++
                    return if (req.path == "/makeOrderNo.do" && ++orders >= 2) reply else normal.dispatch(req)
                }
            }
            val r = service().purchase(5, theRound())
            assertEquals(name, listOf(1, 0, 1, 3), counts(r))
            assertTrue(name, classifyPurchaseFailure(r.partialFailure!!.cause) is PurchaseFailure.Rejected)
            assertEquals(name, 1, payments)
        }
    }

    @Test
    fun `first payment unknown reports one unknown game and four not tried`() = runBlocking {
        server.dispatcher = replyOn("/connPro.do", 1, html)
        val e = runCatching { service().purchase(5, theRound()) }.exceptionOrNull() as PaymentUnknownException
        assertEquals(1, e.games)
        assertEquals(4, e.notTriedGames)
    }

    @Test
    fun `lost connection before the first payment is rejected`() = runBlocking {
        server.shutdown()
        val e = runCatching { service().purchase(5, 348) }.exceptionOrNull()!!
        assertTrue("$e", classifyPurchaseFailure(e) is PurchaseFailure.Rejected)
    }

    private suspend fun diagnosisOf(reply: MockResponse): String {
        server.dispatcher = replyOn("/connPro.do", 2, reply)
        val cause = service().purchase(2, theRound()).partialFailure!!.cause as PaymentUnknownException
        return cause.diagnosis.toString().replace(Regex("""\+\d+ms"""), "+Nms")
    }

    @Test
    fun `diagnosis names the reply without its content`() = runBlocking {
        val redirect = MockResponse().setResponseCode(302)
            .addHeader("Location", "/tester/pt720/login.do;jsessionid=SECRET?id=tester")
            .addHeader("Set-Cookie", "JSESSIONID=ROTATED; Path=/")
        assertEquals("HTTP 200 · text/html · server-error 40 \"error ocurred!\" · pay#2 +Nms", diagnosisOf(html))
        assertEquals("HTTP 302 · /#/#/login.do · empty 0 · pay#2 +Nms · new-session", diagnosisOf(redirect))
        assertEquals("HTTP 403 · other 13 · pay#2 +Nms", diagnosisOf(MockResponse().setResponseCode(403).setBody("tester99 1234")))
        assertEquals("HTTP 200 · json 8 · JSONException · pay#2 +Nms", diagnosisOf(MockResponse().setBody("""{"q":"ab""")))
        assertTrue(diagnosisOf(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)).endsWith("Exception · pay#2 +Nms"))
    }

    @Test
    fun `server text that carries ticket or order numbers never reaches the reason`() = runBlocking {
        val reply = enc(JSONObject().put("resultCode", "120").put("resultMsg", """{"data":{"prchsLtNoInfoLstCn":"574067|202607170194572|1|325|1"}}""").toString())
        server.dispatcher = replyOn("/connPro.do", 2, reply)
        val cause = service().purchase(2, theRound()).partialFailure!!.cause
        assertEquals("구매 실패(code=120): 결과 불명 — 내역으로 대조하세요", cause.message)
    }

    @Test
    fun `unknown payment names the exact ticket it asked for`() = runBlocking {
        server.dispatcher = replyOn("/connPro.do", 2, html)
        val payment = service().purchase(2, theRound()).partialFailure!!.payment!!
        assertEquals(listOf("1:574067"), payment.tickets)
    }

    @Test
    fun `payment request counts as sent only when its body goes out`() {
        var sent = 0
        server.dispatcher = happyDispatcher()
        session.postOnce(session.el("/x"), "q=1") { sent++ }.close()
        assertEquals(1, sent)
        server.shutdown()
        assertTrue(runCatching { DhlotterySession(elUrl = session.elUrl).run { postOnce(el("/x"), "q=1") { sent++ } } }.isFailure)
        assertEquals(1, sent)
    }

    @Test
    fun `payment without any reply names no http status`() = runBlocking {
        server.dispatcher = replyOn("/connPro.do", 2, MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val cause = service().purchase(2, theRound()).partialFailure!!.cause
        assertEquals("서버 응답 오류 (/connPro.do) — 결과 불명, 재시도 금지", cause.message)
    }
}
