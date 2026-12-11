package com.umicorp.autolotto720

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.NotificationManagerCompat
import com.umicorp.autolotto720.data.AutoRunRecord
import com.umicorp.autolotto720.ui.screen.HomeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test

class HomeAutoRunNoticeTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()

    @Test fun homeWarnsWhenNotificationsAreOffAndShowsTheLastScheduledRun() {
        val activity = screen.activity
        assumeFalse(NotificationManagerCompat.from(activity).areNotificationsEnabled())
        val app = activity.appContainer
        val record = AutoRunRecord(
            at = 1_765_411_200_000L,
            title = "🎰 AutoLotto720 자동 구매 완료!",
            body = "제 325회 · 1게임\n1조 483010\n⚠️ 나머지 4게임은 구매되지 않았습니다. 내역을 확인해주세요.",
        )
        runBlocking {
            app.ensureHydrated()
            app.setAutoEnabled(true)
        }
        try {
            assertTrue(app.store.setLastAutoRun(record))
            screen.setContent { HomeScreen(onNavigateToNumbers = {}) }
            screen.onNodeWithText(activity.getString(R.string.notificationOffWarning)).performScrollTo().assertIsDisplayed()
            screen.onNodeWithText(activity.getString(R.string.buttonOpenNotificationSettings)).performScrollTo().assertIsDisplayed()
            screen.onNodeWithText(record.body).performScrollTo().assertIsDisplayed()
        } finally {
            runBlocking { app.setAutoEnabled(false) }
        }
    }
}
