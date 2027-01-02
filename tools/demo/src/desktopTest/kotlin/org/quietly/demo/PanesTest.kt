package org.quietly.demo

import kotlinx.coroutines.runBlocking
import org.quietly.app.ui.Route
import org.quietly.app.ui.TextScale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** On a computer the list stays next to the chat, and "back" belongs to the list. */
class PanesTest {
    private fun desktop() = Shot(phone = false, english = true, dark = false, width = 1240, height = 780, scale = TextScale.DEFAULT)
    private fun Shot.routes() = ui.stack.map { it.route }

    @Test
    fun backInTheListLeavesTheChatOpen() = with(desktop()) {
        open(Route.Settings, Route.Security, Route.Chat("olena"))
        ui.backInList()
        assertEquals(listOf(Route.Chats, Route.Settings, Route.Chat("olena")), routes())
        assertTrue(ui.back()) // the key Esc does the same
        assertEquals(listOf<Route>(Route.Chats, Route.Chat("olena")), routes())
        assertFalse(ui.canGoBack)
        assertFalse(ui.back())
        // An open profile is closed by its own button, and not by the one of the list.
        open(Route.Settings, Route.Chat("olena"), Route.Profile("olena"))
        ui.backInList()
        assertEquals(listOf(Route.Chats, Route.Chat("olena"), Route.Profile("olena")), routes())
    }

    @Test
    fun aNewChatAndAnAcceptedRequestLeadBackToTheList() = with(desktop()) {
        open(Route.Add(), Route.Chat("olena"))
        ui.push(Route.Chat("olena"))
        assertEquals(listOf<Route>(Route.Chats, Route.Chat("olena")), routes())
        val request = core.chats.value!!.first { it.request }.id
        open(Route.Requests, Route.Chat(request))
        val others = core.chats.value!!.count { it.request } - 1
        runBlocking { ui.accept(request) }
        assertEquals(if (others == 0) listOf(Route.Chats, Route.Chat(request)) else listOf(Route.Chats, Route.Requests, Route.Chat(request)), routes())
    }
}
