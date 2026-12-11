package com.umicorp.autolotto720

import androidx.activity.ComponentActivity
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
            assertTrue(app.saveNumberConfig(listOf(first) + List(4) { Slot720.Unset }, FallbackPolicy.GIVE_UP, false))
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
            assertTrue(app.saveNumberConfig(listOf(first) + List(4) { Slot720.FullAuto }, FallbackPolicy.GIVE_UP, false))
            app.numberConfig.value
        }

        screen.setContent { PurchaseSetupScreen() }
        screen.onNodeWithText(activity.getString(R.string.buttonReset)).performScrollTo().performClick()

        screen.waitUntil(5_000) { app.numberConfig.value.revision > before.revision }
        val fresh = runBlocking { AppContainer(activity).also { it.ensureHydrated() }.numberConfig.value }
        assertEquals(listOf(Slot720.Unset) + List(4) { Slot720.FullAuto }, fresh.slots)
        screen.onNodeWithText(activity.getString(R.string.buttonSaveDone)).assertExists()
    }
}
