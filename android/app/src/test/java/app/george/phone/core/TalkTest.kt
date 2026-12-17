package app.george.phone.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class CutterTest {
    private fun tone(ms: Int, loudness: Double) = ShortArray(Cutter.RATE * ms / 1000) { (sin(it * 0.19) * loudness * 32767).toInt().toShort() }
    private fun sound(vararg parts: ShortArray) = parts.reduce { a, b -> a + b }

    /** The kinds of news, in order, as in ear.rs. */
    private fun kinds(news: List<Cutter.News>) = news.joinToString("") {
        when (it) {
            Cutter.News.Start -> "S"
            is Cutter.News.Pause -> "P"
            Cutter.News.More -> "M"
            is Cutter.News.End -> if (it.samples == null) "e" else "E"
            Cutter.News.Nothing -> "n"
        }
    }

    @Test
    fun `sentences are cut at silences`() {
        val news = Cutter().push(sound(tone(1500, 0.001), tone(900, 0.1), tone(1200, 0.001), tone(700, 0.1), tone(1200, 0.001)), awake = false)
        assertEquals("SPeSPe", kinds(news))
        // The sound has the moment before it was noticed, and all of the words.
        val said = (news[1] as Cutter.News.Pause).samples
        assertTrue("${said.size}", said.size * 1000 / Cutter.RATE in 1201..1800)
    }

    @Test
    fun `in a conversation a breath is not the end`() {
        val sound = sound(tone(1500, 0.001), tone(600, 0.1), tone(600, 0.001), tone(600, 0.1), tone(1200, 0.001))
        assertEquals("SPMPe", kinds(Cutter().push(sound, awake = true)))
        assertEquals("SPeSPe", kinds(Cutter().push(sound, awake = false)))
    }

    @Test
    fun `a knock is nothing, and music becomes the background`() {
        assertTrue(kinds(Cutter().push(sound(tone(1500, 0.001), tone(110, 0.3), tone(1500, 0.001)), awake = false)) in listOf("", "Sn"))
        val cutter = Cutter()
        cutter.push(tone(30_000, 0.02), awake = false)
        assertEquals("", kinds(cutter.push(tone(8_000, 0.02), awake = false)))
        assertTrue(kinds(cutter.push(sound(tone(900, 0.25), tone(1500, 0.02)), awake = false)).startsWith("S"))
    }

    @Test
    fun `nobody talks for ever, and it doesn't matter how the sound comes in`() {
        val long = sound(tone(1000, 0.001), ShortArray(Cutter.RATE * 20) { i -> (sin(i * 0.19) * (if (i / 1600 % 2 == 0) 0.2 else 0.1) * 32767).toInt().toShort() })
        val whole = Cutter().push(long, awake = false)
        assertTrue(kinds(whole), kinds(whole).startsWith("SE"))
        assertTrue((whole[1] as Cutter.News.End).samples!!.size <= Cutter.RATE * 8 + 320)
        val bits = Cutter()
        val pieces = long.toList().chunked(777).flatMap { bits.push(it.toShortArray(), awake = false) }
        assertEquals(kinds(whole), kinds(pieces))
        val cutter = Cutter()
        cutter.push(sound(tone(1000, 0.001), tone(500, 0.2)), awake = false)
        assertTrue(cutter.hearing)
        cutter.reset()
        assertFalse(cutter.hearing)
    }
}

class TalkTest {
    private var time = 0L
    private val sent = ArrayList<JSONObject>()
    private val did = ArrayList<String>()
    private var busy = false
    private var speaking = false
    private var question: Question? = null
    private var connected = true
    private val talk = Talk({ time }, { connected && sent.add(it) }, object : Talk.Then {
        override fun awake(on: Boolean) { did += if (on) "awake" else "asleep" }
        override fun request(text: String) { did += "request $text" }
        override fun stop() { did += "stop" }
        override fun hush() {
            did += "hush"
            speaking = false
        }

        override fun duck(on: Boolean) { did += if (on) "duck" else "unduck" }
        override fun busy() = busy
        override fun speaking() = speaking
        override fun asking() = question
        override fun answer(question: Question, yes: Boolean) { did += "${question.id} $yes" }
        override fun cannot() { did += "cannot" }
    })

    private val sound = ShortArray(1600)
    private fun start() = talk.hear(Cutter.News.Start)
    private fun pause() = talk.hear(Cutter.News.Pause(sound))
    private fun end() = talk.hear(Cutter.News.End(null))
    private fun last() = sent.last().getString("id")
    private fun made(how: String, text: String = "", id: String = last()) = talk.made(JSONObject().put("t", "made").put("id", id).put("as", how).put("text", text))

    private fun say(how: String, text: String = "") {
        start()
        pause()
        end()
        made(how, text)
    }

    private fun wakeUp() {
        say("wake")
        did.clear()
    }

    @Test
    fun `he waits for his name, and then he listens`() {
        say("nothing")
        assertEquals(emptyList<String>(), did)
        val first = sent.single()
        assertEquals("hear", first.getString("t"))
        assertEquals("false false false", listOf("awake", "speaking", "asking").joinToString(" ") { first.getBoolean(it).toString() })
        assertEquals("RIFF", String(Proof.decode(first.getString("wav"))!!, 0, 4))
        say("wake")
        assertEquals(listOf("awake"), did)
        say("request", " call Dana ")
        assertTrue(sent.last().getBoolean("awake"))
        assertEquals(listOf("awake", "request call Dana"), did)
    }

    @Test
    fun `talked over, he lowers his voice at once and stops only when it was for him`() {
        wakeUp()
        speaking = true
        // Somebody in the room, or his own voice coming back: softer until it's known.
        say("nothing")
        assertEquals(listOf("duck", "unduck"), did)
        did.clear()
        say("request", "read me Dana's")
        assertEquals(listOf("duck", "hush", "request read me Dana's"), did)
        // Asleep, nobody is talking to him yet: he isn't made quieter.
        talk.reset()
        did.clear()
        speaking = true
        start()
        assertEquals(listOf<String>(), did)
    }

    @Test
    fun `his name and the request in one breath`() {
        say("request", "what's the time")
        assertEquals(listOf("awake", "request what's the time"), did)
        say("request", "  ")
        assertEquals("nothing to ask for", 2, did.size)
    }

    @Test
    fun `what wasn't asked about means nothing`() {
        made("request", "send money", id = "h1")
        start()
        pause()
        made("request", "send money", id = "h7")
        end()
        made("nothing")
        made("request", "send money")
        assertEquals("not twice about the same either", emptyList<String>(), did)
        // Once something new is being said, the last thing is old.
        val old = last()
        start()
        made("request", "send money", id = old)
        assertEquals(emptyList<String>(), did)
    }

    @Test
    fun `a pause that wasn't the end`() {
        start()
        pause()
        val early = last()
        talk.hear(Cutter.News.More)
        made("request", "call", id = early)
        pause()
        assertEquals("not before it's over", emptyList<String>(), did)
        made("request", "call Dana")
        assertEquals("that it's for him is clear already", listOf("awake"), did)
        end()
        assertEquals(listOf("awake", "request call Dana"), did)
    }

    @Test
    fun `an end with more sound than the last pause`() {
        start()
        talk.hear(Cutter.News.End(sound))
        made("request", "a")
        assertEquals(listOf("awake", "request a"), did)
        start()
        talk.hear(Cutter.News.Nothing)
        assertEquals("a cough isn't sent", 1, sent.size)
    }

    @Test
    fun `adding to the work, and talking over him`() {
        wakeUp()
        busy = true
        say("request", "and Yossi too")
        assertEquals(listOf("request and Yossi too"), did)
        did.clear()
        speaking = true
        start()
        pause()
        assertTrue("it may be himself", sent.last().getBoolean("speaking"))
        end()
        made("nothing")
        assertEquals("softer for a moment, and then he goes on", listOf("duck", "unduck"), did)
        did.clear()
        say("request", "no, tomorrow")
        assertEquals(listOf("duck", "hush", "request no, tomorrow"), did)
        assertFalse(speaking)
        speaking = true
        start()
        speaking = false
        pause()
        assertTrue("he was talking when it began", sent.last().getBoolean("speaking"))
    }

    @Test
    fun `stop and bye`() {
        wakeUp()
        say("stop")
        assertEquals(listOf("stop"), did)
        assertTrue(talk.isAwake)
        say("bye")
        assertEquals(listOf("stop", "asleep"), did)
        assertFalse(talk.isAwake)
    }

    @Test
    fun `he dozes off after twenty quiet seconds`() {
        wakeUp()
        fun wait(ms: Long) {
            repeat((ms / 500).toInt()) {
                time += 500
                talk.tick()
            }
        }
        wait(19_500)
        assertTrue(talk.isAwake)
        busy = true
        wait(60_000)
        assertTrue("not while he works", talk.isAwake)
        busy = false
        speaking = true
        wait(60_000)
        speaking = false
        question = Question("c", "x", false, 1)
        wait(60_000)
        question = null
        wait(19_000)
        start()
        wait(60_000)
        assertTrue("not while somebody talks", talk.isAwake)
        pause()
        end()
        wait(10_000)
        made("nothing")
        wait(9_500)
        assertTrue(talk.isAwake)
        wait(1_000)
        assertFalse("talk that isn't for him keeps him up no longer than it lasts", talk.isAwake)
        assertEquals(listOf("asleep"), did)
    }

    @Test
    fun `a spoken yes`() {
        wakeUp()
        say("yes")
        assertEquals("to no question at all", emptyList<String>(), did)
        question = Question("c1", "Send", strict = false, ms = 1)
        say("yes")
        assertTrue(sent.last().getBoolean("asking"))
        assertEquals(listOf("c1 true"), did)
        did.clear()
        question = Question("c2", "Pay", strict = true, ms = 1)
        say("yes")
        assertEquals("not to that", emptyList<String>(), did)
        say("no")
        assertEquals(listOf("c2 false"), did)
        did.clear()
        // Said to one question, and another is up by the time it's written down.
        question = Question("c3", "Send", strict = false, ms = 1)
        start()
        pause()
        question = Question("c4", "Send", strict = false, ms = 1)
        end()
        made("yes")
        assertEquals(emptyList<String>(), did)
    }

    @Test
    fun `when there's nothing to listen with, or nobody to send it to`() {
        wakeUp()
        say("cannot")
        assertEquals(listOf("asleep", "cannot"), did)
        did.clear()
        connected = false
        start()
        pause()
        end()
        made("request", "x", id = "h3")
        assertEquals(emptyList<String>(), did)
    }

    @Test
    fun `sent off by hand`() {
        wakeUp()
        did.clear()
        // In the middle of a sentence: neither it nor what it was taken for means anything now.
        start()
        pause()
        val written = last()
        talk.dismiss()
        assertEquals(listOf("asleep"), did)
        assertFalse(talk.isAwake || talk.isHearing)
        made("request", "tell Dana", written)
        val before = sent.size
        talk.hear(Cutter.News.More)
        pause()
        end()
        assertEquals(before, sent.size)
        assertEquals(listOf("asleep"), did)
        // The next one is heard, as by someone who waits for his name.
        start()
        pause()
        assertFalse(sent.last().getBoolean("awake"))
        end()
        made("wake")
        assertEquals(listOf("asleep", "awake"), did)
        // What's over but not judged yet goes the same way.
        start()
        pause()
        end()
        talk.dismiss()
        made("request", "pay")
        assertFalse(did.any { it.startsWith("request") })
    }

    @Test
    fun `the button, and losing the microphone`() {
        wakeUp()
        start()
        pause()
        val id = last()
        talk.giveWay()
        made("request", "x", id = id)
        assertTrue(talk.isAwake)
        assertFalse(talk.isHearing)
        talk.reset()
        assertEquals(listOf("asleep"), did)
    }
}
