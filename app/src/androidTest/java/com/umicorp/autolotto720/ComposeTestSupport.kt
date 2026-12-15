package com.umicorp.autolotto720

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.toSize
import com.umicorp.autolotto720.data.FallbackPolicy
import com.umicorp.autolotto720.data.Slot720
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.util.Locale

fun bounds(node: SemanticsNode) = Rect(node.positionInRoot, node.size.toSize())

fun layoutOf(node: SemanticsNode): TextLayoutResult =
    mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()

fun assertInside(node: SemanticsNode, container: Rect, at: String) {
    val b = bounds(node)
    assertTrue(
        "${node.config.getOrNull(SemanticsProperties.Text)} at $at: $b outside $container",
        b.left >= container.left - 1 && b.right <= container.right + 1 && b.top >= container.top - 1 && b.bottom <= container.bottom + 1,
    )
}

/** [tag] 아래 글자가 [minTexts]개 이상이고 모두 [tag] 안에 들며 잘리지 않는다. [truncationExempt]의 글자는 잘림 검사에서 뺀다. */
fun SemanticsNodeInteractionsProvider.assertTextFits(
    tag: String,
    at: String,
    minTexts: Int = 1,
    truncationExempt: Set<String> = emptySet(),
) {
    val container = bounds(onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode())
    val texts = onAllNodes(
        hasAnyAncestor(hasTestTag(tag)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
        useUnmergedTree = true,
    ).fetchSemanticsNodes()
    assertTrue("${texts.size} texts under $tag at $at", texts.size >= minTexts)
    texts.forEach { node ->
        val name = node.config.getOrNull(SemanticsProperties.Text)
        if (name?.singleOrNull()?.text !in truncationExempt) {
            val r = layoutOf(node)
            assertFalse("$name truncated at $at", r.didOverflowHeight || r.isLineEllipsized(r.lineCount - 1))
        }
        assertInside(node, container, at)
    }
}

fun Context.withLocale(locale: Locale): Context =
    createConfigurationContext(Configuration(resources.configuration).apply { setLocale(locale) })

/** [context]의 언어와 [fontScale] 글자 크기로 [content]를 그린다. 넘기지 않은 쪽은 지금 값 그대로다. */
@Composable
fun LocaleAndFontScale(
    context: Context = LocalContext.current,
    fontScale: Float = LocalDensity.current.fontScale,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalContext provides context,
        LocalConfiguration provides context.resources.configuration,
        LocalResources provides context.resources,
        LocalDensity provides Density(LocalDensity.current.density, fontScale),
        content = content,
    )
}

/** 만들 때 기기의 번호 설정과 예산 한도를 기억하고, [restore]가 그 값으로 되돌린다. */
class DeviceBudgetState(private val app: AppContainer) {
    private val original = runBlocking {
        app.ensureHydrated()
        Triple(app.numberConfig.value, app.dailyBudget.value, app.weeklyBudget.value)
    }

    fun arrange(setMode: Boolean, setCount: Int = 1, slots: List<Slot720> = List(5) { Slot720.Unset }, daily: Int, round: Int) {
        runBlocking {
            assertTrue(app.saveNumberConfig(slots, FallbackPolicy.REASSIGN_ALL, setMode, setCount))
            app.setDailyBudget(daily)
            app.setWeeklyBudget(round)
        }
    }

    fun restore() {
        runBlocking {
            val (config, daily, round) = original
            app.saveNumberConfig(config.slots, config.fallback, config.setMode, config.setCount)
            app.setDailyBudget(daily)
            app.setWeeklyBudget(round)
        }
    }
}
