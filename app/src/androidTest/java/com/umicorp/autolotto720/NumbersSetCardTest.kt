package com.umicorp.autolotto720

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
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
import com.umicorp.autolotto720.ui.screen.LimitWarningCard
import com.umicorp.autolotto720.ui.screen.PurchaseSetupScreen
import com.umicorp.autolotto720.ui.screen.SetCountCard
import com.umicorp.autolotto720.ui.screen.SettingsScreen
import com.umicorp.autolotto720.ui.theme.AutoLotto720Theme
import com.umicorp.autolotto720.ui.util.formatNumber
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.Locale

private val APP_PILL_NAV = 101.dp
private val SYSTEM_NAV_INSET = 24.dp  // 테스트 에뮬레이터 실측 navigationBars inset(63px @ 420dpi)
private val BOTTOM_NAV_HEIGHT = APP_PILL_NAV + SYSTEM_NAV_INSET

class NumbersSetCardTest {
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
    private fun totalText(sets: Int) = str(R.string.setTotalValue, sets * 5, formatNumber(sets * SET_PRICE))
    private fun chip(n: Int) = isSelectable() and hasText("$n") and
        hasAnyAncestor(hasContentDescription(activity.getString(R.string.setCountLabel)))

    @Test fun chipTapUpdatesTotalWarnsAndMarksUnsaved() {
        arrange(setMode = true, setCount = 1, daily = 5_000, round = 5_000)
        screen.setContent { PurchaseSetupScreen() }

        screen.onNodeWithText(totalText(1)).assertIsDisplayed()
        screen.onNode(chip(1)).assertIsSelected()
        screen.onNodeWithText(str(R.string.buttonSaveDone)).assertExists()
        screen.onNodeWithText(str(R.string.buttonBudgetSettings)).assertDoesNotExist()

        screen.onNode(chip(2)).performClick()

        screen.onNodeWithText(totalText(2)).assertIsDisplayed()
        screen.onNode(chip(2)).assertIsSelected()
        screen.onNodeWithText(str(R.string.setLimitWarnBoth, "10,000", "5,000", "5,000")).assertIsDisplayed()
        screen.onNodeWithText(str(R.string.buttonSaveSets, 2)).assertIsDisplayed()
        screen.onNodeWithText(str(R.string.buttonSaveDone)).assertDoesNotExist()
    }

    @Test fun koreanWarningAndSaveButtonShareTheFirstScreenAboveTheBottomNav() {
        arrange(setMode = true, setCount = 2, daily = 5_000, round = 5_000)
        val ko = activity.createConfigurationContext(
            Configuration(activity.resources.configuration).apply { setLocale(Locale.KOREAN) },
        )
        screen.setContent {
            CompositionLocalProvider(
                LocalContext provides ko,
                LocalConfiguration provides ko.resources.configuration,
                LocalResources provides ko.resources,
            ) { PurchaseSetupScreen(Modifier.padding(bottom = BOTTOM_NAV_HEIGHT)) }
        }

        assertFullyVisible(hasText(ko.getString(R.string.setLimitWarnBoth, "10,000", "5,000", "5,000")))
        assertFullyVisible(hasText(ko.getString(R.string.buttonSaveDone)) and hasClickAction())
    }

    @Test fun savingOverTheLimitOffersBudgetSettings() {
        arrange(setMode = true, setCount = 1, daily = 5_000, round = 5_000)
        var opened by mutableIntStateOf(0)
        screen.setContent { PurchaseSetupScreen(onOpenBudgetSettings = { opened++ }) }

        screen.onNode(chip(2)).performClick()
        screen.onNodeWithText(str(R.string.buttonSaveSets, 2)).performClick()

        val overLimit = str(R.string.snackbarSaveSetsOverLimit, 2)
        screen.waitUntil(5_000) { screen.onAllNodes(hasText(overLimit)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, app.numberConfig.value.setCount)
        assertEquals(2, runBlocking { AppContainer(activity).also { it.ensureHydrated() }.numberConfig.value.setCount })
        screen.onNodeWithText(str(R.string.buttonSaveDone)).assertExists()

        screen.onNode(hasText(str(R.string.buttonBudgetSettings)) and hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)))
            .performClick()
        screen.waitUntil(5_000) { opened == 1 }
    }

    @Test fun slotModeSavingOverTheLimitOffersBudgetSettings() {
        arrange(setMode = false, slots = List(5) { Slot720.FullAuto }, daily = 3_000, round = 3_000)
        var opened by mutableIntStateOf(0)
        screen.setContent { PurchaseSetupScreen(onOpenBudgetSettings = { opened++ }) }

        screen.onNodeWithText(str(R.string.buttonSaveDone)).performScrollTo().performClick()

        val saved = str(R.string.snackbarSaveSuccess, 5)
        screen.waitUntil(5_000) { screen.onAllNodes(hasText(saved)).fetchSemanticsNodes().isNotEmpty() }
        screen.onNode(hasText(str(R.string.buttonBudgetSettings)) and hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)))
            .performClick()
        screen.waitUntil(5_000) { opened == 1 }
    }

    @Test fun warningFollowsTheSavedLimits() {
        arrange(setMode = true, setCount = 2, daily = 5_000, round = 5_000)
        screen.setContent { PurchaseSetupScreen() }
        screen.onNodeWithText(str(R.string.setLimitWarnBoth, "10,000", "5,000", "5,000")).assertIsDisplayed()

        runBlocking { app.setWeeklyBudget(10_000) }
        val dailyOnly = str(R.string.setLimitWarnDaily, "10,000", "5,000")
        screen.waitUntil(5_000) { screen.onAllNodes(hasText(dailyOnly)).fetchSemanticsNodes().isNotEmpty() }

        runBlocking { app.setDailyBudget(10_000) }
        screen.waitUntil(5_000) { screen.onAllNodes(hasText(dailyOnly)).fetchSemanticsNodes().isEmpty() }
        screen.onNodeWithText(str(R.string.buttonBudgetSettings)).assertDoesNotExist()
    }

    @Test fun slotModeWarnsWhenGamesExceedTheLimit() {
        arrange(setMode = false, slots = List(5) { Slot720.FullAuto }, daily = 3_000, round = 3_000)
        screen.setContent { PurchaseSetupScreen() }

        screen.onNodeWithText(str(R.string.setLimitWarnBoth, "5,000", "3,000", "3,000")).assertExists()
        screen.onNodeWithText(str(R.string.buttonSaveDone)).assertExists()
    }

    @Test fun switchingToSlotModeAndBackRestoresTheSavedCount() {
        arrange(setMode = true, setCount = 3, daily = 150_000, round = 150_000)
        screen.setContent { PurchaseSetupScreen() }

        screen.onNode(chip(5)).performClick()
        screen.onNodeWithText(str(R.string.slotModeLabel)).performClick()
        screen.onNodeWithText(str(R.string.setModeLabel)).performClick()

        screen.onNode(chip(3)).assertIsSelected()
        screen.onNodeWithText(totalText(3)).assertExists()
    }

    @Test fun chipsTotalAndWarningExposeTheirAccessibilityRoles() {
        arrange(setMode = true, setCount = 2, daily = 5_000, round = 5_000)
        screen.setContent { PurchaseSetupScreen() }

        screen.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup) and
            hasContentDescription(str(R.string.setCountLabel))).assertExists()
        screen.onNode(chip(2)).assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        screen.onNodeWithText(totalText(2)).assert(polite)
        screen.onNodeWithText(str(R.string.setLimitWarnBoth, "10,000", "5,000", "5,000")).assert(polite)
        screen.onNode(hasText(str(R.string.buttonBudgetSettings)) and hasClickAction()).assertExists()
    }

    @Test fun setCardAndWarningCardFitAtLargeFontScales() {
        var fontScale by mutableFloatStateOf(1f)
        screen.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                AutoLotto720Theme {
                    Column(Modifier.width(320.dp)) {
                        SetCountCard(setCount = 5, total = 25_000, enabled = true, onSetCountChange = {}, modifier = Modifier.testTag("setCard"))
                        LimitWarningCard(
                            total = 25_000, dailyLimit = 5_000, roundLimit = 5_000, onOpenBudgetSettings = {},
                            modifier = Modifier.testTag("warningCard"),
                        )
                    }
                }
            }
        }
        val warningHeights = mutableListOf<Float>()
        for (scale in listOf(1f, 1.3f, 2f)) {
            fontScale = scale
            screen.waitForIdle()
            warningHeights += screen.onNodeWithTag("warningCard").fetchSemanticsNode().size.height.toFloat()
            assertTextFits("setCard", scale)
            assertTextFits("warningCard", scale)
            screen.onAllNodes(isSelectable() and hasAnyAncestor(hasTestTag("setCard")), useUnmergedTree = true)
                .fetchSemanticsNodes().also { assertEquals(5, it.size) }
                .forEach { chip -> chip.children.forEach { assertInside(it, chip, scale) } }
        }
        assertEquals("warning card grows with the font: $warningHeights", warningHeights.sorted().distinct(), warningHeights)
    }

    @Test fun budgetFocusRequestScrollsSettingsToTheBudgetSection() {
        var request by mutableIntStateOf(0)
        screen.setContent {
            Box(Modifier.height(400.dp)) { SettingsScreen(budgetFocusRequest = request, onNavigateToNumbers = {}) }
        }
        val dailyRow = hasText(str(R.string.budgetDailyLabel))
        val visible = { runCatching { screen.onNode(dailyRow).assertIsDisplayed() }.isSuccess }
        assertFalse("budget section must start below the fold for this test to mean anything", visible())

        request++

        screen.waitUntil(5_000) { visible() }
    }

    @Test fun budgetFocusPulsesOnlyTheLimitBelowTheSavedTotal() {
        arrange(setMode = true, setCount = 2, daily = 5_000, round = 10_000)
        var request by mutableIntStateOf(0)
        screen.setContent {
            Box(Modifier.height(400.dp)) { SettingsScreen(budgetFocusRequest = request, onNavigateToNumbers = {}) }
        }
        screen.mainClock.autoAdvance = false
        request++
        val dailyRow = hasText(str(R.string.budgetDailyLabel)) and hasClickAction()
        val roundRow = hasText(str(R.string.budgetWeeklyLabel)) and hasClickAction()
        val samples = (1..60).mapNotNull {
            screen.mainClock.advanceTimeBy(50)
            if (fullyVisible(dailyRow) && fullyVisible(roundRow)) edgePixel(dailyRow) to edgePixel(roundRow) else null
        }
        assertTrue("rows never came into view", samples.size > 10)
        val roundColors = samples.map { it.second }.distinct()
        assertEquals("per-draw limit 10,000 covers the total and must not pulse", 1, roundColors.size)
        assertTrue("daily limit 5,000 is below the total and must pulse", samples.any { it.first != it.second })
        assertEquals("pulse runs once and ends", samples.last().second, samples.last().first)
    }

    private fun bounds(node: SemanticsNode) = Rect(node.positionInRoot, node.size.toSize())

    private fun fullyVisible(matcher: SemanticsMatcher): Boolean =
        screen.onNode(matcher).fetchSemanticsNode().let { it.boundsInRoot.height >= it.size.height - 1 }

    private fun assertFullyVisible(matcher: SemanticsMatcher) {
        val node = screen.onNode(matcher).fetchSemanticsNode()
        assertEquals("${node.config.getOrNull(SemanticsProperties.Text)} clipped", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
    }

    private fun edgePixel(row: SemanticsMatcher): Int {
        val image = screen.onNode(row).captureToImage().asAndroidBitmap()
        return image.getPixel(image.width - 3, image.height / 2)
    }

    private fun assertInside(inner: SemanticsNode, outer: SemanticsNode, scale: Float) {
        val i = bounds(inner)
        val o = bounds(outer)
        assertTrue(
            "${inner.config.getOrNull(SemanticsProperties.Text)} at $scale: $i outside $o",
            i.left >= o.left - 1 && i.top >= o.top - 1 && i.right <= o.right + 1 && i.bottom <= o.bottom + 1,
        )
    }

    private fun assertTextFits(tag: String, scale: Float) {
        val container = screen.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        val texts = screen.onAllNodes(
            hasAnyAncestor(hasTestTag(tag)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        assertTrue("no text under $tag", texts.isNotEmpty())
        texts.forEach { node ->
            val layout = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
            val r = layout.single()
            assertFalse(
                "${node.config[SemanticsProperties.Text]} truncated at $scale",
                r.didOverflowHeight || r.isLineEllipsized(r.lineCount - 1),
            )
            assertInside(node, container, scale)
        }
    }
}
