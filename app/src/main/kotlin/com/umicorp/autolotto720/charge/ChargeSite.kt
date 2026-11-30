package com.umicorp.autolotto720.charge

import com.umicorp.autolotto720.data.UNIT_PRICE
import com.umicorp.autolotto720.data.Window
import com.umicorp.autolotto720.dhlottery.ApiConstants
import com.umicorp.autolotto720.dhlottery.DhlotterySession
import com.umicorp.autolotto720.dhlottery.fetchLedgerPages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate

/** 로그인된 세션으로 충전 전 사이트 값을 읽는다(돈 안 움직임). 켜기 시트 단계 0과 예약 구매 워커가 같이 쓴다. */
class ChargeSite(private val session: DhlotterySession) : ChargeSiteReads {

    override suspend fun easyChargeInfo(): EasyChargeInfo = withContext(Dispatchers.IO) {
        parseEasyChargeInfo(getJson(session.mobile(ApiConstants.SMART_CHARGE_INFO), session.mobile(ApiConstants.CHARGE_PAGE)))
    }

    /** 원장에서 오늘 구매한 모든 상품(인터넷 구매 한도는 상품을 합쳐 1일 150,000원, pt720/intro). */
    override suspend fun todayPurchasedAmount(today: LocalDate): Int? = withContext(Dispatchers.IO) {
        session.get(session.base(ApiConstants.MYPAGE_LEDGER)).close()
        purchasedAmount(fetchLedgerPages(session, Window(today, today)))
    }

    private fun getJson(url: String, referer: String): String = session.get(
        url,
        mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json", "Referer" to referer),
    ).use {
        if (!it.isSuccessful) throw IOException("charge_info_http_${it.code}")
        it.body?.string().orEmpty()
    }
}

/**
 * 원장 행들의 구매 금액. 앱이 이미 읽는 두 상품만 값을 매긴다: 연금복권720+는 `gmInfo`의 조:번호 하나가 1,000원,
 * 로또6/45는 `prchsQty` 한 게임이 1,000원. 그 밖의 상품이나 값이 빈 행이 있으면 null(모르면 충전하지 않는다).
 */
fun purchasedAmount(rows: List<JSONObject>): Int? = rows.fold(0 as Int?) { sum, o ->
    val games = when {
        o.optString("ltGdsCd") == "LP72" -> o.optString("gmInfo").split(",").count { it.isNotBlank() }.takeIf { it > 0 }
        o.optString("ltGdsNm") == "로또6/45" -> o.optString("prchsQty").toIntOrNull()?.takeIf { it > 0 }
        else -> null
    }
    if (sum == null || games == null) null else sum + games * UNIT_PRICE.toInt()
}

/** `selectSmrtChrgInfo.do` 응답. 케이뱅크 계좌 값이 없으면 미연결(사이트 화면의 `.easyBefore` 분기와 같은 기준). */
fun parseEasyChargeInfo(body: String): EasyChargeInfo {
    val data = json(body).optJSONObject("data") ?: throw IOException("charge_info_no_data")
    val user = data.optJSONObject("easyChargeUser")
    return EasyChargeInfo(
        linked = user?.optString("kbankAccount").orEmpty().isNotBlank(),
        usable = user?.optString("easyChargeUse") == "Y",
        maintenance = user?.optString("maintenaceUseYn") == "Y",
        todayCount = data.optInt("dlyMndpChrgNmtm", 0),
    )
}

/** 충전 화면의 "※ 오늘 충전 가능 금액 : 130,000" 문구에서 금액. 숫자가 없으면 null. */
fun parseAvailableAmount(text: String): Int? =
    text.substringAfterLast(':').filter(Char::isDigit).takeIf { it.isNotEmpty() }?.toIntOrNull()

private fun json(body: String): JSONObject {
    if (!body.trimStart().startsWith("{")) throw IOException("charge_not_json")
    return JSONObject(body)
}
