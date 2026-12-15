package com.umicorp.autolotto720

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.scheduler.AlarmScheduler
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
        store = armedStore(context, "worker_wiring_test")
    }

    @After fun tearDown() {
        fake.shutdown()
        notifications.cancelAll()
        AlarmScheduler(context).cancelAll()
    }

    @Test fun savedTwoSetsBuyTenTicketsAndPostOneNotificationThatTheHomeCardRepeats() {
        store.setLanguage("ko")
        val progressWhileSetTwoPays = AtomicReference<String?>()
        fake.onConnPro = { set -> if (set == 2) progressWhileSetTwoPays.set(store.getSetProgress()) }

        assertEquals(ListenableWorker.Result.success(), runAutoPurchase(context, fake, store))

        assertEquals(2, fake.payments)
        assertEquals(10_000, store.spentInRound(round))
        assertNotNull("set 1 progress must be on disk before set 2 pays", progressWhileSetTwoPays.get())
        assertNull(store.getSetProgress())
        val title = "🎰 AutoLotto720 자동 구매 완료!"
        val body = "제 ${round}회 · 2세트 · 10매\n세트 1 · 1~5조 482911\n세트 2 · 1~5조 482912"
        val notification = notifications.awaitSingle()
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
        store.setLanguage("en")

        runAutoPurchase(context, fake, store)

        val notification = notifications.awaitSingle()
        assertEquals(title, notification.title)
        assertEquals("Round $round · 2 set(s) · 10 tickets\nSet 1 · Groups 1–5 482911\nSet 2 · Groups 1–5 482912", notification.text)
    }

    @Test fun lowBalanceBeforeSetTwoGivesTheEnglishPartialTitle() {
        store.setLanguage("en")
        fake.balance = 4_000

        runAutoPurchase(context, fake, store)

        assertEquals(1, fake.payments)
        assertEquals(5_000, store.spentInRound(round))
        assertEquals("⚠️ AutoLotto720 partial purchase", notifications.awaitSingle().title)
    }
}
