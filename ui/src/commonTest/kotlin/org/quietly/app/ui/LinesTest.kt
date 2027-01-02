package org.quietly.app.ui

import org.quietly.app.core.MessageItem
import org.quietly.app.core.Messages
import org.quietly.app.core.Note
import org.quietly.app.core.ReactionItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LinesTest {
    // Noon in UTC is the same day everywhere the tests run, and so are the minutes after it.
    private val noon = 1_767_355_200_000L
    private fun m(id: String, minute: Int, mine: Boolean = false, block: MessageItem.() -> MessageItem = { this }) =
        MessageItem(id, mine, noon + minute * 60_000L, id).block()

    /** Oldest first: `[a` starts a group, `a]` ends one. */
    private fun shape(messages: Messages) = linesOf(messages).reversed().joinToString(" ") {
        when (it) {
            is Line.Day -> "day"
            Line.New -> "new"
            is Line.Message -> (if (it.first) "[" else "") + it.m.id + (if (it.last) "]" else "")
        }
    }

    @Test
    fun groupsOnePersonWithinThreeMinutes() {
        assertEquals("day [a b] [c] [d]", shape(Messages(listOf(m("a", 0), m("b", 2), m("c", 3, mine = true), m("d", 9, mine = true)))))
    }

    @Test
    fun aNoteAReactionAndTheNewMarkEndAGroup() {
        val reaction = ReactionItem("👍", mine = false, count = 1)
        assertEquals("day [a] b]", shape(Messages(listOf(m("a", 0) { copy(reactions = listOf(reaction)) }, m("b", 1)))))
        assertEquals("day [a] [n] [b]", shape(Messages(listOf(m("a", 0), m("n", 1) { copy(note = Note.DEVICE_ADDED) }, m("b", 2)))))
        assertEquals("day [a] new [b c]", shape(Messages(listOf(m("a", 0), m("b", 1), m("c", 2)), firstNew = "b")))
    }

    @Test
    fun everyDayHasItsLabelAndEveryKeyIsItsOwn() {
        val day = 24 * 60
        val lines = linesOf(Messages(listOf(m("a", 0), m("b", day), m("c", day + 1), m("d", 400 * day)), firstNew = "b"))
        assertEquals("day [a] day new [b c] day [d]", shape(Messages(listOf(m("a", 0), m("b", day), m("c", day + 1), m("d", 400 * day)), firstNew = "b")))
        assertEquals(lines.size, lines.map { it.key }.toSet().size)
    }

    @Test
    fun theClockOfTheOtherSideMayRunBackwards() {
        assertTrue(shape(Messages(listOf(m("a", 5), m("b", 4)))).endsWith("[a b]"))
        assertTrue(shape(Messages(listOf(m("a", 50), m("b", 4)))).endsWith("[a] [b]"))
    }
}
