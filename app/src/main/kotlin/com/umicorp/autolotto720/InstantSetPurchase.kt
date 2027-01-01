package com.umicorp.autolotto720

import com.umicorp.autolotto720.data.BudgetGuard
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.SpendEntry
import com.umicorp.autolotto720.data.Ticket720
import com.umicorp.autolotto720.data.UNIT_PRICE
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
    val unknown = e.toResult(round, sets)
    confirmByHistory(unknown.copy(recordFailed = !e.recorded), store, ledgerSnapshot, history())
}

/**
 * 지금 바로 구매의 매수별 본문. 호출 조건은 [instantBuySets]와 같다.
 * 산 게임 없이 결과를 모르는 게임만 남으면 [history]로 즉시 대조한다. 일부만 확인되면 나머지는 모르는 게임으로 남는다.
 *
 * @throws com.umicorp.autolotto720.dhlottery.DhlotteryException 첫 게임의 결제 전 거절, 또는 결제 준비 실패(무결제, 재시도 가능).
 * @throws AppContainer.PurchaseResultUnknownException 결과를 모르는 게임을 내역으로 확증하지 못했다.
 */
suspend fun instantBuyGames(
    games: Int,
    round: Int,
    epochDay: Long,
    owner: String,
    store: SecureStore,
    ledgerSnapshot: List<SpendEntry>,
    purchase: suspend () -> PurchaseResult720,
    history: suspend () -> List<Ticket720>,
): PurchaseResult720 {
    val r = try {
        buyGames(games, round, epochDay, owner, store, purchase)
    } catch (e: PendingWriteFailedException) {
        throw DhlotteryException(e.message ?: "")
    }
    if (r.tickets.isNotEmpty() || r.partialFailure == null) return r
    val seen = history()
    return confirmPartByHistory(r, store, seen) ?: confirmByHistory(r, store, ledgerSnapshot, seen)
}

/** 결과를 모르는 티켓 중 일부만 내역 [seen]에 있으면 있는 것만 확정하고 미결 구매에 나머지를 남긴다. 일부가 아니면 null. */
private fun confirmPartByHistory(unknown: PurchaseResult720, store: SecureStore, seen: List<Ticket720>): PurchaseResult720? {
    val rest = pendingWithoutSeen(store.getPendingPurchase(), seen) ?: return null
    runCatching { store.setPendingPurchase(rest) }
    val failure = requireNotNull(unknown.partialFailure)
    val unseen = failure.unknownTickets.filterNot { seen.hasTickets(unknown.round, listOf(it)) }
    return unknown.copy(
        tickets = seen.filter { it.round == unknown.round }, amount = (failure.unknownGames - unseen.size) * UNIT_PRICE.toInt(), confirmedByHistory = true,
        partialFailure = failure.copy(unknownGames = unseen.size, unknownTickets = unseen),
    )
}

/** 산 게임 없이 끝난 [unknown]을 내역 [seen]으로 확증한다. 기대 금액은 실행 전 원장의 이 회차 지출 + 모르는 게임 금액이고, 결제를 요청한 티켓이 내역에 있어야 한다. */
private suspend fun confirmByHistory(
    unknown: PurchaseResult720,
    store: SecureStore,
    ledgerSnapshot: List<SpendEntry>,
    seen: List<Ticket720>,
): PurchaseResult720 {
    val failure = requireNotNull(unknown.partialFailure)
    val amount = failure.unknownGames * UNIT_PRICE.toInt()
    val expected = BudgetGuard.spentInRound(ledgerSnapshot, unknown.round) + amount
    if (!isRoundCoveredByHistory(unknown.round, expected, seen) || !seen.hasTickets(unknown.round, failure.payment?.tickets.orEmpty())) {
        throw AppContainer.PurchaseResultUnknownException(failure.cause, failure)
    }
    val confirmed = unknown.copy(
        tickets = seen.filter { it.round == unknown.round }, amount = amount, stop = null, confirmedByHistory = true,
        partialFailure = failure.copy(unknownGames = 0).takeIf { it.notTriedGames > 0 },
    )
    return withContext(NonCancellable) {
        val settled = !unknown.recordFailed && runCatching { store.clearPendingPurchase() }.getOrDefault(false)
        confirmed.copy(recordFailed = !settled)
    }
}
