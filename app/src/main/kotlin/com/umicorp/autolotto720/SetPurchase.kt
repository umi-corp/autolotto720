package com.umicorp.autolotto720

import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.Ticket720
import com.umicorp.autolotto720.data.UNIT_PRICE
import com.umicorp.autolotto720.dhlottery.PartialFailure
import com.umicorp.autolotto720.dhlottery.PurchaseResult720
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.dhlottery.SetStop
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject
import java.time.Clock
import java.time.ZonedDateTime
import kotlin.coroutines.cancellation.CancellationException

const val TICKETS_PER_SET = 5

const val SET_PRICE = TICKETS_PER_SET * UNIT_PRICE.toInt()

/** 세트 1의 PENDING 선기록 실패 — 아무것도 보내지 않았다. 호출부는 재시도 가능한 결제 준비 실패로 다룬다. */
class PendingWriteFailedException : Exception("결제 준비에 실패했습니다. 다시 시도해주세요.")

/** 세트 1 결과 불명. 메시지는 원인 그대로다. [recorded]=회차 가드·원장·PENDING(원장 반영) commit 성공 여부. */
class SetResultUnknownException(override val cause: Exception, val recorded: Boolean) : Exception(cause.message ?: cause.toString(), cause)

/** 산 세트 없이 세트 1이 결과 불명으로 끝난 결과. 뒤 세트는 시도하지 않았다. */
fun SetResultUnknownException.toResult(round: Int, sets: Int): PurchaseResult720 =
    PurchaseResult720(round, emptyList(), 0, unknownSet(cause, notTriedSets = sets - 1), requestedSets = sets, stop = SetStop.Unknown(1))

private fun unknownSet(cause: Exception, notTriedSets: Int) =
    PartialFailure(unknownGames = TICKETS_PER_SET, notTriedGames = notTriedSets * TICKETS_PER_SET, cause = cause)

/**
 * 모든조 세트를 [count]개 차례로 산다. 세트마다 PENDING(5,000원) 선기록 → [purchase] 1회 → [SecureStore.recordSet] 한 commit.
 * 호출부는 PurchaseLock 안에서 합계 예산 검사와 세트 1 앞 충전을 끝낸 뒤 부르고, recordFailed면 예약 자동 구매를 끈다.
 *
 * @param count 살 세트 수(1~5). 추가 구매는 1.
 * @param clock 세트 2부터 판매 시간·회차 불변 확인용.
 * @param balance 세트 2부터 직전 예치금 조회(무결제). null·예외는 잔액 확인 실패.
 * @param writeProgress 예약 구매만 true — 세트 수 2 이상이면 확정 세트의 commit에 [SetProgress]를 싣는다.
 * @param onSetStart 세트 k/N 시작(진행 표시용).
 * @return 산 세트 전부의 티켓, 멈춘 이유([PurchaseResult720.stop]), 기록 실패 여부([PurchaseResult720.recordFailed]).
 * @throws PendingWriteFailedException 세트 1 PENDING 선기록 실패(무결제).
 * @throws SetResultUnknownException 세트 1 결과 불명(기록을 마친 뒤).
 * @throws com.umicorp.autolotto720.dhlottery.DhlotteryException 세트 1 결제 전 거절(원래 예외).
 * @throws CancellationException 세트 1 결제 전 취소.
 */
suspend fun buySets(
    count: Int,
    round: Int,
    epochDay: Long,
    owner: String,
    store: SecureStore,
    clock: Clock,
    purchase: suspend (NumberConfig720, Int) -> PurchaseResult720,
    balance: suspend () -> Int?,
    writeProgress: Boolean = false,
    onSetStart: (set: Int, sets: Int) -> Unit = { _, _ -> },
): PurchaseResult720 {
    require(count in 1..NumberConfig720.MAX_SET_COUNT) { "세트 수는 1~${NumberConfig720.MAX_SET_COUNT}여야 합니다: $count" }
    val paid = mutableListOf<Ticket720>()
    val confirmed = mutableListOf<String>()
    var amount = 0
    fun result(stop: SetStop?, recordFailed: Boolean = false, partial: PartialFailure? = null) =
        PurchaseResult720(round, paid.toList(), amount, partial, requestedSets = count, stop = stop, recordFailed = recordFailed)
    fun progress(): String? =
        if (writeProgress && count >= 2 && confirmed.isNotEmpty()) SetProgress(round, owner, count, confirmed.size, confirmed.toList()).toJson()
        else null
    fun record(pending: String?): Boolean =
        runCatching { store.recordSet(round, owner, epochDay, SET_PRICE, pending, progress()) }.getOrDefault(false)
    val pendingBeforePayment = pendingJson(round, epochDay, SET_PRICE, owner = owner)
    val pendingInLedger = pendingJson(round, epochDay, SET_PRICE, ledgerOk = true, owner = owner)
    val oneSet = NumberConfig720.empty().copy(setMode = true)

    for (set in 1..count) {
        if (set >= 2) {
            if (!currentCoroutineContext().isActive) return result(SetStop.Interrupted)
            val now = ZonedDateTime.now(clock)
            if (Round720.isSalesClosed(now) || Round720.getUpcomingDrawRound(now) != round) return result(SetStop.SalesClosed)
            val b = try {
                balance()
            } catch (_: CancellationException) {
                return result(SetStop.Interrupted)
            } catch (_: Exception) {
                null
            }
            if (b == null) return result(SetStop.BalanceUnknown)
            if (b < SET_PRICE) return result(SetStop.BalanceLow)
        }
        onSetStart(set, count)
        if (!runCatching { store.setPendingPurchase(pendingBeforePayment) }.getOrDefault(false)) {
            if (set == 1) throw PendingWriteFailedException()
            return result(SetStop.PendingWriteFailed)
        }
        val r = try {
            purchase(oneSet, round)
        } catch (e: CancellationException) {
            runCatching { store.clearPendingPurchase() }
            if (set == 1) throw e
            return result(SetStop.Interrupted)
        } catch (e: Exception) {
            when (classifyPurchaseFailure(e)) {
                is PurchaseFailure.Rejected -> {
                    runCatching { store.clearPendingPurchase() }
                    if (set == 1) throw e
                    return result(SetStop.Rejected(e))
                }
                is PurchaseFailure.Unknown -> {
                    val recorded = record(pendingInLedger)
                    if (set == 1) throw SetResultUnknownException(e, recorded)
                    return result(SetStop.Unknown(set), recordFailed = !recorded, partial = unknownSet(e, notTriedSets = count - set))
                }
            }
        }
        paid += r.tickets
        amount += r.amount
        if (r.tickets.size != TICKETS_PER_SET || r.partialFailure != null) {
            return result(SetStop.InSetPartial(set), recordFailed = !record(pendingInLedger), partial = r.partialFailure)
        }
        confirmed += r.tickets.first().number
        if (!record(pending = null)) return result(SetStop.RecordFailed, recordFailed = true)
    }
    return result(null)
}

/** 예약 구매 진행 기록(재실행 알림 전용) — [sets]세트 중 [done]세트를 확정했고 그 번호가 [numbers]다. */
data class SetProgress(val round: Int, val owner: String, val sets: Int, val done: Int, val numbers: List<String>) {
    init {
        require(round > 0 && owner.isNotBlank() && sets in 2..NumberConfig720.MAX_SET_COUNT && done in 1..sets)
        require(numbers.size == done && numbers.all { it.matches(SIX_DIGITS) })
    }

    fun toJson(): String = JSONObject().put("round", round).put("owner", owner).put("sets", sets)
        .put("done", done).put("numbers", JSONArray(numbers)).toString()
}

/** 필드 하나라도 없거나 타입·범위가 틀리면 null — 호출부는 기록을 통째로 버린다. */
fun parseSetProgress(json: String?): SetProgress? = if (json == null) null else runCatching {
    val o = JSONObject(json)
    val numbers = o.get("numbers") as JSONArray
    SetProgress(
        round = o.get("round") as Int,
        owner = o.get("owner") as String,
        sets = o.get("sets") as Int,
        done = o.get("done") as Int,
        numbers = List(numbers.length()) { numbers.get(it) as String },
    )
}.getOrNull()

private val SIX_DIGITS = Regex("\\d{6}")
