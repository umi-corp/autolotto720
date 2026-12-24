package com.umicorp.autolotto720

import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.UNIT_PRICE
import com.umicorp.autolotto720.dhlottery.PartialFailure
import com.umicorp.autolotto720.dhlottery.PaymentUnknownException
import com.umicorp.autolotto720.dhlottery.PurchaseResult720
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * 매수별 게임을 한 번 산다: PENDING 선기록 → [purchase] 1회 → 회차 가드·원장·PENDING을 한 commit으로 기록.
 * 원장에는 산 게임과 결과를 모르는 게임만 적는다. 모르는 게임이 있으면 그 금액의 PENDING을 남겨 이 회차의 추가 결제를 막는다.
 * 호출부는 PurchaseLock 안에서 재진입 확인·예산 검사·로그인을 끝낸 뒤 부른다.
 *
 * @param games 사려는 게임 수.
 * @return 산 게임이 없어도 결과를 모르는 게임이 있으면 던지지 않고 [PartialFailure]로 돌려준다.
 *   [PurchaseResult720.recordFailed]면 아무것도 기록되지 않았고 선기록한 PENDING이 가드로 남아 있다.
 * @throws PendingWriteFailedException PENDING 선기록 실패(무결제).
 * @throws com.umicorp.autolotto720.dhlottery.DhlotteryException 첫 게임의 결제 전 거절(원래 예외).
 * @throws CancellationException 첫 결제 전 취소.
 */
suspend fun buyGames(
    games: Int,
    round: Int,
    epochDay: Long,
    owner: String,
    store: SecureStore,
    purchase: suspend () -> PurchaseResult720,
): PurchaseResult720 {
    val price = UNIT_PRICE.toInt()
    if (!runCatching { store.setPendingPurchase(pendingJson(round, epochDay, games * price, owner = owner)) }.getOrDefault(false)) {
        throw PendingWriteFailedException()
    }
    val r = try {
        purchase()
    } catch (e: Exception) {
        if (e is CancellationException || classifyPurchaseFailure(e) is PurchaseFailure.Rejected) {
            runCatching { store.clearPendingPurchase() }
            throw e
        }
        val unknown = e as? PaymentUnknownException
        PurchaseResult720(
            round, emptyList(), 0,
            PartialFailure(unknownGames = unknown?.games ?: games, notTriedGames = unknown?.notTriedGames ?: 0, cause = e),
        )
    }
    val unknownAmount = (r.partialFailure?.unknownGames ?: 0) * price
    val pending = if (unknownAmount > 0)
        pendingJson(round, epochDay, unknownAmount, ledgerOk = true, owner = owner, tickets = r.partialFailure?.payment?.tickets.orEmpty())
    else null
    val recorded = withContext(NonCancellable) {
        runCatching { store.recordSet(round, owner, epochDay, r.amount + unknownAmount, pending, progress = null) }.getOrDefault(false)
    }
    return if (recorded) r else r.copy(recordFailed = true)
}
