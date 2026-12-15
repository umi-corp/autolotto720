package com.umicorp.autolotto720

import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.umicorp.autolotto720.data.NumberConfig720
import com.umicorp.autolotto720.data.Slot720
import com.umicorp.autolotto720.data.Ticket720
import com.umicorp.autolotto720.dhlottery.DhlotteryException
import com.umicorp.autolotto720.dhlottery.PurchaseResult720
import com.umicorp.autolotto720.dhlottery.SetStop
import com.umicorp.autolotto720.ui.screen.InstantPurchaseDialogs
import com.umicorp.autolotto720.ui.screen.SetResultLines
import com.umicorp.autolotto720.ui.theme.AutoLotto720Theme
import com.umicorp.autolotto720.ui.vm.PurchaseSetupViewModel.InstantState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.time.LocalDateTime
import java.util.Locale

class InstantSetDialogsTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()

    private val activity get() = screen.activity
    private fun str(id: Int, vararg args: Any) = activity.getString(id, *args)

    private var confirmedFirst = 0
    private var confirmedExtraSet = 0
    private var dismissed = 0
    private var budgetSettingsOpened = 0
    private var errorColor = Color.Unspecified
    private var state by mutableStateOf<InstantState>(InstantState.Idle)

    private fun show(initial: InstantState) {
        state = initial
        screen.setContent {
            AutoLotto720Theme {
                errorColor = MaterialTheme.colorScheme.error
                InstantPurchaseDialogs(
                    state = state,
                    onConfirmFirst = { confirmedFirst++ },
                    onConfirmExtra = {},
                    onConfirmExtraSet = { confirmedExtraSet++ },
                    onDismiss = { dismissed++ },
                    onOpenBudgetSettings = { budgetSettingsOpened++ },
                )
            }
        }
    }

    private fun set(number: String, groups: List<Int> = (1..5).toList()) =
        groups.map { Ticket720(ROUND, it, number, purchaseDate = LocalDateTime.of(2026, 12, 18, 10, 0)) }

    private fun setsConfig(n: Int) = NumberConfig720.empty().copy(setMode = true, setCount = n)

    private fun showResult(result: PurchaseResult720) = show(InstantState.Success(result, setMode = true))

    private fun assertShown(text: String) = screen.onNodeWithText(text).assertIsDisplayed()

    private fun assertAbsent(text: String) = screen.onNodeWithText(text).assertDoesNotExist()

    private fun layoutOf(node: SemanticsNode): TextLayoutResult =
        mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()

    private fun textColor(text: String): Color = layoutOf(screen.onNodeWithText(text).fetchSemanticsNode()).layoutInput.style.color

    private fun assertError(text: String) {
        assertShown(text)
        assertEquals(text, errorColor, textColor(text))
    }

    // ---------- 확인·추가 구매·진행 ----------

    @Test fun firstPurchaseConfirmShowsSetCountTicketsAndTotal() {
        show(InstantState.ConfirmingFirst(ROUND, setsConfig(2)))

        assertShown(str(R.string.instantConfirmSetBody, ROUND, 2, 10, "10,000"))
        assertShown(str(R.string.buttonCancel))
        screen.onNodeWithText(str(R.string.buttonConfirm)).performClick()
        assertEquals(1, confirmedFirst)
    }

    @Test fun slotModeConfirmKeepsTheGamesText() {
        val slots = NumberConfig720.empty().copy(slots = listOf(Slot720.FullAuto, Slot720.FullAuto, Slot720.Unset, Slot720.Unset, Slot720.Unset))
        show(InstantState.ConfirmingFirst(ROUND, slots))

        assertShown(str(R.string.instantConfirmBody, ROUND, 2, "2,000"))
    }

    @Test fun extraSetConfirmAddsTheOneSetNoteOnlyWhenTwoOrMoreSetsAreSaved() {
        show(InstantState.PickingExtra(ROUND, setMode = true, setCount = 3))

        assertShown(str(R.string.setModeConfirm, ROUND))
        assertShown(str(R.string.extraPickSetNote))
        screen.onNodeWithText(str(R.string.buttonConfirm)).performClick()
        assertEquals(1, confirmedExtraSet)

        state = InstantState.PickingExtra(ROUND, setMode = true, setCount = 1)
        assertShown(str(R.string.setModeConfirm, ROUND))
        assertAbsent(str(R.string.extraPickSetNote))
    }

    @Test fun progressShowsTheSetNumberOnlyForTwoOrMoreSets() {
        show(InstantState.InProgress(set = 2, sets = 3))

        assertShown(str(R.string.instantSetProgress, 2, 3))

        state = InstantState.InProgress(set = 1, sets = 1)
        assertShown(str(R.string.instantInProgress))

        state = InstantState.InProgress()
        assertShown(str(R.string.instantInProgress))
    }

    // ---------- 결과 창 ----------

    @Test fun allTwoSetsBoughtShowsTheSummaryAndTwoSetLines() {
        showResult(PurchaseResult720(ROUND, set(A) + set(B), 10_000, requestedSets = 2))

        assertShown(str(R.string.instantSuccessTitle))
        assertShown(str(R.string.setPurchaseSummary, ROUND, 2, 10))
        assertShown(str(R.string.setPreviewLabel, 1))
        assertShown(str(R.string.setPreviewLabel, 2))
        assertEquals(2, screen.onAllNodes(hasText(str(R.string.setGroupsAll))).fetchSemanticsNodes().size)
        assertAbsent(str(R.string.setBuyMoreHint))
    }

    @Test fun setTwoRejectedShowsThePartialTitleTheReasonAndTheBuyMoreHint() {
        val reason = "구매 실패(code=300): 예치금이 부족합니다"
        showResult(PurchaseResult720(ROUND, set(A), 5_000, requestedSets = 3, stop = SetStop.Rejected(DhlotteryException(reason))))

        assertShown(str(R.string.instantPartialTitle))
        assertShown(str(R.string.setPartialSummary, ROUND, 3, 1, 5))
        assertError(str(R.string.setRemainingNotPurchased, 2))
        assertError(str(R.string.setFailReason, reason))
        assertShown(str(R.string.setBuyMoreHint))
        assertTrue(textColor(str(R.string.setBuyMoreHint)) != errorColor)
    }

    @Test fun salesClosedShowsTheClosedLineWithoutTheBuyMoreHint() {
        showResult(PurchaseResult720(ROUND, set(A) + set(B), 10_000, requestedSets = 3, stop = SetStop.SalesClosed))

        assertShown(str(R.string.instantPartialTitle))
        assertShown(str(R.string.setPartialSummary, ROUND, 3, 2, 10))
        assertError(str(R.string.setSalesClosedRemaining, 1))
        assertAbsent(str(R.string.setBuyMoreHint))
    }

    @Test fun interruptionAndAFailedPaymentSetupShowTheirReasonWithoutTheBuyMoreHint() {
        showResult(PurchaseResult720(ROUND, set(A), 5_000, requestedSets = 3, stop = SetStop.Interrupted))

        assertShown(str(R.string.instantPartialTitle))
        assertError(str(R.string.setFailReason, str(R.string.reasonInterrupted)))
        assertAbsent(str(R.string.setBuyMoreHint))

        state = InstantState.Success(PurchaseResult720(ROUND, set(A), 5_000, requestedSets = 3, stop = SetStop.PendingWriteFailed), setMode = true)

        assertError(str(R.string.setFailReason, str(R.string.reasonPrepareFailed)))
        assertAbsent(str(R.string.setBuyMoreHint))
    }

    @Test fun setTwoUnknownNeedsCheckingWithoutTheBuyMoreHint() {
        showResult(PurchaseResult720(ROUND, set(A), 5_000, requestedSets = 3, stop = SetStop.Unknown(2, IOException("timeout"))))

        assertShown(str(R.string.instantUnknownTitle))
        assertShown(str(R.string.setPartialSummary, ROUND, 3, 1, 5))
        assertError(str(R.string.setResultUnknown, 2))
        assertError(str(R.string.setRemainingNotPurchased, 1))
        assertAbsent(str(R.string.setBuyMoreHint))
    }

    @Test fun inSetPartialShowsTheConfirmedGroupsPillAndTheUnconfirmedCount() {
        showResult(PurchaseResult720(ROUND, set(A) + set(B, listOf(1, 2, 4)), 8_000, requestedSets = 2, stop = SetStop.InSetPartial(2)))

        assertShown(str(R.string.instantUnknownTitle))
        assertShown(str(R.string.setPartialSummary, ROUND, 2, 1, 8))
        assertShown(str(R.string.setGroupsSome, "1·2·4"))
        assertError(str(R.string.setPartialInSet, 2, 3, 2))
        assertAbsent(str(R.string.setBuyMoreHint))
    }

    @Test fun historyConfirmedSetOneOfThreeKeepsTheHistoryTitleAndSaysTheRestWereNotBought() {
        showResult(PurchaseResult720(ROUND, set(A), 5_000, confirmedByHistory = true, requestedSets = 3))

        assertShown(str(R.string.instantSuccessTitleFromHistory))
        assertShown(str(R.string.instantSuccessFromHistoryNote))
        assertAbsent(str(R.string.setPreviewLabel, 1))
        assertError(str(R.string.setRemainingNotPurchased, 2))
    }

    @Test fun recordFailureOfTheOnlySetShowsTheSuccessTitleAndWarns() {
        val paidNotRecorded = PurchaseResult720(ROUND, set(A), 5_000, requestedSets = 1, stop = SetStop.RecordFailed, recordFailed = true)
        show(InstantState.Success(paidNotRecorded, guardSaved = false, setMode = true))

        assertShown(str(R.string.instantSuccessTitle))
        assertAbsent(str(R.string.instantPartialTitle))
        assertShown(str(R.string.setPurchaseSummary, ROUND, 1, 5))
        assertError(str(R.string.instantGuardSaveFailed))
    }

    // ---------- 예산 초과 ----------

    @Test fun budgetExceededShowsTheAttemptAndBothLimitsAndOffersBudgetSettings() {
        show(InstantState.BudgetExceeded(attempt = 15_000, daily = 5_000, weekly = 10_000))

        assertShown(str(R.string.instantErrorTitle))
        val body = str(R.string.instantBudgetExceededBody, "15,000", "5,000", "10,000").split("\n")
        body.forEach(::assertShown)
        screen.onNode(hasText(str(R.string.buttonBudgetSettings)) and hasClickAction()).performClick()
        assertEquals(1, budgetSettingsOpened)
        assertEquals(1, dismissed)
    }

    // ---------- 세트 줄 줄바꿈 ----------

    @Test fun setLinesFitAtLargeFontScalesWithTheBallGroupKeptWhole() {
        val lines = setResultView(
            PurchaseResult720(ROUND, set(SEVENS) + set(EIGHTS, listOf(1, 2, 4)), 8_000, requestedSets = 2, stop = SetStop.InSetPartial(2)),
        ).lines
        var fontScale by mutableFloatStateOf(1f)
        var locale by mutableStateOf(Locale.KOREAN)
        screen.setContent {
            val localized = localized(locale)
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides localized.resources.configuration,
                LocalResources provides localized.resources,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                AutoLotto720Theme {
                    Column(Modifier.width(232.dp).testTag("lines")) { SetResultLines(lines, fromHistory = false) }
                }
            }
        }
        for (l in listOf(Locale.KOREAN, Locale.ENGLISH)) {
            for (scale in listOf(1f, 1.3f, 2f)) {
                locale = l
                fontScale = scale
                screen.waitForIdle()
                assertTextFits("lines", "$l@$scale", ballDigits = setOf("7", "8"))
                listOf("7", "8").forEach { digit ->
                    val balls = screen.onAllNodes(hasText(digit) and hasAnyAncestor(hasTestTag("lines")), useUnmergedTree = true)
                        .fetchSemanticsNodes()
                    val tops = balls.map { it.positionInRoot.y }
                    val widths = balls.map { it.size.width }
                    assertEquals("balls $digit at $l@$scale", 6, balls.size)
                    assertEquals("ball group $digit split at $l@$scale: $tops", 1, tops.distinct().size)
                    assertTrue("balls $digit squeezed at $l@$scale: $widths", widths.first() > 0 && widths.distinct().size == 1)
                }
            }
        }
    }

    private fun localized(locale: Locale): Context =
        activity.createConfigurationContext(Configuration(activity.resources.configuration).apply { setLocale(locale) })

    private fun bounds(node: SemanticsNode) = Rect(node.positionInRoot, node.size.toSize())

    private fun assertTextFits(tag: String, at: String, ballDigits: Set<String>) {
        val container = bounds(screen.onNode(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNode())
        val texts = screen.onAllNodes(
            hasAnyAncestor(hasTestTag(tag)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        assertTrue("no text under $tag", texts.isNotEmpty())
        texts.forEach { node ->
            val r = layoutOf(node)
            val name = node.config.getOrNull(SemanticsProperties.Text)
            if (name?.singleOrNull()?.text !in ballDigits) {
                assertFalse("$name truncated at $at", r.didOverflowHeight || r.isLineEllipsized(r.lineCount - 1))
            }
            val b = bounds(node)
            assertTrue(
                "$name at $at: $b outside $container",
                b.left >= container.left - 1 && b.right <= container.right + 1 && b.top >= container.top - 1 && b.bottom <= container.bottom + 1,
            )
        }
    }

    private companion object {
        const val ROUND = 1203
        const val A = "574067"
        const val B = "012345"
        const val SEVENS = "777777"
        const val EIGHTS = "888888"
    }
}
