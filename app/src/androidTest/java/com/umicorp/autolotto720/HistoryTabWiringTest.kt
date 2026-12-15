package com.umicorp.autolotto720

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.umicorp.autolotto720.dhlottery.Round720
import com.umicorp.autolotto720.ui.screen.HistoryScreen
import com.umicorp.autolotto720.ui.theme.AutoLotto720Theme
import com.umicorp.autolotto720.ui.vm.HistoryViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** 내역 탭이 로그인 뒤 실제 조회 경로(내역 서비스 → 화면 묶음)로 한 회차 10매를 한 카드에 그린다. */
class HistoryTabWiringTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()

    private val round = Round720.getUpcomingDrawRound()
    private val fake = FakeDhlottery(
        history = listOf(FakeDhlottery.HistoryOrder(round, "482911"), FakeDhlottery.HistoryOrder(round, "482912")),
    ).start()
    private val owner = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    @After fun tearDown() {
        screen.runOnUiThread { owner.viewModelStore.clear() }
        fake.shutdown()
    }

    @Test fun twoSetsOfOneRoundShowAsOneRoundCardWithTenTickets() {
        val activity = screen.activity
        val app = AppContainer(activity, testStore(activity, "history_wiring_test"), fake::session)
        runBlocking { app.login("fakeuser", "fakepass") }
        ViewModelProvider(owner, app.viewModelFactory)[HistoryViewModel::class.java]

        screen.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                AutoLotto720Theme { HistoryScreen() }
            }
        }

        screen.waitUntil(10_000) { runCatching { screen.onNodeWithText(activity.getString(R.string.roundLabel, round)).assertExists() }.isSuccess }
        val groupLabels = (1..5).sumOf { jo ->
            screen.onAllNodes(hasText(activity.getString(R.string.joLabel, jo)), useUnmergedTree = true).fetchSemanticsNodes().size
        }
        assertEquals(10, groupLabels)
        screen.onNodeWithText(activity.getString(R.string.roundLabel, round)).assertExists()
    }
}
