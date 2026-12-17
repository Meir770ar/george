package app.george.phone.core

import org.json.JSONObject
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Something asked for at the Mac, to be done on this phone. */
data class Guest(val id: String, val text: String)

enum class Welcome { ONCE, ALWAYS, NO }

/**
 * Requests for this phone that were begun at the Mac. Each has to be allowed here: by a press on
 * this phone, or by an "always" pressed here before. Nothing the Mac says does it, and until
 * then no command for it is accepted.
 *
 * Everything in here happens under `lock`, which is the [Assistant]'s own.
 */
class Guests(
    private val lock: Any,
    private val timer: ScheduledExecutorService,
    private val screen: Screen,
    private val device: Device,
    private val store: PairingStore,
    private val words: (Say, String) -> String,
    private val send: (JSONObject) -> Unit,
    /** A request that the user made here is being worked on. */
    private val busy: () -> Boolean,
    /** From here on it's a request like any other. */
    private val accept: (String) -> Unit,
    private val waitMs: Long = 60_000,
    private val leastMs: Long = 500,
    private val lookMs: Long = 250,
) {
    interface Screen {
        /** Over whatever is open: may the Mac do this here? */
        fun ask(guest: Guest)
        /** The phone is locked: something to see on the lock screen. */
        fun knock(guest: Guest)
        fun hide(id: String)
        /** The question is in front of the user: it's up, and the screen is on and unlocked. */
        fun inSight(id: String): Boolean
    }

    private enum class Stage { LOCKED, ASKING }

    private class Waiting(val guest: Guest) {
        var stage = Stage.LOCKED
        var askedAt = 0L
        var end: ScheduledFuture<*>? = null
        var look: ScheduledFuture<*>? = null
    }

    private var waiting: Waiting? = null
    /** Every id that came, so that none of them counts twice. */
    private val seen = LinkedHashSet<String>()
    /** The one that was let in, until it's over. */
    var current = ""
        private set

    fun begin(id: String, text: String): Unit = synchronized(lock) {
        if (id.isEmpty() || id.length > 100) return
        waiting?.let { if (it.guest.id == id) return tellWaiting(it) }
        // The same one again opens nothing, and asks nothing.
        if (id in seen) return if (id == current) tell(id) else turnAway(id, "refused", Say.GUEST_REFUSED)
        seen.add(id)
        if (seen.size > 500) seen.remove(seen.first())
        when {
            busy() || current.isNotEmpty() || waiting != null -> turnAway(id, "busy", Say.BUSY)
            !device.ready -> turnAway(id, "no_access", Say.NO_ACCESS)
            !device.locked && store.always -> let(id)
            else -> {
                val fresh = Waiting(Guest(id, text.take(600)))
                waiting = fresh
                fresh.end = timer.schedule({ runOut(fresh) }, waitMs, TimeUnit.MILLISECONDS)
                if (device.locked) {
                    tellWaiting(fresh)
                    screen.knock(fresh.guest)
                    fresh.look = timer.scheduleWithFixedDelay({ unlocked(fresh) }, lookMs, lookMs, TimeUnit.MILLISECONDS)
                } else {
                    ask(fresh)
                }
            }
        }
    }

    private fun unlocked(which: Waiting): Unit = synchronized(lock) {
        if (waiting !== which || device.locked) return
        which.look?.cancel(false)
        screen.hide(which.guest.id)
        when {
            !device.ready -> finish(which) { turnAway(it, "no_access", Say.NO_ACCESS) }
            store.always -> finish(which, ::let)
            else -> ask(which)
        }
    }

    private fun ask(which: Waiting) {
        which.stage = Stage.ASKING
        which.askedAt = System.nanoTime()
        tellWaiting(which)
        screen.ask(which.guest)
    }

    /** The user pressed one of the buttons. A yes counts only for what they could see, and had the time to. */
    fun press(id: String, choice: Welcome): Unit = synchronized(lock) {
        val which = waiting?.takeIf { it.guest.id == id && it.stage == Stage.ASKING } ?: return
        if (choice == Welcome.NO) return finish(which) { turnAway(it, "refused", Say.GUEST_REFUSED) }
        if (!screen.inSight(id) || System.nanoTime() - which.askedAt < leastMs * 1_000_000) return
        if (choice == Welcome.ALWAYS) store.always = true
        finish(which, ::let)
    }

    private fun runOut(which: Waiting): Unit = synchronized(lock) {
        if (waiting !== which) return
        finish(which) { if (which.stage == Stage.LOCKED || device.locked) turnAway(it, "locked", Say.LOCKED) else turnAway(it, "refused", Say.GUEST_REFUSED) }
    }

    /** The Mac says it's over, or given up. True if it was the one being worked on. */
    fun done(id: String): Boolean = synchronized(lock) {
        waiting?.let { if (it.guest.id == id) finish(it) {} }
        // One that comes later by this name was given up already.
        if (id.isNotEmpty()) seen.add(id)
        return (id.isNotEmpty() && id == current).also { if (it) current = "" }
    }

    /** The user asked for something themselves: that goes first. True if one was being worked on. */
    fun giveWay(): Boolean = synchronized(lock) {
        waiting?.let { finish(it) { id -> turnAway(id, "busy", Say.BUSY) } }
        return current.isNotEmpty().also { current = "" }
    }

    /** A stop: whatever waits is refused, and what was let in is over. */
    fun stop(): Unit = synchronized(lock) {
        waiting?.let { finish(it) { id -> turnAway(id, "refused", Say.GUEST_REFUSED) } }
        current = ""
    }

    /** The connection is gone, and nobody is left to answer. */
    fun drop(): Unit = synchronized(lock) {
        waiting?.let { finish(it) {} }
        current = ""
    }

    private fun let(id: String) {
        current = id
        // Open before it's said: the first command can be back within milliseconds.
        accept(id)
        tell(id)
    }

    private fun finish(which: Waiting, then: (String) -> Unit) {
        waiting = null
        which.end?.cancel(false)
        which.look?.cancel(false)
        screen.hide(which.guest.id)
        then(which.guest.id)
    }

    private fun begun(id: String) = JSONObject().put("t", "begun").put("id", id)

    private fun tell(id: String) = send(begun(id).put("ok", true))

    private fun turnAway(id: String, why: String, say: Say) = send(begun(id).put("ok", false).put("why", why).put("say", words(say, "")))

    private fun tellWaiting(which: Waiting) = send(begun(which.guest.id).put("waiting", if (which.stage == Stage.LOCKED) "unlock" else "allow"))
}
