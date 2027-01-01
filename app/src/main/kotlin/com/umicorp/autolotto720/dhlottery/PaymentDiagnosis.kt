package com.umicorp.autolotto720.dhlottery

import com.umicorp.autolotto720.data.UNIT_PRICE
import okhttp3.Response

/**
 * 결과를 모르는 결제 1건의 진단 값. [toString]이 문의용 한 줄이다.
 * 계정·번호·주문번호·쿠키 값은 담지 않는다. 응답 본문은 HTML일 때 가린 글자 일부만 담는다([htmlText]).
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

/** 상태 코드, 형식, 이동 경로(쿼리·세션 ID 제외, [account]와 숫자가 든 마디는 #), 본문 종류와 글자 수, HTML이면 본문의 글자 일부. */
internal fun describeReply(response: Response, body: String, account: String): List<String> {
    val kind = bodyKind(body)
    return listOfNotNull(
        "HTTP ${response.code}",
        response.body?.contentType()?.let { "${it.type}/${it.subtype}" },
        response.header("Location")?.let(response.request.url::resolve)
            ?.encodedPath?.substringBefore(';')?.split("/")
            ?.joinToString("/") { if (it.isNotEmpty() && (it == account || it.any(Char::isDigit))) "#" else it },
        "$kind ${body.length}" + htmlText(response, body, kind, account)?.let { " \"$it\"" }.orEmpty(),
    )
}

private fun bodyKind(body: String): String = when {
    body.isBlank() -> "empty"
    body.trimStart().startsWith("{") -> "json"
    SERVER_ERROR_TEXTS.any { body.contains(it, ignoreCase = true) } -> "server-error"
    body.trimStart().startsWith("<") -> "html"
    else -> "other"
}

/** 동행복권 el 서버의 예외 화면 문구(서버의 철자 그대로)와 바른 철자. */
private val SERVER_ERROR_TEXTS = listOf("error ocurred", "error occurred")

private const val HTML_READ_LIMIT = 20_000
private const val HTML_TEXT_LIMIT = 100
private const val MIN_COOKIE_VALUE = 4

/**
 * HTML 응답에서 alert 문구와 보이는 글자를(문구를 바로 적은 alert가 없으면 스크립트째) 뽑아 [maskReply]로 가린 앞 [HTML_TEXT_LIMIT]자.
 * HTML이 아니거나, 가릴 [account]를 모르거나, 뽑지 못하면 null — 결제 판정에는 영향을 주지 않는다.
 */
private fun htmlText(response: Response, body: String, kind: String, account: String): String? = runCatching {
    val isHtml = kind != "json" && (body.trimStart().startsWith("<") || response.body?.contentType()?.subtype == "html")
    if (!isHtml || account.isBlank()) return null
    val page = body.take(HTML_READ_LIMIT)
    val anyCase = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    val markup = Regex("<style\\b.*?</style\\s*>|<!--.*?-->|<[^>]*>", anyCase)
    val alerts = Regex("alert\\s*\\(\\s*([\"'])(.{0,300}?)\\1", RegexOption.DOT_MATCHES_ALL).findAll(page).map { it.groupValues[2] }.toList()
    val shown = if (alerts.isEmpty()) page else page.replace(Regex("<script\\b.*?</script\\s*>", anyCase), " ")
    val text = (alerts + shown.replace(markup, " ")).joinToString(" ")
    maskReply(text, (cookieValues(response) + account).sortedByDescending { it.length }).take(HTML_TEXT_LIMIT).ifBlank { null }
}.getOrNull()

/** [secrets](긴 것부터), 숫자, 낱말로 보이지 않는 영문(세션 값, 일부만 가린 아이디 등)을 #로 바꾸고 공백을 줄인다. */
private fun maskReply(text: String, secrets: List<String>): String {
    val word = Regex("[A-Z]?[a-z]{1,19}|[A-Z]{1,19}")
    return secrets
        .fold(text) { masked, secret -> masked.replace(secret, "#", ignoreCase = true) }
        .replace(Regex("\\\\[nrt]|&[A-Za-z]+;"), " ")
        .replace(Regex("[A-Za-z0-9_]+\\**")) { if (it.value.matches(word)) it.value else "#" }
        .replace(Regex("\\p{Nd}"), "#")
        .replace(Regex("#(\\s*#)+"), "#")
        .replace(Regex("\\s+"), " ")
        .replace('"', '\'')
        .trim()
}

/** 이 요청에 보낸 쿠키와 응답이 준 쿠키의 값. 짧은 값은 가리면 다른 글자까지 지워서 뺀다. */
private fun cookieValues(response: Response): List<String> =
    (response.request.header("Cookie").orEmpty().split(";") + response.headers("Set-Cookie").map { it.substringBefore(';') })
        .map { it.substringAfter('=').trim() }.filter { it.length >= MIN_COOKIE_VALUE }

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
