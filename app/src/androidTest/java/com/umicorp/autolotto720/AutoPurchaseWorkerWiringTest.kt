package com.umicorp.autolotto720

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.service.notification.StatusBarNotification
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.umicorp.autolotto720.data.BudgetGuard
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.scheduler.AlarmScheduler
import com.umicorp.autolotto720.scheduler.AutoPurchaseWorker
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicReference

class AutoPurchaseWorkerWiringTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val fake = FakeDhlottery()
    private lateinit var store: SecureStore
    private val round = Round720.getUpcomingDrawRound()

    @Before fun setUp() {
        assumeFalse("sales are closed now", Round720.isSalesClosed(ZonedDateTime.now(Round720.KST)))
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        notifications.cancelAll()
        fake.start()
        store = testStore(context, "worker_wiring_test")
    }

    @After fun tearDown() {
        fake.shutdown()
        notifications.cancelAll()
        AlarmScheduler(context).cancelAll()
    }

    private fun arrange(language: String, sets: Int = 2, daily: Int = 10_000, perRound: Int = 10_000) {
        store.saveCredentials("fakeuser", "fakepass")
        store.setAutoEnabled(true)
        store.setLanguage(language)
        store.setNumberConfig(NumberConfig720.empty().copy(setMode = true, setCount = sets).toJson())
        store.setDailyBudget(daily)
        store.setWeeklyBudget(perRound)
    }

    private fun runWorker() = runAutoPurchase(context, fake, store)

    private fun spentThisRound() = BudgetGuard.spentInRound(BudgetGuard.parseLedger(store.getSpendLedger()), round)

    private fun posted() = notifications.awaitSingle()

    private val StatusBarNotification.title get() = notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private val StatusBarNotification.text get() = notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()

    @Test fun savedTwoSetsBuyTenTicketsAndPostOneNotificationThatTheHomeCardRepeats() {
        arrange(language = "ko")
        val progressWhileSetTwoPays = AtomicReference<String?>()
        fake.onConnPro = { set -> if (set == 2) progressWhileSetTwoPays.set(store.getSetProgress()) }

        assertEquals(ListenableWorker.Result.success(), runWorker())

        assertEquals(2, fake.payments)
        assertEquals(10_000, spentThisRound())
        assertNotNull("set 1 progress must be on disk before set 2 pays", progressWhileSetTwoPays.get())
        assertNull(store.getSetProgress())
        val title = "🎰 AutoLotto720 자동 구매 완료!"
        val body = "제 ${round}회 · 2세트 · 10매\n세트 1 · 1~5조 482911\n세트 2 · 1~5조 482912"
        val notification = posted()
        assertEquals(1, notification.id)
        assertEquals(title, notification.title)
        assertEquals(body, notification.text)
        val home = store.getLastAutoRun()
        assertEquals(title, home?.title)
        assertEquals(body, home?.body)
    }

    @Test fun storedEnglishOverridesTheKoreanDeviceForTheCompleteTitle() {
        val title = "🎰 AutoLotto720 purchase complete"
        assertNotEquals("device language must differ from the stored one", title, context.getString(R.string.notifyAutoPurchaseDoneTitle))
        arrange(language = "en")

        runWorker()

        val notification = posted()
        assertEquals(title, notification.title)
        assertEquals("Round $round · 2 set(s) · 10 tickets\nSet 1 · Groups 1–5 482911\nSet 2 · Groups 1–5 482912", notification.text)
    }

    @Test fun lowBalanceBeforeSetTwoGivesTheEnglishPartialTitle() {
        arrange(language = "en")
        fake.balance = 4_000

        runWorker()

        assertEquals(1, fake.payments)
        assertEquals(5_000, spentThisRound())
        assertEquals("⚠️ AutoLotto720 partial purchase", posted().title)
    }
}

/** 예약 구매 워커 한 번을 [fake] 서버와 [store]로 돌린다. */
fun runAutoPurchase(context: Context, fake: FakeDhlottery, store: SecureStore): ListenableWorker.Result = runBlocking {
    TestListenableWorkerBuilder<AutoPurchaseWorker>(context)
        .setWorkerFactory(object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                AutoPurchaseWorker(appContext, workerParameters, fake::session) { store }
        })
        .build()
        .doWork()
}

/** 이 앱이 올린 알림이 정확히 하나 나타날 때까지 3초 기다려 돌려준다. */
fun NotificationManager.awaitSingle(): StatusBarNotification {
    val deadline = System.currentTimeMillis() + 3_000
    while (activeNotifications.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50)
    return activeNotifications.single()
}
