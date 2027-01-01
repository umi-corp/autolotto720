package com.umicorp.autolotto720

import com.umicorp.autolotto720.dhlottery.Crypto720
import com.umicorp.autolotto720.dhlottery.DhlotterySession
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.atomic.AtomicInteger

/**
 * 기기 안에서 도는 가짜 동행복권(로그인·잔액·모든조 세트와 지정번호 구매·구매 내역). 실계정·실결제 없이 앱의 실제 서비스 코드가 이 서버를 부른다.
 * [onConnPro]는 세트 k의 결제 요청이 도착했을 때 응답 전에 불린다(k는 1부터). [unreadableAt]번째 결제에는 [unreadable]로 답한다.
 * [takenGroup]조의 지정번호는 이미 팔렸다고 답한다.
 */
class FakeDhlottery(
    var balance: Int = 50_000,
    var onConnPro: (set: Int) -> Unit = {},
    var history: List<HistoryOrder> = emptyList(),
    var unreadableAt: Int = 0,
    var unreadable: MockResponse = MockResponse().setResponseCode(503).setHeader("Content-Type", "text/html").setBody("<html></html>"),
    var takenGroup: Int = 0,
) {
    data class HistoryOrder(val round: Int, val number: String)

    private val server = MockWebServer()
    private val jses = "FAKEELSESSION0123456789ABCDEFGHIJKLMN"
    private val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair().public as RSAPublicKey
    private val connPro = AtomicInteger()
    private val autoNo = AtomicInteger()

    /** 지금까지 받은 결제 요청(connPro) 수. */
    val payments: Int get() = connPro.get()

    fun start(): FakeDhlottery = apply {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = respond(request)
        }
        server.start()
    }

    fun shutdown() = server.shutdown()

    fun session(): DhlotterySession {
        val base = server.url("/").toString().trimEnd('/')
        return DhlotterySession(baseUrl = base, olottoUrl = base, elUrl = base, mobileUrl = base)
    }

    private fun setNumber(set: Int) = "48291$set"

    private fun respond(req: RecordedRequest): MockResponse = when (req.path?.substringBefore('?')) {
        "/login/selectRsaModulus.do" -> json(
            JSONObject().put("data", JSONObject().put("rsaModulus", rsa.modulus.toString(16)).put("publicExponent", rsa.publicExponent.toString(16))),
        )
        "/login/securityLoginCheck.do" -> MockResponse().addHeader("Set-Cookie", "JSESSIONID=LOGINSESSION; Path=/")
        "/mypage/selectUserMndp.do" -> json(JSONObject().put("data", JSONObject().put("userMndp", JSONObject().put("crntEntrsAmt", balance))))
        "/game/pension720/game.jsp" ->
            MockResponse().setBody("""<input name="USER_ID" value="fakeuser"/>""").addHeader("Set-Cookie", "JSESSIONID=$jses; Path=/")
        "/makeAutoNo.do" -> {
            val number = setNumber(autoNo.incrementAndGet())
            enc(JSONObject().put("resultCode", "100").put("selClsNo", "1,2,3,4,5").put("selLotNo", number))
        }
        "/checkVerifyNo.do" -> {
            val asked = form(req)
            val allGroups = asked["AUTO_SEL_SET"] == "SA"
            val taken = takenGroup != 0 && (allGroups || asked["SEL_CLASS"] == "$takenGroup")
            enc(
                JSONObject().put("resultCode", "100")
                    .put("resultMsg", "100/Y/${if (taken) "Y" else "N"}/${asked["ROUND"]}/${asked["AUTO_SEL_SET"]}/${asked["SEL_CLASS"]}/${asked["SEL_NO"]}/M"),
            )
        }
        "/makeOrderNo.do" -> enc(JSONObject().put("resultCode", "100").put("orderNo", "1").put("orderDate", "2026-12-16 10:00:00"))
        "/connPro.do" -> {
            val set = connPro.incrementAndGet()
            onConnPro(set)
            if (set == unreadableAt) unreadable
            else {
                val tickets = form(req).getValue("BUY_NO").split(",")
                val rows = tickets.joinToString(",") { "${it.drop(1)}|20261216000$set|100${it.first()}|0|${it.first()}" }
                val inner = JSONObject().put("resultCode", "100").put("data", JSONObject().put("ltPrchsQty", tickets.size).put("prchsLtNoInfoLstCn", rows))
                enc(JSONObject().put("resultCode", "100").put("resultMsg", inner.toString()))
            }
        }
        "/mypage/selectMyLotteryledger.do" -> json(JSONObject().put("data", JSONObject().put("list", JSONArray(history.map(::ledgerItem)))))
        "/", "/login", "/main", "/mypage/mylotteryledger", "/game/TotalGame.jsp" -> MockResponse().setBody("ok")
        else -> MockResponse().setResponseCode(404)
    }

    /** 암호화된 요청 본문 `q=`의 필드. */
    private fun form(req: RecordedRequest): Map<String, String> =
        Crypto720.decrypt(req.body.readUtf8().removePrefix("q=").replace("%252B", "+").replace("%2F", "/").replace("%3D", "="), jses)
            .split("&").associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    private fun ledgerItem(order: HistoryOrder) = JSONObject()
        .put("ltGdsCd", "LP72").put("ltEpsd", order.round)
        .put("gmInfo", (1..5).joinToString(",") { "$it:${order.number}" })
        .put("ltWnResult", "미추첨").put("eltOrdrDt", "2026-12-16")

    private fun json(body: JSONObject) = MockResponse().setBody(body.toString())

    private fun enc(body: JSONObject) = json(JSONObject().put("q", Crypto720.encrypt(body.toString(), jses)))
}
