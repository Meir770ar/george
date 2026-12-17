package app.george.phone.core

import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

enum class Target(val wire: String) { PHONE("phone"), MAC("mac") }

enum class Phase { IDLE, THINKING, WORKING }

/** What the user sees and hears. May be called from any thread. */
interface Face {
    fun connection(state: Connection)
    fun heard(request: String, text: String)
    fun phase(phase: Phase, text: String)
    fun answer(request: String, text: String, wav: ByteArray?)
    /** `chats`, `chat` or `in`: for [Chats]. */
    fun chats(message: JSONObject)
    /** For [Updates]. */
    fun newest(message: JSONObject)
    /** Stop talking and take down whatever is up. */
    fun quiet()
}

/**
 * Puts the parts together: what the user asks goes to the Mac, and what the Mac says
 * goes to the screen, to the speaker or through [Commands].
 */
class Assistant(
    val gate: Gate,
    private val store: PairingStore,
    policy: HostPolicy,
    private val loop: ScheduledExecutorService,
    /** Commands run here one at a time, in the order they came. */
    private val worker: ExecutorService,
    device: Device,
    questions: Confirmations.Screen,
    guestScreen: Guests.Screen,
    private val face: Face,
    words: (Say, String) -> String,
    backoff: Backoff = Backoff(),
    leastMs: Long = 3_000,
    finder: Finder? = null,
    sockets: (String) -> List<SocketFactory?> = { listOf(null) },
    guestMs: Long = 60_000,
    guestLeastMs: Long = 500,
) {
    private val commands = Commands(device, gate, words)
    private var last = 0
    @Volatile
    private var alone = 0
    /** The request being worked on. Answers to older ones are shown, but don't end it. */
    @Volatile
    private var current = ""
    /** After a stop: whatever was still on its way isn't for showing or saying. */
    @Volatile
    private var hushed = false
    /** The requests made since the last stop. An answer to any other was on its way before it. */
    private val asked: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet())

    val client: PhoneClient = PhoneClient(store, policy, loop, object : PhoneClient.Listener {
        override fun connection(state: Connection) {
            if (state !is Connection.Ready) {
                confirmations.cancel()
                guests.drop()
                // Nothing more can come of it, and nobody is left to send the result to.
                if (gate.open()) gate.stop()
                if (current.isNotEmpty()) settle()
            }
            face.connection(state)
        }

        override fun message(message: JSONObject) = hear(message)
    }, backoff, finder, sockets)

    val confirmations: Confirmations = Confirmations(gate, loop, questions, { id, yes ->
        client.send(JSONObject().put("t", "confirm_answer").put("id", id).put("yes", yes))
    }, leastMs)

    /** What's asked for at the Mac, to be done here. */
    val guests: Guests = Guests(
        lock = this, loop, guestScreen, device, store, words,
        send = { client.send(it) },
        busy = { current.isNotEmpty() && current != guests.current },
        accept = ::accept,
        waitMs = guestMs, leastMs = guestLeastMs,
    )

    private fun accept(id: String) {
        gate.allowed(id)
        current = id
        asked += id
        hushed = false
        face.phase(Phase.THINKING, "")
    }

    /** `chat`: the one it belongs to, "new", or null for the one used last. Returns the request's id, or null if there's nobody to ask. */
    fun say(text: String, target: Target, chat: String? = null): String? = request(target, chat) { it.put("t", "say").put("text", text) }

    fun audio(wav: ByteArray, target: Target, chat: String? = null): String? = request(target, chat) { it.put("t", "audio").put("wav", Proof.encode(wav)) }

    @Synchronized
    private fun request(target: Target, chat: String?, fill: (JSONObject) -> JSONObject): String? {
        val id = "r${++last}-${System.currentTimeMillis().toString(36)}"
        val message = fill(JSONObject()).put("id", id).put("target", target.wire)
        chat?.let { message.put("chat", it) }
        if (!client.connected) return null
        // What was begun at the Mac makes way, with all that's still coming for it.
        if (guests.giveWay()) {
            gate.close()
            confirmations.cancel()
        }
        // Open before it's sent: the first command can be back within milliseconds.
        if (target == Target.PHONE) gate.requested(id) else gate.requestedElsewhere()
        current = id
        asked += id
        hushed = false
        if (!client.send(message)) {
            gate.stop()
            current = ""
            return null
        }
        face.phase(Phase.THINKING, "")
        return id
    }

    /** Here first, then the Mac: it works with no connection at all. */
    fun stop() {
        gate.stop()
        hushed = true
        asked.clear()
        confirmations.cancel()
        guests.stop()
        settle()
        face.quiet()
        client.send(JSONObject().put("t", "stop"))
    }

    /** The user's finger came down somewhere that isn't ours. */
    fun touched(ago: Long = 0) {
        if (gate.touch(ago)) client.send(JSONObject().put("t", "touched"))
    }

    fun unpair() {
        stop()
        client.unpair()
    }

    /** Who wants to know what the Mac made of something heard. */
    @Volatile
    var made: (JSONObject) -> Unit = {}

    private fun settle() {
        current = ""
        gate.settled()
        face.phase(Phase.IDLE, "")
    }

    /** A request begun at the Mac is over: quietly, as the answer is there. */
    @Synchronized
    private fun done(id: String) {
        if (!guests.done(id)) return
        confirmations.cancel()
        // It was allowed for this, and not for ten minutes more.
        gate.close()
        settle()
    }

    private fun hear(message: JSONObject) {
        when (message.optString("t")) {
            "do" -> {
                // The permission is from now: a stop while it waits its turn still counts.
                val pass = gate.pass(if (message.isNull("req")) null else message.optString("req"))
                worker.execute {
                    // Work that came from a question allowed here rather than a request: still a sign on screen.
                    val lone = current.isEmpty() && gate.open()
                    if (lone) face.phase(Phase.WORKING, "")
                    client.send(commands.run(message, pass))
                    if (lone) {
                        val mine = ++alone
                        loop.schedule({ if (mine == alone && current.isEmpty()) face.phase(Phase.IDLE, "") }, 3, TimeUnit.SECONDS)
                    }
                }
            }
            "heard" -> if (!hushed) face.heard(message.optString("id"), message.optString("text"))
            "status" -> {
                val text = message.optString("text").take(200)
                val wanted = !hushed && (current.isNotEmpty() || gate.open())
                when (message.optString("phase")) {
                    "thinking" -> if (wanted) face.phase(Phase.THINKING, text)
                    "working" -> if (wanted) face.phase(Phase.WORKING, text)
                    "idle" -> settle()
                }
            }
            "begin" -> guests.begin(message.optString("id"), message.optString("text"))
            "done" -> done(message.optString("id"))
            "made" -> made(message)
            "chats", "chat", "in" -> face.chats(message)
            "newest" -> face.newest(message)
            "answer" -> if (!hushed) {
                val id = message.optString("id")
                // What was asked for at the Mac is answered there.
                if (id.isNotEmpty() && id == guests.current) return done(id)
                // Asked before a stop, and answered only now that something else has been asked.
                if (id.isNotEmpty() && id !in asked) return
                if (current.isEmpty() || id.isEmpty() || id == current) settle() else gate.answered(id)
                face.answer(id, message.optString("text"), message.optString("wav").takeIf { it.isNotEmpty() }?.let(Proof::decode))
            }
            "confirm" -> confirmations.ask(
                message.optString("id"), message.optString("what"),
                // Anything but a plain "false" is the careful kind.
                strict = message.opt("strict") != false, ms = message.optLong("ms", 6_000),
            )
        }
    }
}
