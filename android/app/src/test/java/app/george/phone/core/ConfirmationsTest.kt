package app.george.phone.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class ConfirmationsTest {
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val gate = Gate { System.nanoTime() / 1_000_000 }
    private val answers = LinkedBlockingQueue<Pair<String, Boolean>>()
    private var visible = true
    private var shown: String? = null
    private val screen = object : Confirmations.Screen {
        override fun show(question: Question) {
            shown = question.id
        }

        override fun hide(id: String) {
            if (shown == id) shown = null
        }

        override fun inSight(id: String) = visible && shown == id
    }
    private val questions = Confirmations(gate, timer, screen, { id, yes -> answers.add(id to yes) }, leastMs = 30)

    @After
    fun end() {
        timer.shutdownNow()
    }

    private fun answer() = answers.poll(2, TimeUnit.SECONDS)

    @Test
    fun `time runs out - yes unless strict`() {
        gate.requested()
        questions.ask("a", "Send", strict = false, ms = 40)
        assertEquals("a" to true, answer())
        assertTrue(gate.approved())
        questions.ask("b", "Pay", strict = true, ms = 40)
        assertEquals("b" to false, answer())
        assertFalse(gate.approved())
        assertNull(shown)
    }

    @Test
    fun `nobody saw it, so nobody agreed`() {
        gate.requested()
        visible = false
        questions.ask("a", "Send", strict = false, ms = 40)
        assertEquals("a" to false, answer())
        assertFalse(gate.approved())
    }

    @Test
    fun `there's always time to say no`() {
        gate.requested()
        val started = System.nanoTime()
        questions.ask("a", "Send", strict = false, ms = 0)
        answer()
        assertTrue(System.nanoTime() - started >= 29_000_000)
    }

    @Test
    fun `pressed`() {
        questions.ask("a", "Pay", strict = true, ms = 60_000)
        questions.press("other", true)
        assertNull(answers.poll())
        questions.press("a", true)
        assertEquals("a" to true, answer())
        assertTrue(gate.open())
        questions.press("a", true)
        assertNull("only once", answers.poll())
    }

    @Test
    fun `a new question or a stop answers the old one no`() {
        gate.requested()
        questions.ask("a", "Send", strict = false, ms = 60_000)
        questions.ask("b", "Send", strict = false, ms = 60_000)
        assertEquals("a" to false, answer())
        questions.cancel()
        assertEquals("b" to false, answer())
        assertFalse(gate.approved())
    }

    @Test
    fun `a yes that was said, not pressed`() {
        gate.requested()
        questions.ask("a", "Pay", strict = true, ms = 60_000)
        questions.said("a", true)
        assertNull("not to a strict one", answers.poll())
        questions.said("a", false)
        assertEquals("a" to false, answer())
        questions.ask("b", "Send", strict = false, ms = 60_000)
        visible = false
        questions.said("b", true)
        assertNull("nor to one that can't be seen", answers.poll())
        visible = true
        questions.said("b", true)
        assertEquals("b" to true, answer())
        assertTrue(gate.approved())
        gate.stop()
        questions.ask("c", "Send", strict = false, ms = 60_000)
        questions.said("c", true)
        assertEquals("c" to true, answer())
        assertFalse("and it opens nothing", gate.open())
    }
}
