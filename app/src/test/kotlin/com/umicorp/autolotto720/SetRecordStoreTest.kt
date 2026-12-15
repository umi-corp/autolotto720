package com.umicorp.autolotto720

import com.umicorp.autolotto720.data.BudgetGuard
import com.umicorp.autolotto720.data.SpendEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 세트 1개의 결제 뒤 기록은 회차 가드·원장·PENDING·진행 기록을 한 번의 commit으로 쓴다. */
class SetRecordStoreTest {

    private val disk = HashMap<String, Any?>()
    private var commitOk = true
    private var commits = 0
    private fun open() = mapStore(disk) { commits++; commitOk }

    private val progress = SetProgress(325, "umi", sets = 2, done = 1, numbers = listOf("574067")).toJson()

    @Test fun `a paid set writes guard, ledger, clears PENDING and writes progress in one commit`() {
        val store = open()
        store.recordSpend(324, 100, 5000)
        store.setPendingPurchase(pendingJson(325, 101, 5000, owner = "umi"))

        commits = 0
        assertTrue(store.recordSet(325, "umi", 101, 5000, pending = null, progress = progress))
        assertEquals(1, commits)

        val reopened = open()
        assertEquals(325, reopened.getLastPurchasedRound())
        assertEquals("umi", reopened.getLastPurchaseOwner())
        assertEquals(listOf(SpendEntry(324, 100, 5000), SpendEntry(325, 101, 5000)), BudgetGuard.parseLedger(reopened.getSpendLedger()))
        assertNull(reopened.getPendingPurchase())
        assertEquals(progress, reopened.getSetProgress())
    }

    @Test fun `an unknown set keeps PENDING rewritten as already in the ledger`() {
        val store = open()
        store.setPendingPurchase(pendingJson(325, 101, 5000, owner = "umi"))
        val after = pendingJson(325, 101, 5000, ledgerOk = true, owner = "umi")

        commits = 0
        assertTrue(store.recordSet(325, "umi", 101, 5000, pending = after, progress = null))
        assertEquals(1, commits)

        val reopened = open()
        assertEquals(after, reopened.getPendingPurchase())
        assertTrue(parsePendingLedgerOk(reopened.getPendingPurchase()))
        assertEquals(5000, BudgetGuard.spentInRound(BudgetGuard.parseLedger(reopened.getSpendLedger()), 325))
        assertNull(reopened.getSetProgress())
    }

    @Test fun `a failed commit writes nothing and PENDING stays as the backup guard`() {
        val store = open()
        val pending = pendingJson(325, 101, 5000, owner = "umi")
        store.setPendingPurchase(pending)
        val before = HashMap(disk)
        commitOk = false

        assertFalse(store.recordSet(325, "umi", 101, 5000, pending = null, progress = progress))

        assertEquals(before, disk)
        assertEquals(pending, open().getPendingPurchase())
    }

    @Test fun `progress can be discarded`() {
        val store = open()
        store.recordSet(325, "umi", 101, 5000, pending = null, progress = progress)
        assertTrue(store.clearSetProgress())
        assertNull(open().getSetProgress())
    }
}
