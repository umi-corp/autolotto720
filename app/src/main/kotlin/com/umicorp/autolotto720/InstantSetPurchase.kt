package com.umicorp.autolotto720

import com.umicorp.autolotto720.data.BudgetGuard
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.SpendEntry
import com.umicorp.autolotto720.data.Ticket720
import com.umicorp.autolotto720.dhlottery.DhlotteryException
import com.umicorp.autolotto720.dhlottery.PurchaseResult720
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.time.Clock

/** 지금 바로 구매가 살 세트 수. null이면 슬롯 모드 경로다. 추가 구매는 저장한 세트 수와 관계없이 1세트다. */
fun instantSetCount(extra: Boolean, extraSet: Boolean, config: NumberConfig720?): Int? = when {
    extra -> if (extraSet) 1 else null
    config?.setMode == true -> config.setCount
    else -> null
}

/** 지금 바로 구매 시도 금액(세트 모드는 합계). 미결 PENDING까지 더해 한도를 넘으면 [BudgetExceededException]을 던진다. */
fun instantAttempt(
    extra: Boolean,
    extraSet: Boolean,
    autoGames: Int,
    config: NumberConfig720?,
    ledger: List<SpendEntry>,
    today: Long,
    round: Int,
    daily: Int,
    weekly: Int,
    pending: SpendEntry?,
): Int {
    val attempt = if (extra) extraAttemptAmount(extraSet, autoGames) else attemptAmount(requireNotNull(config) { "구매할 게임 설정이 없습니다." })
    if (!BudgetGuard.check(ledger, today, round, attempt, daily, weekly, pending)) throw BudgetExceededException(attempt, daily, weekly)
    return attempt
}

/**
 * 지금 바로 구매의 세트 모드 본문. 호출부가 PurchaseLock 안에서 게이트·PENDING 관문·합계 예산 검사·로그인을 끝낸 뒤 부른다.
 * 세트 1 결과 불명은 [history]로 즉시 대조한다. 기대 금액은 [ledgerSnapshot](실행 전 원장)의 이 회차 지출 + 1세트이고,
 * 확증되면 내역 기준 결과를 돌려주며 뒤 세트는 사지 않는다.
 *
 * @return 산 세트의 결과. [PurchaseResult720.recordFailed]면 호출부가 예약 자동 구매를 끄고 기록 실패로 알린다.
 * @throws com.umicorp.autolotto720.dhlottery.DhlotteryException 세트 1 결제 전 거절, 또는 결제 준비 실패(무결제, 재시도 가능).
 * @throws AppContainer.PurchaseResultUnknownException 세트 1 결과 불명을 내역으로 확증하지 못했다.
 */
suspend fun instantBuySets(
    sets: Int,
    round: Int,
    epochDay: Long,
    owner: String,
    store: SecureStore,
    ledgerSnapshot: List<SpendEntry>,
    clock: Clock,
    purchase: suspend (NumberConfig720, Int) -> PurchaseResult720,
    balance: suspend () -> Int?,
    history: suspend () -> List<Ticket720>,
    onSetStart: (set: Int, sets: Int) -> Unit = { _, _ -> },
): PurchaseResult720 = try {
    buySets(sets, round, epochDay, owner, store, clock, purchase, balance, onSetStart = onSetStart)
} catch (e: PendingWriteFailedException) {
    throw DhlotteryException(e.message ?: "")
} catch (e: SetResultUnknownException) {
    val seen = history()
    if (!isRoundCoveredByHistory(round, BudgetGuard.spentInRound(ledgerSnapshot, round) + SET_PRICE, seen)) {
        throw AppContainer.PurchaseResultUnknownException(e.cause ?: e)
    }
    val confirmed = PurchaseResult720(round, seen.filter { it.round == round }, SET_PRICE, confirmedByHistory = true, requestedSets = sets)
    withContext(NonCancellable) {
        val settled = e.recorded && runCatching { store.clearPendingPurchase() }.getOrDefault(false)
        if (settled) confirmed else confirmed.copy(recordFailed = true)
    }
}

/** 결과 창의 세트 모드 본문. 내역으로 확증한 세트 1 결과는 뒤 세트를 사지 않았으므로 남은 세트 수를 덧붙인다. */
fun instantSetResultView(result: PurchaseResult720): SetResultView {
    val view = setResultView(result)
    if (!result.confirmedByHistory || result.requestedSets <= 1) return view
    return view.copy(lines = view.lines + SetResultLine.NotPurchased(result.requestedSets - 1))
}
