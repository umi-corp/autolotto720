package com.umicorp.autolotto720.dhlottery

import com.umicorp.autolotto720.data.UNIT_PRICE
import okhttp3.Response

/**
 * 결과를 모르는 결제 1건의 진단 값. [toString]이 문의용 한 줄이다.
 * 응답 본문·계정·번호·주문번호·쿠키 값은 담지 않는다.
 *
 * @param reply 응답 요약([describeReply]). 응답이 없으면 빈 목록.
 * @param error 응답을 읽다 난 예외의 종류 이름.
 * @param payment 이 구매 실행에서 몇 번째 결제 요청인가.
 * @param sincePreviousMs 직전 결제 응답부터 이 요청까지 걸린 시간. 첫 결제면 null.
 * @param newSession 구매 중 서버가 다른 JSESSIONID를 보냈는가.
 */
data class PaymentDiagnosis(
    val reply: List<String>,
    val error: String?,
    val payment: Int,
    val sincePreviousMs: Long?,
    val newSession: Boolean,
) {
    override fun toString(): String = (
        reply + listOfNotNull(
            error,
            "pay#$payment" + sincePreviousMs?.let { " +${it}ms" }.orEmpty(),
            "new-session".takeIf { newSession },
        )
    ).joinToString(" · ")
}

/** 상태 코드, 형식, 이동 경로(쿼리·세션 ID 제외, [account]와 숫자가 든 마디는 #), 본문 종류와 글자 수. */
internal fun describeReply(response: Response, body: String, account: String): List<String> = listOfNotNull(
    "HTTP ${response.code}",
    response.body?.contentType()?.let { "${it.type}/${it.subtype}" },
    response.header("Location")?.let(response.request.url::resolve)
        ?.encodedPath?.substringBefore(';')?.split("/")
        ?.joinToString("/") { if (it.isNotEmpty() && (it == account || it.any(Char::isDigit))) "#" else it },
    "${bodyKind(body)} ${body.length}",
)

private fun bodyKind(body: String): String = when {
    body.isBlank() -> "empty"
    body.trimStart().startsWith("{") -> "json"
    // 동행복권 el 서버의 예외 화면에 오는 고정 문구(철자 그대로)
    "error ocurred" in body -> "server-error"
    body.trimStart().startsWith("<") -> "html"
    else -> "other"
}

/**
 * 결제 요청을 보낸 뒤의 실패 — 결제됐는지 모른다. 재시도 금지.
 *
 * @param tickets 이 결제 요청에 담긴 "조:번호"(매수별 1개, 모든조 세트 5개). 내역 대조에만 쓰고 알림·기록 문구에는 넣지 않는다.
 * @param notTriedGames 산 게임 없이 끝난 구매에서, 이 실패로 요청하지 않은 뒤 게임 수.
 */
class PaymentUnknownException(
    message: String,
    cause: Throwable?,
    val tickets: List<String>,
    val diagnosis: PaymentDiagnosis,
    val notTriedGames: Int = 0,
) : DhlotteryException(message, cause) {
    val games: Int get() = tickets.size

    /** 결제 시도 뒤 잔액 [balance]가 이 결제 금액 이상이면 잔액 부족이 아니었다. 미만이면 부족했거나 결제돼 줄었다. */
    fun balanceToken(balance: Int): String = (games * UNIT_PRICE.toInt()).let { if (balance >= it) "balance-after>=$it" else "balance-after<$it" }

    fun withNotTried(notTriedGames: Int) = PaymentUnknownException(message.orEmpty(), cause, tickets, diagnosis, notTriedGames)
}
