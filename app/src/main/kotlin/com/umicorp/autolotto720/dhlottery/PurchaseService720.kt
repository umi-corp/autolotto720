package com.umicorp.autolotto720.dhlottery

import com.umicorp.autolotto720.data.FallbackPolicy
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.Slot720
import com.umicorp.autolotto720.data.Ticket720
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Clock
import java.time.LocalDateTime
import kotlin.coroutines.cancellation.CancellationException

/**
 * 연금복권720+ 온라인 구매 서비스 (el.dhlottery.co.kr + pension.js AES 서브시스템).
 *
 * 라이브 캡처로 확정한 4단계 계약(720-purchase-resume-runbook.md):
 *   0) el 세션 확립: TotalGame.jsp?LottoId=LP72 → game.jsp 로 el JSESSIONID(암호화 passphrase) 발급
 *   1) makeAutoNo.do  — 반자동(조 고정, 번호 자동배정). 무결제.
 *   2) makeOrderNo.do — 주문번호 예약. 무결제.
 *   3) connPro.do     — 실결제(₩1,000/게임). **비멱등 → 재시도 절대 금지.** 무응답/HTML=결과불명.
 *
 * 각 단계: 평문(jQuery serialize 동치, 값 URL-encode) → [Crypto720.encrypt] → [Crypto720.wireQ](이중
 * 인코딩) → `q=`로 POST → 응답 `{q}` 복호화 → JSON. passphrase(JSESSIONID)는 서버가 회전시킬 수 있어
 * **매 단계 쿠키에서 새로 읽는다**(브라우저 encrypt()가 매번 getCookie하는 것과 동일).
 *
 * 게이트: 이 서비스는 [Feature720.PURCHASE_ENABLED]를 **직접 검사하지 않는다** — 자동구매 무장은
 * 호출부([com.umicorp.autolotto720.scheduler.AutoPurchaseWorker])가 게이트한다. 따라서 감독 하의
 * 단발 실구매(폰 검증)로 이 코드를 실행할 수 있고, 스케줄 자동발화는 워커 게이트가 계속 막는다.
 */
class PurchaseService720(
    private val auth: AuthService,
    private val session: DhlotterySession,
    private val clock: Clock = Clock.system(Round720.KST),
) {
    private val elHost: String get() = session.elUrl.toHttpUrl().host
    private var payments = 0
    private var lastPaymentEndedAt: Long? = null

    /**
     * 번호 탭 설정([NumberConfig720]) 기반 구매 — 슬롯별 조/번호를 그대로 산다.
     *  - [Slot720.FullAuto] → 조·번호 모두 자동(조는 슬롯 위치로 1..5 분산)
     *  - [Slot720.SemiAuto] → 조 고정, 번호 자동배정
     *  - [Slot720.Manual]   → 조+지정번호. 점유(매진) 시 [NumberConfig720.fallback] 정책 적용.
     * 같은 번호 1~5조([NumberConfig720.sameNumber])는 모든조 주문 하나로 사고, 한 조라도 이미 팔렸으면 게임별로 산다.
     */
    suspend fun purchase(config: NumberConfig720, round: Int): PurchaseResult720 = paying { caller ->
        if (config.setMode) return@paying purchaseSet(round, caller)   // 모든조 세트(SA) — 슬롯 매핑 앞에서 분기
        val specs = config.slots.mapIndexedNotNull { i, slot ->
            when (slot) {
                Slot720.Unset -> null
                Slot720.FullAuto -> GameSpec.Auto(jo = (i % 5) + 1)
                is Slot720.SemiAuto -> GameSpec.Auto(jo = slot.group)
                is Slot720.Manual -> GameSpec.Manual(jo = slot.group, digits = slot.digits)
            }
        }
        if (specs.isEmpty()) throw DhlotteryException("구매할 게임이 없습니다 (번호 탭에서 설정하세요)")
        if (specs.size > 5) throw DhlotteryException("온라인 구매 한도는 5게임입니다 (현재: ${specs.size})")
        config.sameNumber?.let { number -> purchaseSameNumber(round, number, caller) }?.let { return@paying it }
        purchaseGames(specs, config.fallback, round, caller)
    }

    /** 반자동 [games]게임(조 1..5 순환, 번호 자동배정) 구매 — 감독 테스트/워커 브리지용 간이 진입점. */
    suspend fun purchase(games: Int, round: Int): PurchaseResult720 = paying { caller ->
        if (games !in 1..5) throw DhlotteryException("게임 수는 1~5개여야 합니다. (현재: $games)")
        purchaseGames(List(games) { GameSpec.Auto(jo = (it % 5) + 1) }, FallbackPolicy.REASSIGN_ALL, round, caller)
    }

    /** 호출자가 취소돼도 이미 결제된 결과를 돌려받도록 [block]을 취소 불가로 실행한다. */
    private suspend fun <T> paying(block: (caller: Job) -> T): T {
        val caller = currentCoroutineContext().job
        caller.ensureActive()
        return withContext(NonCancellable) {
            withContext(Dispatchers.IO) {
                try {
                    block(caller)
                } catch (e: Exception) {
                    throw e.asPurchaseFailure()
                }
            }
        }
    }

    /** 결제 요청 뒤의 실패는 [pay]가 모두 [PaymentUnknownException]으로 바꾸므로, 남은 일반 예외는 결제 전 실패다. */
    private fun Exception.asPurchaseFailure(): Exception =
        if (this is DhlotteryException || this is CancellationException) this else DhlotteryException(BEFORE_PAYMENT_MESSAGE, this)

    /** 구매 게임 스펙 — 자동/반자동(조 고정, 번호 자동)과 수동(조+지정번호). */
    sealed interface GameSpec {
        val jo: Int
        data class Auto(override val jo: Int) : GameSpec {
            init { require(jo in 1..5) { "조는 1~5여야 합니다: $jo" } }
        }
        data class Manual(override val jo: Int, val digits: List<Int>) : GameSpec {
            init {
                require(jo in 1..5) { "조는 1~5여야 합니다: $jo" }
                require(digits.size == 6 && digits.all { it in 0..9 }) { "번호는 6자리(0~9)여야 합니다: $digits" }
            }
            val number: String get() = digits.joinToString("")
        }
    }

    // round는 호출부(PurchaseLock 안)가 확정해 주입 — 서비스 내부 재계산 금지(TOCTOU 방지, 모든 경로 동일 회차).
    private fun purchaseGames(specs: List<GameSpec>, fallback: FallbackPolicy, round: Int, caller: Job): PurchaseResult720 {
        require(specs.size in 1..5) { "게임 수는 1~5개여야 합니다: ${specs.size}" }
        // 세션 확립(el JSESSIONID 발급) + USER_ID 추출을 먼저 — freeze는 그 다음이어야 game.jsp 쿠키가 저장된다.
        val userId = establishGameSession()
        if (elJsessionId() == null) throw DhlotteryException("게임 세션 확립 실패 (로그인 상태를 확인하세요)")

        // 이후 구매 동안 el JSESSIONID 고정 — 서버가 응답에서 회전시켜도 주문(makeOrderNo)과 결제(connPro)가
        // 같은 세션에 묶이게 한다(회전 시 주문 유실 방지). 브라우저 동작과 동일.
        session.cookies.freeze("JSESSIONID")
        try {
            // GIVE_UP 폴백으로 스킵된 게임은 null → 제외. connPro 성공이 다음 게임의 "구매 진행중" 락을 해제.
            // 전부 스킵돼 빈 결과가 나올 수 있음(지정번호 점유 + 구매 포기) — 이는 오류가 아니라 정책상 정상 결과.
            // 게임 도중 오류(한도 초과 등): 이미 결제된 게임이 있으면 버리지 않고 남은 게임을 중단, 부분 성공으로
            // 반환한다 — 호출자가 회차 가드를 기록해야 재실행 중복결제를 막는다. 한 게임도 못 샀으면 전체 실패(throw).
            val tickets = mutableListOf<Ticket720>()
            var failure: PartialFailure? = null
            for ((i, spec) in specs.withIndex()) {
                if (!caller.isActive) {
                    if (tickets.isEmpty()) caller.ensureActive()
                    failure = PartialFailure(unknownGames = 0, notTriedGames = specs.size - i, cause = CancellationException("purchase cancelled"))
                    break
                }
                val ticket = try {
                    purchaseOneGame(round, spec, userId, fallback)
                } catch (e: Exception) {
                    val notTried = specs.size - i - 1
                    val unknown = e as? PaymentUnknownException
                    if (tickets.isEmpty()) throw unknown?.withNotTried(notTried) ?: e
                    failure = PartialFailure(
                        unknownGames = unknown?.games ?: 0,
                        rejectedGames = if (unknown == null) 1 else 0,
                        notTriedGames = notTried,
                        cause = e.asPurchaseFailure(),
                    )
                    break
                }
                if (ticket != null) tickets += ticket
            }
            return PurchaseResult720(round, tickets, tickets.size * UNIT_PRICE, failure)
        } finally {
            session.cookies.unfreeze("JSESSIONID")
        }
    }

    /**
     * 모든조 세트(SA) 구매 — makeAutoNo(SA, 5조 공통 번호 1개) → makeOrderNo(SA, 5매 예약) → connPro 1회.
     * 티켓은 응답 prchsLtNoInfoLstCn 행 수(N)로 판정: N=5 완전, 1≤N<5 부분(전액 원장·PartialFailure),
     * N=0/형식이상 결과 불명 throw. connPro 이후 실패는 명시 거절만 확정, 그 외 "결과 불명" 마커.
     */
    private fun purchaseSet(round: Int, caller: Job): PurchaseResult720 {   // round 주입, 폴백 개념 없음(자동번호 1개 배정)
        val userId = establishGameSession()
        if (elJsessionId() == null) throw DhlotteryException("게임 세션 확립 실패 (로그인 상태를 확인하세요)")
        session.cookies.freeze("JSESSIONID")
        try {
            val number = assignSetNumber(round)
            caller.ensureActive()
            return buySet(round, number, userId, manual = false)
        } finally {
            session.cookies.unfreeze("JSESSIONID")
        }
    }

    /** 지정번호 [number]의 1~5조를 번호 확인 1회, 주문 1회, 결제 1회로 산다. 서버가 살 수 없는 번호라고 답하면 주문 없이 null. */
    private fun purchaseSameNumber(round: Int, number: String, caller: Job): PurchaseResult720? {
        val userId = establishGameSession()
        if (elJsessionId() == null) throw DhlotteryException("게임 세션 확립 실패 (로그인 상태를 확인하세요)")
        session.cookies.freeze("JSESSIONID")
        try {
            if (!verifySetAvailable(round, number)) return null
            caller.ensureActive()
            return buySet(round, number, userId, manual = true)
        } catch (e: Exception) {
            if (e is PaymentUnknownException || e is CancellationException) throw e
            throw DhlotteryException("5게임은 구매되지 않았습니다.\n사유: ${e.asPurchaseFailure().message}", e)
        } finally {
            session.cookies.unfreeze("JSESSIONID")
        }
    }

    /** 지정번호 [number]를 다섯 조 모두 살 수 있는가. 서버 답의 뜻을 모르면 던진다. */
    private fun verifySetAvailable(round: Int, number: String): Boolean {
        val r = encStep(ApiConstants.CHECK_VERIFY_NO_720, buildPlain(
            "ROUND" to round.toString(), "SEL_NO" to number, "BUY_CNT" to "5",
            "AUTO_SEL_SET" to "SA", "SEL_CLASS" to "", "BUY_TYPE" to "M", "ACCS_TYPE" to "01",
        ))
        requireSuccess(r, "세트 번호 확인")
        val verify = verifyField(r, 1, "verifyYn")
        val recommend = verifyField(r, 2, "recommendYN")
        val sameNumber = verifyField(r, 6, "selLotNo").split(",").all { it == number }
        return when {
            verifyField(r, 3, "round") != round.toString() -> throw DhlotteryException(BEFORE_PAYMENT_MESSAGE)
            verify == "N" || verify == "Y" && recommend == "Y" -> false
            verify == "Y" && recommend == "N" && sameNumber -> true
            else -> throw DhlotteryException(BEFORE_PAYMENT_MESSAGE)
        }
    }

    /** makeAutoNo를 SA로 1회 호출 → 5개 조 공통 6자리 번호. */
    private fun assignSetNumber(round: Int): String {
        val r = encStep(ApiConstants.MAKE_AUTO_NO_720, buildPlain(
            "ROUND" to round.toString(), "SEL_NO" to "", "BUY_CNT" to "",
            "AUTO_SEL_SET" to "SA", "SEL_CLASS" to "", "BUY_TYPE" to "A", "ACCS_TYPE" to "01",
        ))
        requireSuccess(r, "세트 번호 배정")
        val number = r.optString("selLotNo").split(",").first()
        require(number.matches(Regex("\\d{6}"))) { "세트 배정 번호 형식 오류: $number" }
        return number
    }

    /** makeOrderNo(SA·5매) → connPro(SA·5매·1회) → 실응답 행 수 기준 티켓. [manual]=true면 지정번호(buytype=M) 계약. */
    private fun buySet(round: Int, number: String, userId: String, manual: Boolean): PurchaseResult720 {
        val buyType = if (manual) "M" else "A"
        val r2 = encStep(ApiConstants.MAKE_ORDER_NO_720, buildPlain(
            "ROUND" to round.toString(), "SEL_NO" to number, "BUY_CNT" to "5",
            "AUTO_SEL_SET" to "SA", "SEL_CLASS" to "", "BUY_TYPE" to buyType, "ACCS_TYPE" to "01",
        ))
        requireSuccess(r2, "세트 주문 생성")
        val orderNo = r2.optString("orderNo"); val orderDate = r2.optString("orderDate")
        require(orderNo.isNotBlank() && orderDate.isNotBlank()) { "세트 주문번호 누락" }

        val buyNo = (1..5).joinToString(",") { "$it$number" }
        val asked = (1..5).map { "$it:$number" }
        return pay(asked, userId, buildPlain(
            "ROUND" to round.toString(), "FLAG" to "", "BUY_KIND" to "01",
            "BUY_NO" to buyNo, "BUY_CNT" to "5", "BUY_SET_TYPE" to "SA,SA,SA,SA,SA",
            "BUY_TYPE" to "$buyType,".repeat(5), "ACCS_TYPE" to "01",
            "orderNo" to orderNo, "orderDate" to orderDate, "TRANSACTION_ID" to "", "WIN_DATE" to "",
            "USER_ID" to userId, "PAY_TYPE" to "",
            "resultErrorCode" to "", "resultErrorMsg" to "", "resultOrderNo" to "",
            "WORKING_FLAG" to "false", "NUM_CHANGE_TYPE" to "",
            "auto_process" to if (manual) "N" else "Y", "set_type" to "SA", "classnum" to "", "selnum" to number, "buytype" to buyType,
            "num1" to number[0].toString(), "num2" to number[1].toString(), "num3" to number[2].toString(),
            "num4" to number[3].toString(), "num5" to number[4].toString(), "num6" to number[5].toString(),
            "DSEC" to "0", "CLOSE_DATE" to "", "verifyYN" to if (manual) "Y" else "N", "curdeposit" to "0", "curpay" to "5000",
        )) { r3 ->
            val tickets = parseSetTickets(r3, round, number)   // 형식 이상/0행이면 여기서 "결과 불명" throw
            val failure = if (tickets.size < 5)
                PartialFailure(
                    unknownGames = 5 - tickets.size,
                    cause = DhlotteryException("세트 부분완료 — 결과 불명분은 내역으로 대조하세요"),
                    unknownTickets = asked - tickets.map { "${it.jo}:${it.number}" }.toSet(),
                )
            else null
            PurchaseResult720(round, tickets, tickets.size * UNIT_PRICE, failure)
        }
    }

    /**
     * prchsLtNoInfoLstCn 다중 행(세미콜론/개행 구분) → 티켓. 각 행 "번호|주문|일련|회차|조".
     * 형식이상(요청번호[reqNumber] 불일치·조 1..5 범위밖·조 중복·6행+)은 **조용히 버리지 않고** "결과 불명"으로
     * throw한다 — 서버가 code=100이어도 응답 행이 이상하면 파싱 전체를 신뢰할 수 없으므로 통째 불명 처리(회차
     * 가드가 Unknown에도 커밋돼 이중결제를 막는다). "정상 행 N개(1≤N<5)"는 부분 성공, "형식 이상"은 불명 throw로 구분.
     */
    private fun parseSetTickets(r3: JSONObject, round: Int, reqNumber: String): List<Ticket720> {
        val raw = extractPrchsInfo(r3)
        // 실측(325회 세트 구매): 행 구분자는 **콤마**, 필드 구분자는 `|`. 방어적으로 `;`·개행도 함께 분리하고 각 행 trim.
        val rows = raw.split(",", ";", "\n").map { it.trim() }.filter { it.isNotBlank() }
        if (rows.size > 5) throw DhlotteryException("세트 응답 이상(${rows.size}행) — 결과 불명, 내역으로 대조하세요")
        val seenJo = mutableSetOf<Int>()
        val tickets = rows.map { row ->
            val f = row.split("|")
            val no = f.getOrNull(0)
            val jo = f.getOrNull(4)?.toIntOrNull()
            if (no != reqNumber || jo == null || jo !in 1..5 || !seenJo.add(jo)) {
                throw DhlotteryException("세트 응답 형식 이상 — 결과 불명, 내역으로 대조하세요")
            }
            Ticket720(round = round, jo = jo, number = no, purchaseDate = LocalDateTime.now(clock))
        }
        if (tickets.isEmpty()) throw DhlotteryException("세트 구매 결과 불명 — 내역으로 대조하세요")
        return tickets
    }

    /**
     * connPro 응답에서 prchsLtNoInfoLstCn 원문 추출.
     * 실측(325회 세트): connPro는 실제 payload를 top-level이 아니라 **`resultMsg`에 JSON 문자열로 중첩**해 반환한다
     * (`{"resultCode":"100","resultMsg":"{...\"data\":{\"prchsLtNoInfoLstCn\":...}}"}`). top-level `data`도 방어적으로
     * 먼저 확인해 서버가 형식을 바꿔도(또는 낱장 경로처럼 top-level인 응답도) 견디게 한다.
     */
    private fun extractPrchsInfo(r3: JSONObject): String {
        r3.optJSONObject("data")?.optString("prchsLtNoInfoLstCn")?.takeIf { it.isNotBlank() }?.let { return it }
        val inner = runCatching { JSONObject(r3.optString("resultMsg")) }.getOrNull()
        return inner?.optJSONObject("data")?.optString("prchsLtNoInfoLstCn").orEmpty()
    }

    /** 모든 비-SUCCESS 코드에 "결과 불명" 마커를 심는다. 복권·주문번호가 섞일 수 있는 긴 숫자가 든 서버 msg는 싣지 않는다. */
    private fun rejectionMessage(code: String, r3: JSONObject): String {
        val msg = r3.optString("resultMsg").ifBlank { r3.optString("resultMessage") }
        val shown = msg.takeUnless { it.isBlank() || LONG_NUMBER in it } ?: "내역으로 대조하세요"
        return "구매 실패(code=$code): 결과 불명 — $shown"
    }

    /** el 게임 클라이언트 진입 → el JSESSIONID(암호화 passphrase) 발급 + game.jsp의 USER_ID 반환.
     *  데스크톱 UA 필수 — game.jsp는 모바일 UA를 감지하면 모바일 구매 페이지로 보내(계약과 다른 응답). */
    private fun establishGameSession(): String {
        session.get(session.el(ApiConstants.TOTAL_GAME_720), mapOf("User-Agent" to DESKTOP_UA), follow = true).close()
        val gameHtml = session.get(
            session.el(ApiConstants.GAME720),
            mapOf("User-Agent" to DESKTOP_UA, "Referer" to session.el(ApiConstants.TOTAL_GAME_720)),
            follow = true,
        ).use { it.body?.string().orEmpty() }
        val userId = Regex("""name="USER_ID"\s+value="([^"]*)"""").find(gameHtml)?.groupValues?.get(1).orEmpty()
        dbg("게임 세션 확립: elJSESSIONID=${elJsessionId() != null} userIdFound=${userId.isNotBlank()}")
        return userId
    }

    /**
     * 1게임 구매. 자동/반자동은 makeAutoNo로 번호 배정, 수동은 checkVerifyNo로 지정번호 점유 확인.
     * 수동 지정번호가 점유(매진)면 [fallback]에 따라 스킵(null)·같은 조 자동·조까지 자동으로 대체한다.
     * makeOrderNo까지 무결제, connPro가 단발 실결제(재시도 금지). GIVE_UP 스킵 시 null 반환.
     */
    private fun purchaseOneGame(round: Int, spec: GameSpec, userId: String, fallback: FallbackPolicy): Ticket720? {
        return when (spec) {
            is GameSpec.Auto -> {
                val (jo, number) = assignAuto(round, spec.jo)
                buyNumber(round, jo, number, userId, manual = false)
            }
            is GameSpec.Manual -> {
                if (verifyManualAvailable(round, spec.jo, spec.number)) {
                    buyNumber(round, spec.jo.toString(), spec.number, userId, manual = true)
                } else when (fallback) {
                    FallbackPolicy.GIVE_UP -> null   // 점유 → 이 게임 스킵
                    FallbackPolicy.KEEP_GROUP_RANDOM -> {  // 조 유지, 번호 자동 재배정
                        val (jo, number) = assignAuto(round, spec.jo)
                        buyNumber(round, jo, number, userId, manual = false)
                    }
                    FallbackPolicy.REASSIGN_ALL -> {  // 조+번호 모두 자동 재배정
                        val (jo, number) = assignAuto(round, (spec.jo % 5) + 1)
                        buyNumber(round, jo, number, userId, manual = false)
                    }
                }
            }
        }
    }

    /** makeAutoNo로 [reqJo] 조의 번호를 서버 배정받는다(무결제) → (조, 6자리번호). */
    private fun assignAuto(round: Int, reqJo: Int): Pair<String, String> {
        val r = encStep(ApiConstants.MAKE_AUTO_NO_720, buildPlain(
            "ROUND" to round.toString(), "SEL_NO" to "", "BUY_CNT" to "",
            "AUTO_SEL_SET" to "S", "SEL_CLASS" to reqJo.toString(), "BUY_TYPE" to "A", "ACCS_TYPE" to "01",
        ))
        requireSuccess(r, "번호 배정")
        val jo = r.optString("selClsNo").split(",").first().ifBlank { reqJo.toString() }
        val number = r.optString("selLotNo").split(",").first()
        require(number.matches(Regex("\\d{6}"))) { "배정 번호 형식 오류: $number" }
        return jo to number
    }

    /**
     * 수동 지정번호([number] in 조 [jo])의 구매 가능(비점유) 여부를 checkVerifyNo로 확인한다(무결제).
     *
     * 라이브 응답(실측): resultMsg가 슬래시 구분 문자열
     *   `resultCode/verifyYn/recommendYN/회차/셋트/조들/번호들/타입`
     *   예) 가능 `100/Y/N/325/S/1/483010/M` · 점유 `100/Y/Y/325/S/1,1,1,1,1/917128,…/A`(서버 추천번호 동반)
     * verifyYn=="Y" 이고 recommendYN=="N"(점유 아님)이면 구매 가능. 슬래시 파싱을 우선하되,
     * 형식이 바뀌면 동일 이름의 JSON 필드로 폴백한다.
     */
    private fun verifyManualAvailable(round: Int, jo: Int, number: String): Boolean {
        val r = encStep(ApiConstants.CHECK_VERIFY_NO_720, buildPlain(
            "ROUND" to round.toString(), "SEL_NO" to number, "BUY_CNT" to "1",
            "AUTO_SEL_SET" to "S", "SEL_CLASS" to jo.toString(), "BUY_TYPE" to "M", "ACCS_TYPE" to "01",
        ))
        if (r.optString("resultCode") != "100") return false
        return verifyField(r, 1, "verifyYn") == "Y" && verifyField(r, 2, "recommendYN") != "Y"  // 점유(추천) 아님
    }

    /** checkVerifyNo 답 [r]에서 resultMsg의 [index]번째 슬래시 값, 비었으면 JSON 필드 [name]. 대문자로 돌려준다. */
    private fun verifyField(r: JSONObject, index: Int, name: String): String =
        (r.optString("resultMsg").split("/").getOrNull(index)?.trim()?.ifEmpty { null } ?: r.optString(name)).uppercase()

    /**
     * makeOrderNo(예약, 무결제) → connPro(실결제, 단발) → 발급 티켓. [manual]=true면 수동(buytype=M) 계약.
     * connPro는 #frm 전체 필드를 브라우저 serialize 순서로 전송해야 서버가 예외 없이 처리한다.
     */
    private fun buyNumber(round: Int, jo: String, number: String, userId: String, manual: Boolean): Ticket720 {
        val buyType = if (manual) "M" else "A"
        val autoProcess = if (manual) "N" else "Y"
        val verifyYn = if (manual) "Y" else "N"

        val r2 = encStep(ApiConstants.MAKE_ORDER_NO_720, buildPlain(
            "ROUND" to round.toString(), "SEL_NO" to number, "BUY_CNT" to "1",
            "AUTO_SEL_SET" to "S", "SEL_CLASS" to jo, "BUY_TYPE" to buyType, "ACCS_TYPE" to "01",
        ))
        requireSuccess(r2, "주문 생성")
        val orderNo = r2.optString("orderNo")
        val orderDate = r2.optString("orderDate")
        require(orderNo.isNotBlank() && orderDate.isNotBlank()) { "주문번호 누락" }

        return pay(listOf("$jo:$number"), userId, buildPlain(
            "ROUND" to round.toString(), "FLAG" to "", "BUY_KIND" to "01",
            "BUY_NO" to "$jo$number", "BUY_CNT" to "1", "BUY_SET_TYPE" to "S", "BUY_TYPE" to buyType, "ACCS_TYPE" to "01",
            "orderNo" to orderNo, "orderDate" to orderDate, "TRANSACTION_ID" to "", "WIN_DATE" to "",
            "USER_ID" to userId, "PAY_TYPE" to "",
            "resultErrorCode" to "", "resultErrorMsg" to "", "resultOrderNo" to "",
            "WORKING_FLAG" to "false", "NUM_CHANGE_TYPE" to "",
            "auto_process" to autoProcess, "set_type" to "S", "classnum" to jo, "selnum" to number, "buytype" to buyType,
            "num1" to number[0].toString(), "num2" to number[1].toString(), "num3" to number[2].toString(),
            "num4" to number[3].toString(), "num5" to number[4].toString(), "num6" to number[5].toString(),
            "DSEC" to "0", "CLOSE_DATE" to "", "verifyYN" to verifyYn, "curdeposit" to "0", "curpay" to "1000",
        )) { r3 ->
            // 성공 응답(실측): data.prchsLtNoInfoLstCn = "번호|주문번호|일련번호|회차|조". 형식 이상 시 요청값 폴백.
            val info = r3.optJSONObject("data")?.optString("prchsLtNoInfoLstCn").orEmpty().split("|")
            val soldNo = info.getOrNull(0)?.takeIf { it.matches(Regex("\\d{6}")) } ?: number
            val soldJo = info.getOrNull(4)?.toIntOrNull()?.takeIf { it in 1..5 } ?: jo.toInt()
            Ticket720(round = round, jo = soldJo, number = soldNo, purchaseDate = LocalDateTime.now(clock))
        }
    }

    /**
     * 실결제 요청 1회. 본문을 보낸 뒤의 실패는 원인과 관계없이 [PaymentUnknownException]이다.
     * 비-SUCCESS 코드도 마찬가지다: 결제되지 않았다고 확인된 코드가 없다.
     *
     * @param tickets 이 요청이 사는 "조:번호".
     */
    private fun <T> pay(tickets: List<String>, account: String, plain: String, read: (JSONObject) -> T): T {
        val path = ApiConstants.CONN_PRO_720
        val jses = requireElSession(path)
        val body = encryptedBody(plain, jses)
        val sincePreviousMs = lastPaymentEndedAt?.let { (System.nanoTime() - it) / 1_000_000 }
        payments++
        var sent = false
        var httpStatus: Int? = null
        var reply = emptyList<String>()
        try {
            val text = session.postOnce(session.el(path), body, elHeaders(), onSend = { sent = true }).use { response ->
                httpStatus = response.code
                reply = listOf("HTTP ${response.code}")
                response.body?.string().orEmpty().also { reply = describeReply(response, it, account) }
            }
            val json = decode(path, text, jses) ?: throw DhlotteryException(unreadablePayment(httpStatus))
            val code = json.optString("resultCode")
            if (code !in SUCCESS_CODES) throw DhlotteryException(rejectionMessage(code, json))
            return read(json)
        } catch (e: Exception) {
            if (!sent) throw e
            val known = e as? DhlotteryException
            throw PaymentUnknownException(
                message = known?.message ?: unreadablePayment(httpStatus),
                cause = e,
                tickets = tickets,
                diagnosis = PaymentDiagnosis(
                    reply, e.javaClass.simpleName.takeIf { known == null }, payments, sincePreviousMs, session.cookies.wasRotated("JSESSIONID"),
                ),
            )
        } finally {
            lastPaymentEndedAt = System.nanoTime()
        }
    }

    private fun unreadablePayment(httpStatus: Int?): String =
        "서버 응답 오류 (${listOfNotNull(ApiConstants.CONN_PRO_720, httpStatus?.let { "HTTP $it" }).joinToString(", ")}) — 결과 불명, 재시도 금지"

    /** 결제 전 el 암호화 단계 실행: 평문 → q(암호문, 이중 인코딩) POST → 응답 `{q}` 복호화 → JSON. */
    private fun encStep(path: String, plain: String): JSONObject {
        val jses = requireElSession(path)
        val text = session.post(session.el(path), encryptedBody(plain, jses), elHeaders()).use { it.body?.string().orEmpty() }
        return decode(path, text, jses) ?: throw DhlotteryException("$BEFORE_PAYMENT_MESSAGE ($path)")
    }

    /** passphrase는 요청 직전 쿠키의 현재 JSESSIONID(회전 대응). */
    private fun requireElSession(path: String): String = elJsessionId() ?: run {
        dbg("$path: el JSESSIONID 없음 (세션 미확립)")
        throw DhlotteryException("세션 만료 — 다시 로그인하세요")
    }

    private fun encryptedBody(plain: String, jses: String): String = "q=${Crypto720.wireQ(Crypto720.encrypt(plain, jses))}"

    private fun elHeaders(): Map<String, String> = mapOf(
        "User-Agent" to DESKTOP_UA,
        "X-Requested-With" to "XMLHttpRequest",
        "Referer" to session.el(ApiConstants.GAME720),
        "Origin" to session.elUrl,
    )

    /** 응답 본문 → 복호화한 JSON. JSON 객체가 아니면(HTML "error ocurred" 등) null. */
    private fun decode(path: String, body: String, jses: String): JSONObject? {
        val isJson = body.trimStart().startsWith("{")
        dbg("$path: json=$isJson jsesLen=${jses.length} bodyLen=${body.length}")
        if (!isJson) return null
        val enc = JSONObject(body).optString("q")
        val json = if (enc.isNotBlank()) Crypto720.decrypt(enc, jses) else body
        val obj = JSONObject(json)
        dbg("$path: resultCode=${obj.optString("resultCode")} resultMsg=${obj.optString("resultMsg")}")
        return obj
    }

    /** [DEBUG 전용] 구매 단계 로깅 — 자격증명/계정ID/응답 본문은 남기지 않는다(단계·코드·크기만). */
    private fun dbg(msg: String) {
        if (com.umicorp.autolotto720.BuildConfig.DEBUG) android.util.Log.d("Purchase720", msg)
    }

    private fun elJsessionId(): String? = session.cookies.cookieValue(elHost, "JSESSIONID")

    private fun requireSuccess(resp: JSONObject, step: String) {
        val code = resp.optString("resultCode")
        if (code != "100") {
            throw DhlotteryException("$step 실패(code=$code): ${resp.optString("resultMsg").ifBlank { "판매 마감 또는 일시 오류" }}")
        }
    }

    /** jQuery `.serialize()` 동치 — 값을 application/x-www-form-urlencoded로 인코딩(orderDate 공백·콜론 등). */
    private fun buildPlain(vararg fields: Pair<String, String>): String =
        fields.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    private companion object {
        const val UNIT_PRICE = 1000
        const val BEFORE_PAYMENT_MESSAGE = "동행복권 서버 응답을 읽지 못해 결제 전에 멈췄고 결제되지 않았습니다."
        val LONG_NUMBER = Regex("\\d{6}")
        val SUCCESS_CODES = setOf("100")   // 실측 확정된 완료만. 110/120은 Task 8 전까지 결과 불명으로 처리.
        // el 게임 서버는 데스크톱 UA 전제(모바일 UA → 모바일 페이지 리다이렉트). 라이브 캡처에 쓴 UA.
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}

/** 720 구매 결과. [partialFailure]가 있으면 다게임 구매가 도중에 끊긴 부분 성공 — [tickets]는 실제 결제분만. */
data class PurchaseResult720(
    val round: Int,
    val tickets: List<Ticket720>,
    val amount: Int,
    val partialFailure: PartialFailure? = null,
    /**
     * 결제 응답이 아니라 **구매 내역 대조**로 확정된 결과인가(결과 불명 복구 경로).
     * true면 [tickets]는 이번 시도분이 아니라 **그 회차 전체** — 원장 응답의 구매일이 날짜 단위라
     * 같은 회차의 이전 구매와 이번 시도를 구분할 수 없다. 화면은 이 플래그로 문구를 갈라 오해를 막는다.
     */
    val confirmedByHistory: Boolean = false,
    /** 여러 세트 구매에서 요청한 세트 수. */
    val requestedSets: Int = 1,
    /** 세트 구매가 멈춘 이유. null이면 멈춤 없이 끝났다. */
    val stop: SetStop? = null,
    /** 결제 뒤 기록 commit이 실패했다 — 예약 자동 구매를 끄고 PENDING을 백업 가드로 남겨야 한다. */
    val recordFailed: Boolean = false,
)

/**
 * 다게임 구매 중단.
 *
 * @param unknownGames 결제 요청을 보냈지만 결과를 모르는 게임 수.
 * @param rejectedGames 결제 요청 전에 실패해 사지 않은 것이 확실한 게임 수.
 * @param notTriedGames 앞 게임에서 멈춰 시작하지 않은 게임 수.
 * @param cause 첫 실패 원인.
 * @param unknownTickets 결과를 모르는 "조:번호". 알 수 없으면 빈 목록.
 */
data class PartialFailure(
    val unknownGames: Int,
    val rejectedGames: Int = 0,
    val notTriedGames: Int = 0,
    val cause: Exception,
    val unknownTickets: List<String> = (cause as? PaymentUnknownException)?.tickets.orEmpty(),
) {
    val payment: PaymentUnknownException? get() = cause as? PaymentUnknownException
}

/** 여러 세트 구매가 세트 [set] 또는 그 앞에서 멈춘 이유. 멈춘 뒤 그 회차의 뒤 세트는 사지 않는다. */
sealed interface SetStop {
    /** 결제 전 서버 거절(번호 배정·주문 단계). 그 세트는 원장에 없다. */
    data class Rejected(val cause: Exception) : SetStop
    /** 세트 직전 잔액이 5,000원 미만 — 보내지 않았다. 거절로 다룬다. */
    data object BalanceLow : SetStop
    /** 세트 직전 잔액 조회 실패 — 보내지 않았다. */
    data object BalanceUnknown : SetStop
    /** 세트 직전 PENDING 선기록 실패 — 보내지 않았다. */
    data object PendingWriteFailed : SetStop
    /** 결제 결과 불명. 원장에 기록하고 PENDING을 남겼다. */
    data class Unknown(val set: Int) : SetStop
    /** 세트 안 부분 완료(1~4매). 원장에 기록하고 PENDING을 남겼다. */
    data class InSetPartial(val set: Int) : SetStop
    /** 세트 사이 판매 마감 또는 회차 경계 — 보내지 않았다. */
    data object SalesClosed : SetStop
    /** 세트 사이 호출자 취소 — 보내지 않았다. */
    data object Interrupted : SetStop
    /** 5매 확정 세트의 기록 commit 실패. */
    data object RecordFailed : SetStop
}
