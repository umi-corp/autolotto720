package com.umicorp.autolotto720.dhlottery

import com.umicorp.autolotto720.PurchaseFailure
import com.umicorp.autolotto720.classifyPurchaseFailure
import com.umicorp.autolotto720.data.FallbackPolicy
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.Slot720
import com.umicorp.autolotto720.scheduler.AutoPurchaseWorker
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.URLDecoder
import java.time.Clock
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** 직접 정한 같은 번호 1~5조를 모든조 주문 하나로 사는 경로. 가짜 서버가 받은 요청 순서와 필드로 확인한다. */
class SameNumberSetTest {
    private val jses = "TESTSESSION0123456789ABCDEFGHIJKLMNOP"
    private val round = 350
    private val clock = Clock.fixed(Instant.parse("2027-01-01T03:00:00Z"), Round720.KST)
    private lateinit var server: MockWebServer
    private lateinit var session: DhlotterySession
    private val site = Site()

    @Before fun setUp() {
        server = MockWebServer().apply { start(); dispatcher = site }
        val base = server.url("/").toString().trimEnd('/')
        session = DhlotterySession(baseUrl = base, olottoUrl = base, elUrl = base)
    }

    @After fun tearDown() = server.shutdown()

    private fun enc(json: String) = MockResponse().setBody(JSONObject().put("q", Crypto720.encrypt(json, jses)).toString())
    private fun html(body: String = "<html>x</html>") = MockResponse().setBody(body).addHeader("Content-Type", "text/html;charset=UTF-8")

    /** 공식 화면 응답(344회 실측)과 같은 필드의 번호 확인 답. */
    private fun verdict(form: Map<String, String>, verify: String = "Y", recommend: String = "N", number: String = form.getValue("SEL_NO"), round: Int = this.round) =
        enc(
            JSONObject().put("resultCode", "100")
                .put("resultMsg", "100/$verify/$recommend/$round/${form["AUTO_SEL_SET"]}/${form["SEL_CLASS"]}/$number/M")
                .put("verifyYn", verify).put("recommendYN", recommend).put("round", "$round")
                .put("autoSelSet", form["AUTO_SEL_SET"]).put("selClsNo", form["SEL_CLASS"]).put("selLotNo", number).toString(),
        )

    private fun receipt(tickets: List<String>): MockResponse {
        val rows = tickets.joinToString(",") { "${it.drop(1)}|1|1|$round|${it.first()}" }
        val inner = JSONObject().put("data", JSONObject().put("prchsLtNoInfoLstCn", rows))
        return enc(JSONObject().put("resultCode", "100").put("resultMsg", inner.toString()).toString())
    }

    private inner class Site : Dispatcher() {
        val log = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
        var onVerify: (Map<String, String>) -> MockResponse = { verdict(it) }
        var onOrder: () -> MockResponse = { enc("""{"resultCode":"100","orderNo":"77","orderDate":"2027-01-01 12:00:03"}""") }
        var onPay: (Map<String, String>) -> MockResponse = { receipt(it.getValue("BUY_NO").split(",")) }

        var userId = "tester"

        fun sent(path: String) = log.filter { it.first == path }.map { it.second }
        val posts get() = log.map { it.first }.filter { it.endsWith(".do") }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path!!.substringBefore('?')
            val form = request.body.readUtf8().takeIf { it.startsWith("q=") }?.let { q ->
                Crypto720.decrypt(q.drop(2).replace("%252B", "+").replace("%2F", "/").replace("%3D", "="), jses)
                    .split("&").associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            }.orEmpty()
            log += path to form
            return when (path) {
                "/game/TotalGame.jsp" -> MockResponse().setBody("ok")
                "/game/pension720/game.jsp" -> MockResponse().setBody("""<input name="USER_ID" value="$userId"/>""")
                    .addHeader("Set-Cookie", "JSESSIONID=$jses; Path=/")
                "/checkVerifyNo.do" -> onVerify(form)
                "/makeAutoNo.do" -> enc("""{"resultCode":"100","selClsNo":"${form["SEL_CLASS"]}","selLotNo":"999999","round":"$round"}""")
                "/makeOrderNo.do" -> onOrder()
                "/connPro.do" -> onPay(form)
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private fun manual(group: Int, number: String = "012345") = Slot720.Manual(group, number.map { it - '0' })
    private fun config(vararg slots: Slot720, fallback: FallbackPolicy = FallbackPolicy.GIVE_UP) =
        NumberConfig720.empty().copy(slots = List(5) { slots.getOrElse(it) { Slot720.Unset } }, fallback = fallback)

    /** 지정번호 주문 하나의 요청 순서. */
    private val chosen = listOf("/checkVerifyNo.do", "/makeOrderNo.do", "/connPro.do")
    private val sameNumber = config(manual(3), manual(1), manual(5), manual(2), manual(4))
    private fun buy(config: NumberConfig720 = sameNumber) =
        runBlocking { PurchaseService720(AuthService(session), session, clock).purchase(config, round) }

    @Test fun `same number in groups 1 to 5 in any slot order is checked, ordered and paid once`() {
        val r = buy()

        assertEquals(chosen, site.posts)
        assertEquals((1..5).map { it to "012345" }, r.tickets.map { it.jo to it.number })
        assertEquals(5_000, r.amount)
        assertEquals(null, r.partialFailure)
    }

    @Test fun `check, order and payment carry the chosen number as a manual all-groups order`() {
        buy()

        val asked = mapOf(
            "ROUND" to "350", "SEL_NO" to "012345", "BUY_CNT" to "5", "AUTO_SEL_SET" to "SA", "SEL_CLASS" to "", "BUY_TYPE" to "M", "ACCS_TYPE" to "01",
        )
        assertEquals(listOf(asked), site.sent("/checkVerifyNo.do"))
        assertEquals(listOf(asked), site.sent("/makeOrderNo.do"))
        val payment = site.sent("/connPro.do").single()
        val expected = mapOf(
            "BUY_NO" to "1012345,2012345,3012345,4012345,5012345", "BUY_CNT" to "5", "BUY_SET_TYPE" to "SA,SA,SA,SA,SA",
            "BUY_TYPE" to "M,M,M,M,M,", "orderNo" to "77", "USER_ID" to "tester", "set_type" to "SA", "selnum" to "012345",
            "buytype" to "M", "auto_process" to "N", "verifyYN" to "Y", "curpay" to "5000",
        )
        assertEquals(expected, payment.filterKeys { it in expected })
    }

    /** 모든조 확인과 2조 확인에는 살 수 없다고, 나머지 조에는 살 수 있다고 답한다. */
    private fun takenInGroup2(verify: String = "Y", recommend: String = "Y"): (Map<String, String>) -> MockResponse = { form ->
        if (form["AUTO_SEL_SET"] == "SA" || form["SEL_CLASS"] == "2") verdict(form, verify, recommend, number = "111111") else verdict(form)
    }

    @Test fun `a taken group falls back to buying game by game without an all-groups order`() {
        for ((verify, recommend) in listOf("Y" to "Y", "N" to "N")) {
            site.log.clear()
            site.onVerify = takenInGroup2(verify, recommend)

            val r = buy()

            assertEquals(listOf(3, 1, 5, 4), r.tickets.map { it.jo })
            assertEquals(List(4) { "1" }, site.sent("/makeOrderNo.do").map { it["BUY_CNT"] })
            assertEquals(List(4) { "1" }, site.sent("/connPro.do").map { it["BUY_CNT"] })
            assertEquals(6, site.sent("/checkVerifyNo.do").size)
        }
    }

    @Test fun `the saved choice for a taken number is kept in the fallback`() {
        site.onVerify = takenInGroup2()

        val kept = buy(sameNumber.copy(fallback = FallbackPolicy.KEEP_GROUP_RANDOM)).tickets.associate { it.jo to it.number }
        assertEquals(mapOf(3 to "012345", 1 to "012345", 5 to "012345", 2 to "999999", 4 to "012345"), kept)

        val moved = buy(sameNumber.copy(fallback = FallbackPolicy.REASSIGN_ALL)).tickets.map { it.jo to it.number }
        assertEquals(listOf(3 to "012345", 1 to "012345", 5 to "012345", 3 to "999999", 4 to "012345"), moved)
    }

    private fun rejection(): DhlotteryException = runCatching { buy() }.exceptionOrNull() as DhlotteryException

    @Test fun `an unreadable or unknown check stops before any order and says nothing was bought`() {
        val answers = mapOf<String, (Map<String, String>) -> MockResponse>(
            "html" to { html() },
            "dropped" to { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) },
            "unknown code" to { enc("""{"resultCode":"303","resultMsg":"요청 티켓의 검증이 되지 않았습니다"}""") },
            "no verdict" to { enc("""{"resultCode":"100"}""") },
            "strange verdict" to { verdict(it, verify = "Y", recommend = "X") },
            "other round" to { verdict(it, round = 349) },
            "other number" to { verdict(it, number = "543210") },
            "one group only" to { verdict(it + ("AUTO_SEL_SET" to "S") + ("SEL_CLASS" to "1")) },
        )
        answers.forEach { (name, answer) ->
            site.log.clear()
            site.onVerify = answer

            val e = rejection()

            assertTrue("$name: ${e.message}", e.message!!.startsWith("5게임은 구매되지 않았습니다.\n사유: "))
            assertEquals("scheduled purchase notification", e.message, AutoPurchaseWorker.failureBody("[purchase] ${e.message}", false))
            assertTrue(name, classifyPurchaseFailure(e) is PurchaseFailure.Rejected)
            assertEquals(name, setOf("/checkVerifyNo.do"), site.posts.toSet())
        }
    }

    @Test fun `a failed order ends the purchase without buying game by game`() {
        val answers = listOf(html(), enc("""{"resultCode":"302","resultMsg":"판매 마감"}"""), enc("""{"resultCode":"100"}"""))
        answers.forEach { answer ->
            site.log.clear()
            site.onOrder = { answer }

            val e = rejection()

            assertTrue(e.message, e.message!!.startsWith("5게임은 구매되지 않았습니다.\n사유: "))
            assertTrue(classifyPurchaseFailure(e) is PurchaseFailure.Rejected)
            assertEquals(listOf("/checkVerifyNo.do", "/makeOrderNo.do"), site.posts)
        }
    }

    private val allFive = listOf("1:012345", "2:012345", "3:012345", "4:012345", "5:012345")

    @Test fun `an unknown payment is sent once and names all five tickets`() {
        val answers = mapOf<String, (Map<String, String>) -> MockResponse>(
            "html" to { html() },
            "dropped" to { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) },
            "refused code" to { enc("""{"resultCode":"120","resultMsg":"x"}""") },
            "no ticket" to { receipt(emptyList()) },
            "other number" to { receipt(listOf("1012345", "2012345", "3999999", "4012345", "5012345")) },
            "same group twice" to { receipt(listOf("1012345", "2012345", "3012345", "4012345", "4012345")) },
        )
        answers.forEach { (name, answer) ->
            site.log.clear()
            site.onPay = answer

            val e = runCatching { buy() }.exceptionOrNull()

            assertEquals(name, allFive, (e as PaymentUnknownException).tickets)
            assertEquals(name, 0, e.notTriedGames)
            assertEquals(name, chosen, site.posts)
        }
    }

    @Test fun `a receipt for three groups names the two groups still unknown`() {
        site.onPay = { receipt(listOf("1012345", "4012345", "5012345")) }

        val r = buy()

        assertEquals(listOf(1, 4, 5), r.tickets.map { it.jo })
        assertEquals(3_000, r.amount)
        assertEquals(2, r.partialFailure?.unknownGames)
        assertEquals(listOf("2:012345", "3:012345"), r.partialFailure?.unknownTickets)
    }

    @Test fun `a purchase cancelled during the check sends no order`() = runBlocking {
        val buyer = CompletableDeferred<Job>()
        site.onVerify = { runBlocking { buyer.await().cancel() }; verdict(it) }
        var thrown: Throwable? = null

        val job = launch(Dispatchers.Default) {
            try { PurchaseService720(AuthService(session), session, clock).purchase(sameNumber, round) } catch (e: Throwable) { thrown = e }
        }
        buyer.complete(job)
        job.join()

        assertTrue("$thrown", thrown is CancellationException)
        assertEquals(listOf("/checkVerifyNo.do"), site.posts)
    }

    @Test fun `every other set of games is still bought one order per game`() {
        val assigned = listOf("/makeAutoNo.do", "/makeOrderNo.do", "/connPro.do")
        val fourChosen = chosen + chosen + chosen + chosen
        val cases = mapOf(
            "four same numbers" to (Slot720.Unset to fourChosen),
            "one number differs" to (manual(5, "012346") to fourChosen + chosen),
            "a group twice" to (manual(4) to fourChosen + chosen),
            "one automatic number" to (Slot720.SemiAuto(5) to fourChosen + assigned),
            "one automatic game" to (Slot720.FullAuto to fourChosen + assigned),
        )
        cases.forEach { (name, case) ->
            val (fifth, requests) = case
            site.log.clear()

            val r = buy(config(manual(1), manual(2), manual(3), manual(4), fifth))

            assertEquals(name, requests, site.posts)
            assertEquals(name, requests.count { it == "/connPro.do" }, r.tickets.size)
            assertEquals(name, setOf("S"), site.sent("/connPro.do").map { it["BUY_SET_TYPE"] }.toSet())
        }
    }

    private fun diagnosisOf(body: String, cookie: String = "WMONID=abc; Path=/", type: String = "text/html;charset=UTF-8"): String {
        site.onPay = { MockResponse().setBody(body).addHeader("Content-Type", type).addHeader("Set-Cookie", cookie) }
        return (runCatching { buy() }.exceptionOrNull() as PaymentUnknownException).diagnosis.toString()
    }

    @Test fun `html payment reply leaves its alert text in the diagnosis`() {
        val page = """
            <script type="text/javascript" src="/lotto/js/pension.js"></script>
            <script language="javascript">
                function windowClose(){ parent.window.close(); }
                alert("로그인후 이용하세요\n(Code : 999)");
                windowClose();
            </script>"""
        assertEquals("HTTP 200 · text/html · html ${page.length} \"로그인후 이용하세요 (Code : #)\" · pay#1", diagnosisOf(page))
    }

    @Test fun `error page spelled either way is a server error and keeps its visible text`() {
        listOf("error ocurred!", "Error occurred", "ERROR OCCURRED").forEach { text ->
            val page = "<html><head><title>오류</title><style>b{color:red}</style></head><body><!-- x --><b>$text</b></body></html>"
            assertEquals("HTTP 200 · text/html · server-error ${page.length} \"오류 $text\" · pay#1", diagnosisOf(page))
        }
    }

    @Test fun `message passed to alert through a variable is still read`() {
        val page = "<title>안내</title><script>var m='로그인이 필요합니다'; alert(m);</script>"
        assertEquals("HTTP 200 · text/html · html ${page.length} \"안내 var m='로그인이 필요합니다'; alert(m);\" · pay#1", diagnosisOf(page))
    }

    @Test fun `script without a message keeps the script itself`() {
        val page = "<script>location.href='/login.do';</script>"
        assertEquals("HTTP 200 · text/html · html ${page.length} \"location.href='/login.do';\" · pay#1", diagnosisOf(page))
    }

    @Test fun `reply text never carries account, numbers, order or cookie values and is cut short`() {
        val page = "<p>Tester님 testers-own-value te**** 012345 0 1 2 3 4 5 &#48;&#49; ０１２ 주문 20270101ABC $jses xYzAbCd TOKENtoken " + "가나다 ".repeat(100) + "</p>"

        val line = diagnosisOf(page, cookie = "WMONID=testers-own-value; Path=/")

        listOf("own", "value", "te*", "tester", "012345", "20270101", "ABC", "TESTSESSION", "xYzAbCd", "TOKENtoken").forEach {
            assertFalse("$it in $line", line.contains(it, ignoreCase = true))
        }
        val text = line.substringAfter('"').substringBeforeLast('"')
        assertFalse(line, text.any(Char::isDigit))
        assertTrue(text, text.startsWith("#님 "))
        assertTrue(text, "주문" in text && "가나다" in text)
        assertEquals(100, text.length)
    }

    @Test fun `reply text is left out when the account is unknown or the reply is not html`() {
        assertFalse(diagnosisOf("plain 안내", type = "text/plain").contains("안내"))
        assertEquals("HTTP 200 · text/html · json 38 · pay#1", diagnosisOf("""{"resultCode":"E000","resultMsg":"안내"}"""))
        site.userId = ""
        assertFalse(diagnosisOf("<p>안내</p>").contains("안내"))
    }

    @Test fun `only the head of a huge reply is read`() {
        assertEquals("HTTP 200 · text/html · html 2000009 \"안내\" · pay#1", diagnosisOf("<p>안내</p>" + " ".repeat(2_000_000 - 1) + "끝"))
    }

    @Test fun `a taken answer listing other tickets one by one still falls back`() {
        site.onVerify = { form ->
            if (form["AUTO_SEL_SET"] == "SA") verdict(form + ("AUTO_SEL_SET" to "S") + ("SEL_CLASS" to "1,3"), recommend = "Y", number = "111111,222222")
            else verdict(form)
        }

        assertEquals(5, buy().tickets.size)
        assertEquals(List(5) { "S" }, site.sent("/connPro.do").map { it["BUY_SET_TYPE"] })
    }
}
