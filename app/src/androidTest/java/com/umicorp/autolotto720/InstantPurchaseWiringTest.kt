package com.umicorp.autolotto720

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.platform.app.InstrumentationRegistry
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.Ticket720
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.scheduler.AlarmScheduler
import com.umicorp.autolotto720.ui.vm.PurchaseSetupViewModel
import com.umicorp.autolotto720.ui.vm.PurchaseSetupViewModel.InstantState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.concurrent.ConcurrentHashMap

class InstantPurchaseWiringTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val fake = FakeDhlottery()
    private val viewModels = ViewModelStore()
    @Volatile private var failNextCommit = false
    private lateinit var store: SecureStore
    private lateinit var app: AppContainer
    private val round = Round720.getUpcomingDrawRound()

    @Before fun setUp() {
        assumeFalse("sales are closed now", Round720.isSalesClosed(ZonedDateTime.now(Round720.KST)))
        fake.start()
        store = armedStore(context, "instant_wiring_test") { failNextCommit.also { failNextCommit = false } }
        app = AppContainer(context, store, fake::session)
        runBlocking { app.ensureHydrated() }
    }

    @After fun tearDown() {
        instrumentation.runOnMainSync { viewModels.clear() }
        fake.shutdown()
        AlarmScheduler(context).cancelAll()
    }

    @Test fun firstPurchaseWithTwoSavedSetsReportsEachSetAndGuardsTheRound() {
        val vm = ViewModelProvider(viewModels, app.viewModelFactory)[PurchaseSetupViewModel::class.java]
        val stateAtPayment = ConcurrentHashMap<Int, InstantState>()
        fake.onConnPro = { set -> stateAtPayment[set] = vm.instantState.value }

        instrumentation.runOnMainSync { vm.onInstantTap() }
        waitFor("first purchase confirmation") { vm.instantState.value as? InstantState.ConfirmingFirst }
        instrumentation.runOnMainSync { vm.confirmFirst() }
        val success = waitFor("purchase result") { vm.instantState.value as? InstantState.Success }

        assertEquals(mapOf(1 to InstantState.InProgress(1, 2), 2 to InstantState.InProgress(2, 2)), stateAtPayment)
        assertTrue(success.setMode)
        assertTrue(success.guardSaved)
        assertEquals(10, success.result.tickets.size)
        assertEquals(round, app.lastPurchasedRound.value)
        assertEquals(10_000, store.spentInRound(round))
    }

    @Test fun historyWithThreeOfFiveUnknownTicketsLeavesTwoPendingAndAllFiveReleaseTheRound() {
        val asked = (1..5).map { "$it:012345" }
        assertTrue(store.recordSpend(round, 1, 5_000))
        assertTrue(store.setPendingPurchase(pendingJson(round, 1, 5_000, ledgerOk = true, owner = "fakeuser", tickets = asked)))
        fun seen(groups: Int) = (1..groups).map { Ticket720(round, it, "012345", purchaseDate = LocalDateTime.now()) }

        runBlocking { app.reconcilePendingPurchase(seen(3), "fakeuser") }

        assertEquals(2_000, parsePending(store.getPendingPurchase())?.amount)
        assertEquals(asked.drop(3), pendingTickets(store.getPendingPurchase()))

        runBlocking { app.reconcilePendingPurchase(seen(5), "fakeuser") }

        assertNull(store.getPendingPurchase())
        assertEquals(5_000, store.spentInRound(round))
        assertEquals(round, app.lastPurchasedRound.value)
    }

    @Test fun aPaidSetThatCannotBeRecordedTurnsAutoPurchaseOffAndStillReportsTheTickets() {
        fake.onConnPro = { failNextCommit = true }

        val error = runCatching {
            runBlocking { app.instantPurchase(extra = false, expectedRound = round, autoGames = 0, config = app.numberConfig.value) }
        }.exceptionOrNull()

        assertTrue("$error", error is AppContainer.PurchaseRecordFailedException)
        assertEquals(5, (error as AppContainer.PurchaseRecordFailedException).result.tickets.size)
        assertEquals(1, fake.payments)
        assertFalse("auto-purchase switch on screen", app.autoEnabled.value)
        assertFalse("auto-purchase switch on disk", store.getAutoEnabled())
        assertEquals(round, app.lastPurchasedRound.value)
    }
}
