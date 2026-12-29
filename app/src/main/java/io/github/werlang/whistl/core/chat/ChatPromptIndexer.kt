package io.github.werlang.whistl.core.chat

/** The bytes one index call scans before it answers. */
internal const val INDEX_BLOCK_BYTES: Long = 32L * 1024 * 1024

/** The most candidate bytes one index call returns; in base64 they stay under 256 KiB. */
internal const val INDEX_OUTPUT_BYTES: Int = 176 * 1024

/** What one index command produced. */
internal sealed interface ChatIndexPage {
    /**
     * @property next where the following call starts.
     * @property more whether the transcript goes on after [next].
     * @property prompts maps the candidates; it runs only when the page is still wanted.
     */
    class Rows(val next: Long, val more: Boolean, val prompts: () -> List<ChatPrompt>) : ChatIndexPage

    /** The command failed, or answered for another session. */
    data object Failed : ChatIndexPage

    /** The transcript is shorter than what was already scanned: start over. */
    data object Truncated : ChatIndexPage
}

/**
 * Accumulates the prompts of one session, from its start to its end, one block per call (SPEC §2.5). It never touches the
 * reader's window, so it may run while a poll or a page is in flight.
 */
internal class ChatPromptIndexer {
    private val prompts = ArrayList<ChatPrompt>()
    private var session: String? = null
    private var cursor: Long = 0L
    private var complete: Boolean = false

    /** Bumped by every reset, so a page requested before it is dropped. */
    private var epoch: Long = 0L

    /** Forgets everything, because the session or its file was replaced. */
    fun reset() {
        epoch++
        prompts.clear()
        session = null
        cursor = 0L
        complete = false
    }

    /**
     * Scans the next block.
     *
     * @param current names the session and file being read now, or `null` when none is known yet.
     * @param fetch runs the index command from a position.
     */
    suspend fun next(current: () -> String?, fetch: suspend (from: Long) -> ChatIndexPage): ChatPromptIndex {
        val wanted = current()
        if (wanted != session) reset()
        if (wanted == null) return snapshot(failed = true)
        session = wanted
        val requested = epoch
        val from = cursor
        val page = fetch(from)
        if (current() != wanted && requested == epoch) reset()
        if (requested != epoch || from != cursor) return snapshot()
        when (page) {
            ChatIndexPage.Failed -> return snapshot(failed = true)
            ChatIndexPage.Truncated -> reset()
            is ChatIndexPage.Rows -> {
                if (page.next < from || (page.more && page.next == from)) return snapshot(failed = true)
                prompts += page.prompts()
                cursor = page.next
                complete = !page.more
            }
        }
        return snapshot()
    }

    private fun snapshot(failed: Boolean = false): ChatPromptIndex =
        ChatPromptIndex(prompts = prompts.toList(), complete = complete && !failed, failed = failed)
}

/**
 * Parses the candidates an `index` script mode returned: `<offset> <first bytes of the line>` per candidate, then
 * `@next <offset> <0|1>`.
 *
 * @param data the decoded payload.
 * @param map the harness's mapper, which decides what is a prompt exactly as it does for the window.
 */
internal fun parseIndexPage(data: ByteArray, map: (List<ClaudeTranscriptLine>) -> List<ChatItem>): ChatIndexPage {
    val rows = splitTranscriptLines(0L, data, dropLeadingPartial = false).lines.map { it.bytes }
    val trailer = rows.lastOrNull()?.toString(Charsets.UTF_8)?.let { INDEX_TRAILER.matchEntire(it) }
        ?: return ChatIndexPage.Failed
    val next = trailer.groupValues[1].toLongOrNull() ?: return ChatIndexPage.Failed
    val lines = rows.dropLast(1).map { row ->
        val space = row.indexOf(' '.code.toByte())
        val offset = if (space > 0) row.copyOf(space).toString(Charsets.UTF_8).toLongOrNull() else null
        ClaudeTranscriptLine(
            offset = offset ?: return ChatIndexPage.Failed,
            bytes = closeTruncatedJson(row.copyOfRange(space + 1, row.size)) ?: ByteArray(0),
        )
    }
    return ChatIndexPage.Rows(next = next, more = trailer.groupValues[2] == "1") {
        map(lines).mapNotNull { item -> (item as? ChatItem.User)?.let { ChatPrompt(it.id, it.text) } }
    }
}

private val INDEX_TRAILER: Regex = Regex("^@next ([0-9]{1,18}) ([01])$")
