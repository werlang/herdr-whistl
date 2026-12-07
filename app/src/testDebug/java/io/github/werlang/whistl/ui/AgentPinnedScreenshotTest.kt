package io.github.werlang.whistl.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The golden for the fixed last-prompt strip (SPEC §2.5): a long prompt occupies two lines with an ellipsis in the
 * compact bar above the chat list. It complements AgentPinnedUserTest, which measures the same bar in dp and reads the
 * text layout; the frame is the visual record of the crop and of the strip's place above the scrollable transcript.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentPinnedScreenshotTest : ScreenHarness() {

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun agentChatLongPrompt() {
        val frame = renderVariants(
            ShotScreen.AgentChatLong,
            listOf(ShotVariant(dark = true)),
            locale = "en",
        ).getValue(ShotVariant(dark = true))
        assertTrue("agent-chat-long dark frame is ${frame.size} bytes", frame.size > MIN_PNG_BYTES)
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun agentChatScrolled() {
        val frame = renderVariants(
            ShotScreen.AgentChatScrolled,
            listOf(ShotVariant(dark = true)),
            locale = "en",
        ).getValue(ShotVariant(dark = true))
        assertTrue("agent-chat-scrolled dark frame is ${frame.size} bytes", frame.size > MIN_PNG_BYTES)
    }
}
