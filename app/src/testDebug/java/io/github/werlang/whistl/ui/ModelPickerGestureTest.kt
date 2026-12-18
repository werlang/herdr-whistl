package io.github.werlang.whistl.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import io.github.werlang.whistl.domain.DetectedModel
import io.github.werlang.whistl.domain.ModelCatalog
import io.github.werlang.whistl.domain.ModelControl
import io.github.werlang.whistl.domain.ModelOption
import io.github.werlang.whistl.domain.ModelSwitchPhase
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_EFFORT_SLIDER_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_EFFORT_THUMB_TAG
import io.github.werlang.whistl.ui.agent.AgentModelUiState
import io.github.werlang.whistl.ui.agent.ModelCatalogState
import io.github.werlang.whistl.ui.agent.ModelPickerPopover
import io.github.werlang.whistl.ui.theme.WhistlTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The real Compose Slider gesture in the model popover (SPEC §2.5): dragging updates the hoisted value without
 * releasing until the finger lifts, and tapping the track releases exactly once.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
class ModelPickerGestureTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val catalog = ModelCatalog(
        id = "claude-code",
        harnessName = "Claude Code",
        models = listOf(
            ModelOption(
                id = "sonnet",
                label = "Claude Sonnet",
                efforts = listOf("low", "medium", "high", "max"),
            ),
        ),
    )

    private val stops = listOf("low", "medium", "high", "max")

    private fun effortState(sliderValue: Float): AgentModelUiState = AgentModelUiState(
        catalog = catalog,
        catalogState = ModelCatalogState.Ready,
        detected = DetectedModel("sonnet", "Claude Sonnet", "medium"),
        phase = ModelSwitchPhase.Confirmed(DetectedModel("sonnet", "Claude Sonnet", "medium")),
        canSwitch = true,
        pickerOpen = true,
        listOpen = false,
        effortSliderValue = sliderValue,
        effort = "medium",
    )

    private fun setSliderContent(onDrag: (Float) -> Unit, onRelease: () -> Unit) {
        composeRule.setContent {
            var sliderValue by remember { mutableStateOf(ModelControl.sliderValueForEffort(1, stops.size)) }
            WhistlTheme(darkTheme = true) {
                ModelPickerPopover(
                    model = effortState(sliderValue),
                    onOpenModelList = {},
                    onBackToEffort = {},
                    onEffortDrag = { value ->
                        sliderValue = value
                        onDrag(value)
                    },
                    onEffortRelease = onRelease,
                    onSelectEffortStop = {},
                    onApplyStagedModel = {},
                    onCancelStagedModel = {},
                    onSelectModel = {},
                    onSearch = {},
                    onToggleCustom = {},
                    onCustomChange = {},
                    onSubmitCustom = {},
                    onNativePicker = {},
                )
            }
        }
        composeRule.waitUntilAtLeastOneExists(hasTestTag(AGENT_MODEL_EFFORT_SLIDER_TAG), timeoutMillis = 5_000)
        composeRule.waitForIdle()
    }

    private fun thumbCenterInSlider(): Offset {
        val slider = composeRule.onNodeWithTag(AGENT_MODEL_EFFORT_SLIDER_TAG, useUnmergedTree = true)
            .fetchSemanticsNode()
        val thumb = composeRule.onNodeWithTag(AGENT_MODEL_EFFORT_THUMB_TAG, useUnmergedTree = true)
            .fetchSemanticsNode()
        return thumb.boundsInRoot.center - slider.boundsInRoot.topLeft
    }

    @Test
    fun draggingTheThumbKeepsDraggingWithoutReleaseUntilUp() {
        val dragValues = mutableListOf<Float>()
        var releases = 0
        setSliderContent(onDrag = { dragValues += it }, onRelease = { releases++ })
        val thumbCenter = thumbCenterInSlider()

        composeRule.onNodeWithTag(AGENT_MODEL_EFFORT_SLIDER_TAG, useUnmergedTree = true).performTouchInput {
            down(thumbCenter)
            moveTo(Offset(width * 0.55f, thumbCenter.y))
            moveTo(Offset(width * 0.75f, thumbCenter.y))
            moveTo(Offset(width - 1f, thumbCenter.y))
        }
        composeRule.waitForIdle()
        assertTrue("dragging must call the drag callback", dragValues.isNotEmpty())
        assertEquals("release must not fire before up", 0, releases)
        assertEquals(stops.lastIndex, ModelControl.effortIndexFromSlider(dragValues.last(), stops.size))

        composeRule.onNodeWithTag(AGENT_MODEL_EFFORT_SLIDER_TAG, useUnmergedTree = true).performTouchInput {
            up()
        }
        composeRule.waitForIdle()
        assertEquals("release must fire exactly once on up", 1, releases)
        assertEquals(stops.lastIndex, ModelControl.effortIndexFromSlider(dragValues.last(), stops.size))
    }

    @Test
    fun tappingTheTrackReleasesExactlyOnce() {
        val dragValues = mutableListOf<Float>()
        var releases = 0
        setSliderContent(onDrag = { dragValues += it }, onRelease = { releases++ })

        composeRule.onNodeWithTag(AGENT_MODEL_EFFORT_SLIDER_TAG, useUnmergedTree = true).performTouchInput {
            click(Offset(width * 0.75f, height / 2f))
        }
        composeRule.waitForIdle()

        assertEquals("a track tap must release exactly once", 1, releases)
        assertTrue("a track tap must move the slider", dragValues.isNotEmpty())
    }
}
