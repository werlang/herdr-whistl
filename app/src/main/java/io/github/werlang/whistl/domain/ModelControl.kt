package io.github.werlang.whistl.domain

import kotlin.math.roundToInt

/**
 * Pure helpers for the discrete effort slider (SPEC §2.5), matching the desktop agent-chat mod's
 * `model-control.js`.
 *
 * The slider speaks percent (`0f..100f`) while efforts are discrete stops along it.
 */
object ModelControl {
    /** Keeps [value] inside `[min, max]`, falling back to [min] when not finite. */
    fun clampFloat(value: Float, min: Float, max: Float): Float =
        if (!value.isFinite()) min else value.coerceIn(min, max)

    /**
     * The effort stop index under a `0f..100f` slider value, or `-1` when [count] is not positive.
     *
     * @param value slider value in `0f..100f`.
     * @param count number of discrete effort stops.
     */
    fun effortIndexFromSlider(value: Float, count: Int): Int {
        if (count <= 0) return -1
        if (count == 1) return 0
        val ratio = clampFloat(value, 0f, 100f) / 100f
        return (ratio * (count - 1)).roundToInt().coerceIn(0, count - 1)
    }

    /**
     * Where an effort stop sits on the `0f..100f` slider.
     *
     * @param index stop index.
     * @param count number of discrete effort stops.
     */
    fun sliderValueForEffort(index: Int, count: Int): Float {
        if (count <= 1) return 0f
        return (index.coerceIn(0, count - 1).toFloat() / (count - 1)) * 100f
    }

    /**
     * The stop a known effort id sits on: an exact match first, then a `default`/`auto` alias when [effortId] is
     * absent, then `medium`, then the middle of the scale. Returns `-1` when [ids] is empty.
     *
     * @param ids effort ids ordered low to high.
     * @param effortId active effort id, or `null` when unknown.
     */
    fun resolveEffortIndex(ids: List<String>, effortId: String?): Int {
        if (ids.isEmpty()) return -1
        val want = effortId?.trim()?.lowercase().orEmpty()
        if (want.isNotEmpty()) {
            val exact = ids.indexOfFirst { it.lowercase() == want }
            if (exact >= 0) return exact
        }
        val alias = ids.indexOfFirst {
            it.equals("default", ignoreCase = true) || it.equals("auto", ignoreCase = true)
        }
        if (alias >= 0 && want.isEmpty()) return alias
        val medium = ids.indexOfFirst { it.equals("medium", ignoreCase = true) }
        if (medium >= 0) return medium
        return (ids.size - 1) / 2
    }
}
