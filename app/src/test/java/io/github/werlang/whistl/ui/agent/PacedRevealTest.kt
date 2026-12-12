package io.github.werlang.whistl.ui.agent

import io.github.werlang.whistl.core.chat.ChatItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The paced reveal's step function. Each expected sequence was produced by running the agent-chat mod's paced-reveal.js
 * on the same text, step after step, until it returned the whole length.
 */
class PacedRevealTest {
    private fun steps(text: String): List<Int> {
        val out = mutableListOf<Int>()
        var shown = 0
        while (shown < text.length) {
            shown = nextRevealLength(text, shown)
            out += shown
        }
        return out
    }

    @Test
    fun shortReplyEndsOnWordBoundaries() {
        assertEquals(listOf(12, 20, 28, 35), steps("Hello world, this is a short reply."))
    }

    @Test
    fun sentenceMatchesTheModStepForStep() {
        val text = "The parser rejects an empty line before it reaches the tokenizer. I will look at the branch that " +
            "returns early and then run the failing test again to confirm the fix."
        assertEquals(listOf(10, 18, 27, 39, 50, 65, 72, 80, 91, 104, 110, 119, 127, 135, 146, 157, 166), steps(text))
        assertEquals(65, nextRevealLength(text, 50))
    }

    @Test
    fun emojiIsNeverSplit() {
        assertEquals(listOf(6, 12, 18, 24, 30, 36, 42, 48, 54, 84), steps("😀".repeat(42)))
        // One ASCII letter first puts every cut in the middle of a pair; each moves one unit forward.
        assertEquals(listOf(7, 13, 19, 25, 31, 37, 43, 49, 55, 81), steps("a" + "😀".repeat(40)))
    }

    @Test
    fun aWordLongerThanTheSnapIsCutAndAShortTailFinishes() {
        val text = "a".repeat(30) + " " + "b".repeat(80) + " end"
        assertEquals(listOf(30, 36, 42, 48, 54, 60, 66, 72, 78, 84, 111, 115), steps(text))
    }

    @Test
    fun backlogJumpsToItsLastStretch() {
        val text = (0 until 600).joinToString(" ") { "word$it" }
        val seq = steps(text)
        assertEquals(4689, text.length)
        assertEquals(2409, seq.first())
        assertEquals(listOf(2409, 2529, 2641, 2745, 2849, 2945, 3033, 3121, 3201, 3281), seq.take(10))
        assertEquals(65, seq.size)
        assertEquals(2409, nextRevealLength(text, 10))
    }

    @Test
    fun doneReturnsTheWholeLength() {
        assertEquals(5, nextRevealLength("hello", 5))
        assertEquals(5, nextRevealLength("hello", 9))
    }

    @Test
    fun startRulesFollowTheMod() {
        val old = ChatItem.Assistant(1, "Earlier reply.")
        // A reply that was not on screen starts from nothing.
        assertEquals(0, revealStart(ChatItem.Assistant(2, "New reply."), null, listOf(old)))
        // A reply already on screen in full is not revealed.
        assertNull(revealStart(old, null, listOf(old)))
        // A reply that grew continues from what was visible.
        assertEquals(14, revealStart(old.copy(text = "Earlier reply. More."), null, listOf(old)))
        // A reveal in progress continues from its cut, not from the start.
        val reveal = ChatReveal(2, "New reply.", 4)
        assertEquals(4, revealStart(ChatItem.Assistant(2, "New reply. And more."), reveal, listOf(old)))
        // Text over the ceiling appears at once.
        assertNull(revealStart(ChatItem.Assistant(3, "x".repeat(REVEAL_MAX_CHARS + 1)), null, emptyList()))
    }
}
