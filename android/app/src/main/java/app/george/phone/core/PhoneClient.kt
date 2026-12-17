package app.george.phone.core

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Where the pairing is kept. */
interface PairingStore {
    fun load(): Pairing?
    fun save(pairing: Pairing)
    /** This also forgets [always]. */
    fun forget()

    /**
     * The user pressed "always": what's begun at this Mac may go on here without asking. It's
     * theirs alone to change, and it belongs to one pairing.
     */
    var always: Boolean
}

sealed interface Connection {
    data object Unpaired : Connection
    data object Connecting : Connection
    data class Ready(val mac: String) : Connection
    /** Trying again later. */
    data class Waiting(val why: Trouble) : Connection
}

enum class Trouble {
    UNREACHABLE,
    /** Something took the connection and then said nothing, as when a filter there blocks the answers. */
    SILENT,
    NOT_OUR_MAC,
    NOT_KNOWN_THERE,
    REFUSED,
}

sealed interface Paired {
    data object Yes : Paired
    data class No(val trouble: Trouble) : Paired
}

/** A place to try. */
data class Spot(val host: String, val port: Int)

/** Looks for Macs on the local network. What it finds may be anyone's. */
interface Finder {
    /** `found` may be called from any thread, any number of times, until [stop]. */
    fun start(found: (Spot) -> Unit)
    fun stop()
}

/**
 * The connection to the Mac: finds it, proves, stays up and comes back. All of its state is
 * touched only on `loop`, which has to be single-threaded; the listener is called there.
 *
 * Addresses are tried one after the other, the one that worked last first. If none of them
 * is the Mac, those that the [Finder] comes up with are. An address means nothing by
 * itself: whoever answers there is let in only with the key.
 */
class PhoneClient(
    private val store: PairingStore,
    private val policy: HostPolicy,
    private val loop: ScheduledExecutorService,
    private val listener: Listener,
    private val backoff: Backoff = Backoff(),
    private val finder: Finder? = null,
    /** The ways out to an address, best first. Null is the one the phone takes by itself. */
    private val sockets: (host: String) -> List<SocketFactory?> = { listOf(null) },
    private val lookMs: Long = 4_000,
) {
    interface Listener {
        fun connection(state: Connection)
        /** Only from the Mac this phone is paired with, after both sides proved it. */
        fun message(message: JSONObject)
    }

    private val http = OkHttpClient.Builder()
        .dns(OnlyTheMac())
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    /**
     * Android can allow unencrypted traffic for a name but not for a range of addresses.
     * So the app allows it for one made-up name only, and this is the only thing that
     * knows what the name stands for: the address checked a moment before.
     */
    private class OnlyTheMac : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val address = hostname.removeSuffix(".$MAC_NAME").takeIf { it != hostname }?.replace('-', '.')
            val numbers = address?.let(HostPolicy::octets) ?: throw UnknownHostException("not the Mac")
            return listOf(InetAddress.getByAddress(numbers.map(Int::toByte).toByteArray()))
        }
    }

    /** Sealing and sending are one step: the Mac opens messages in the order they were sealed. */
    private class Out(private val socket: WebSocket, private val seal: Seal) {
        @Synchronized
        fun send(message: JSONObject): Boolean {
            val plain = message.toString().toByteArray()
            if (plain.size + Seal.TAG > BIGGEST_FRAME) return false
            if (socket.send(seal.close(plain).toByteString())) return true
            // One was sealed and didn't go, so nothing after it would open.
            socket.cancel()
            return false
        }
    }

    /** One pairing, or one go at finding the Mac: the places to try, and what came of them. */
    private class Round(val device: String, val key: ByteArray, told: List<Spot>, val pairing: Pairing?, val invitation: Invitation? = null, val name: String = "", val done: (Paired) -> Unit = {}) {
        val left = ArrayDeque(told)
        val tried = HashSet(told)
        val began = System.nanoTime()
        var looked = false
        var looking: ScheduledFuture<*>? = null
        var worst = Trouble.UNREACHABLE
    }

    /** One connection. What comes from any but the current one is ignored. */
    private class Line(val spot: Spot, val round: Round, val found: Boolean, val ways: List<SocketFactory?>) {
        lateinit var socket: WebSocket
        val handshake = Handshake(round.device, round.key)
        var keys: Handshake.Keys? = null
        var out: Out? = null
        var ready = false
        var deadline: ScheduledFuture<*>? = null
        /** Someone took the connection, and then said nothing. */
        var silent = false
    }

    private var round: Round? = null
    private var line: Line? = null
    private var retry: ScheduledFuture<*>? = null
    private var running = false
    private var changed = false
    private var state: Connection = Connection.Unpaired

    fun start() = loop.execute {
        if (running) return@execute
        running = true
        connect()
    }

    fun stop() = loop.execute {
        running = false
        drop()
    }

    /** There's a network that wasn't there before: no reason to wait. */
    fun networkAvailable() = loop.execute {
        val now = round
        when {
            !running || line?.ready == true || now?.invitation != null -> {}
            // Addresses that were out of reach may not be any more. Several networks may
            // come at once, though, and one go is enough for them.
            now != null && System.nanoTime() - now.began < 1_000_000_000 -> changed = true
            else -> {
                backoff.reset()
                connect()
            }
        }
    }

    /** The local network, or the tailnet, is gone, and a connection over it with it. */
    fun networkLost(tailnet: Boolean) = loop.execute {
        val now = line
        if (running && now?.ready == true && HostPolicy.isTailnet(now.spot.host) == tailnet) {
            backoff.reset()
            connect()
        }
    }

    val connected: Boolean get() = open != null

    /** Sends if the Mac is there and proved who it is. */
    fun send(message: JSONObject): Boolean = open?.send(message) == true

    /** Once it's ready, for sending from any thread. */
    @Volatile
    private var open: Out? = null

    fun pair(invitation: Invitation, name: String, done: (Paired) -> Unit) = loop.execute {
        if (!invitation.hosts.all(policy::allows)) return@execute done(Paired.No(Trouble.UNREACHABLE))
        drop()
        tell(Connection.Connecting)
        val spots = invitation.hosts.map { Spot(it, invitation.port) }
        round = Round("new", invitation.code.toByteArray(), spots, null, invitation, name, done)
        next()
    }

    /** The user changed their mind. `done` isn't called. */
    fun cancelPairing() = loop.execute {
        if (round?.invitation == null) return@execute
        drop()
        if (running) connect() else tell(Connection.Unpaired)
    }

    fun unpair() = loop.execute {
        drop()
        store.forget()
        tell(Connection.Unpaired)
    }

    private fun connect() {
        drop()
        val pairing = store.load()
        // Checked again here: what was saved may have been saved by a debug build.
        val hosts = pairing?.hosts.orEmpty().filter(policy::allows)
        if (pairing == null || hosts.isEmpty()) return tell(Connection.Unpaired)
        if (state !is Connection.Waiting) tell(Connection.Connecting)
        round = Round(pairing.device, pairing.key, hosts.map { Spot(it, pairing.port) }, pairing)
        next()
    }

    /** Tries the next place, or looks for more, or gives up for now. */
    private fun next() {
        val now = round ?: return
        val spot = now.left.removeFirstOrNull()
        when {
            spot != null -> dial(Line(spot, now, found = now.looked, ways = sockets(spot.host)))
            now.looking != null -> {}
            !now.looked && finder != null && now.invitation == null -> {
                now.looked = true
                now.looking = loop.schedule({ lookedEnough(now) }, lookMs, TimeUnit.MILLISECONDS)
                finder.start { spot -> if (!loop.isShutdown) loop.execute { found(now, spot) } }
            }
            else -> giveUp(now)
        }
    }

    private fun found(by: Round, spot: Spot) {
        if (round !== by || by.looking == null || !policy.allows(spot.host) || spot.port !in 1..65535) return
        if (by.tried.size >= MOST_TRIED || !by.tried.add(spot)) return
        by.left.add(spot)
        if (line == null) next()
    }

    private fun lookedEnough(by: Round) {
        if (round !== by) return
        finder?.stop()
        by.looking = null
        if (line == null) next()
    }

    private fun giveUp(now: Round) {
        drop()
        if (now.invitation != null) {
            now.done(Paired.No(now.worst))
            // Back to the Mac it was paired with before, if there was one.
            return if (running) connect() else tell(Connection.Unpaired)
        }
        tell(Connection.Waiting(now.worst))
        if (!running) return
        if (changed) backoff.reset()
        retry = loop.schedule(::connect, if (changed) 0 else backoff.next(), TimeUnit.MILLISECONDS)
        changed = false
    }

    private fun dial(fresh: Line) {
        line = fresh
        val (host, port) = fresh.spot
        val request = Request.Builder()
            .url("http://${host.replace('.', '-')}.$MAC_NAME:$port/phone")
            .header("Host", "$host:$port")
            .build()
        fresh.deadline = loop.schedule({ lost(fresh) }, GREETING_S, TimeUnit.SECONDS)
        val by = fresh.ways.firstOrNull()?.let { http.newBuilder().socketFactory(it).build() } ?: http
        fresh.socket = by.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = on(fresh) { webSocket.send(fresh.handshake.hello.toString()) }

            override fun onMessage(webSocket: WebSocket, text: String) = on(fresh) {
                when {
                    // After the way in, nothing in clear comes from the Mac.
                    fresh.keys != null || text.length > BIGGEST_GREETING -> lost(fresh)
                    else -> parse(text)?.let { greeted(fresh, it) }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = on(fresh) {
                val plain = fresh.keys?.takeIf { bytes.size <= BIGGEST_FRAME }?.theirs?.open(bytes.toByteArray())
                val message = plain?.let { parse(String(it, Charsets.UTF_8)) }
                if (message == null) lost(fresh) else hear(fresh, message)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = on(fresh) { lost(fresh) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = on(fresh) { lost(fresh) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = on(fresh) {
                fresh.silent = response == null && connected(t)
                lost(fresh)
            }
        })
    }

    /** Whether it got as far as a connection before it failed. The library doesn't say, but its errors do. */
    private fun connected(error: Throwable) = when (error) {
        is ConnectException, is NoRouteToHostException, is UnknownHostException -> false
        is SocketTimeoutException -> error.message?.contains("connect", ignoreCase = true) != true
        is EOFException, is SocketException -> true
        is IOException -> error.message?.startsWith("unexpected end of stream") == true
        else -> false
    }

    private fun on(which: Line, what: () -> Unit) {
        if (!loop.isShutdown) loop.execute { if (line === which) what() }
    }

    /** One of the first messages, in clear. */
    private fun greeted(from: Line, message: JSONObject) {
        when (val step = from.handshake.hear(message)) {
            is Handshake.In -> {
                from.keys = step.keys
                from.socket.send(step.proof.toString())
                val out = Out(from.socket, step.keys.ours).also { from.out = it }
                if (from.round.invitation != null) out.send(JSONObject().put("t", "pair").put("name", from.round.name))
            }
            is Handshake.Fail -> {
                lost(
                    from,
                    when (step.why) {
                        Handshake.Why.UNKNOWN_HERE -> Trouble.NOT_KNOWN_THERE
                        Handshake.Why.REFUSED -> Trouble.REFUSED
                        Handshake.Why.WRONG_PROOF, Handshake.Why.OUT_OF_ORDER -> Trouble.NOT_OUR_MAC
                    },
                )
            }
            Handshake.Ignore -> {}
        }
    }

    /** Anything after that, opened: the Mac with the key said it. */
    private fun hear(from: Line, message: JSONObject) {
        val type = message.optString("t")
        when {
            from.round.invitation != null -> hearPairing(from, from.round.invitation, message)
            from.ready && type == "unpaired" -> {
                drop()
                store.forget()
                tell(Connection.Unpaired)
            }
            from.ready -> listener.message(message)
            type == "ready" -> ready(from, message)
            // Nothing else counts before that.
            else -> lost(from, Trouble.NOT_OUR_MAC)
        }
    }

    private fun ready(from: Line, message: JSONObject) {
        from.deadline?.cancel(false)
        from.ready = true
        stopLooking()
        round = null
        changed = false
        val old = from.round.pairing!!
        val told = message.optJSONArray("hosts")
        val hosts = (0 until (told?.length() ?: 0)).map { told!!.optString(it) }.filter(policy::allows).ifEmpty { old.hosts }
        // The one that works goes first, for next time.
        val now = (listOf(from.spot.host) + hosts).distinct().take(HostPolicy.MOST)
        if (now != old.hosts || from.spot.port != old.port) runCatching { store.save(Pairing(now, from.spot.port, old.device, old.key)) }
        open = from.out
        backoff.reset()
        tell(Connection.Ready(message.optString("mac").take(80)))
    }

    private fun hearPairing(from: Line, invitation: Invitation, message: JSONObject) {
        when (message.optString("t")) {
            "paired" -> {
                val key = Proof.decode(message.optString("key"))
                val device = message.optString("device")
                if (key?.size != 32 || device.isEmpty()) return lost(from, Trouble.NOT_OUR_MAC)
                val hosts = (listOf(from.spot.host) + invitation.hosts).distinct()
                val saved = runCatching { store.save(Pairing(hosts, invitation.port, device, key)) }.isSuccess
                // Whatever the last computer was allowed, this one wasn't.
                store.always = false
                drop()
                from.round.done(if (saved) Paired.Yes else Paired.No(Trouble.UNREACHABLE))
                // From here on the key speaks for this phone, on a connection of its own.
                backoff.reset()
                if (running) connect() else tell(Connection.Connecting)
            }
            "refused" -> {
                // From the Mac itself: there's nothing to ask at its other addresses.
                from.round.left.clear()
                lost(from, Trouble.REFUSED)
            }
        }
    }

    /** This connection is over, or never was one. */
    private fun lost(which: Line, why: Trouble = Trouble.UNREACHABLE) {
        if (line !== which) return
        if (which.ready) {
            drop()
            tell(Connection.Waiting(Trouble.UNREACHABLE))
            if (running) retry = loop.schedule(::connect, backoff.next(), TimeUnit.MILLISECONDS)
            return
        }
        val what = if (why == Trouble.UNREACHABLE && which.silent) Trouble.SILENT else why
        // Somebody else's Mac on the same network isn't worth a word.
        if (!which.found && what > which.round.worst) which.round.worst = what
        // Nobody there that way: the same place, another way.
        if (why == Trouble.UNREACHABLE && which.keys == null && which.ways.size > 1) {
            hangUp()
            return dial(Line(which.spot, which.round, which.found, which.ways.drop(1)))
        }
        hangUp()
        next()
    }

    private fun stopLooking() {
        val now = round ?: return
        if (now.looking == null) return
        now.looking?.cancel(false)
        now.looking = null
        finder?.stop()
    }

    private fun hangUp() {
        open = null
        val old = line ?: return
        line = null
        old.deadline?.cancel(false)
        if (!old.ready || !old.socket.close(1000, null)) old.socket.cancel()
        // A close that gets no answer shouldn't hold the socket for long.
        else if (!loop.isShutdown) loop.schedule({ old.socket.cancel() }, 2, TimeUnit.SECONDS)
    }

    private fun drop() {
        retry?.cancel(false)
        retry = null
        stopLooking()
        round = null
        hangUp()
    }

    private fun tell(now: Connection) {
        if (now == state && now != Connection.Unpaired) return
        state = now
        listener.connection(now)
    }

    companion object {
        /** Not a real name: see [OnlyTheMac] and network_security_config.xml. */
        const val MAC_NAME = "mac.george.internal"
        /** To connect and get in, for each address. */
        private const val GREETING_S = 7L
        private const val BIGGEST_GREETING = 4_096
        /** However many answer on the local network. */
        private const val MOST_TRIED = 24
    }
}
