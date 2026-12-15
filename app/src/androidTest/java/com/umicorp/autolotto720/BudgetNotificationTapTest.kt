package com.umicorp.autolotto720

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.SecureStore
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.scheduler.AlarmScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.ZonedDateTime

/** 예약 구매가 예산 한도로 멈춘 알림을 누르면 앱이 설정 탭의 예산 한도 칸까지 내려간다. */
class BudgetNotificationTapTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val fake = FakeDhlottery()
    private lateinit var store: SecureStore

    @Before fun setUp() {
        assumeFalse("sales are closed now", Round720.isSalesClosed(ZonedDateTime.now(Round720.KST)))
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        notifications.cancelAll()
        fake.start()
        store = testStore(context, "budget_tap_test").apply {
            saveCredentials("fakeuser", "fakepass")
            setAutoEnabled(true)
            setNumberConfig(NumberConfig720.empty().copy(setMode = true, setCount = 2).toJson())
            setDailyBudget(5_000)
            setWeeklyBudget(10_000)
        }
    }

    @After fun tearDown() {
        fake.shutdown()
        notifications.cancelAll()
        AlarmScheduler(context).cancelAll()
    }

    @Test fun tappingTheBudgetNotificationScrollsSettingsToTheBudgetLimits() {
        runAutoPurchase(context, fake, store)
        val posted = notifications.activeNotifications.single()
        assertEquals(context.getString(R.string.notifyBudgetTitle), posted.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(0, fake.payments)

        posted.notification.contentIntent.send()

        val dailyLimitRow = hasText(context.getString(R.string.budgetDailyLabel)) and hasClickAction()
        val upperHalf = context.resources.displayMetrics.heightPixels / 2f
        screen.waitUntil(10_000) {
            runCatching { screen.onNode(dailyLimitRow).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top < upperHalf }.getOrDefault(false)
        }
    }
}
