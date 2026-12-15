package com.umicorp.autolotto720

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.umicorp.autolotto720.data.FallbackPolicy
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.Slot720
import com.umicorp.autolotto720.ui.screen.SettingsScreen
import com.umicorp.autolotto720.ui.screen.TAG_DAILY_LIMIT_WARNING
import com.umicorp.autolotto720.ui.screen.TAG_ROUND_LIMIT_WARNING
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class SettingsBudgetNoteTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()

    private val activity get() = screen.activity
    private val app get() = activity.appContainer
    private lateinit var original: Triple<NumberConfig720, Int, Int>

    @Before fun rememberDeviceState() = runBlocking {
        app.ensureHydrated()
        original = Triple(app.numberConfig.value, app.dailyBudget.value, app.weeklyBudget.value)
    }

    @After fun restoreDeviceState() = runBlocking {
        val (config, daily, round) = original
        app.saveNumberConfig(config.slots, config.fallback, config.setMode, config.setCount)
        app.setDailyBudget(daily)
        app.setWeeklyBudget(round)
    }

    private fun arrange(setMode: Boolean, setCount: Int = 1, slots: List<Slot720> = List(5) { Slot720.Unset }, daily: Int, round: Int) =
        runBlocking {
            assertTrue(app.saveNumberConfig(slots, FallbackPolicy.REASSIGN_ALL, setMode, setCount))
            app.setDailyBudget(daily)
            app.setWeeklyBudget(round)
        }

    private fun str(id: Int, vararg args: Any) = activity.getString(id, *args)
    private fun showSettings(onNavigateToNumbers: () -> Unit = {}) =
        screen.setContent { SettingsScreen(onNavigateToNumbers = onNavigateToNumbers) }

    @Test fun defaultLimitsAndOneSetExplainTheLimitAndShowThePerDrawTotal() {
        arrange(setMode = true, setCount = 1, daily = 5_000, round = 5_000)
        showSettings()

        screen.onNodeWithText(str(R.string.budgetLimitNote)).performScrollTo().assertIsDisplayed()
        screen.onNodeWithText(str(R.string.budgetCurrentSetting, "5,000")).assertIsDisplayed()
        screen.onNode(hasText(str(R.string.budgetCurrentOverLimit, "5,000"))).assertDoesNotExist()
        screen.onNodeWithTag(TAG_DAILY_LIMIT_WARNING, useUnmergedTree = true).assertDoesNotExist()
        screen.onNodeWithTag(TAG_ROUND_LIMIT_WARNING, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun totalOverBothLimitsWarnsAndMarksBothRows() {
        arrange(setMode = true, setCount = 2, daily = 5_000, round = 5_000)
        showSettings()

        screen.onNodeWithText(str(R.string.budgetCurrentOverLimit, "10,000")).performScrollTo().assertIsDisplayed()
        screen.onNode(hasText(str(R.string.budgetCurrentSetting, "10,000"))).assertDoesNotExist()
        screen.onNodeWithTag(TAG_DAILY_LIMIT_WARNING, useUnmergedTree = true).assertIsDisplayed()
        screen.onNodeWithTag(TAG_ROUND_LIMIT_WARNING, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun raisingTheLimitsReturnsToTheCurrentSettingAndClearsTheMarks() {
        arrange(setMode = true, setCount = 2, daily = 5_000, round = 5_000)
        showSettings()
        val overLimit = hasText(str(R.string.budgetCurrentOverLimit, "10,000"))
        screen.onNode(overLimit).performScrollTo()

        runBlocking { app.setDailyBudget(10_000) }
        screen.waitUntil(5_000) { !exists(hasTestTag(TAG_DAILY_LIMIT_WARNING)) }
        screen.onNode(overLimit).assertIsDisplayed()
        screen.onNodeWithTag(TAG_ROUND_LIMIT_WARNING, useUnmergedTree = true).assertIsDisplayed()

        runBlocking { app.setWeeklyBudget(10_000) }
        val currentSetting = hasText(str(R.string.budgetCurrentSetting, "10,000"))
        screen.waitUntil(5_000) { exists(currentSetting) }
        screen.onNode(overLimit).assertDoesNotExist()
        screen.onNodeWithTag(TAG_ROUND_LIMIT_WARNING, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun noSavedGamesAskToChooseTheAmountInTheNumbersTab() {
        arrange(setMode = false, daily = 5_000, round = 5_000)
        showSettings()

        screen.onNodeWithText(str(R.string.budgetCurrentSettingEmpty)).performScrollTo().assertIsDisplayed()
        screen.onNode(hasText(str(R.string.budgetCurrentSetting, "0"))).assertDoesNotExist()
    }

    @Test fun limitDialogShowsTheNumbersTabTotalUnderTheInput() {
        arrange(setMode = true, setCount = 2, daily = 150_000, round = 150_000)
        showSettings()

        screen.onNode(hasText(str(R.string.budgetDailyLabel)) and hasClickAction()).performScrollTo().performClick()

        screen.onNodeWithText(str(R.string.budgetDialogNumbersTotal, "10,000")).assertIsDisplayed()
    }

    private fun exists(matcher: SemanticsMatcher) =
        screen.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
}
