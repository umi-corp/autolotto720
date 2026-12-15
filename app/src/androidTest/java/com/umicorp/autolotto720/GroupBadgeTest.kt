package com.umicorp.autolotto720

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.umicorp.autolotto720.ui.screen.JoNumberDisplay
import com.umicorp.autolotto720.ui.theme.AutoLotto720Theme
import com.umicorp.autolotto720.ui.util.localizedJoLabel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class GroupBadgeTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()

    @Test fun proportionalGroupLabelsKeepFirstBallsAligned() {
        val groups = 1..5
        screen.setContent {
            AutoLotto720Theme {
                val typography = MaterialTheme.typography
                MaterialTheme(
                    typography = typography.copy(
                        labelMedium = typography.labelMedium.copy(fontFeatureSettings = "pnum"),
                    ),
                ) {
                    Surface {
                        Column {
                            groups.forEach { group ->
                                JoNumberDisplay(
                                    joLabel = localizedJoLabel(group),
                                    number = "345678",
                                    modifier = Modifier.testTag("group-$group"),
                                )
                            }
                        }
                    }
                }
            }
        }

        val firstBallPositions = groups.map { group ->
            screen.onNode(hasText("3") and hasAnyAncestor(hasTestTag("group-$group")))
                .assertIsDisplayed().getBoundsInRoot().left
        }
        assertEquals("First ball positions: $firstBallPositions", 1, firstBallPositions.distinct().size)
    }
}
