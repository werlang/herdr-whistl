package io.github.werlang.whistl.core.chat

/**
 * One complete transcript line inside a byte window.
 *
 * @property offset the line's first byte in the file.
 * @property bytes the line's bytes without the trailing `\n`; a line larger than one read keeps only a clipped, still
 *   valid JSON form of them (see [clipTranscriptLine]).
 * @property end the offset just after the line's `\n` in the file, which a clipped line's [bytes] cannot tell.
 */
internal data class ClaudeTranscriptLine(
    val offset: Long,
    val bytes: ByteArray,
    val end: Long = offset + bytes.size + 1L,
) {
    /** The line as UTF-8 text; one line is decoded on its own so a byte cap can never split a character within it. */
    val text: String get() = bytes.toString(Charsets.UTF_8)
}

/**
 * The complete lines of one byte window.
 *
 * @property lines the complete lines, in file order.
 * @property cursor the offset just after the last `\n`, or [start] when the window holds no newline. A trailing segment
 *   without a newline is not in [lines] and does not advance the cursor, so the next read can fetch and complete it.
 */
internal data class ClaudeTranscriptLines(
    val lines: List<ClaudeTranscriptLine>,
    val cursor: Long,
)

/**
 * Splits one transcript window into complete lines (SPEC §2.5).
 *
 * A tail or earlier window may start in the middle of a line: [dropLeadingPartial] skips through the first `\n` so that
 * fragment is never returned as a line. The flag has no effect at offset `0`, which is always a line start. A trailing
 * segment without `\n` is left pending; its bytes are not copied and the cursor stays at the line start so the next
 * window can include them again.
 *
 * @param start the file offset of the window's first byte.
 * @param bytes the window's bytes.
 * @param dropLeadingPartial `true` for a window that may start inside a line.
 * @return the complete lines and the next cursor.
 */
internal fun splitTranscriptLines(
    start: Long,
    bytes: ByteArray,
    dropLeadingPartial: Boolean,
): ClaudeTranscriptLines {
    var index = 0
    if (dropLeadingPartial && start > 0L) {
        val newline = bytes.indexOf(NEWLINE)
        if (newline < 0) return ClaudeTranscriptLines(emptyList(), start)
        index = newline + 1
    }

    val lines = ArrayList<ClaudeTranscriptLine>()
    var cursor = start + index
    var lineStart = index
    while (index < bytes.size) {
        if (bytes[index] == NEWLINE) {
            lines += ClaudeTranscriptLine(
                offset = start + lineStart,
                bytes = bytes.copyOfRange(lineStart, index),
            )
            cursor = start + index + 1
            lineStart = index + 1
        }
        index++
    }
    return ClaudeTranscriptLines(lines = lines, cursor = cursor)
}

private const val NEWLINE: Byte = 10
