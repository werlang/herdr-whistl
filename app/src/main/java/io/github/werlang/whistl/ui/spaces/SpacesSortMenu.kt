package io.github.werlang.whistl.ui.spaces

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.data.SpaceSort
import io.github.werlang.whistl.data.SpaceSortMode
import io.github.werlang.whistl.ui.components.MinTouchTarget

internal const val SPACES_SORT_BUTTON_TAG = "spaces-sort-button"
internal const val SPACES_SORT_MENU_TAG = "spaces-sort-menu"
internal const val SPACES_SORT_PINNED_ICON_TAG = "spaces-sort-pinned-icon"

/** Header control and popup for the sort preference of the Spaces destination. */
@Composable
internal fun SpacesSortMenu(sort: SpaceSort, onMode: (SpaceSortMode) -> Unit, onPinnedFirst: (Boolean) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val showPinnedFirst = sort.mode != SpaceSortMode.Manual
    val description = stringResource(
        if (showPinnedFirst && sort.pinnedFirst) R.string.spaces_sort_description_pinned else R.string.spaces_sort_description,
        stringResource(sort.mode.label()),
    )
    Box {
        SortTooltip(description) {
            IconButton(
                onClick = { expanded = true },
                modifier = Modifier.size(MinTouchTarget).testTag(SPACES_SORT_BUTTON_TAG),
            ) {
                Icon(sort.mode.icon(), contentDescription = description)
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.testTag(SPACES_SORT_MENU_TAG),
        ) {
            SpaceSortMode.entries.forEach { mode ->
                val active = mode == sort.mode
                DropdownMenuItem(
                    text = { Text(stringResource(mode.label())) },
                    leadingIcon = { Icon(mode.icon(), contentDescription = null) },
                    trailingIcon = { if (active) Icon(Icons.Filled.Check, contentDescription = null) },
                    modifier = Modifier.semantics { selected = active },
                    onClick = {
                        onMode(mode)
                        expanded = false
                    },
                )
            }
            if (showPinnedFirst) {
                HorizontalDivider()
                SortTooltip(stringResource(R.string.spaces_sort_pinned_first_hint)) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.spaces_sort_pinned_first)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_pin),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp).testTag(SPACES_SORT_PINNED_ICON_TAG),
                            )
                        },
                        trailingIcon = { Checkbox(checked = sort.pinnedFirst, onCheckedChange = null) },
                        modifier = Modifier.semantics {
                            role = Role.Checkbox
                            toggleableState = ToggleableState(sort.pinnedFirst)
                        },
                        onClick = { onPinnedFirst(!sort.pinnedFirst) },
                    )
                }
            }
        }
    }
}

/** Adds the same contextual label for touch long-press and pointer hover. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SortTooltip(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        content = content,
    )
}

@StringRes
private fun SpaceSortMode.label(): Int = when (this) {
    SpaceSortMode.Manual -> R.string.spaces_sort_manual
    SpaceSortMode.Name -> R.string.spaces_sort_name
    SpaceSortMode.Priority -> R.string.spaces_sort_priority
    SpaceSortMode.Dirty -> R.string.spaces_sort_dirty
    SpaceSortMode.Unpushed -> R.string.spaces_sort_unpushed
    SpaceSortMode.Activity -> R.string.spaces_sort_activity
}

private fun SpaceSortMode.icon() = when (this) {
    SpaceSortMode.Manual -> Icons.Filled.Menu
    SpaceSortMode.Name -> Icons.AutoMirrored.Filled.List
    SpaceSortMode.Priority -> Icons.Filled.Star
    SpaceSortMode.Dirty -> Icons.Filled.Edit
    SpaceSortMode.Unpushed -> Icons.Filled.KeyboardArrowUp
    SpaceSortMode.Activity -> Icons.Filled.DateRange
}
