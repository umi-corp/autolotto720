package com.umicorp.autolotto720

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.umicorp.autolotto720.data.FallbackPolicy
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.Slot720
import com.umicorp.autolotto720.ui.screen.AutoGamesRow
import com.umicorp.autolotto720.ui.screen.BudgetLimitNote
import com.umicorp.autolotto720.ui.screen.SettingsScreen
import com.umicorp.autolotto720.ui.screen.TAG_DAILY_LIMIT_WARNING
import com.umicorp.autolotto720.ui.screen.TAG_ROUND_LIMIT_WARNING
import com.umicorp.autolotto720.ui.theme.AutoLotto720Theme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.Locale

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

    @Test fun numbersTabButtonOpensTheNumbersTabUnderItsScreenReaderName() {
        arrange(setMode = true, setCount = 1, daily = 5_000, round = 5_000)
        var opened = 0
        showSettings { opened++ }
        val button = hasContentDescription(str(R.string.cdGoToNumbersTab)) and hasClickAction()

        screen.onNode(button).performScrollTo()
            .assert(hasText(str(R.string.buttonNumbersTab)))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, opened)

        runBlocking { assertTrue(app.saveNumberConfig(List(5) { Slot720.Unset }, FallbackPolicy.REASSIGN_ALL, true, 2)) }
        screen.waitUntil(5_000) { exists(hasText(str(R.string.budgetCurrentOverLimit, "10,000"))) }
        screen.onNode(button).performScrollTo().performClick()
        assertEquals(2, opened)
    }

    @Test fun explanationAndCurrentSettingReadAsOneBlock() {
        arrange(setMode = true, setCount = 1, daily = 5_000, round = 5_000)
        showSettings()

        screen.onNode(hasText(str(R.string.budgetLimitNote)) and hasText(str(R.string.budgetCurrentSetting, "5,000")))
            .performScrollTo().assertIsDisplayed()
    }

    @Test fun autoRowSummarizesSetsInSetModeAndGamesInSlotMode() {
        var row by mutableStateOf(NumberConfig720.empty().copy(setMode = true, setCount = 3) to 5)
        screen.setContent { AutoGamesRow(config = row.first, autoGames = row.second, onClick = {}) }

        screen.onNodeWithText(str(R.string.setsConfigured, 3)).assertIsDisplayed()
        screen.onNodeWithText(str(R.string.hintChangeInNumberTab)).assertIsDisplayed()
        screen.onNode(hasText(str(R.string.gamesConfigured, 5))).assertDoesNotExist()

        row = NumberConfig720.empty().copy(slots = List(4) { Slot720.FullAuto } + Slot720.Unset) to 4
        screen.onNodeWithText(str(R.string.gamesConfigured, 4)).assertIsDisplayed()
        screen.onNodeWithText(str(R.string.hintChangeInNumberTab)).assertIsDisplayed()

        row = NumberConfig720.empty() to 0
        screen.onNodeWithText(str(R.string.gamesConfigured, 0)).assertIsDisplayed()
        screen.onNodeWithText(str(R.string.hintSetupGamesInNumberTab)).assertIsDisplayed()
    }

    @Test fun noteFitsAtLargeFontScalesAndDropsTheButtonBelowANarrowSentence() {
        val ko = activity.createConfigurationContext(
            Configuration(activity.resources.configuration).apply { setLocale(Locale.KOREAN) },
        )
        var fontScale by mutableFloatStateOf(1f)
        var width by mutableStateOf(400.dp)
        var state by mutableStateOf(5_000 to false)
        screen.setContent {
            CompositionLocalProvider(
                LocalContext provides ko,
                LocalConfiguration provides ko.resources.configuration,
                LocalResources provides ko.resources,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                AutoLotto720Theme {
                    Box(Modifier.width(width).testTag(NOTE_BOX)) {
                        BudgetLimitNote(total = state.first, overLimit = state.second, onNavigateToNumbers = {}, modifier = Modifier.testTag(NOTE))
                    }
                }
            }
        }
        val sentences = listOf(
            (5_000 to false) to ko.getString(R.string.budgetCurrentSetting, "5,000"),
            (0 to false) to ko.getString(R.string.budgetCurrentSettingEmpty),
            (10_000 to true) to ko.getString(R.string.budgetCurrentOverLimit, "10,000"),
        )
        val arrangements = mutableMapOf<String, Boolean>()
        for (w in listOf(400.dp, 320.dp)) for (scale in listOf(1f, 1.3f, 2f)) for ((s, sentence) in sentences) {
            width = w
            fontScale = scale
            state = s
            screen.waitForIdle()
            val at = "$sentence @ $w × $scale"
            assertTextFits(at)
            arrangements[at] = assertButtonBesideOrBelow(sentence, ko.getString(R.string.cdGoToNumbersTab), at)
        }
        val s28 = ko.getString(R.string.budgetCurrentSetting, "5,000")
        assertEquals("S28 and the button share a line at 1.0 on a wide card", true, arrangements["$s28 @ ${400.dp} × 1.0"])
        assertEquals("the button drops below S28 at 1.3 on a narrow card", false, arrangements["$s28 @ ${320.dp} × 1.3"])
    }

    /** @return true = 버튼이 문장과 같은 줄. 같은 줄이면 문장은 한 줄이고 버튼과 겹치지 않으며, 아래 줄이면 버튼은 문장 아래다. 버튼은 늘 오른쪽 끝이다. */
    private fun assertButtonBesideOrBelow(sentence: String, buttonName: String, at: String): Boolean {
        val text = screen.onNode(hasText(sentence), useUnmergedTree = true).fetchSemanticsNode()
        val button = bounds(screen.onNode(hasContentDescription(buttonName), useUnmergedTree = true).fetchSemanticsNode())
        val sentenceBox = bounds(text)
        val box = bounds(screen.onNodeWithTag(NOTE_BOX).fetchSemanticsNode())
        val endPadding = with(screen.density) { 8.dp.toPx() }
        assertEquals("button not at the right edge at $at", box.right - endPadding, button.right, 1f)
        val inline = button.top < sentenceBox.bottom
        if (inline) {
            assertEquals("sentence squeezed beside the button at $at", 1, layoutOf(text).lineCount)
            assertTrue("button overlaps the sentence at $at", button.left >= sentenceBox.right - 1)
        } else {
            assertTrue("button not below the sentence at $at", button.top >= sentenceBox.bottom - 1)
        }
        return inline
    }

    private fun assertTextFits(at: String) {
        val container = bounds(screen.onNodeWithTag(NOTE).fetchSemanticsNode())
        val texts = screen.onAllNodes(
            hasAnyAncestor(hasTestTag(NOTE)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        assertTrue("no text in the note at $at", texts.size >= 3)
        texts.forEach { node ->
            val r = layoutOf(node)
            val name = node.config.getOrNull(SemanticsProperties.Text)
            assertFalse("$name truncated at $at", r.didOverflowHeight || r.isLineEllipsized(r.lineCount - 1))
            val b = bounds(node)
            assertTrue(
                "$name at $at: $b outside $container",
                b.left >= container.left - 1 && b.right <= container.right + 1 && b.top >= container.top - 1 && b.bottom <= container.bottom + 1,
            )
        }
    }

    private fun bounds(node: SemanticsNode) = Rect(node.positionInRoot, node.size.toSize())

    private fun layoutOf(node: SemanticsNode): TextLayoutResult =
        mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()

    private fun exists(matcher: SemanticsMatcher) =
        screen.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private companion object {
        const val NOTE = "budgetNote"
        const val NOTE_BOX = "budgetNoteBox"
    }
}
