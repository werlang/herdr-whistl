package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.core.chat.ChatItem

/** Longest label kept for one prompt; the row truncates further to fit. */
const val PROMPT_OUTLINE_LABEL_CHARS: Int = 160

/** The outline is offered once the window holds this many prompts: with one, the pinned strip already is the outline. */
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
 * @property id the [ChatItem.User] to scroll to.
 * @property label the prompt on one line, at most [PROMPT_OUTLINE_LABEL_CHARS] characters.
 * @property number its position among the loaded prompts, counting from the first one (1-based).
 * @property current whether it is the prompt the pinned strip names: the one being answered at this scroll position.
 */
data class PromptOutlineEntry(val id: Long, val label: String, val number: Int, val current: Boolean)

/**
 * Every prompt the person sent in the loaded window, newest first, so a long session can be navigated by question instead
 * of by scrolling (the agent-chat mod's prompt-outline.js). The numbers count in reading order, so the newest prompt has
 * the highest one.
 *
 * @param items the window.
 * @param currentId the prompt the pinned strip names, if any.
 */
fun promptOutline(items: List<ChatItem>, currentId: Long?): List<PromptOutlineEntry> {
    val prompts = mutableListOf<PromptOutlineEntry>()
    for (item in items) {
        if (item !is ChatItem.User) continue
        val text = oneLine(item.text)
        if (text.isEmpty()) continue
        val label = if (text.length > PROMPT_OUTLINE_LABEL_CHARS) {
            text.take(PROMPT_OUTLINE_LABEL_CHARS - 1).trimEnd() + "…" // i18n-ok: an ellipsis glyph, not a word
        } else {
            text
        }
        prompts += PromptOutlineEntry(item.id, label, prompts.size + 1, item.id == currentId)
    }
    return prompts.asReversed().toList()
}
