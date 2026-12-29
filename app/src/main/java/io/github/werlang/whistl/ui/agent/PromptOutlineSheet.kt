package io.github.werlang.whistl.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.werlang.whistl.R
import io.github.werlang.whistl.ui.components.MinTouchTarget
import io.github.werlang.whistl.ui.components.SheetDragHandle
import io.github.werlang.whistl.ui.theme.LocalWhistlTokens

/** The test tag of the button that opens the prompt outline. */
const val AGENT_CHAT_OUTLINE_TAG: String = "agent-chat-outline"

/** The test tag of the sheet with every prompt. */
const val AGENT_CHAT_OUTLINE_SHEET_TAG: String = "agent-chat-outline-sheet"

/** The test tag of the list of prompts inside the sheet. */
const val AGENT_CHAT_OUTLINE_LIST_TAG: String = "agent-chat-outline-list"

/** The test tag of the search field of the sheet. */
const val AGENT_CHAT_OUTLINE_SEARCH_TAG: String = "agent-chat-outline-search"

/** The test tag prefix of one prompt in the outline; the prompt's item id follows it. */
const val AGENT_CHAT_OUTLINE_ROW_TAG: String = "agent-chat-outline-row-"

/** Visual diameter of the outline button; its touch target remains [MinTouchTarget]. */
private val OUTLINE_BUTTON_SIZE = 38.dp

/** The button beside the pinned strip that lists every prompt of the session. */
@Composable
internal fun PromptOutlineButton(description: String, open: Boolean, onOpen: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .size(MinTouchTarget)
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = description }
            .testTag(AGENT_CHAT_OUTLINE_TAG),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.size(OUTLINE_BUTTON_SIZE),
            shape = CircleShape,
            color = LocalWhistlTokens.current.field,
            border = BorderStroke(1.dp, if (open) accent else MaterialTheme.colorScheme.outlineVariant),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.List,
                    contentDescription = null,
                    tint = if (open) accent else LocalWhistlTokens.current.muted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Every prompt of the session, newest first, with the one being read marked and in view. It fills in while the session is
 * scanned. A prompt that is not loaded shows its progress in its own row and can be cancelled.
 *
 * @param entries the prompts known so far.
 * @param state the scan and the jump in flight.
 * @param onPick opens the conversation at a prompt.
 * @param onRetryIndex scans again after a failure.
 * @param onRetrySeek asks again for the prompt that could not be opened, when it is known.
 * @param onCancelSeek gives up the jump, or dismisses its failure.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PromptOutlineSheet(
    entries: List<PromptOutlineEntry>,
    state: ChatUiState,
    onPick: (Long) -> Unit,
    onRetryIndex: () -> Unit,
    onRetrySeek: (() -> Unit)?,
    onCancelSeek: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalWhistlTokens.current
    var query by remember { mutableStateOf("") }
    val shown = remember(entries, query) {
        val wanted = query.trim()
        if (wanted.isEmpty()) entries else entries.filter { it.text.contains(wanted, ignoreCase = true) }
    }
    // One row of context above the prompt being read, which also says that the list goes on.
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (entries.indexOfFirst { it.current } - 1).coerceAtLeast(0),
    )
    ModalBottomSheet(
        dragHandle = { SheetDragHandle() },
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag(AGENT_CHAT_OUTLINE_SHEET_TAG),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.agent_chat_outline_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                Text(
                    text = pluralStringResource(R.plurals.agent_chat_outline_count, shown.size, shown.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.muted,
                )
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.agent_chat_outline_search)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag(AGENT_CHAT_OUTLINE_SEARCH_TAG),
            )
            when {
                state.seekFailed -> ChatSeekNotice(failed = true, onRetry = onRetrySeek, onCancel = onCancelSeek)
                state.indexing -> ChatProgress(stringResource(R.string.agent_chat_outline_indexing))
                state.promptIndex?.failed == true -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.agent_chat_outline_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onRetryIndex, modifier = Modifier.heightIn(min = MinTouchTarget)) {
                        Text(stringResource(R.string.agent_chat_retry))
                    }
                }
            }
            if (shown.isEmpty() && query.isNotBlank()) {
                Text(
                    text = stringResource(R.string.agent_chat_outline_no_match),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.muted,
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false).testTag(AGENT_CHAT_OUTLINE_LIST_TAG),
            ) {
                items(shown, key = { it.id }) { entry ->
                    PromptOutlineRow(
                        entry = entry,
                        seeking = entry.id == state.seekingPrompt,
                        onPick = { onPick(entry.id) },
                        onCancelSeek = onCancelSeek,
                    )
                }
            }
        }
    }
}

@Composable
private fun PromptOutlineRow(entry: PromptOutlineEntry, seeking: Boolean, onPick: () -> Unit, onCancelSeek: () -> Unit) {
    val tokens = LocalWhistlTokens.current
    val currentLabel = stringResource(R.string.agent_chat_outline_current)
    val openingLabel = stringResource(R.string.agent_chat_outline_opening)
    Row(
        modifier = Modifier.fillMaxWidth().then(if (entry.current) Modifier.background(tokens.field) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(role = Role.Button, onClick = onPick)
                .semantics {
                    selected = entry.current
                    if (seeking) stateDescription = openingLabel else if (entry.current) stateDescription = currentLabel
                }
                .testTag(AGENT_CHAT_OUTLINE_ROW_TAG + entry.id)
                .heightIn(min = MinTouchTarget)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (seeking) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(
                text = entry.number?.let { stringResource(R.string.agent_chat_outline_row, it, entry.label) } ?: entry.label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (entry.current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                fontWeight = if (entry.current) FontWeight.SemiBold else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (seeking) {
            TextButton(onClick = onCancelSeek, modifier = Modifier.heightIn(min = MinTouchTarget)) {
                Text(stringResource(R.string.agent_chat_outline_cancel))
            }
        }
    }
}
