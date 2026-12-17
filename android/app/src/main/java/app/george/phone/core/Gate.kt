package app.george.phone.core

/** Why a command was refused, as the Mac is told. */
enum class Code(val wire: String) {
    LOCKED("locked"), SECURE("secure"), PRIVATE("private"), PASSWORD("password"), NEEDS_YES("needs_yes"),
    TOUCHED("touched"), STOPPED("stopped"), NO_FIELD("no_field"), NOT_FOUND("not_found"), NO_ACCESS("no_access"),
    FAILED("failed"),
}

/** The same for people. The app has each in the phone's language. */
enum class Say {
    LOCKED, SECURE, PRIVATE, OWN_SCREEN, PASSWORD, NEEDS_YES, TOUCHED, STOPPED, NOT_ASKED, NO_FIELD, NO_APP, MANY_APPS,
    BAD_LINK, NO_ACCESS, OUTSIDE, UNKNOWN_COMMAND, FAILED, GUEST_REFUSED, BUSY,
}

class Refused(val code: Code, val say: Say, val detail: String = "") : Exception(code.wire)

/**
 * Whether George may act on this phone right now. It may only within a request the user
 * made or allowed here, not after a stop, and not while the user's own finger is at
 * work. Nothing the Mac sends opens it.
 *
 * `now` counts milliseconds and never goes back, also while the phone sleeps.
 */
class Gate(private val now: () -> Long) {
    /** One command's permission, from when it arrived until it's done. */
    inner class Pass internal constructor(private val stops: Int, private val request: String?) {
        private var touches = -1

        /** Right before it starts. */
        fun begin() = synchronized(this@Gate) {
            touches = this@Gate.touches
            check()
            if (lastTouch?.let { now() - it < QUIET_MS } == true) throw Refused(Code.TOUCHED, Say.TOUCHED)
        }

        /** Again at every step: throws once it has to end. */
        fun check() = synchronized(this@Gate) {
            if (stops != this@Gate.stops) throw Refused(Code.STOPPED, Say.STOPPED)
            if (!open()) throw Refused(Code.STOPPED, if (stopped) Say.STOPPED else Say.NOT_ASKED)
            // For a request that was stopped or answered, even if there's a newer one.
            if (request != null && request !in requests) throw Refused(Code.STOPPED, Say.STOPPED)
            if (touches >= 0 && touches != this@Gate.touches) throw Refused(Code.TOUCHED, Say.TOUCHED)
        }
    }

    private var openUntil: Long? = null
    private var stops = 0
    private var touches = 0
    private var lastTouch: Long? = null
    private var requestedAt: Long? = null
    private var yesAt: Long? = null
    private var asked = false
    /** The requests for this phone being worked on. Mostly one; more when the user adds to it meanwhile. */
    private val requests = HashSet<String>()
    /** The last thing that happened was a stop. */
    private var stopped = false
    private var elsewhere = false
    private var running = 0

    /** The user asked for something to be done on this phone. */
    @Synchronized
    fun requested(id: String = "") {
        requests.add(id)
        openUntil = now() + OPEN_MS
        requestedAt = now()
        // The finger that asked isn't interrupting.
        lastTouch = null
        yesAt = null
        asked = true
        stopped = false
        elsewhere = false
    }

    /**
     * Something asked for at the Mac, which the user allowed here. Unlike a request made here it
     * doesn't excuse a finger that's on the screen: that may be doing something else.
     */
    @Synchronized
    fun allowed(id: String) {
        val finger = lastTouch
        requested(id)
        lastTouch = finger
        requestedAt = null
    }

    /** What was allowed is over, and the permission with it. */
    @Synchronized
    fun close() {
        stop()
        stopped = false
    }

    /** The user asked for something to be done on the Mac: that opens nothing here. */
    @Synchronized
    fun requestedElsewhere() {
        elsewhere = true
    }

    /** The request was answered, or the Mac says it's doing nothing. */
    @Synchronized
    fun settled() {
        requests.clear()
        asked = false
        elsewhere = false
    }

    /** One of several was answered. */
    @Synchronized
    fun answered(id: String) {
        requests.remove(id)
    }

    @Synchronized
    fun open(): Boolean = openUntil?.let { now() < it } == true

    /** George is at work here, so there's a sign on screen and a touch interrupts. */
    @Synchronized
    fun working(): Boolean = open() && (asked || running > 0)

    /** `request`: the one the command says it's for, if it says. */
    @Synchronized
    fun pass(request: String? = null) = Pass(stops, request)

    @Synchronized
    fun started() {
        running++
    }

    @Synchronized
    fun ended() {
        running--
    }

    /** Everything under way and everything still coming is off, until the user asks again. */
    @Synchronized
    fun stop() {
        stops++
        stopped = true
        requests.clear()
        openUntil = null
        yesAt = null
        asked = false
    }

    /** The user's finger came down, some milliseconds `ago`. True when the Mac should hear about it. */
    @Synchronized
    fun touch(ago: Long = 0): Boolean {
        // The finger that pressed Send.
        if (requestedAt?.let { now() - ago <= it } == true) return false
        val first = lastTouch?.let { now() - it >= QUIET_MS } != false
        lastTouch = now()
        touches++
        return first && working()
    }

    /**
     * A yes collected here. One the user pressed also allows George to go on with
     * something it wasn't asked on this phone. One that came by itself doesn't, nor
     * does one about work on the Mac.
     */
    @Synchronized
    fun yes(pressed: Boolean) {
        if (pressed && !elsewhere) {
            openUntil = now() + OPEN_MS
            stopped = false
        }
        if (open()) yesAt = now()
    }

    @Synchronized
    fun no() {
        yesAt = null
    }

    /** Whether there's a fresh yes. */
    @Synchronized
    fun approved(): Boolean = yesAt?.let { now() - it < YES_MS } == true

    /** Use the yes up: each is for one press. */
    @Synchronized
    fun spend() {
        yesAt = null
    }

    companion object {
        const val OPEN_MS = 10 * 60_000L
        const val QUIET_MS = 1_000L
        const val YES_MS = 10_000L
    }
}
