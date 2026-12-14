package io.github.werlang.whistl.ui

import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.werlang.whistl.R
import io.github.werlang.whistl.domain.DetectedModel
import io.github.werlang.whistl.domain.ModelCatalog
import io.github.werlang.whistl.domain.ModelCatalogDiscovery
import io.github.werlang.whistl.domain.ModelControl
import io.github.werlang.whistl.domain.ModelOption
import io.github.werlang.whistl.domain.ModelProvider
import io.github.werlang.whistl.domain.ModelSwitchPhase
import io.github.werlang.whistl.domain.ModelSwitcher
import io.github.werlang.whistl.support.Fixtures
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_BACK_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_CHANGE_ROW_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_EFFORT_SLIDER_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_EFFORT_THUMB_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_EFFORT_VIEW_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_LIST_VIEW_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_NATIVE_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_OTHER_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_POPOVER_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_SEARCH_CLEAR_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_SEARCH_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_UNAVAILABLE_TAG
import io.github.werlang.whistl.ui.agent.AgentModelUiState
import io.github.werlang.whistl.ui.agent.ModelCatalogState
import io.github.werlang.whistl.ui.agent.ModelPickerPopover
import io.github.werlang.whistl.ui.agent.modelEffortTag
import io.github.werlang.whistl.ui.agent.modelOptionTag
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.theme.WhistlTheme
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Visual and accessibility evidence for the rebuilt two-screen model popover in both themes, both locales and the
 * 1.3× font scale (SPEC §2.5): effort slider first with ≥ 48 dp thumb target, second-screen searchable list with
 * checkmarks and provider groups, and honest unavailable state when a harness reports no models.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ModelPickerVisualTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun discoveredClaudeCatalog(): ModelCatalog =
        ModelSwitcher.catalogs.first { it.id == "claude-code" }.withDiscovered(
            ModelCatalogDiscovery.parseClaudeModelsResponse(
                """{"type":"control_response","request_id":"1","response":{"subtype":"success","response":{"models":[""" +
                    """{"value":"default","displayName":"Default (recommended)","resolvedModel":"claude-sonnet-4-6","description":"Default model","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
                    """{"value":"sonnet","displayName":"Claude Sonnet","resolvedModel":"claude-sonnet-4-6","description":"Balanced for everyday work","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
                    """{"value":"opus","displayName":"Claude Opus","resolvedModel":"claude-opus-4-6","description":"Deepest reasoning","supportsEffort":true,"supportedEffortLevels":["low","medium","high","max"]},""" +
                    """{"value":"haiku","displayName":"Claude Haiku","resolvedModel":"claude-haiku-4-5","description":"Fast replies","supportsEffort":false,"supportedEffortLevels":[]}""" +
                    """]}}}""",
            ),
        )

    /** A Claude Code popover opening on the effort slider at Medium. */
    private fun claudeEffortModel(listOpen: Boolean = false): AgentModelUiState = AgentModelUiState(
        catalog = discoveredClaudeCatalog(),
        catalogState = ModelCatalogState.Ready,
        detected = DetectedModel("sonnet", "Claude Sonnet", "medium"),
        phase = ModelSwitchPhase.Confirmed(DetectedModel("sonnet", "Claude Sonnet", "medium")),
        canSwitch = true,
        pickerOpen = true,
        listOpen = listOpen,
        effortSliderValue = ModelControl.sliderValueForEffort(1, 4),
        effort = "medium",
    )

    /** A seven-row provider-grouped catalog just above the search threshold, with no effort levels. */
    private fun largeCatalog(): ModelCatalog {
        val anthropic = ModelProvider("anthropic", "Anthropic")
        val openai = ModelProvider("openai", "OpenAI")
        return ModelCatalog(
            id = "opencode",
            harnessName = "OpenCode",
            models = (1..4).map { ModelOption("anthropic/model-$it", "Model $it", provider = anthropic) } +
                (5..7).map { ModelOption("openai/model-$it", "Model $it", provider = openai) },
            supportsCustomId = true,
        )
    }

    private fun show(model: AgentModelUiState, dark: Boolean, fontScale: Float = 1f) {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = SHOT_DENSITY, fontScale = fontScale)) {
                WhistlTheme(darkTheme = dark) {
                    ModelPickerPopover(
                        model = model,
                        onOpenModelList = {},
                        onBackToEffort = {},
                        onEffortDrag = {},
                        onEffortRelease = {},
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
        }
        composeRule.waitUntilAtLeastOneExists(hasTestTag(AGENT_MODEL_POPOVER_TAG), timeoutMillis = 5_000)
        composeRule.waitForIdle()
    }

    private fun assertLocalizedEffortScreen() {
        val app = RuntimeEnvironment.getApplication()
        composeRule.onNodeWithTag(AGENT_MODEL_EFFORT_VIEW_TAG).assertExists()
        composeRule.onNodeWithTag(AGENT_MODEL_LIST_VIEW_TAG).assertDoesNotExist()
        composeRule.onNodeWithText("Claude Sonnet").assertExists()
        composeRule.onNodeWithText(app.getString(R.string.agent_model_models_button)).assertExists()
        composeRule.onNodeWithTag(modelEffortTag("medium")).assertIsSelected()
        composeRule.onNodeWithTag(AGENT_MODEL_EFFORT_SLIDER_TAG, useUnmergedTree = true)
            .assertHeightIsAtLeast(MinTouchTarget)
        composeRule.onNodeWithTag(AGENT_MODEL_EFFORT_THUMB_TAG, useUnmergedTree = true)
            .assertHeightIsAtLeast(MinTouchTarget)
            .assertWidthIsAtLeast(MinTouchTarget)
        composeRule.onNodeWithTag(AGENT_MODEL_CHANGE_ROW_TAG, useUnmergedTree = true)
            .assertHeightIsAtLeast(MinTouchTarget)
            .assertWidthIsAtLeast(MinTouchTarget)
        listOf("low", "medium", "high", "max").forEach { level ->
            composeRule.onNodeWithTag(modelEffortTag(level), useUnmergedTree = true)
                .assertHeightIsAtLeast(MinTouchTarget)
                .assertWidthIsAtLeast(MinTouchTarget)
        }
    }

    private fun capture(name: String, dark: Boolean, fontScale: Float) {
        show(claudeEffortModel(), dark = dark, fontScale = fontScale)
        assertLocalizedEffortScreen()

        val directory = File(Fixtures.repoRoot(), "app/build/outputs/model-picker-previews")
        check(directory.isDirectory || directory.mkdirs()) { "cannot create ${directory.absolutePath}" }
        val file = File(directory, "$name.png")
        composeRule.onNodeWithTag(AGENT_MODEL_POPOVER_TAG, useUnmergedTree = true)
            .captureRoboImage(file, RoborazziOptions(RoborazziTaskType.Record))
        val bytes = file.readBytes()
        assertTrue("$name: the evidence PNG is empty", bytes.size > 4 * 1024)
        assertRealFrame(name, bytes)
        frames[name] = bytes
    }

    /** A real frame has at least 64 distinct colours and a luminance standard deviation of at least 5. */
    private fun assertRealFrame(name: String, png: ByteArray) {
        val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val colours = pixels.toHashSet().size
        var sum = 0.0
        var sumSquares = 0.0
        for (pixel in pixels) {
            val luminance = 0.2126 * ((pixel shr 16) and 0xff) +
                0.7152 * ((pixel shr 8) and 0xff) +
                0.0722 * (pixel and 0xff)
            sum += luminance
            sumSquares += luminance * luminance
        }
        val mean = sum / pixels.size
        val spread = kotlin.math.sqrt((sumSquares / pixels.size - mean * mean).coerceAtLeast(0.0))
        assertTrue("$name: $colours distinct colours, need 64", colours >= 64)
        assertTrue("$name: luminance spread ${"%.1f".format(spread)}, need 5", spread >= 5.0)
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun a1DarkEnglish() = capture("dark_en", dark = true, fontScale = 1f)

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun a2LightEnglish() = capture("light_en", dark = false, fontScale = 1f)

    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun a3DarkPortuguese() = capture("dark_pt-BR", dark = true, fontScale = 1f)

    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h891dp-xxhdpi")
    fun a4LightPortuguese() = capture("light_pt-BR", dark = false, fontScale = 1f)

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun a5DarkEnglishLargeFont() = capture("dark_en_fs13", dark = true, fontScale = 1.3f)

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun b1SecondScreenListShowsSearchGroupsCheckAndBack() {
        val catalog = largeCatalog()
        var models by mutableStateOf(catalog.models.take(6))
        composeRule.setContent {
            var query by remember { mutableStateOf("") }
            WhistlTheme(darkTheme = true) {
                ModelPickerPopover(
                    model = AgentModelUiState(
                        catalog = catalog.copy(models = models),
                        catalogState = ModelCatalogState.Ready,
                        detected = DetectedModel("anthropic/model-3", "Model 3"),
                        phase = ModelSwitchPhase.Confirmed(DetectedModel("anthropic/model-3", "Model 3")),
                        canSwitch = true,
                        pickerOpen = true,
                        listOpen = true,
                        search = query,
                    ),
                    onOpenModelList = {},
                    onBackToEffort = {},
                    onEffortDrag = {},
                    onEffortRelease = {},
                    onSelectEffortStop = {},
                    onApplyStagedModel = {},
                    onCancelStagedModel = {},
                    onSelectModel = {},
                    onSearch = { query = it },
                    onToggleCustom = {},
                    onCustomChange = {},
                    onSubmitCustom = {},
                    onNativePicker = {},
                )
            }
        }
        composeRule.waitUntilAtLeastOneExists(hasTestTag(AGENT_MODEL_LIST_VIEW_TAG), timeoutMillis = 5_000)
        // No efforts on this catalog → no Back button and no empty slider.
        composeRule.onNodeWithTag(AGENT_MODEL_BACK_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(AGENT_MODEL_EFFORT_SLIDER_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(AGENT_MODEL_SEARCH_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(modelOptionTag("anthropic/model-3")).assertIsSelected()
        composeRule.onNodeWithText("Anthropic").assertExists()
        composeRule.onNodeWithText("OpenAI").assertExists()

        // Above 6 models → search appears and filters.
        composeRule.runOnIdle { models = catalog.models }
        composeRule.onNodeWithTag(AGENT_MODEL_SEARCH_TAG, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag(AGENT_MODEL_SEARCH_TAG, useUnmergedTree = true).performTextInput("5")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Model 5").assertExists()
        composeRule.onNodeWithText("Model 1").assertDoesNotExist()
        composeRule.onNodeWithTag(AGENT_MODEL_SEARCH_TAG, useUnmergedTree = true).performTextInput("xyz")
        composeRule.onNodeWithText(
            RuntimeEnvironment.getApplication().getString(R.string.agent_model_search_empty, "5xyz"),
        ).assertExists()
        composeRule.onNodeWithTag(AGENT_MODEL_SEARCH_CLEAR_TAG, useUnmergedTree = true)
            .assertHeightIsAtLeast(MinTouchTarget)
            .assertWidthIsAtLeast(MinTouchTarget)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Model 1").assertExists()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun b2UnavailableCatalogShowsHonestMessageAndNoEmptySlider() {
        val unavailable = AgentModelUiState(
            catalog = ModelSwitcher.catalogs.first { it.id == "claude-code" },
            catalogState = ModelCatalogState.Unavailable,
            canSwitch = true,
            pickerOpen = true,
            listOpen = false,
        )
        show(unavailable, dark = true)
        composeRule.onNodeWithTag(AGENT_MODEL_LIST_VIEW_TAG).assertExists()
        composeRule.onNodeWithTag(AGENT_MODEL_EFFORT_SLIDER_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(AGENT_MODEL_UNAVAILABLE_TAG).assertExists()
        composeRule.onNodeWithTag(AGENT_MODEL_NATIVE_TAG).assertExists()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun b3EveryClickableOnEffortAndListScreensIsLargeEnough() {
        var listOpen by mutableStateOf(false)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = SHOT_DENSITY, fontScale = 1f)) {
                WhistlTheme(darkTheme = true) {
                    ModelPickerPopover(
                        model = claudeEffortModel(listOpen = listOpen),
                        onOpenModelList = { listOpen = true },
                        onBackToEffort = { listOpen = false },
                        onEffortDrag = {},
                        onEffortRelease = {},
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
        }
        composeRule.waitUntilAtLeastOneExists(hasTestTag(AGENT_MODEL_EFFORT_VIEW_TAG), timeoutMillis = 5_000)
        assertAllClickablesAtLeast48Dp()

        composeRule.runOnIdle { listOpen = true }
        composeRule.waitUntilAtLeastOneExists(hasTestTag(AGENT_MODEL_LIST_VIEW_TAG), timeoutMillis = 5_000)
        composeRule.onNodeWithTag(AGENT_MODEL_BACK_TAG, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag(modelOptionTag("sonnet")).assertIsSelected()
        composeRule.onNodeWithTag(AGENT_MODEL_OTHER_TAG, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag(AGENT_MODEL_NATIVE_TAG, useUnmergedTree = true).assertExists()
        assertAllClickablesAtLeast48Dp()
    }

    private fun assertAllClickablesAtLeast48Dp() {
        val density = SHOT_DENSITY
        val nodes = composeRule.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue("no clickable node found in the model popover", nodes.isNotEmpty())
        nodes.forEachIndexed { index, node ->
            val width = node.size.width / density
            val height = node.size.height / density
            assertTrue(
                "clickable node #$index is ${width}x${height} dp, below 48",
                width >= 48f && height >= 48f,
            )
        }
    }

    @Test
    fun zTheRecordedVariantsDiffer() {
        val expected = setOf("dark_en", "light_en", "dark_pt-BR", "light_pt-BR", "dark_en_fs13")
        assertTrue("missing evidence frames: ${expected - frames.keys}", frames.keys.containsAll(expected))
        assertFalse("dark and light rendered the same", frames.getValue("dark_en").contentEquals(frames.getValue("light_en")))
        assertFalse("English and Portuguese rendered the same", frames.getValue("dark_en").contentEquals(frames.getValue("dark_pt-BR")))
        assertFalse("light English and Portuguese rendered the same", frames.getValue("light_en").contentEquals(frames.getValue("light_pt-BR")))
        assertFalse("the 1.3× font scale rendered the same", frames.getValue("dark_en").contentEquals(frames.getValue("dark_en_fs13")))
    }

    private companion object {
        val frames = mutableMapOf<String, ByteArray>()
    }
}
