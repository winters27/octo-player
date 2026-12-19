package app.winters.octo.look

import android.app.Application
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.winters.octo.design.LineSlider
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.design.SliderLook
import app.winters.octo.design.material.MaterialAwareTheme
import app.winters.octo.design.material.MaterialKit
import app.winters.octo.testing.RobolectricComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MaterialSliderTest {
    @get:Rule
    val composeRule = RobolectricComposeRule()
    private val rule get() = composeRule.compose

    private fun kit() = MaterialKit(darkColorScheme(), light = false)

    @Test
    fun singleSemanticsNodeCarriesDescriptionRangeInfoAndSetProgress() {
        val kit = kit()
        rule.setContent {
            ProvideOctoTheme(kit.palette, kit) {
                MaterialAwareTheme {
                    LineSlider(
                        fraction = { 0.5f },
                        onSeek = {},
                        live = true,
                        steps = 20,
                        look = SliderLook.Jewel,
                        valueLabel = { f -> "${(f * 100f).roundToInt()}%" },
                        modifier = Modifier.semantics {
                            contentDescription = "Discovery"
                            stateDescription = "50%"
                        },
                    )
                }
            }
        }

        val matching = rule.onAllNodes(hasContentDescription("Discovery"))
        matching.assertCountEquals(1)
        val config = matching[0].fetchSemanticsNode().config
        assertNotNull("ProgressBarRangeInfo on same node", config.getOrNull(SemanticsProperties.ProgressBarRangeInfo))
        assertNotNull("SetProgress action on same node", config.getOrNull(SemanticsActions.SetProgress))
        assertEquals("50%", config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test
    fun cancelledDragCallsOnCancelAndSkipsOnReleaseWhileEvaluatingValueLabel() {
        val kit = kit()
        var draft by mutableFloatStateOf(0.5f)
        var committed = 0.5f
        var releases = 0
        var cancels = 0
        val seenLabels = mutableListOf<String>()
        val interaction = MutableInteractionSource()

        rule.setContent {
            ProvideOctoTheme(kit.palette, kit) {
                MaterialAwareTheme {
                    Box(Modifier.fillMaxWidth().padding(top = 48.dp, start = 16.dp, end = 16.dp)) {
                        LineSlider(
                            fraction = { draft },
                            onSeek = { draft = it },
                            live = true,
                            steps = 20,
                            look = SliderLook.Jewel,
                            valueLabel = { f ->
                                val formatted = "${(f * 100f).roundToInt()}%"
                                seenLabels += formatted
                                formatted
                            },
                            interactionSource = interaction,
                            onRelease = {
                                releases++
                                committed = draft
                            },
                            onCancel = {
                                cancels++
                                draft = committed
                            },
                            modifier = Modifier.semantics { contentDescription = "Discovery" },
                        )
                    }
                }
            }
        }

        rule.onNodeWithContentDescription("Discovery").performTouchInput {
            down(center)
            moveBy(Offset(width * 0.25f, 0f))
            cancel()
        }
        rule.waitForIdle()

        assertTrue("valueLabel evaluated during drag", seenLabels.isNotEmpty())
        assertEquals("onCancel called once", 1, cancels)
        assertEquals("onRelease not called on cancelled drag", 0, releases)
        assertEquals("committed value unchanged", 0.5f, committed, 0.001f)
        assertEquals("draft reverted on cancel", 0.5f, draft, 0.001f)
    }

    @Test
    fun completedDragCallsOnReleaseAndNotOnCancel() {
        val kit = kit()
        var draft by mutableFloatStateOf(0.5f)
        var releases = 0
        var cancels = 0

        rule.setContent {
            ProvideOctoTheme(kit.palette, kit) {
                MaterialAwareTheme {
                    Box(Modifier.fillMaxWidth().padding(top = 48.dp, start = 16.dp, end = 16.dp)) {
                        LineSlider(
                            fraction = { draft },
                            onSeek = { draft = it },
                            live = true,
                            steps = 20,
                            look = SliderLook.Jewel,
                            onRelease = { releases++ },
                            onCancel = { cancels++ },
                            modifier = Modifier.semantics { contentDescription = "Discovery" },
                        )
                    }
                }
            }
        }

        rule.onNodeWithContentDescription("Discovery").performTouchInput {
            down(center)
            moveBy(Offset(width * 0.25f, 0f))
            up()
        }
        rule.waitForIdle()

        assertEquals("onRelease called once", 1, releases)
        assertEquals("onCancel not called on completed drag", 0, cancels)
        assertTrue("draft moved forward", draft > 0.5f)
    }
}
