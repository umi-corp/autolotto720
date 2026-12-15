package com.umicorp.autolotto720

import android.content.Context
import android.content.SharedPreferences
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.dhlottery.Crypto720
import com.umicorp.autolotto720.dhlottery.DhlotterySession
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.atomic.AtomicInteger

/**
 * 기기 안에서 도는 가짜 동행복권(로그인·잔액·모든조 세트 구매·구매 내역). 실계정·실결제 없이 앱의 실제 서비스 코드가 이 서버를 부른다.
 * [onConnPro]는 세트 k의 결제 요청이 도착했을 때 응답 전에 불린다(k는 1부터).
 */
class FakeDhlottery(
    var balance: Int = 50_000,
    var onConnPro: (set: Int) -> Unit = {},
    var history: List<HistoryOrder> = emptyList(),
) {
    data class HistoryOrder(val round: Int, val number: String, val groups: List<Int> = (1..5).toList())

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

    /** 세트 k에 배정되는 번호. */
    fun setNumber(set: Int) = "48291$set"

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
        "/makeOrderNo.do" -> enc(JSONObject().put("resultCode", "100").put("orderNo", "1").put("orderDate", "2026-12-16 10:00:00"))
        "/connPro.do" -> {
            val set = connPro.incrementAndGet()
            onConnPro(set)
            val number = setNumber(set)
            val rows = (1..5).joinToString(",") { "$number|20261216000$set|100$it|0|$it" }
            val inner = JSONObject().put("resultCode", "100").put("data", JSONObject().put("ltPrchsQty", 5).put("prchsLtNoInfoLstCn", rows))
            enc(JSONObject().put("resultCode", "100").put("resultMsg", inner.toString()))
        }
        "/mypage/selectMyLotteryledger.do" -> json(JSONObject().put("data", JSONObject().put("list", JSONArray(history.map(::ledgerItem)))))
        "/", "/login", "/main", "/mypage/mylotteryledger", "/game/TotalGame.jsp" -> MockResponse().setBody("ok")
        else -> MockResponse().setResponseCode(404)
    }

    private fun ledgerItem(order: HistoryOrder) = JSONObject()
        .put("ltGdsCd", "LP72").put("ltEpsd", order.round)
        .put("gmInfo", order.groups.joinToString(",") { "$it:${order.number}" })
        .put("ltWnResult", "미추첨").put("eltOrdrDt", "2026-12-16")

    private fun json(body: JSONObject) = MockResponse().setBody(body.toString())

    private fun enc(body: JSONObject) = json(JSONObject().put("q", Crypto720.encrypt(body.toString(), jses)))
}

/** 기기 실제 앱 저장소와 따로 쓰는 시험용 저장소. 매번 비운 채로 연다. [failCommit]이 true를 돌려주는 commit은 아무것도 쓰지 않는다. */
fun testStore(context: Context, name: String, failCommit: () -> Boolean = { false }): SecureStore {
    val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE).apply { edit().clear().commit() }
    return SecureStore(context, failingCommits(prefs, failCommit))
}

private fun failingCommits(prefs: SharedPreferences, failCommit: () -> Boolean): SharedPreferences = object : SharedPreferences by prefs {
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val real = prefs.edit()
        override fun putString(key: String?, value: String?) = apply { real.putString(key, value) }
        override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { real.putStringSet(key, values) }
        override fun putInt(key: String?, value: Int) = apply { real.putInt(key, value) }
        override fun putLong(key: String?, value: Long) = apply { real.putLong(key, value) }
        override fun putFloat(key: String?, value: Float) = apply { real.putFloat(key, value) }
        override fun putBoolean(key: String?, value: Boolean) = apply { real.putBoolean(key, value) }
        override fun remove(key: String?) = apply { real.remove(key) }
        override fun clear() = apply { real.clear() }
        override fun commit(): Boolean = !failCommit() && real.commit()
        override fun apply() = real.apply()
    }
}
