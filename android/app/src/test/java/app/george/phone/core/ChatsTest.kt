package app.george.phone.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatsTest {
    private val sent = ArrayList<String>()
    private val timers = ArrayList<() -> Unit>()
    private var online = true
    private var watched = true
    private val chats = Chats({ if (online) sent += it.toString(); online }, { _, then -> timers += then }, { watched }, {})

    private fun message(text: String) = chats.come(JSONObject(text))
    private fun list(vararg rows: Pair<String, Long>) = chats.come(
        JSONObject().put("t", "chats").put("list", JSONArray(rows.map { (id, at) -> JSONObject().put("id", id).put("title", "About $id").put("at", at).put("busy", false).put("last", "x") })),
    )
    private fun chat(id: String, vararg said: Pair<String, String>, busy: Boolean = false) = chats.come(
        JSONObject().put("t", "chat").put("id", id).put("title", "About $id").put("busy", busy)
            .put("messages", JSONArray(said.mapIndexed { i, (who, text) -> JSONObject().put("id", "m$i").put("who", who).put("text", text).put("steps", 0) })),
    )
    private fun placed(request: String, chat: String) = message("""{"t":"in","id":"$request","chat":"$chat","title":"About $chat"}""")
    private fun said() = chats.lines.joinToString(" / ") { (if (it.mine) "me: " else "he: ") + it.text }
    private fun later() = timers.toList().also { timers.clear() }.forEach { it() }

    @Test
    fun `the list, newest first, however it came`() {
        chats.refresh()
        assertNull(chats.rows)
        assertTrue(chats.rowsWait)
        list("a" to 5, "b" to 9)
        assertEquals(listOf("b", "a"), chats.rows!!.map { it.id })
        assertFalse(chats.rowsWait)
        message("""{"t":"chats","list":[{"title":"no id"},7,{"id":"c","title":null}]}""")
        assertEquals(listOf(""), chats.rows!!.map { it.title })
        message("""{"t":"chats"}""")
        assertEquals(0, chats.rows!!.size)
    }

    @Test
    fun `a computer that's too old for it`() {
        chats.refresh()
        assertFalse(chats.rowsSilent)
        later()
        assertTrue(chats.rowsSilent)
        // It was only slow.
        list("a" to 1)
        assertFalse(chats.rowsSilent)
        // An answer that came in time leaves nothing behind, nor does one that was lost with the connection.
        chats.refresh()
        list("a" to 1)
        chats.refresh()
        chats.connected(false)
        later()
        assertFalse(chats.rowsSilent)
        online = false
        chats.refresh()
        later()
        assertFalse(chats.rowsSilent)
    }

    @Test
    fun `what's said goes to the open chat, or the last one, or a new one`() {
        // Over other apps, with nothing known yet: the computer knows which was last.
        assertNull(chats.tag(here = false))
        // On an empty page, what's written begins one.
        assertEquals("new", chats.tag(here = true))
        chats.asked("r1", "hello")
        // Its name isn't known yet, and another new one would be wrong.
        assertNull(chats.tag(here = true))
        placed("r1", "a")
        assertEquals("a", chats.tag(here = false))
        chats.show("b")
        assertEquals("b", chats.tag(here = false))
        chats.begin()
        assertEquals("new", chats.tag(here = false))
        chats.asked("r2", "hi")
        assertNull(chats.tag(here = false))
        chats.forget()
        assertNull(chats.tag(here = false))
    }

    @Test
    fun `he stays where he went while it was on its way`() {
        chats.asked("r1", "hello")
        chats.show("b")
        placed("r1", "a")
        assertEquals("b", chats.open)
        chat("b", "user" to "old")
        chats.answered("r1", "there")
        assertEquals("me: old", said())
        // Nor does a page that was left come back.
        chats.begin()
        chat("b", "user" to "old")
        assertEquals("", said())
        // And what was begun at the computer moves nothing.
        placed("b1", "c")
        assertNull(chats.open)
    }

    @Test
    fun `a conversation, as it's said and as the computer has it`() {
        chats.show("a")
        chat("a", "user" to "one", "george" to "two")
        chats.asked("r1", "")
        assertEquals("me: one / he: two / me: ", said())
        chats.heard("r1", "three")
        placed("r1", "a")
        // Told before it was written down there: it doesn't disappear.
        chat("a", "user" to "one", "george" to "two")
        assertEquals("me: one / he: two / me: three", said())
        chat("a", "user" to "one", "george" to "two", "user" to "three", busy = true)
        assertEquals("me: one / he: two / me: three", said())
        assertTrue(chats.busy && chats.waits)
        sent.clear()
        chats.answered("r1", "four")
        assertEquals("me: one / he: two / me: three / he: four", said())
        assertEquals(listOf("""{"t":"chats"}""", "chat"), listOf(sent[0], JSONObject(sent[1]).getString("t")))
        assertFalse(chats.waits)
    }

    @Test
    fun `an answer that's in no chat stays in sight`() {
        chats.asked("r1", "hello")
        sent.clear()
        chats.answered("r1", "There's no agent there")
        assertEquals("me: hello / he: There's no agent there", said())
        assertEquals(0, sent.size)
    }

    @Test
    fun `nothing is asked for while nobody looks`() {
        watched = false
        chats.connected(true)
        chats.asked("r1", "hello")
        placed("r1", "a")
        chats.answered("r1", "hi")
        assertEquals(0, sent.size)
        // Opening it shows all of it.
        watched = true
        chats.refresh()
        assertEquals(2, sent.size)
    }

    @Test
    fun `stopped, and cut off`() {
        chats.asked("r1", "hello")
        placed("r1", "a")
        chats.stopped()
        assertFalse(chats.waits)
        sent.clear()
        later()
        assertEquals(2, sent.size)
        chats.asked("r2", "again")
        chats.connected(false)
        assertFalse(chats.waits)
        assertEquals("me: hello / me: again", said())
    }

    @Test
    fun `one that's gone`() {
        chats.show("a")
        message("""{"t":"chat","id":"a","gone":true}""")
        assertTrue(chats.gone)
        assertNull(chats.open)
        assertEquals("new", chats.tag(here = false))
        chats.asked("r1", "hello")
        assertFalse(chats.gone)
        assertEquals("me: hello", said())
    }
}
