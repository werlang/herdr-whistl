package io.github.werlang.whistl.core.chat

/**
 * Computes how many leading raw entries (JSONL lines or OpenCode rows) to drop on a fresh tail read
 * so the initial window starts at the most recent [ChatItem.User] (SPEC §2.5).
 *
 * Returns `0` when [items] has no [ChatItem.User] (preserving assistant-only, notice-only, or empty
 * windows instead of blanking the screen) or when the most recent [ChatItem.User] is already
 * `items.first()` (keeping leading non-visible metadata such as Codex's `session_meta` intact so
 * `windowStart` stays `0` and `hasEarlier` stays `false`).
 */
internal fun initialTailDropCount(
    items: List<ChatItem>,
    perEntry: IntArray,
): Int {
    val lastUserItemIndex = items.indexOfLast { it is ChatItem.User }
    if (lastUserItemIndex <= 0) return 0
    var seen = 0
    for (entryIndex in perEntry.indices) {
        seen += perEntry[entryIndex]
        if (seen > lastUserItemIndex) return entryIndex
    }
    return 0
}
