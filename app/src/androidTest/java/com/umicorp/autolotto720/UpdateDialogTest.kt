package com.umicorp.autolotto720

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import com.umicorp.autolotto720.ui.UpdateDialog
import com.umicorp.autolotto720.ui.theme.AutoLotto720Theme
import com.umicorp.autolotto720.update.UpdateInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class UpdateDialogTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()

    @Test fun userCanScrollToFinalReleaseNoteWithTitleAndButtonsFixed() {
        val version = "9.9.9"
        val finalLine = "End of release notes"
        val body = List(36) { index ->
            "Release note ${index + 1}: Improvements to the update screen."
        } + finalLine
        screen.setContent {
            AutoLotto720Theme {
                UpdateDialog(UpdateInfo(version, "https://example.invalid/update.apk", body.joinToString("\n")))
            }
        }

        val activity = screen.activity
        val fixedLabels = listOf(
            activity.getString(R.string.updateAvailableTitle, version),
            activity.getString(R.string.buttonUpdateNow),
            activity.getString(R.string.buttonUpdateLater),
        ).map { screen.onNodeWithText(it).assertIsDisplayed() }
        val initialBounds = fixedLabels.map { it.getBoundsInRoot() }

        val notes = screen.onNodeWithText(finalLine, substring = true)
        notes.assertIsDisplayed()
        repeat(5) { notes.performTouchInput { swipeUp() } }

        val layout = mutableListOf<TextLayoutResult>()
        notes.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        val result = layout.single()
        val viewport = notes.fetchSemanticsNode()
        val lastLine = result.lineCount - 1
        val lastTop = viewport.positionInRoot.y + result.getLineTop(lastLine)
        val lastBottom = viewport.positionInRoot.y + result.getLineBottom(lastLine)
        val bounds = viewport.boundsInRoot
        assertTrue(
            "Final line at ${result.layoutInput.density.fontScale}×: $lastTop–$lastBottom px, visible bounds: $bounds",
            !result.hasVisualOverflow && lastTop >= bounds.top - 1 && lastBottom <= bounds.bottom + 1,
        )
        assertEquals(initialBounds, fixedLabels.map { it.assertIsDisplayed().getBoundsInRoot() })
    }
}
