package io.github.werlang.whistl.core.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The minimal initial window rule over raw entry counts (SPEC §2.5): a fresh tail keeps the entry that holds the most
 * recent user prompt and drops every entry before it, while a window with no prompt or a leading prompt stays whole.
 */
class ChatWindowTrimTest {

    private fun user(id: Long): ChatItem = ChatItem.User(id, "prompt-$id")
    private fun assistant(id: Long): ChatItem = ChatItem.Assistant(id, "answer-$id")
    private fun notice(id: Long): ChatItem = ChatItem.Notice(id, ChatNoticeLevel.Info, ChatNoticeKind.Interrupted)

    @Test
    fun multiplePromptsDropEverythingBeforeTheMostRecentOne() {
        val items = listOf(user(1), assistant(2), user(3), assistant(4), user(5), assistant(6))

        val drop = initialTailDropCount(items, intArrayOf(1, 1, 1, 1, 1, 1))

        assertEquals(4, drop)
    }

    @Test
    fun anAssistantOnlyWindowIsNeverTrimmed() {
        val items = listOf(assistant(1), assistant(2))

        assertEquals(0, initialTailDropCount(items, intArrayOf(1, 1)))
    }

    @Test
    fun aNoticeOnlyWindowIsNeverTrimmed() {
        val items = listOf(notice(1), notice(2))

        assertEquals(0, initialTailDropCount(items, intArrayOf(1, 1)))
    }

    @Test
    fun anEmptyWindowIsNeverTrimmed() {
        assertEquals(0, initialTailDropCount(emptyList<ChatItem>(), intArrayOf()))
    }

    @Test
    fun aSinglePromptAtTheFrontKeepsLeadingMetadataEntries() {
        // Codex's session_meta and other non-visible entries contribute zero items, so the prompt is first in the list
        // while the raw window still starts at offset 0.
        val items = listOf(user(1))

        assertEquals(0, initialTailDropCount(items, intArrayOf(0, 0, 1)))
    }

    @Test
    fun aNoticeBeforeTheOnlyPromptIsDropped() {
        val items = listOf(notice(1), user(2))

        assertEquals(1, initialTailDropCount(items, intArrayOf(1, 1)))
    }

    @Test
    fun aMultiItemEntryReturnsTheEntryThatHoldsTheMostRecentPrompt() {
        val items = listOf(user(1), assistant(2), notice(3), user(4), assistant(5))

        // The first line produced three items, the second two; the last prompt is item index 3 inside entry 1.
        assertEquals(1, initialTailDropCount(items, intArrayOf(3, 2)))
    }

    @Test
    fun theEntryAlreadyAtTheFrontIsNotDroppedForAMultiItemEntry() {
        val items = listOf(user(1), assistant(2), user(3))

        assertEquals(0, initialTailDropCount(items, intArrayOf(3)))
    }

    @Test
    fun zeroItemEntriesBeforeThePromptAreCountedInTheDrop() {
        val items = listOf(user(1), assistant(2), user(3))

        // The metadata entry between the first turn and the answer contributes no item but still occupies a line.
        assertEquals(3, initialTailDropCount(items, intArrayOf(1, 0, 1, 1)))
    }
}
