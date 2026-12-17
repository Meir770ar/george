package app.george.phone.core

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.PrintWriter
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The app's real connection, handshake and rules against tools/fake_mac.py, over a real socket. */
class FakeMacTest {
    private lateinit var process: Process
    private lateinit var type: PrintWriter
    private val said = LinkedBlockingQueue<JSONObject>()

    private val loop = Executors.newSingleThreadScheduledExecutor()
    private val worker = Executors.newSingleThreadExecutor()
    private val states = LinkedBlockingQueue<Connection>()
    private val seen = LinkedBlockingQueue<String>()
    private val device = FakeDevice()
    private val gate = Gate { System.nanoTime() / 1_000_000 }
    private val store = object : PairingStore {
        @Volatile
        var saved: Pairing? = null
        override fun load() = saved
        override fun save(pairing: Pairing) {
            saved = pairing
        }

        override fun forget() {
            saved = null
            always = false
        }

        @Volatile
        override var always = false
    }
    private val questions = object : Confirmations.Screen {
        @Volatile
        var up: Question? = null
        override fun show(question: Question) {
            up = question
            seen += "question ${question.what}"
        }

        override fun hide(id: String) {
            up = null
        }

        override fun inSight(id: String) = up?.id == id
    }
    /** The question about something begun at the Mac, and whether it can be seen. */
    private val guests = object : Guests.Screen {
        @Volatile
        var up: Guest? = null
        @Volatile
        var visible = true
        override fun ask(guest: Guest) {
            up = guest
            seen += "may it ${guest.text}"
        }

        override fun knock(guest: Guest) {
            seen += "knock ${guest.text}"
        }

        override fun hide(id: String) {
            up = null
            seen += "gone $id"
        }

        override fun inSight(id: String) = visible && up?.id == id
    }
    private val chats = LinkedBlockingQueue<JSONObject>()
    private val face = object : Face {
        override fun connection(state: Connection) {
            states += state
        }

        override fun heard(request: String, text: String) {
            seen += "heard $text"
        }

        override fun phase(phase: Phase, text: String) {
            seen += "$phase $text".trim()
        }

        override fun answer(request: String, text: String, wav: ByteArray?) {
            seen += "answer $text ${wav?.size}"
        }

        override fun chats(message: JSONObject) {
            chats += message
        }

        override fun newest(message: JSONObject) {
            seen += "newest ${message.getInt("code")}"
        }

        override fun quiet() {
            seen += "quiet"
        }
    }
    /** What a look around the local network comes up with. */
    private val nearby = java.util.concurrent.CopyOnWriteArrayList<Spot>()
    private val looks = LinkedBlockingQueue<String>()
    private val assistant = Assistant(
        gate, store, HostPolicy(loopback = true), loop, worker, device, questions, guests, face, { say, detail -> "$say $detail".trim() },
        Backoff(first = 50, most = 200), leastMs = 50, guestMs = 1_200, guestLeastMs = 40, finder = object : Finder {
            override fun start(found: (Spot) -> Unit) {
                looks += "start"
                nearby.forEach(found)
            }

            override fun stop() {
                looks += "stop"
            }
        },
    )

    @Before
    fun start() {
        process = ProcessBuilder("python3", System.getProperty("george.fakeMac"), "--json", "--port", "0").redirectError(ProcessBuilder.Redirect.INHERIT).start()
        type = PrintWriter(process.outputStream, true)
        thread(isDaemon = true) { process.inputStream.bufferedReader().forEachLine { said += JSONObject(it) } }
    }

    @After
    fun end() {
        assistant.client.stop()
        process.destroy()
        loop.shutdown()
        worker.shutdown()
    }

    private fun event(name: String): JSONObject {
        while (true) {
            val next = said.poll(10, TimeUnit.SECONDS) ?: throw AssertionError("the fake Mac never said $name")
            if (next.getString("event") == name) return next
        }
    }

    /** The next message from the phone of this type. */
    private fun heard(t: String): JSONObject {
        while (true) {
            val message = event("heard").getJSONObject("message")
            if (message.getString("t") == t) return message
        }
    }

    private inline fun <reified T : Connection> state(): T {
        while (true) {
            val next = states.poll(10, TimeUnit.SECONDS) ?: throw AssertionError("never ${T::class.simpleName}")
            if (next is T) return next
        }
    }

    private fun shows(what: String) {
        while (true) {
            val next = seen.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("never showed $what")
            if (next == what) return
        }
    }

    private fun pair(invitation: Invitation): Paired {
        val answer = LinkedBlockingQueue<Paired>()
        assistant.client.pair(invitation, "Test phone") { answer += it }
        return answer.poll(10, TimeUnit.SECONDS) ?: throw AssertionError("no answer to pairing")
    }

    private fun invited() = Invitation.parse(event("code").getString("link"), HostPolicy(loopback = true))!!

    private fun paired() {
        assistant.client.start()
        assertEquals(Paired.Yes, pair(invited()))
        assertEquals("Test phone", event("paired").getString("name"))
        assertEquals(Connection.Ready("Fake Mac"), state<Connection.Ready>())
        event("ready")
    }

    private fun command(json: String): JSONObject {
        type.println(json)
        return heard("result")
    }

    @Test
    fun `pairing with the code, once`() {
        assistant.client.start()
        val invitation = invited()
        val wrong = invitation.copy(code = if (invitation.code[0] == '0') "1" + invitation.code.drop(1) else "0" + invitation.code.drop(1))
        assertEquals(Paired.No(Trouble.NOT_OUR_MAC), pair(wrong))
        assertNull(store.saved)
        assertEquals(Paired.Yes, pair(invitation))
        assertEquals(32, store.saved!!.key.size)
        state<Connection.Ready>()
        assertEquals("the Mac sees its own address", "127.0.0.1:${invitation.port}", event("ready").getString("host"))
        assertEquals("a used code is no good", Paired.No(Trouble.REFUSED), pair(invitation))
        assertNotNull("and the old pairing still stands", store.saved)
        state<Connection.Ready>()
    }

    @Test
    fun `coming back by itself, proving it again`() {
        paired()
        repeat(2) {
            type.println("/drop")
            event("gone")
            assertEquals(Trouble.UNREACHABLE, state<Connection.Waiting>().why)
            state<Connection.Ready>()
            event("ready")
        }
        // And once more from what was saved, as after a restart.
        assistant.client.stop()
        event("gone")
        assistant.client.start()
        state<Connection.Ready>()
        event("ready")
    }

    @Test
    fun `a Mac that can't prove itself gets nothing`() {
        paired()
        type.println("/wrong on")
        event("wrong")
        type.println("/drop")
        event("gone")
        while (state<Connection.Waiting>().why != Trouble.NOT_OUR_MAC) Unit
        assertNotNull(store.saved)
        assertNull(assistant.say("hello", Target.PHONE))
        type.println("/wrong off")
        state<Connection.Ready>()
        for (event in said) assertFalse("no proof was sent", event.getString("event") == "bad_proof")
    }

    @Test
    fun `unpaired`() {
        paired()
        type.println("/unpair")
        state<Connection.Unpaired>()
        assertNull(store.saved)
    }

    @Test
    fun `a stranger saying unpaired doesn't make it forget`() {
        paired()
        type.println("/forget")
        type.println("/drop")
        while (state<Connection.Waiting>().why != Trouble.NOT_KNOWN_THERE) Unit
        assertNotNull(store.saved)
    }

    @Test
    fun `no request, no commands - then a whole one`() {
        paired()
        val early = command("""{"t":"do","id":1,"cmd":"look"}""")
        assertFalse(early.getBoolean("ok"))
        assertEquals("stopped", early.getString("error"))

        assertNotNull(assistant.say("tell Dana hi", Target.PHONE))
        val request = heard("say")
        assertEquals("tell Dana hi phone", request.getString("text") + " " + request.getString("target"))
        shows("THINKING")
        type.println("""{"t":"status","phase":"working","text":"Opening WhatsApp"}""")
        shows("WORKING Opening WhatsApp")

        val look = command("""{"t":"do","id":2,"cmd":"look","width":720}""")
        assertEquals(2, look.getInt("id"))
        assertEquals("3 bytes", look.getString("jpeg"))
        assertEquals("WhatsApp", command("open name=WhatsApp").getString("app"))

        device.shown = listOf(FakeWindow(FakeNode(children = listOf(button("Send"))), "com.whatsapp", "WhatsApp"))
        val tap = """{"t":"do","id":4,"cmd":"tap","x":10,"y":10,"approved":true}"""
        val no = command(tap)
        assertEquals("needs_yes Send", no.getString("error") + " " + no.getString("label"))

        // Strict: silence is a no.
        type.println("""{"t":"confirm","id":"c1","what":"Pay","strict":true,"ms":60}""")
        val silence = heard("confirm_answer")
        assertEquals("c1 false", silence.getString("id") + " " + silence.getBoolean("yes"))
        assertEquals("needs_yes", command(tap).getString("error"))

        // Not strict: silence is a yes, good for one press.
        type.println("""{"t":"confirm","id":"c2","what":"Send hi to Dana","strict":false,"ms":60}""")
        assertTrue(heard("confirm_answer").getBoolean("yes"))
        assertTrue(command(tap).getBoolean("ok"))
        assertEquals("needs_yes", command(tap).getString("error"))

        type.println("""{"t":"answer","id":"${request.getString("id")}","text":"Done","wav":"AAAA"}""")
        shows("IDLE")
        shows("answer Done 3")
    }

    @Test
    fun `chats are told of, and a request says which it is for`() {
        paired()
        val told = Chats({ assistant.client.send(it) }, { _, _ -> }, { true }, {})
        fun come() = chats.poll(5, TimeUnit.SECONDS)!!.also(told::come).getString("t")
        type.println("/chats on")
        told.refresh()
        assertEquals("chats", come())
        assertEquals("c1 c2 c3 c4 c5", told.rows!!.joinToString(" ") { it.id })
        told.show("c2")
        assertEquals("chat", come())
        assertEquals("Find yesterday’s presentation", told.lines.first().text)

        // It goes on in the open one, and a new one is made by asking for it.
        fun ask(words: String): String {
            val id = assistant.say(words, Target.MAC, told.tag(here = false))!!
            told.asked(id, words)
            heard("say").let { assertEquals(words, it.getString("text")) }
            assertEquals("in", come())
            return id
        }
        ask("open it")
        assertEquals("c2", told.open)
        told.begin()
        val id = ask("what's the time")
        // Now that it has a name, all of it is asked for.
        assertEquals("chat", come())
        assertTrue(told.open !in listOf("c2", null))
        type.println("""{"t":"answer","id":"$id","text":"Noon"}""")
        shows("answer Noon null")
        told.answered(id, "Noon")
        assertEquals("chats", come())
        assertEquals("chat", come())
        assertEquals(listOf("what's the time", "Noon"), told.lines.map { it.text })
    }

    @Test
    fun `the newest version comes through`() {
        paired()
        type.println("""{"t":"newest","name":"0.6.0","code":7,"url":"https://github.com/yoni2528/george/releases/latest"}""")
        shows("newest 7")
    }

    @Test
    fun `speech goes out whole`() {
        paired()
        assertNotNull(assistant.audio(Wav.of(ByteArray(Wav.MOST_BYTES)), Target.MAC))
        val audio = heard("audio")
        assertEquals("${Wav.MOST_BYTES + 44} bytes mac", audio.getString("wav") + " " + audio.getString("target"))
        type.println("""{"t":"heard","id":"${audio.getString("id")}","text":"מה השעה"}""")
        shows("heard מה השעה")
        assertEquals("a request for the Mac doesn't open the phone", "stopped", command("look").getString("error"))
    }

    @Test
    fun `stop and touch`() {
        paired()
        assistant.say("scroll", Target.PHONE)
        heard("say")
        val held = java.util.concurrent.CountDownLatch(1)
        val started = java.util.concurrent.CountDownLatch(1)
        device.during = {
            started.countDown()
            held.await()
        }
        type.println("""{"t":"do","id":1,"cmd":"swipe","x1":5,"y1":900,"x2":5,"y2":100}""")
        type.println("""{"t":"do","id":2,"cmd":"look"}""")
        assertTrue(started.await(5, TimeUnit.SECONDS))
        Thread.sleep(200)
        assistant.stop()
        held.countDown()
        heard("stop")
        // The second was already here and waiting its turn.
        while (true) {
            val result = heard("result")
            if (result.getInt("id") != 2) continue
            assertEquals("stopped", result.getString("error"))
            break
        }
        assertEquals("stopped", command("look").getString("error"))
        type.println("""{"t":"answer","id":"late","text":"late"}""")

        device.during = {}
        assistant.say("again", Target.PHONE)
        heard("say")
        assertTrue(command("look").getBoolean("ok"))
        // All of that can fit in the millisecond of the request, whose own finger doesn't count.
        Thread.sleep(5)
        assistant.touched()
        heard("touched")
        assertEquals("touched", command("look").getString("error"))
        Thread.sleep(1_100)
        assertTrue(command("look").getBoolean("ok"))
        if (seen.any { it.startsWith("answer late") }) fail("an answer from before the stop was shown")
    }

    @Test
    fun `commands that say which request they're for`() {
        paired()
        assistant.say("first", Target.PHONE)
        val first = heard("say").getString("id")
        fun look(request: String) = command(JSONObject().put("t", "do").put("cmd", "look").put("req", request).toString())
        assertTrue(look(first).getBoolean("ok"))
        assertTrue("a null is the same as nothing", command("""{"t":"do","cmd":"look","req":null}""").getBoolean("ok"))
        assistant.stop()
        assistant.say("second", Target.PHONE)
        val second = heard("say").getString("id")
        // What was on its way when the user stopped comes after the new request was made.
        assertEquals("stopped", look(first).getString("error"))
        assertTrue(look(second).getBoolean("ok"))
        // The fake Mac fills in the last request it heard.
        type.println("/req on")
        event("req")
        assertTrue(command("look").getBoolean("ok"))
        assistant.say("for the Mac", Target.MAC)
        val third = heard("say").getString("id")
        assertEquals("stopped", look(third).getString("error"))
    }

    @Test
    fun `losing the Mac closes the phone`() {
        paired()
        assistant.say("go", Target.PHONE)
        heard("say")
        assertTrue(gate.open())
        type.println("/drop")
        state<Connection.Waiting>()
        assertFalse(gate.open())
    }

    @Test
    fun `other addresses are refused`() {
        assertTrue(pair(Invitation(listOf("127.0.0.1", "8.8.8.8"), 7430, "ABCD2345EFGH6789")) is Paired.No)
        store.saved = Pairing(listOf("8.8.8.8"), 7430, "x", ByteArray(32))
        assistant.client.start()
        state<Connection.Unpaired>()
    }

    private val here = "127.0.0.1"

    private fun saved() = store.saved!!

    /** As if it had been saved with other addresses. */
    private fun saveWith(vararg hosts: String, port: Int = saved().port) {
        store.saved = Pairing(hosts.toList(), port, saved().device, saved().key)
    }

    private fun comeBack() {
        assistant.client.start()
        state<Connection.Ready>()
        event("ready")
    }

    private fun goAway() {
        assistant.client.stop()
        event("gone")
        states.clear()
    }

    @Test
    fun `the addresses the Mac gives are kept, the one that works first`() {
        paired()
        goAway()
        type.println("/hosts 192.168.1.20,8.8.8.8,evil.com,100.64.0.9,$here")
        event("hosts")
        comeBack()
        assertEquals("none that aren't allowed", listOf(here, "192.168.1.20", "100.64.0.9"), saved().hosts)
        goAway()
        type.println("/hosts 10.0.0.7")
        event("hosts")
        comeBack()
        assertEquals("the old ones are forgotten", listOf(here, "10.0.0.7"), saved().hosts)
    }

    @Test
    fun `the next address is tried when one doesn't answer`() {
        paired()
        goAway()
        val key = saved().key
        // Nobody is at the first two.
        saveWith("127.0.0.2", "127.0.0.3", here)
        val began = System.nanoTime()
        comeBack()
        val took = (System.nanoTime() - began) / 1_000_000
        assertTrue("about 3 s each at most, not $took ms", took < 8_000)
        assertEquals(here, saved().hosts.first())
        assertTrue(key.contentEquals(saved().key))
        assertTrue("no need to look around", looks.isEmpty())
    }

    @Test
    fun `pairing over the second address`() {
        assistant.client.start()
        val invitation = invited()
        assertEquals(Paired.Yes, pair(invitation.copy(hosts = listOf("127.0.0.2", here))))
        assertEquals(listOf(here, "127.0.0.2"), saved().hosts)
        state<Connection.Ready>()
    }

    @Test
    fun `found on the network after it moved, among others' Macs`() {
        // Somebody else's George, who's never heard of this phone, and one that lies.
        val stranger = ProcessBuilder("python3", System.getProperty("george.fakeMac"), "--json", "--port", "0").start()
        try {
            val others = stranger.inputStream.bufferedReader()
            val theirs = JSONObject(others.readLine()).getString("link").substringAfter("port=").substringBefore('&').toInt()
            paired()
            goAway()
            val port = saved().port
            // It was at another port, where nobody is now.
            saveWith(here, port = 1)
            nearby += listOf(Spot("8.8.8.8", port), Spot(here, 0), Spot(here, theirs), Spot(here, 1), Spot(here, port))
            comeBack()
            assertEquals("start", looks.poll())
            assertEquals("and it stops looking", "stop", looks.poll(2, TimeUnit.SECONDS))
            assertEquals("the real one was there as well", "unknown", JSONObject(others.readLine()).getString("event"))
            assertEquals(port, saved().port)
            assertEquals(here, saved().hosts.first())
        } finally {
            stranger.destroy()
        }
    }

    @Test
    fun `a found Mac that isn't ours changes nothing and isn't mentioned`() {
        paired()
        goAway()
        val port = saved().port
        type.println("/forget")
        saveWith(here, port = 1)
        val before = saved()
        nearby += Spot(here, port)
        assistant.client.start()
        assertEquals(Trouble.UNREACHABLE, state<Connection.Waiting>().why)
        event("unknown")
        assertTrue("the very same pairing", before === saved())
    }

    /** It comes back after each of these, on a connection of its own. */
    private fun ends(what: String) {
        paired()
        type.println(what)
        state<Connection.Waiting>()
        event("gone")
        assertEquals(Connection.Ready("Fake Mac"), state<Connection.Ready>())
        event("ready")
    }

    @Test
    fun `a message in clear ends the connection, and does nothing`() {
        ends("""/clear {"t":"unpaired"}""")
        assertNotNull(store.saved)
    }

    @Test
    fun `a message sent again ends the connection`() = ends("/again")

    @Test
    fun `many threads at once, and all of it opens in order`() {
        paired()
        val each = 60
        val all = List(6) { who ->
            thread { repeat(each) { assertTrue(assistant.client.send(JSONObject().put("t", "note").put("n", "$who-$it").put("pad", "x".repeat(it * 97 % 5_000)))) } }
        }
        all.forEach(Thread::join)
        val came = List(6 * each) { heard("note").getString("n") }
        for (who in 0 until 6) assertEquals(List(each) { "$who-$it" }, came.filter { it.startsWith("$who-") })
    }

    @Test
    fun `too much for one message isn't sent, and spoils nothing`() {
        paired()
        assertFalse(assistant.client.send(JSONObject().put("t", "note").put("pad", "x".repeat(BIGGEST_FRAME))))
        assertTrue(assistant.client.send(JSONObject().put("t", "note").put("n", "after")))
        assertEquals("after", heard("note").getString("n"))
    }

    @Test
    fun `when its network goes, it looks for the Mac at once`() {
        paired()
        assistant.say("go", Target.PHONE)
        heard("say")
        assistant.client.networkLost(tailnet = true)
        assistant.client.networkAvailable()
        assertTrue("the tailnet isn't what it's using", command("look").getBoolean("ok"))
        assistant.client.networkLost(tailnet = false)
        state<Connection.Connecting>()
        state<Connection.Ready>()
        assertFalse("and what it was allowed is over", gate.open())
    }

    @Test
    fun `someone who takes the connection and says nothing isn't the same as nobody`() {
        java.net.ServerSocket(0, 8, java.net.InetAddress.getByName(here)).use { mute ->
            assistant.client.start()
            assertEquals(Paired.No(Trouble.SILENT), pair(Invitation(listOf(here), mute.localPort, "ABCD2345EFGH6789")))
        }
        assertEquals(Paired.No(Trouble.UNREACHABLE), pair(Invitation(listOf(here), 1, "ABCD2345EFGH6789")))
    }

    @Test
    fun `changing one's mind while pairing`() {
        java.net.ServerSocket(0, 8, java.net.InetAddress.getByName(here)).use { mute ->
            assistant.client.start()
            state<Connection.Unpaired>()
            val answer = LinkedBlockingQueue<Paired>()
            assistant.client.pair(Invitation(listOf(here), mute.localPort, "ABCD2345EFGH6789"), "x") { answer += it }
            state<Connection.Connecting>()
            assistant.client.cancelPairing()
            state<Connection.Unpaired>()
            assertNull("nobody is told", answer.poll(300, TimeUnit.MILLISECONDS))
        }
        assertEquals("and it still can", Paired.Yes, pair(invited()))
    }

    // Begun at the Mac

    private fun begin(id: String, text: String = "open the calendar") = type.println(JSONObject().put("t", "begin").put("id", id).put("text", text).toString())

    /** What the phone says about it: "waiting allow", "ok", or why not. */
    private fun begun(id: String): String {
        val said = heard("begun")
        assertEquals(id, said.getString("id"))
        if (said.has("waiting")) return "waiting " + said.getString("waiting")
        if (said.getBoolean("ok")) return "ok"
        assertTrue("in words too", said.getString("say").isNotEmpty())
        return said.getString("why")
    }

    private fun look(request: String) = command("""{"t":"do","cmd":"look","req":"$request"}""")

    private fun allow(id: String, how: Welcome = Welcome.ONCE) {
        Thread.sleep(60)
        assistant.guests.press(id, how)
    }

    @Test
    fun `nothing is done for the Mac's own request before the user allows it`() {
        paired()
        begin("b1")
        assertEquals("waiting allow", begun("b1"))
        shows("may it open the calendar")
        assertEquals("stopped", look("b1").getString("error"))
        assertEquals("stopped", command("look").getString("error"))
        assertFalse(gate.open())
        allow("b1")
        assertEquals("ok", begun("b1"))
        assertTrue(look("b1").getBoolean("ok"))
        type.println("""{"t":"status","phase":"working","text":"Opening it"}""")
        shows("WORKING Opening it")
        // It asks here before a press that can't be taken back, as ever.
        device.shown = listOf(FakeWindow(FakeNode(children = listOf(button("Send"))), "com.whatsapp", "WhatsApp"))
        assertEquals("needs_yes", command("""{"t":"do","cmd":"tap","x":10,"y":10,"approved":true,"req":"b1"}""").getString("error"))
        type.println("""{"t":"done","id":"b1"}""")
        shows("IDLE")
        assertEquals("once is for this only", "stopped", command("look").getString("error"))
        assertEquals("stopped", look("b1").getString("error"))
        assertFalse(gate.open())
        assertTrue("and nothing is shown or said", seen.none { it.startsWith("answer") })
    }

    @Test
    fun `a no, and nothing at all`() {
        paired()
        begin("b1")
        begun("b1")
        assistant.guests.press("b1", Welcome.NO)
        assertEquals("refused", begun("b1"))
        begin("b2")
        assertEquals("waiting allow", begun("b2"))
        assertEquals("time ran out", "refused", begun("b2"))
        allow("b2")
        assertEquals("a yes that's too late", "stopped", look("b2").getString("error"))
        assertFalse(store.always)
    }

    @Test
    fun `a yes counts only for what could be seen`() {
        paired()
        guests.visible = false
        begin("b1")
        begun("b1")
        allow("b1", Welcome.ALWAYS)
        assertFalse(gate.open())
        assertFalse(store.always)
        guests.visible = true
        begin("b1")
        assertEquals("asked again about the same one, it's still waiting", "waiting allow", begun("b1"))
        allow("b1")
        assertEquals("ok", begun("b1"))
    }

    @Test
    fun `a yes right as it appears is a finger that was on its way elsewhere`() {
        paired()
        begin("b1")
        shows("may it open the calendar")
        assistant.guests.press("b1", Welcome.ONCE)
        assertFalse(gate.open())
    }

    @Test
    fun `given up while it waits`() {
        paired()
        begin("b1")
        begun("b1")
        type.println("""{"t":"done","id":"b1"}""")
        shows("gone b1")
        allow("b1")
        assertFalse(gate.open())
        // A done that overtook its begin.
        type.println("""{"t":"done","id":"b2"}""")
        begin("b2")
        assertEquals("refused", begun("b2"))
        // Neither is held against the next.
        begin("b3")
        assertEquals("waiting allow", begun("b3"))
    }

    @Test
    fun `the same id opens nothing twice`() {
        paired()
        begin("b1")
        begun("b1")
        allow("b1")
        assertEquals("ok", begun("b1"))
        begin("b1", "something else")
        assertEquals("while it runs, it's the same one", "ok", begun("b1"))
        type.println("""{"t":"done","id":"b1"}""")
        begin("b1")
        assertEquals("refused", begun("b1"))
        assertEquals("stopped", look("b1").getString("error"))
        // Not with an "always" either.
        store.always = true
        begin("b1")
        assertEquals("refused", begun("b1"))
        begin("")
        begin("b2")
        assertEquals("ok", begun("b2"))
    }

    @Test
    fun `a stop, while it waits and while it runs`() {
        paired()
        begin("b1")
        begun("b1")
        assistant.stop()
        assertEquals("refused", begun("b1"))
        begin("b2")
        begun("b2")
        allow("b2")
        assertEquals("ok", begun("b2"))
        assertTrue(look("b2").getBoolean("ok"))
        assistant.stop()
        heard("stop")
        assertEquals("stopped", look("b2").getString("error"))
        begin("b2")
        assertEquals("refused", begun("b2"))
    }

    @Test
    fun `what the user asks for here goes first`() {
        paired()
        // Over one that waits.
        begin("b1")
        begun("b1")
        assistant.say("mine", Target.PHONE)
        assertEquals("busy", begun("b1"))
        val mine = heard("say").getString("id")
        begin("b2")
        assertEquals("while that's being worked on", "busy", begun("b2"))
        type.println("""{"t":"answer","id":"$mine","text":"Done"}""")
        shows("answer Done null")
        // Over one that runs.
        begin("b3")
        begun("b3")
        allow("b3")
        assertEquals("ok", begun("b3"))
        assistant.say("mine too", Target.PHONE)
        val again = heard("say").getString("id")
        assertEquals("stopped", look("b3").getString("error"))
        assertTrue(look(again).getBoolean("ok"))
        type.println("""{"t":"done","id":"b3"}""")
        assertTrue("which its end doesn't touch", look(again).getBoolean("ok"))
        // One for the Mac takes the phone away from it just the same.
        type.println("""{"t":"answer","id":"$again","text":"Done"}""")
        shows("answer Done null")
        begin("b4")
        begun("b4")
        allow("b4")
        assertEquals("ok", begun("b4"))
        assistant.say("on the Mac", Target.MAC)
        heard("say")
        assertEquals("stopped", look("b4").getString("error"))
        assertEquals("stopped", command("look").getString("error"))
    }

    @Test
    fun `always, until it's unpaired`() {
        paired()
        type.println("""{"t":"begin","id":"b0","text":"x","always":true,"ok":true}""")
        assertEquals("no message does it", "waiting allow", begun("b0"))
        allow("b0", Welcome.ALWAYS)
        assertEquals("ok", begun("b0"))
        type.println("""{"t":"done","id":"b0"}""")
        begin("b1")
        assertEquals("ok", begun("b1"))
        type.println("/drop")
        event("gone")
        state<Connection.Waiting>()
        state<Connection.Ready>()
        event("ready")
        assertFalse("what ran is over", gate.open())
        begin("b2")
        assertEquals("ok", begun("b2"))
        assertTrue(look("b2").getBoolean("ok"))
        type.println("/unpair")
        state<Connection.Unpaired>()
        assertFalse(store.always)
        // Nor does it pass to the next one it's paired with.
        store.always = true
        type.println("/pair")
        assertEquals(Paired.Yes, pair(invited()))
        state<Connection.Ready>()
        begin("b3")
        assertEquals("waiting allow", begun("b3"))
    }

    @Test
    fun `locked, and then unlocked or not`() {
        paired()
        device.locked = true
        begin("b1")
        assertEquals("waiting unlock", begun("b1"))
        shows("knock open the calendar")
        allow("b1")
        assertFalse("there's nothing to press yet", gate.open())
        device.locked = false
        assertEquals("waiting allow", begun("b1"))
        allow("b1")
        assertEquals("ok", begun("b1"))
        type.println("""{"t":"done","id":"b1"}""")

        store.always = true
        device.locked = true
        begin("b2")
        assertEquals("waiting unlock", begun("b2"))
        assertFalse(gate.open())
        device.locked = false
        assertEquals("ok", begun("b2"))
        type.println("""{"t":"done","id":"b2"}""")

        device.locked = true
        begin("b3")
        assertEquals("waiting unlock", begun("b3"))
        assertEquals("locked", begun("b3"))
        device.ready = false
        begin("b4")
        assertEquals("no_access", begun("b4"))
    }

    @Test
    fun `a finger already on the screen isn't excused by the Mac's request`() {
        paired()
        store.always = true
        assistant.touched()
        begin("b1")
        assertEquals("ok", begun("b1"))
        assertEquals("touched", look("b1").getString("error"))
    }
}
