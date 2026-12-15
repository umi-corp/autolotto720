package com.umicorp.autolotto720

import com.umicorp.autolotto720.SetResultLine.BuyMore
import com.umicorp.autolotto720.SetResultLine.InSetPartial
import com.umicorp.autolotto720.SetResultLine.NotPurchased
import com.umicorp.autolotto720.SetResultLine.PartialSummary
import com.umicorp.autolotto720.SetResultLine.Reason
import com.umicorp.autolotto720.SetResultLine.SalesClosed
import com.umicorp.autolotto720.SetResultLine.Unknown
import com.umicorp.autolotto720.SetResultLine.Summary
import com.umicorp.autolotto720.SetResultLine.Tickets
import com.umicorp.autolotto720.data.Ticket720
import com.umicorp.autolotto720.dhlottery.DhlotteryException
import com.umicorp.autolotto720.dhlottery.PurchaseResult720
import com.umicorp.autolotto720.dhlottery.SetStop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException
import java.time.LocalDateTime

/** 여러 세트 구매 결과 → 제목 종류와 본문 줄(DESIGN 결정 7·11). */
class SetResultViewTest {

    private val round = 325

    private fun set(number: String, groups: Iterable<Int> = 1..5) =
        groups.map { Ticket720(round, it, number, purchaseDate = LocalDateTime.of(2026, 7, 16, 23, 0)) }

    @Test fun `two complete sets give the done title, the summary and one line per set`() {
        val result = PurchaseResult720(round, set("482913") + set("105377"), 10_000, requestedSets = 2)

        assertEquals(
            SetResultView(
                SetResultTitle.DONE,
                listOf(
                    Summary(round, sets = 2, tickets = 10),
                    Tickets(set = 1, groups = listOf(1, 2, 3, 4, 5), number = "482913"),
                    Tickets(set = 2, groups = listOf(1, 2, 3, 4, 5), number = "105377"),
                ),
            ),
            setResultView(result),
        )
    }

    @Test fun `server rejection of set 2 is partial with the remaining sets, its reason and the buy-more hint`() {
        val rejected = DhlotteryException("세트 주문 생성 실패(code=302): 판매 한도 초과")
        val result = PurchaseResult720(round, set("482913"), 5_000, requestedSets = 3, stop = SetStop.Rejected(rejected))

        assertEquals(
            SetResultView(
                SetResultTitle.PARTIAL,
                listOf(
                    PartialSummary(round, requested = 3, bought = 1, tickets = 5),
                    Tickets(set = 1, groups = listOf(1, 2, 3, 4, 5), number = "482913"),
                    NotPurchased(sets = 2),
                    Reason(SetFailReason.Server("세트 주문 생성 실패(code=302): 판매 한도 초과")),
                    BuyMore,
                ),
            ),
            setResultView(result),
        )
    }

    @Test fun `sales closing between sets is partial with the sales-closed line and no buy-more hint`() {
        val result = PurchaseResult720(round, set("482913") + set("105377"), 10_000, requestedSets = 5, stop = SetStop.SalesClosed)

        assertEquals(
            SetResultView(
                SetResultTitle.PARTIAL,
                listOf(
                    PartialSummary(round, requested = 5, bought = 2, tickets = 10),
                    Tickets(set = 1, groups = listOf(1, 2, 3, 4, 5), number = "482913"),
                    Tickets(set = 2, groups = listOf(1, 2, 3, 4, 5), number = "105377"),
                    SalesClosed(sets = 3),
                ),
            ),
            setResultView(result),
        )
    }

    @Test fun `unknown result of set 2 needs checking and counts set 2 as attempted`() {
        val result = PurchaseResult720(
            round, set("482913"), 5_000, requestedSets = 3, stop = SetStop.Unknown(2, IOException("Read timed out")),
        )

        assertEquals(
            SetResultView(
                SetResultTitle.CHECK_NEEDED,
                listOf(
                    PartialSummary(round, requested = 3, bought = 1, tickets = 5),
                    Tickets(set = 1, groups = listOf(1, 2, 3, 4, 5), number = "482913"),
                    Unknown(set = 2),
                    NotPurchased(sets = 1),
                ),
            ),
            setResultView(result),
        )
    }

    @Test fun `unknown result of the last set has no remaining line`() {
        val result = PurchaseResult720(
            round, set("482913"), 5_000, requestedSets = 2, stop = SetStop.Unknown(2, IOException("Read timed out")),
        )

        assertEquals(
            listOf(
                PartialSummary(round, requested = 2, bought = 1, tickets = 5),
                Tickets(set = 1, groups = listOf(1, 2, 3, 4, 5), number = "482913"),
                Unknown(set = 2),
            ),
            setResultView(result).lines,
        )
    }

    @Test fun `partial set 2 lists only its confirmed groups and needs checking`() {
        val result = PurchaseResult720(
            round, set("482913") + set("105377", listOf(1, 2, 4)), 8_000, requestedSets = 3, stop = SetStop.InSetPartial(2),
        )

        assertEquals(
            SetResultView(
                SetResultTitle.CHECK_NEEDED,
                listOf(
                    PartialSummary(round, requested = 3, bought = 1, tickets = 8),
                    Tickets(set = 1, groups = listOf(1, 2, 3, 4, 5), number = "482913"),
                    Tickets(set = 2, groups = listOf(1, 2, 4), number = "105377"),
                    InSetPartial(set = 2, confirmed = 3, unknown = 2),
                    NotPurchased(sets = 1),
                ),
            ),
            setResultView(result),
        )
    }

    private fun stoppedAfterSet1(stop: SetStop?) = PurchaseResult720(round, set("482913"), 5_000, requestedSets = 3, stop = stop)

    private val afterSet1 = listOf(
        PartialSummary(round, requested = 3, bought = 1, tickets = 5),
        Tickets(set = 1, groups = listOf(1, 2, 3, 4, 5), number = "482913"),
        NotPurchased(sets = 2),
    )

    @Test fun `low balance before set 2 reads as a rejection with the buy-more hint`() {
        assertEquals(
            SetResultView(SetResultTitle.PARTIAL, afterSet1 + Reason(SetFailReason.BalanceLow) + BuyMore),
            setResultView(stoppedAfterSet1(SetStop.BalanceLow)),
        )
    }

    @Test fun `unreadable balance before set 2 gives its reason without the buy-more hint`() {
        assertEquals(
            SetResultView(SetResultTitle.PARTIAL, afterSet1 + Reason(SetFailReason.BalanceUnknown)),
            setResultView(stoppedAfterSet1(SetStop.BalanceUnknown)),
        )
    }

    @Test fun `interruption and a failed PENDING write before set 2 only report the remaining sets`() {
        for (stop in listOf(SetStop.Interrupted, SetStop.PendingWriteFailed)) {
            assertEquals(stop.toString(), SetResultView(SetResultTitle.PARTIAL, afterSet1), setResultView(stoppedAfterSet1(stop)))
        }
    }

    @Test fun `the buy-more hint appears only for a server rejection or a low balance`() {
        val stops = listOf(
            SetStop.Rejected(DhlotteryException("거절")), SetStop.BalanceLow, SetStop.BalanceUnknown, SetStop.PendingWriteFailed,
            SetStop.Unknown(2, IOException("timeout")), SetStop.InSetPartial(2), SetStop.SalesClosed, SetStop.Interrupted,
            SetStop.RecordFailed, null,
        )

        assertEquals(stops.take(2), stops.filter { BuyMore in setResultView(stoppedAfterSet1(it)).lines })
    }

    @Test fun `a history-confirmed round groups tickets by number without a set index`() {
        val shuffled = (set("482913") + set("105377")).sortedBy { it.jo }
        val result = PurchaseResult720(round, shuffled, 10_000, confirmedByHistory = true)

        assertEquals(
            SetResultView(
                SetResultTitle.DONE,
                listOf(
                    Summary(round, sets = 2, tickets = 10),
                    Tickets(set = null, groups = listOf(1, 2, 3, 4, 5), number = "482913"),
                    Tickets(set = null, groups = listOf(1, 2, 3, 4, 5), number = "105377"),
                ),
            ),
            setResultView(result),
        )
    }

    // ---- 재실행 알림: 진행 기록 → 결과 ----

    private val at = LocalDateTime.of(2026, 7, 16, 23, 0)
    private fun progress(sets: Int, numbers: List<String>, round: Int = this.round, owner: String = "umi") =
        SetProgress(round, owner, sets, numbers.size, numbers).toJson()
    private val pendingThisRound = pendingJson(round, 100, SET_PRICE, ledgerOk = true, owner = "umi")

    @Test fun `a PENDING left for the round means the next set's result is unknown`() {
        val result = interruptedSetResult(progress(3, listOf("482913")), pendingThisRound, round, "umi", at)!!

        assertEquals(
            SetResultView(
                SetResultTitle.CHECK_NEEDED,
                listOf(
                    PartialSummary(round, requested = 3, bought = 1, tickets = 5),
                    Tickets(set = 1, groups = listOf(1, 2, 3, 4, 5), number = "482913"),
                    Unknown(set = 2),
                    NotPurchased(sets = 1),
                ),
            ),
            setResultView(result),
        )
    }

    @Test fun `no PENDING for the round means the run stopped between sets`() {
        val otherRoundPending = pendingJson(round - 1, 100, SET_PRICE, owner = "umi")
        for (pending in listOf(null, otherRoundPending)) {
            val result = interruptedSetResult(progress(2, listOf("482913")), pending, round, "umi", at)!!

            assertEquals(
                SetResultView(
                    SetResultTitle.PARTIAL,
                    listOf(
                        PartialSummary(round, requested = 2, bought = 1, tickets = 5),
                        Tickets(set = 1, groups = listOf(1, 2, 3, 4, 5), number = "482913"),
                        NotPurchased(sets = 1),
                    ),
                ),
                setResultView(result),
            )
        }
    }

    @Test fun `every set confirmed reads as a complete purchase even with a PENDING present`() {
        val result = interruptedSetResult(progress(2, listOf("482913", "105377")), pendingThisRound, round, "umi", at)!!

        assertEquals(
            SetResultView(
                SetResultTitle.DONE,
                listOf(
                    Summary(round, sets = 2, tickets = 10),
                    Tickets(set = 1, groups = listOf(1, 2, 3, 4, 5), number = "482913"),
                    Tickets(set = 2, groups = listOf(1, 2, 3, 4, 5), number = "105377"),
                ),
            ),
            setResultView(result),
        )
    }

    @Test fun `another round, another account, no account or a corrupt record gives no notice`() {
        assertNull(interruptedSetResult(progress(2, listOf("482913"), round = round - 1), null, round, "umi", at))
        assertNull(interruptedSetResult(progress(2, listOf("482913"), owner = "other"), null, round, "umi", at))
        assertNull(interruptedSetResult(progress(2, listOf("482913")), null, round, null, at))
        assertNull(interruptedSetResult("{not json", null, round, "umi", at))
        assertNull(interruptedSetResult(null, pendingThisRound, round, "umi", at))
    }
}
