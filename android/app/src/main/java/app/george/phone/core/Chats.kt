package app.george.phone.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * The chats, which are kept on the computer. Here there's only what it told last, in memory,
 * and which of them what's said next belongs to: the one that's open, or was used last.
 *
 * Used from one thread. `later` calls back on it.
 */
class Chats(
    private val send: (JSONObject) -> Boolean,
    private val later: (Long, () -> Unit) -> Unit,
    /** They're on screen. Otherwise nothing is asked for until they are. */
    private val watched: () -> Boolean,
    private val changed: () -> Unit,
) {
    data class Row(val id: String, val title: String, val at: Long, val busy: Boolean, val last: String)

    /** Something said. `steps`: how many things were done for it. */
    data class Line(val id: String, val mine: Boolean, val text: String, val steps: Int = 0, val error: String = "")

    /** Something asked of the computer, which an old one knows nothing about. */
    private inner class Ask {
        private var count = 0
        var waiting = false
            private set
        var silent = false
            private set

        fun go(message: JSONObject) {
            val mine = ++count
            waiting = send(message)
            if (waiting) later(SILENT_MS) {
                if (mine != count || !waiting) return@later
                waiting = false
                silent = true
                changed()
            }
        }

        fun come() {
            waiting = false
            silent = false
        }

        fun drop() {
            count++
            waiting = false
        }
    }

    private val listing = Ask()
    private val reading = Ask()

    /** Null until the computer has told. */
    var rows: List<Row>? = null
        private set
    val rowsWait get() = listing.waiting
    /** It didn't answer in time: too old for this, most likely. */
    val rowsSilent get() = listing.silent

    /** The open chat. Null while it's a new one, or while only the computer knows which was last. */
    var open: String? = null
        private set
    var title = ""
        private set
    var lines: List<Line> = emptyList()
        private set
    /** At work in the open chat, as the computer told it last. */
    var busy = false
        private set
    /** The open chat isn't there any more. What's said next begins a new one. */
    var gone = false
        private set
    val reads get() = reading.waiting
    val readSilent get() = reading.silent

    /** Pressed "New chat", and nothing was said in it yet. */
    private var fresh = false
    private var started = false
    /** Changes with the chat that's open. */
    private var view = 0

    /** A request on its way: where it was made, and whether the computer said which chat it's in. */
    private class Live(val view: Int, var text: String, var placed: Boolean = false)

    private val live = LinkedHashMap<String, Live>()

    /** Is something that was said in the open chat still without an answer? */
    val waits get() = live.values.any { it.view == view }

    fun refresh() {
        listing.go(JSONObject().put("t", "chats"))
        open?.let(::read)
        changed()
    }

    private fun read(id: String) = reading.go(JSONObject().put("t", "chat").put("id", id))

    fun show(id: String) {
        if (id == open) return refresh()
        leave()
        open = id
        title = rows?.firstOrNull { it.id == id }?.title.orEmpty()
        read(id)
        changed()
    }

    fun begin() {
        leave()
        fresh = true
        changed()
    }

    private fun leave() {
        view++
        reading.drop()
        reading.come()
        open = null
        title = ""
        lines = emptyList()
        busy = false
        gone = false
        fresh = false
        started = false
    }

    /** What goes with a request as its `chat`. `here`: said on George's own screen, where an empty page is a new chat. */
    fun tag(here: Boolean): String? = when {
        open != null -> open
        fresh || here && !started -> "new"
        // It goes on in the one this phone used last, which the computer knows.
        else -> null
    }

    /** It was sent. Of something spoken the words come later. */
    fun asked(request: String, text: String) {
        if (gone) leave()
        fresh = false
        started = true
        live[request] = Live(view, text)
        while (live.size > 20) live.remove(live.keys.first())
        add(Line(request, true, text))
        changed()
    }

    fun heard(request: String, text: String) {
        val it = live[request] ?: return
        it.text = text
        if (it.view != view) return
        lines = lines.map { line -> if (line.id == request) line.copy(text = text) else line }
        changed()
    }

    fun answered(request: String, text: String) {
        val it = live.remove(request)
        if (it != null && it.view == view && text.isNotBlank()) add(Line("a:$request", false, text))
        // Without a chat of its own there's nothing to be had there, and what was said here is all there is.
        if (it?.placed == true && watched()) refresh() else changed()
    }

    /** Everything was stopped: what's still missing an answer won't get one. */
    fun stopped() {
        val placed = live.values.any { it.placed }
        live.clear()
        changed()
        // The computer needs a moment to let go as well.
        if (placed) later(1_500) { if (watched()) refresh() }
    }

    /** The connection came, or went. */
    fun connected(on: Boolean) {
        if (on) return if (watched()) refresh() else Unit
        listing.drop()
        reading.drop()
        live.clear()
        changed()
    }

    fun forget() {
        leave()
        listing.drop()
        listing.come()
        live.clear()
        rows = null
        changed()
    }

    private fun add(line: Line) {
        lines = (lines + line).takeLast(MOST_LINES)
    }

    /** From the computer: `chats`, `chat` or `in`. */
    fun come(message: JSONObject) {
        when (message.optString("t")) {
            "chats" -> {
                listing.come()
                rows = message.optJSONArray("list").objects().mapNotNull { row ->
                    val id = row.optString("id").ifEmpty { return@mapNotNull null }
                    Row(id, row.words("title", 200), row.optLong("at"), row.optBoolean("busy"), row.words("last", 200))
                }.distinctBy { it.id }.sortedByDescending { it.at }.take(MOST_ROWS)
            }
            "chat" -> if (message.optString("id") == open) page(message)
            "in" -> {
                val it = live[message.optString("id")] ?: return
                val chat = message.optString("chat").ifEmpty { return }
                it.placed = true
                // He may have opened another meanwhile, and stays there.
                if (it.view == view) {
                    val came = open != chat
                    open = chat
                    title = message.words("title", 200)
                    // What was said in it before, when it's only known now which it is.
                    if (came && watched()) read(chat)
                }
            }
        }
        changed()
    }

    private fun page(message: JSONObject) {
        reading.come()
        if (message.optBoolean("gone")) {
            leave()
            gone = true
            fresh = true
            return
        }
        title = message.words("title", 200)
        busy = message.optBoolean("busy")
        val told = message.optJSONArray("messages").objects().mapIndexed { i, line ->
            Line(line.optString("id").ifEmpty { "$i" }, line.optString("who") == "user", line.words("text", MOST_WORDS), line.optInt("steps"), line.words("error", 500))
        }.filter { it.text.isNotBlank() || it.error.isNotBlank() || it.steps > 0 }
        // What was said here a moment ago may not be there yet.
        val lately = told.filter { it.mine }.takeLast(live.size.coerceAtLeast(1)).map { it.text.trim() }
        val missing = live.filter { (_, it) -> it.view == view && it.text.trim() !in lately }.map { (id, it) -> Line(id, true, it.text) }
        lines = (told + missing).takeLast(MOST_LINES)
    }

    private fun JSONObject.words(name: String, most: Int) = if (isNull(name)) "" else optString(name).trim().take(most)

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

    companion object {
        const val SILENT_MS = 5_000L
        private const val MOST_ROWS = 100
        private const val MOST_LINES = 80
        private const val MOST_WORDS = 8_000
    }
}
