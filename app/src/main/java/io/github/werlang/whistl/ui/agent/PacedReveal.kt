package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.core.chat.ChatItem

/*
 * Paced reveal of the newest reply (SPEC §2.5). Transcripts arrive in whole blocks (a paragraph, a whole reply) on a
 * three-second poll, so drawing them as they land makes the Chat jump. The newest reply is instead revealed on a short
 * clock, a few words per step: each step shows a share of what is still hidden, between REVEAL_MIN_CHARS and
 * REVEAL_MAX_STEP_CHARS, so a block types out in about 1–2 s. A backlog longer than REVEAL_BACKLOG_CHARS first jumps to
 * its last stretch: typing more would only lag behind the agent. A port of the agent-chat mod's paced-reveal.js, with the
 * same numbers, so a reply types out alike on both surfaces.
 */

/** Time between steps. */
const val REVEAL_STEP_MS: Long = 60L

/** Each step shows 1/REVEAL_STEPS of the hidden text, within REVEAL_MIN_CHARS..REVEAL_MAX_STEP_CHARS. */
const val REVEAL_STEPS: Int = 20
const val REVEAL_MIN_CHARS: Int = 6
const val REVEAL_MAX_STEP_CHARS: Int = 120

/** Hidden text beyond this is shown at once; only the last stretch types out. */
const val REVEAL_BACKLOG_CHARS: Int = 2400

/** Text longer than this appears at once: re-parsing its markdown every step costs more than pacing helps. */
const val REVEAL_MAX_CHARS: Int = 24_000

/** A cut is moved to the end of its word when the word ends within this many characters. */
private const val WORD_SNAP: Int = 24

/**
 * JavaScript's `\s`, so a cut lands where the mod's would: Kotlin's own whitespace test differs on a few code points
 * (U+FEFF, the U+001C..U+001F separators).
 */
internal fun isJsSpace(c: Char): Boolean = when (c.code) {
    0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x20, 0xA0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF -> true
    else -> c.code in 0x2000..0x200A
}

/**
 * The length to show after one more step.
 *
 * @param full the reply's whole text.
 * @param shown characters (UTF-16 units) shown now.
 * @return the next length; `full.length` when done.
 */
fun nextRevealLength(full: String, shown: Int): Int {
    val total = full.length
    val remaining = total - shown
    if (remaining <= 0) return total
    val from = if (remaining > REVEAL_BACKLOG_CHARS) total - REVEAL_BACKLOG_CHARS else shown
    val hidden = total - from
    val step = minOf(REVEAL_MAX_STEP_CHARS, maxOf(REVEAL_MIN_CHARS, (hidden + REVEAL_STEPS - 1) / REVEAL_STEPS))
    var end = minOf(total, from + step)
    if (end >= total) return total
    // Finish the word being cut, so a step never shows half a word.
    val restEnd = minOf(total, end + WORD_SNAP + 1)
    var space = -1
    for (i in end until restEnd) {
        if (isJsSpace(full[i])) {
            space = i - end
            break
        }
    }
    if (space in 0..WORD_SNAP) end += space else if (total - end <= WORD_SNAP) end = total
    // Never split a UTF-16 surrogate pair (an emoji).
    if (end in 1..total && full[end - 1].isHighSurrogate()) end++
    return minOf(total, end)
}

/**
 * The reveal in progress: which reply, its whole text and how much of it is on screen.
 *
 * @property itemId the [ChatItem.Assistant] being revealed.
 * @property full its whole text, exactly as the transcript carries it; the item keeps this text and nothing rewrites it.
 * @property shown how many characters are drawn.
 */
data class ChatReveal(val itemId: Long, val full: String, val shown: Int) {
    /** What the screen draws now. */
    val visible: String get() = full.take(shown)
}

/**
 * Where a reveal of the newest reply starts, or `null` when it should simply be drawn. A reply that grew continues from
 * what is on screen, so nothing visible types again; a reply that was not on screen at all starts from nothing; one
 * already on screen in full (an older page loaded above, a tool result arrived below) is not revealed.
 *
 * @param next the newest reply, as received.
 * @param reveal the reveal in progress, if any.
 * @param onScreen the items drawn before this read, with their whole texts.
 * @return the length to start from.
 */
fun revealStart(next: ChatItem.Assistant, reveal: ChatReveal?, onScreen: List<ChatItem>): Int? {
    val text = next.text
    if (text.isEmpty() || text.length > REVEAL_MAX_CHARS) return null
    if (reveal != null && reveal.itemId == next.id && text.startsWith(reveal.full)) {
        return if (reveal.shown < text.length) reveal.shown else null
    }
    val replies = onScreen.filterIsInstance<ChatItem.Assistant>()
    if (replies.any { it.text == text }) return null
    val same = replies.firstOrNull { it.id == next.id } ?: return 0
    // What is visible: the cut of a reply being revealed, or its whole text.
    val visible = if (reveal != null && reveal.itemId == same.id) reveal.shown else same.text.length
    return if (visible < text.length) visible else null
}

/** The newest reply of a window: the one a live tail reveals. */
fun newestReply(items: List<ChatItem>): ChatItem.Assistant? = items.lastOrNull { it is ChatItem.Assistant } as? ChatItem.Assistant
