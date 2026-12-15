package com.umicorp.autolotto720

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.umicorp.autolotto720.data.FallbackPolicy
import com.umicorp.autolotto720.data.Slot720
import com.umicorp.autolotto720.ui.screen.PurchaseSetupScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ApplyGameSavesTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()

    @Test fun applyingOneGamePersistsWithoutPressingSave() {
        val activity = screen.activity
        val app = activity.appContainer
        val first = Slot720.Manual(1, listOf(0, 1, 2, 3, 4, 5))
        val before = runBlocking {
            app.ensureHydrated()
            assertTrue(app.saveNumberConfig(listOf(first) + List(4) { Slot720.Unset }, FallbackPolicy.GIVE_UP, false, app.numberConfig.value.setCount))
            app.numberConfig.value
        }

        screen.setContent { PurchaseSetupScreen() }
        screen.onNodeWithText(activity.getString(R.string.groupAuto)).performScrollTo().performClick()
        screen.onNodeWithText(activity.getString(R.string.buttonConfirmGame, "B")).performScrollTo().performClick()

        screen.waitUntil(5_000) { app.numberConfig.value.revision > before.revision }
        val fresh = runBlocking { AppContainer(activity).also { it.ensureHydrated() }.numberConfig.value }
        assertEquals(listOf(first, Slot720.FullAuto) + List(3) { Slot720.Unset }, fresh.slots)
        screen.onNodeWithText(activity.getString(R.string.buttonSaveDone)).assertExists()
    }

    @Test fun resettingAGamePersistsWithoutPressingSave() {
        val activity = screen.activity
        val app = activity.appContainer
        val first = Slot720.Manual(1, listOf(0, 1, 2, 3, 4, 5))
        val before = runBlocking {
            app.ensureHydrated()
            assertTrue(app.saveNumberConfig(listOf(first) + List(4) { Slot720.FullAuto }, FallbackPolicy.GIVE_UP, false, app.numberConfig.value.setCount))
            app.numberConfig.value
        }

        screen.setContent { PurchaseSetupScreen() }
        screen.onNodeWithText(activity.getString(R.string.buttonReset)).performScrollTo().performClick()

        screen.waitUntil(5_000) { app.numberConfig.value.revision > before.revision }
        val fresh = runBlocking { AppContainer(activity).also { it.ensureHydrated() }.numberConfig.value }
        assertEquals(listOf(Slot720.Unset) + List(4) { Slot720.FullAuto }, fresh.slots)
        screen.onNodeWithText(activity.getString(R.string.buttonSaveDone)).assertExists()
    }

    @Test fun allAutoPersistsWithoutPressingSaveAndUndoRestoresIt() {
        val activity = screen.activity
        val app = activity.appContainer
        val previous = listOf(Slot720.Manual(1, listOf(0, 1, 2, 3, 4, 5))) + List(4) { Slot720.Unset }
        runBlocking {
            app.ensureHydrated()
            assertTrue(app.saveNumberConfig(previous, FallbackPolicy.GIVE_UP, false, app.numberConfig.value.setCount))
        }
        fun freshConfig() = runBlocking { AppContainer(activity).also { it.ensureHydrated() }.numberConfig.value }

        screen.setContent { PurchaseSetupScreen() }
        screen.onNodeWithText(activity.getString(R.string.buttonAllAuto)).performScrollTo().performClick()
        screen.onNodeWithText(activity.getString(R.string.buttonOverwrite)).performClick()
        val undo = hasText(activity.getString(R.string.snackbarUndoAction))
        screen.waitUntil(5_000) { screen.onAllNodes(undo).fetchSemanticsNodes().isNotEmpty() }
        val applied = freshConfig()
        assertEquals(List(5) { Slot720.FullAuto }, applied.slots)
        screen.onNodeWithText(activity.getString(R.string.buttonSaveDone)).assertExists()

        screen.onNodeWithText(activity.getString(R.string.snackbarUndoAction)).performClick()
        screen.waitUntil(5_000) { app.numberConfig.value.revision > applied.revision }
        assertEquals(previous, freshConfig().slots)
    }
}
