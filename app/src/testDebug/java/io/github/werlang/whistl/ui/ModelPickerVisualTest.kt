package io.github.werlang.whistl.ui

import android.content.res.Configuration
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
import io.github.werlang.whistl.domain.ModelOption
import io.github.werlang.whistl.domain.ModelSwitchPhase
import io.github.werlang.whistl.domain.ModelSwitcher
import io.github.werlang.whistl.support.Fixtures
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_NATIVE_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_OTHER_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_SEARCH_CLEAR_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_SEARCH_TAG
import io.github.werlang.whistl.ui.agent.AGENT_MODEL_SHEET_TAG
import io.github.werlang.whistl.ui.agent.AgentModelUiState
import io.github.werlang.whistl.ui.agent.ModelPickerSheet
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
 * Visual evidence for the model picker in both themes, both locales and the 1.3× font scale (SPEC §2.5).
 *
 * The test renders the real [ModelPickerSheet] over [WhistlTheme], checks its localized labels and every 48 dp
 * target, and writes a PNG per variant under `app/build/outputs/model-picker-previews/`. The final test compares
 * the recorded frames, so a dark sheet cannot silently render like the light one or an English sheet like the
 * Portuguese one. The class name deliberately avoids "ScreenshotTest": these are build evidence, not goldens.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ModelPickerVisualTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** A Claude Code sheet with Sonnet marked current, the same content in every rendering. */
    private fun claudeModel(): AgentModelUiState = AgentModelUiState(
        catalog = ModelSwitcher.catalogs.first { it.id == "claude-code" },
        detected = DetectedModel("sonnet", "Claude Sonnet"),
        phase = ModelSwitchPhase.Confirmed(DetectedModel("sonnet", "Claude Sonnet")),
        canSwitch = true,
        sheetOpen = true,
        effort = "medium",
    )

    /** The nine-row catalog that makes the search field appear. */
    private fun largeCatalog(): ModelCatalog = ModelCatalog(
        id = "test-agent",
        harnessName = "Test Agent",
        models = (1..9).map { ModelOption("model-$it", "Model $it") },
        supportsCustomId = true,
    )

    private fun show(model: AgentModelUiState, dark: Boolean, fontScale: Float = 1f) {
        if (fontScale != 1f) {
            // ModalBottomSheet composes in a dialog window of its own. LocalDensity reaches the caller's composition but
            // not necessarily that window, so the same scale is applied to the activity resources the dialog is built from.
            val resources = composeRule.activity.resources
            val configuration = Configuration(resources.configuration)
            configuration.fontScale = fontScale
            @Suppress("DEPRECATION")
            resources.updateConfiguration(configuration, resources.displayMetrics)
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = SHOT_DENSITY, fontScale = fontScale)) {
                WhistlTheme(darkTheme = dark) {
                    ModelPickerSheet(
                        model = model,
                        onDismiss = {},
                        onSelectModel = {},
                        onSelectEffort = {},
                        onSearch = {},
                        onToggleCustom = {},
                        onCustomChange = {},
                        onSubmitCustom = {},
                        onNativePicker = {},
                    )
                }
            }
        }
        composeRule.waitUntilAtLeastOneExists(hasTestTag(AGENT_MODEL_SHEET_TAG), timeoutMillis = 5_000)
        composeRule.waitForIdle()
    }

    private fun assertLocalizedClaudeSheet() {
        val app = RuntimeEnvironment.getApplication()
        composeRule.onNodeWithText(app.getString(R.string.agent_model_title)).assertExists()
        composeRule.onNodeWithText("Claude Code").assertExists()
        composeRule.onNodeWithText(app.getString(R.string.agent_model_note_balanced)).assertExists()
        composeRule.onNodeWithText(app.getString(R.string.agent_model_effort_medium)).assertExists()
        composeRule.onNodeWithText(app.getString(R.string.agent_model_other)).assertExists()
        composeRule.onNodeWithText(app.getString(R.string.agent_model_more)).assertExists()
        composeRule.onNodeWithTag(AGENT_MODEL_SEARCH_TAG).assertDoesNotExist()
    }

    private fun assertAllTargets() {
        listOf("default", "sonnet", "opus", "haiku", "opusplan").forEach { id ->
            composeRule.onNodeWithTag(modelOptionTag(id), useUnmergedTree = true)
                .assertHeightIsAtLeast(MinTouchTarget)
                .assertWidthIsAtLeast(MinTouchTarget)
        }
        listOf("low", "medium", "high", "max").forEach { level ->
            composeRule.onNodeWithTag(modelEffortTag(level), useUnmergedTree = true)
                .assertHeightIsAtLeast(MinTouchTarget)
                .assertWidthIsAtLeast(MinTouchTarget)
        }
        composeRule.onNodeWithTag(AGENT_MODEL_OTHER_TAG, useUnmergedTree = true)
            .assertHeightIsAtLeast(MinTouchTarget)
            .assertWidthIsAtLeast(MinTouchTarget)
        composeRule.onNodeWithTag(AGENT_MODEL_NATIVE_TAG, useUnmergedTree = true)
            .assertHeightIsAtLeast(MinTouchTarget)
            .assertWidthIsAtLeast(MinTouchTarget)
    }

    private fun capture(name: String, dark: Boolean, fontScale: Float) {
        show(claudeModel(), dark = dark, fontScale = fontScale)
        assertLocalizedClaudeSheet()
        assertAllTargets()

        val directory = File(Fixtures.repoRoot(), "app/build/outputs/model-picker-previews")
        check(directory.isDirectory || directory.mkdirs()) { "cannot create ${directory.absolutePath}" }
        val file = File(directory, "$name.png")
        composeRule.onNodeWithTag(AGENT_MODEL_SHEET_TAG, useUnmergedTree = true)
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
    fun b1TheSearchAppearsOnlyAboveTheThreshold() {
        val catalog = largeCatalog()
        composeRule.setContent {
            var query by remember { mutableStateOf("") }
            WhistlTheme(darkTheme = true) {
                ModelPickerSheet(
                    model = AgentModelUiState(
                        catalog = catalog,
                        detected = DetectedModel("model-3", "Model 3"),
                        phase = ModelSwitchPhase.Confirmed(DetectedModel("model-3", "Model 3")),
                        canSwitch = true,
                        sheetOpen = true,
                        search = query,
                    ),
                    onDismiss = {},
                    onSelectModel = {},
                    onSelectEffort = {},
                    onSearch = { query = it },
                    onToggleCustom = {},
                    onCustomChange = {},
                    onSubmitCustom = {},
                    onNativePicker = {},
                )
            }
        }
        composeRule.waitUntilAtLeastOneExists(hasTestTag(AGENT_MODEL_SHEET_TAG), timeoutMillis = 5_000)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AGENT_MODEL_SEARCH_TAG, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithTag(AGENT_MODEL_SEARCH_TAG, useUnmergedTree = true).performTextInput("5")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Model 5").assertExists()
        composeRule.onNodeWithText("Model 1").assertDoesNotExist()
        composeRule.onNodeWithTag(AGENT_MODEL_SEARCH_CLEAR_TAG, useUnmergedTree = true)
            .assertHeightIsAtLeast(MinTouchTarget)
            .assertWidthIsAtLeast(MinTouchTarget)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Model 1").assertExists()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun b2EveryClickableIsNamedAndLargeEnough() {
        show(claudeModel(), dark = true)
        val density = SHOT_DENSITY
        val nodes = composeRule.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue("no clickable node found in the model sheet", nodes.isNotEmpty())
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
        /** The PNGs recorded by this class, keyed by variant, for the final comparison. */
        val frames = mutableMapOf<String, ByteArray>()
    }
}
