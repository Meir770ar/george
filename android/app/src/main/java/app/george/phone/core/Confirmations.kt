package app.george.phone.core

import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** A question for the user, on screen above whatever is open. */
data class Question(val id: String, val what: String, val strict: Boolean, val ms: Long)

/**
 * The Mac's questions, one at a time. When time runs out, a strict one is a no, and an
 * ordinary one is a yes, provided that the user could have seen it and said no.
 */
class Confirmations(
    private val gate: Gate,
    private val timer: ScheduledExecutorService,
    private val screen: Screen,
    private val answer: (id: String, yes: Boolean) -> Unit,
    private val leastMs: Long = 3_000,
) {
    interface Screen {
        fun show(question: Question)
        fun hide(id: String)
        /** The question is in front of the user: it's up, and the screen is on and unlocked. */
        fun inSight(id: String): Boolean
    }

    private var current: Question? = null
    private var timeout: ScheduledFuture<*>? = null

    @Synchronized
    fun ask(id: String, what: String, strict: Boolean, ms: Long) {
        if (id.isEmpty() || current?.id == id) return
        close(false, pressed = false)
        // No time at all wouldn't be asking.
        val question = Question(id, what.take(600), strict, ms.coerceIn(leastMs, 120_000))
        current = question
        screen.show(question)
        timeout = timer.schedule({ runOut(id) }, question.ms, TimeUnit.MILLISECONDS)
    }

    /** The user pressed a button. */
    @Synchronized
    fun press(id: String, yes: Boolean) {
        if (current?.id == id) close(yes, pressed = true)
    }

    /**
     * Said aloud. Anyone may have said it, so it agrees to nothing strict, and unlike a press it
     * doesn't let the Mac go on with something new here.
     */
    @Synchronized
    fun said(id: String, yes: Boolean) {
        val question = current?.takeIf { it.id == id } ?: return
        if (yes && (question.strict || !screen.inSight(id))) return
        close(yes, pressed = false)
    }

    @Synchronized
    private fun runOut(id: String) {
        val question = current?.takeIf { it.id == id } ?: return
        close(!question.strict && screen.inSight(id), pressed = false)
    }

    /** A stop, or the connection is gone. */
    @Synchronized
    fun cancel() = close(false, pressed = false)

    private fun close(yes: Boolean, pressed: Boolean) {
        val question = current ?: return
        current = null
        timeout?.cancel(false)
        if (yes) gate.yes(pressed) else gate.no()
        screen.hide(question.id)
        answer(question.id, yes)
    }
}
