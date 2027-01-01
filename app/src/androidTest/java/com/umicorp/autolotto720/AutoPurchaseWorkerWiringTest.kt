package com.umicorp.autolotto720

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import com.umicorp.autolotto720.data.FallbackPolicy
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.data.Slot720
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.scheduler.AlarmScheduler
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun diagnosisOfAnUnknownPaymentIsOnTheHomeCardAndNotInTheHeightLimitedNotification() {
        store.setLanguage("ko")
        fake.unreadableAt = 2

        runAutoPurchase(context, fake, store)

        val result = "제 ${round}회 · 2세트 중 1세트(5매) 구매\n세트 1 · 1~5조 482911\n세트 2 결과를 확인하지 못했습니다. 내역 탭에서 확인해주세요."
        assertEquals(result, notifications.awaitSingle().text)
        val home = store.getLastAutoRun()!!.body
        assertTrue(home, home.startsWith("$result\n문의용 정보: HTTP 503 · text/html · html 13 · pay#2 +"))
        assertTrue(home, home.endsWith(" · balance-after>=5000"))
    }

    @Test fun fourBoughtGamesAndAnUnknownFifthKeepTheDiagnosisOutOfTheNotification() {
        store.setLanguage("ko")
        store.setNumberConfig(NumberConfig720.empty().copy(slots = List(5) { Slot720.FullAuto }).toJson())
        fake.unreadableAt = 5

        runAutoPurchase(context, fake, store)

        val result = "제 ${round}회 · 4게임\n1조 482911\n1조 482912\n1조 482913\n1조 482914" +
            "\n⚠️ 1게임은 결과를 확인하지 못했습니다. 내역을 확인해주세요.\n사유: 서버 응답 오류 (/connPro.do, HTTP 503) — 결과 불명, 재시도 금지"
        assertEquals(result, notifications.awaitSingle().text)
        val home = store.getLastAutoRun()!!.body
        assertTrue(home, home.startsWith("$result\n문의용 정보: HTTP 503 · "))
        assertEquals(5_000, store.spentInRound(round))
    }

    private fun saveSameNumberInAllGroups() {
        store.setLanguage("ko")
        val slots = (1..5).map { Slot720.Manual(it, listOf(0, 1, 2, 3, 4, 5)) }
        store.setNumberConfig(NumberConfig720.empty().copy(slots = slots, fallback = FallbackPolicy.GIVE_UP).toJson())
    }

    @Test fun sameNumberInAllGroupsIsPaidOnceAndReportedAsFiveGames() {
        saveSameNumberInAllGroups()

        runAutoPurchase(context, fake, store)

        val result = "제 ${round}회 · 5게임\n" + (1..5).joinToString("\n") { "${it}조 012345" }
        assertEquals(result, notifications.awaitSingle().text)
        assertEquals(result, store.getLastAutoRun()?.body)
        assertEquals(1, fake.payments)
        assertEquals(5_000, store.spentInRound(round))
        assertNull(store.getPendingPurchase())
    }

    @Test fun unknownPaymentOfFiveTicketsKeepsTheReplyTextOnTheHomeCardOnly() {
        saveSameNumberInAllGroups()
        fake.unreadableAt = 1
        fake.unreadable = MockResponse().setHeader("Content-Type", "text/html;charset=UTF-8")
            .setBody("<html><script>alert(\"fakeuser님 012345 처리 중 오류입니다\");</script><body>Error occurred</body></html>")

        runAutoPurchase(context, fake, store)

        val result = "제 ${round}회 · 0게임\n⚠️ 5게임은 결과를 확인하지 못했습니다. 내역을 확인해주세요." +
            "\n사유: 서버 응답 오류 (/connPro.do, HTTP 200) — 결과 불명, 재시도 금지"
        assertEquals(result, notifications.awaitSingle().text)
        val home = store.getLastAutoRun()!!.body
        assertTrue(home, home.startsWith("$result\n문의용 정보: HTTP 200 · text/html · server-error "))
        assertTrue(home, home.endsWith(" \"#님 # 처리 중 오류입니다 Error occurred\" · pay#1 · balance-after>=5000"))
        assertEquals(1, fake.payments)
        assertEquals(5_000, store.spentInRound(round))
        assertEquals(5_000, parsePending(store.getPendingPurchase())?.amount)
    }

    @Test fun aGroupAlreadySoldBuysTheOtherFourGameByGame() {
        saveSameNumberInAllGroups()
        fake.takenGroup = 2

        runAutoPurchase(context, fake, store)

        val result = "제 ${round}회 · 4게임\n" + listOf(1, 3, 4, 5).joinToString("\n") { "${it}조 012345" } +
            "\n⚠️ 나머지 1게임은 구매되지 않았습니다. 내역을 확인해주세요."
        assertEquals(result, notifications.awaitSingle().text)
        assertEquals(4, fake.payments)
        assertEquals(4_000, store.spentInRound(round))
    }
}
