package io.github.werlang.whistl.domain

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure effort slider conversions (SPEC §2.5), matching the desktop mod's `model-control.js`.
 */
class ModelControlTest {

    @Test
    fun effortIndexFromSliderMapsPercentToDiscreteStops() {
        assertEquals(-1, ModelControl.effortIndexFromSlider(50f, 0))
        assertEquals(0, ModelControl.effortIndexFromSlider(50f, 1))
        assertEquals(0, ModelControl.effortIndexFromSlider(0f, 4))
        assertEquals(1, ModelControl.effortIndexFromSlider(33.3f, 4))
        assertEquals(2, ModelControl.effortIndexFromSlider(66.7f, 4))
        assertEquals(3, ModelControl.effortIndexFromSlider(100f, 4))
        assertEquals(0, ModelControl.effortIndexFromSlider(-10f, 4))
        assertEquals(3, ModelControl.effortIndexFromSlider(120f, 4))
        assertEquals(0, ModelControl.effortIndexFromSlider(Float.NaN, 4))
    }

    @Test
    fun sliderValueForEffortMapsStopIndexToPercent() {
        assertEquals(0f, ModelControl.sliderValueForEffort(0, 0), 0.01f)
        assertEquals(0f, ModelControl.sliderValueForEffort(0, 1), 0.01f)
        assertEquals(0f, ModelControl.sliderValueForEffort(0, 5), 0.01f)
        assertEquals(25f, ModelControl.sliderValueForEffort(1, 5), 0.01f)
        assertEquals(50f, ModelControl.sliderValueForEffort(2, 5), 0.01f)
        assertEquals(75f, ModelControl.sliderValueForEffort(3, 5), 0.01f)
        assertEquals(100f, ModelControl.sliderValueForEffort(4, 5), 0.01f)
        assertEquals(100f, ModelControl.sliderValueForEffort(99, 5), 0.01f)
    }

    @Test
    fun resolveEffortIndexFollowsExactThenDefaultAliasThenMediumThenMiddle() {
        assertEquals(-1, ModelControl.resolveEffortIndex(emptyList(), "high"))
        // Exact match wins (case-insensitive).
        assertEquals(3, ModelControl.resolveEffortIndex(listOf("low", "medium", "high", "xhigh"), "XHIGH"))
        // Unknown effort prefers default/auto alias when present.
        assertEquals(0, ModelControl.resolveEffortIndex(listOf("default", "low", "medium", "high"), null))
        assertEquals(0, ModelControl.resolveEffortIndex(listOf("auto", "low", "medium"), ""))
        // Unmatched non-empty effort skips the alias and falls back to medium.
        assertEquals(2, ModelControl.resolveEffortIndex(listOf("default", "low", "medium", "high"), "ultra"))
        // Without medium, falls back to the middle of the scale.
        assertEquals(1, ModelControl.resolveEffortIndex(listOf("low", "high", "max"), null))
        assertEquals(0, ModelControl.resolveEffortIndex(listOf("low", "high"), null))
    }
}
