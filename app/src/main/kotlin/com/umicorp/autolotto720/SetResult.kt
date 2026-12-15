package com.umicorp.autolotto720

import android.content.Context
import com.umicorp.autolotto720.data.Ticket720
import com.umicorp.autolotto720.dhlottery.PurchaseResult720
import com.umicorp.autolotto720.dhlottery.SetStop
import java.time.LocalDateTime

/** 여러 세트 구매 결과의 제목 종류. 화면마다 자기 문구로 바꾼다. */
enum class SetResultTitle { DONE, PARTIAL, CHECK_NEEDED }

/** 결과 본문 한 줄. 숫자만 담고, 문구는 렌더러가 고른다. */
sealed interface SetResultLine {
    data class Summary(val round: Int, val sets: Int, val tickets: Int) : SetResultLine

    data class PartialSummary(val round: Int, val requested: Int, val bought: Int, val tickets: Int) : SetResultLine

    /** 같은 번호 한 줄. [set]이 null이면 내역 대조로 확정된 결과라 세트 경계를 모른다. [groups]는 확인된 조. */
    data class Tickets(val set: Int?, val groups: List<Int>, val number: String) : SetResultLine

    data class NotPurchased(val sets: Int) : SetResultLine

    data class SalesClosed(val sets: Int) : SetResultLine

    data class Unknown(val set: Int) : SetResultLine

    data class InSetPartial(val set: Int, val confirmed: Int, val unknown: Int) : SetResultLine

    data class Reason(val reason: SetFailReason) : SetResultLine

    data object BuyMore : SetResultLine
}

sealed interface SetFailReason {
    data class Server(val message: String) : SetFailReason

    data object BalanceLow : SetFailReason

    data object BalanceUnknown : SetFailReason
}

data class SetResultView(val title: SetResultTitle, val lines: List<SetResultLine>)

/** 세트 모드 결과 → 제목 종류와 본문 줄. 결과 창·예약 구매 알림·홈 카드의 세트 줄은 모두 여기서 나온다. */
fun setResultView(result: PurchaseResult720): SetResultView {
    val groups = result.tickets.groupBy { it.number }.entries.mapIndexed { i, (number, tickets) ->
        SetResultLine.Tickets(if (result.confirmedByHistory) null else i + 1, tickets.map { it.jo }.sorted(), number)
    }
    val full = groups.count { it.groups.size == TICKETS_PER_SET }
    val stop = result.stop
        ?: return SetResultView(SetResultTitle.DONE, listOf(SetResultLine.Summary(result.round, full, result.tickets.size)) + groups)
    val head = listOf(SetResultLine.PartialSummary(result.round, result.requestedSets, full, result.tickets.size)) + groups
    val attempted = full + if (stop is SetStop.Unknown || stop is SetStop.InSetPartial) 1 else 0
    val remaining = result.requestedSets - attempted
    val notPurchased = listOfNotNull(SetResultLine.NotPurchased(remaining).takeIf { remaining > 0 })
    return when (stop) {
        is SetStop.Rejected -> SetResultView(
            SetResultTitle.PARTIAL,
            head + notPurchased +
                SetResultLine.Reason(SetFailReason.Server(stop.cause.message ?: stop.cause.toString())) + SetResultLine.BuyMore,
        )
        SetStop.BalanceLow -> SetResultView(
            SetResultTitle.PARTIAL,
            head + notPurchased + SetResultLine.Reason(SetFailReason.BalanceLow) + SetResultLine.BuyMore,
        )
        SetStop.BalanceUnknown -> SetResultView(SetResultTitle.PARTIAL, head + notPurchased + SetResultLine.Reason(SetFailReason.BalanceUnknown))
        SetStop.Interrupted, SetStop.PendingWriteFailed, SetStop.RecordFailed -> SetResultView(SetResultTitle.PARTIAL, head + notPurchased)
        SetStop.SalesClosed -> SetResultView(SetResultTitle.PARTIAL, head + SetResultLine.SalesClosed(remaining))
        is SetStop.Unknown -> SetResultView(SetResultTitle.CHECK_NEEDED, head + SetResultLine.Unknown(stop.set) + notPurchased)
        is SetStop.InSetPartial -> {
            val confirmed = result.tickets.size - TICKETS_PER_SET * (stop.set - 1)
            SetResultView(
                SetResultTitle.CHECK_NEEDED,
                head + SetResultLine.InSetPartial(stop.set, confirmed, TICKETS_PER_SET - confirmed) + notPurchased,
            )
        }
    }
}

/** 예약 구매 재실행 알림용 결과. 진행 기록이 [round]·[owner]의 것이 아니거나 손상이면 null, 그 회차 PENDING이 남았으면 다음 세트가 결과 불명. */
fun interruptedSetResult(progressRaw: String?, pendingRaw: String?, round: Int, owner: String?, at: LocalDateTime): PurchaseResult720? {
    val p = parseSetProgress(progressRaw)?.takeIf { it.round == round && it.owner == owner } ?: return null
    val tickets = p.numbers.flatMap { number -> (1..TICKETS_PER_SET).map { Ticket720(round, it, number, purchaseDate = at) } }
    val stop = when {
        p.done == p.sets -> null
        parsePending(pendingRaw)?.round == round ->
            SetStop.Unknown(p.done + 1, IllegalStateException("이전 실행이 세트 ${p.done + 1} 결과를 기록하기 전에 끝났습니다."))
        else -> SetStop.Interrupted
    }
    return PurchaseResult720(round, tickets, p.done * SET_PRICE, requestedSets = p.sets, stop = stop)
}

private const val TICKETS_PER_SET = 5

/** 본문 한 줄 → 문구. [context]는 앱 언어로 맞춘 컨텍스트. */
fun setResultLineText(context: Context, line: SetResultLine): String = when (line) {
    is SetResultLine.Summary -> context.getString(R.string.setPurchaseSummary, line.round, line.sets, line.tickets)
    is SetResultLine.PartialSummary ->
        context.getString(R.string.setPartialSummary, line.round, line.requested, line.bought, line.tickets)
    is SetResultLine.Tickets -> listOfNotNull(
        line.set?.let { context.getString(R.string.setPreviewLabel, it) },
        "${setGroupsText(context, line.groups)} ${line.number}",
    ).joinToString(" · ")
    is SetResultLine.NotPurchased -> context.getString(R.string.setRemainingNotPurchased, line.sets)
    is SetResultLine.SalesClosed -> context.getString(R.string.setSalesClosedRemaining, line.sets)
    is SetResultLine.Unknown -> context.getString(R.string.setResultUnknown, line.set)
    is SetResultLine.InSetPartial -> context.getString(R.string.setPartialInSet, line.set, line.confirmed, line.unknown)
    is SetResultLine.Reason -> context.getString(
        R.string.setFailReason,
        when (val reason = line.reason) {
            is SetFailReason.Server -> reason.message
            SetFailReason.BalanceLow -> context.getString(R.string.reasonBalanceLow)
            SetFailReason.BalanceUnknown -> context.getString(R.string.reasonBalanceUnknown)
        },
    )
    SetResultLine.BuyMore -> context.getString(R.string.setBuyMoreHint)
}

/** 세트 줄의 조 표기: 다섯 조 전부면 "1~5조", 아니면 확인된 조마다 조 라벨을 "·"로 잇는다. */
fun setGroupsText(context: Context, groups: List<Int>): String =
    if (groups == (1..TICKETS_PER_SET).toList()) context.getString(R.string.setGroupsAll)
    else groups.joinToString("·") { context.getString(R.string.joLabel, it) }
