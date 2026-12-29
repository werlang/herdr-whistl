package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.core.chat.ChatItem
import io.github.werlang.whistl.core.chat.ChatPromptIndex

/** Longest label kept for one prompt; the row truncates further to fit. */
const val PROMPT_OUTLINE_LABEL_CHARS: Int = 160

/** The outline is offered once this many prompts are known: with one, the pinned strip already is the outline. */
const val PROMPT_OUTLINE_MIN_PROMPTS: Int = 2

/**
 * The prompt on one line: a run of JavaScript's whitespace becomes one space, as the mod's `/\s+/g`. Kotlin's own `\s`
 * is the ASCII set, so a pasted no-break space or a line separator would otherwise survive and wrap the row.
 */
private fun oneLine(text: String): String {
    val out = StringBuilder(text.length)
    var pendingSpace = false
    for (c in text) {
        if (isJsSpace(c)) {
            pendingSpace = true
            continue
        }
        if (pendingSpace && out.isNotEmpty()) out.append(' ')
        pendingSpace = false
        out.append(c)
    }
    return out.toString()
}

/**
 * One prompt in the conversation's outline.
 *
 * @property id the [ChatItem.User] to scroll to, loaded or not.
 * @property label the prompt on one line, at most [PROMPT_OUTLINE_LABEL_CHARS] characters.
 * @property number its position in the whole session, counting from the first prompt (1-based), or `null` while the
 *   session has not been scanned that far.
 * @property current whether it is the prompt the pinned strip names: the one being answered at this scroll position.
 * @property text the whole prompt on one line, for the search.
 */
data class PromptOutlineEntry(
    val id: Long,
    val label: String,
    val number: Int?,
    val current: Boolean,
    val text: String = label,
)

/**
 * Every known prompt of the session, newest first, so a long session can be navigated by question instead of by scrolling
 * (the agent-chat mod's prompt-outline.js). It joins the index, which starts at the session's first prompt, with the
 * prompts of the loaded window it has not reached. Those have no number, except where the window itself proves it: a window
 * that starts at the session's start, or the prompts typed after a finished scan.
 *
 * @param items the window.
 * @param currentId the prompt the pinned strip names, if any.
 * @param index the prompts found by scanning the session, if it was scanned.
 * @param fromStart whether the window starts at the session's first entry.
 */
fun promptOutline(
    items: List<ChatItem>,
    currentId: Long?,
    index: ChatPromptIndex? = null,
    fromStart: Boolean = false,
): List<PromptOutlineEntry> {
    val scanned = index?.prompts.orEmpty().map { it.id to oneLine(it.text) }.filter { it.second.isNotEmpty() }
    val numbers = HashMap<Long, Int>()
    scanned.forEachIndexed { position, (id, _) -> numbers[id] = position + 1 }
    val loaded = items.filterIsInstance<ChatItem.User>().map { it.id to oneLine(it.text) }.filter { it.second.isNotEmpty() }
    // The window has no holes, so one prompt whose number is certain numbers the ones after it.
    var next: Int? = if (fromStart) 1 else null
    for ((id, _) in loaded) {
        val number = numbers[id] ?: next ?: continue
        numbers[id] = number
        next = if (fromStart || (index?.complete == true && number >= scanned.size)) number + 1 else null
    }
    val known = scanned.mapTo(HashSet()) { it.first }
    return (scanned + loaded.filter { it.first !in known }).map { (id, text) ->
        val label = if (text.length > PROMPT_OUTLINE_LABEL_CHARS) {
            text.take(PROMPT_OUTLINE_LABEL_CHARS - 1).trimEnd() + "…" // i18n-ok: an ellipsis glyph, not a word
        } else {
            text
        }
        PromptOutlineEntry(id, label, numbers[id], id == currentId, text)
    }.asReversed()
}
