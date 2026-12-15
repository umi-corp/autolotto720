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

class HistoryTabWiringTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()

    private val round = Round720.getUpcomingDrawRound()
    private val fake = FakeDhlottery(
        history = listOf(FakeDhlottery.HistoryOrder(round, "482911"), FakeDhlottery.HistoryOrder(round, "482912")),
    ).start()
    private lateinit var owner: ViewModelStoreOwner

    @After fun tearDown() {
        if (::owner.isInitialized) screen.runOnUiThread { owner.viewModelStore.clear() }
        fake.shutdown()
    }

    @Test fun twoSetsOfOneRoundShowAsOneRoundCardWithTenTickets() {
        val activity = screen.activity
        val app = AppContainer(activity, testStore(activity, "history_wiring_test"), fake::session)
        runBlocking { app.login("fakeuser", "fakepass") }
        owner = ownerHoldingHistoryOf(app)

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
    }

    private fun ownerHoldingHistoryOf(app: AppContainer) = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }.also { ViewModelProvider(it, app.viewModelFactory)[HistoryViewModel::class.java] }
}
