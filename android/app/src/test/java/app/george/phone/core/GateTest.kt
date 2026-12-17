package app.george.phone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

fun refusal(what: () -> Unit): Code? = try {
    what()
    null
} catch (no: Refused) {
    no.code
}

class GateTest {
    private var time = 1_000_000L
    private val gate = Gate { time }

    @Test
    fun `nothing without a request`() {
        assertEquals(Code.STOPPED, refusal { gate.pass().begin() })
        assertFalse(gate.open())
    }

    @Test
    fun `a request opens it for ten minutes`() {
        gate.requested()
        gate.pass().begin()
        time += Gate.OPEN_MS - 1
        gate.pass().begin()
        time += 1
        assertEquals(Code.STOPPED, refusal { gate.pass().begin() })
    }

    @Test
    fun `a request for the Mac opens nothing`() {
        gate.requestedElsewhere()
        assertFalse(gate.open())
        gate.yes(pressed = true)
        assertFalse("nor does a yes to a question about it", gate.open())
        gate.settled()
        gate.yes(pressed = true)
        assertTrue(gate.open())
    }

    @Test
    fun `stop ends what runs and what waits, until the next request`() {
        gate.requested()
        val running = gate.pass().also { it.begin() }
        val waiting = gate.pass()
        gate.stop()
        assertEquals(Code.STOPPED, refusal { running.check() })
        assertEquals(Code.STOPPED, refusal { waiting.begin() })
        assertEquals(Code.STOPPED, refusal { gate.pass().begin() })
        gate.requested()
        assertEquals("what came before the stop stays refused", Code.STOPPED, refusal { waiting.begin() })
        gate.pass().begin()
    }

    @Test
    fun `a command for another request than the one going on`() {
        gate.requested("r1")
        gate.pass("r1").begin()
        gate.pass().begin()
        assertEquals(Code.STOPPED, refusal { gate.pass("r0").begin() })
        assertEquals(Code.STOPPED, refusal { gate.pass("").begin() })
        gate.stop()
        gate.requested("r2")
        assertEquals("sent before the Mac knew of the stop", Code.STOPPED, refusal { gate.pass("r1").begin() })
        gate.pass("r2").begin()
        // Said while it works: it goes on with both.
        gate.requested("r3")
        gate.pass("r2").begin()
        gate.pass("r3").begin()
        gate.answered("r2")
        assertEquals(Code.STOPPED, refusal { gate.pass("r2").begin() })
        val waiting = gate.pass("r3")
        gate.settled()
        assertEquals(Code.STOPPED, refusal { waiting.begin() })
        gate.pass().begin()
    }

    @Test
    fun `a touch ends what runs, and a second has to pass`() {
        gate.requested()
        time += 1
        val running = gate.pass().also { it.begin() }
        assertTrue(gate.touch())
        assertEquals(Code.TOUCHED, refusal { running.check() })
        assertEquals(Code.TOUCHED, refusal { gate.pass().begin() })
        time += 900
        assertFalse("the Mac was told already", gate.touch())
        time += 900
        assertEquals(Code.TOUCHED, refusal { gate.pass().begin() })
        time += 100
        gate.pass().begin()
    }

    @Test
    fun `a touch when nothing is going on is nobody's business`() {
        assertFalse(gate.touch())
        gate.requested()
        gate.settled()
        time += 5_000
        assertFalse(gate.touch())
        gate.started()
        time += 5_000
        assertTrue("but it is during a command", gate.touch())
    }

    @Test
    fun `the finger that sent the request doesn't interrupt it`() {
        gate.touch()
        gate.requested()
        // Word of it may come a moment later than the request it made.
        time += 30
        assertFalse(gate.touch(ago = 60))
        gate.pass().begin()
    }

    @Test
    fun `a yes lasts ten seconds and one press`() {
        gate.requested()
        assertFalse(gate.approved())
        gate.yes(pressed = true)
        time += Gate.YES_MS - 1
        assertTrue(gate.approved())
        time += 1
        assertFalse(gate.approved())
        gate.yes(pressed = false)
        assertTrue(gate.approved())
        gate.spend()
        assertFalse(gate.approved())
        gate.yes(pressed = true)
        gate.no()
        assertFalse(gate.approved())
    }

    @Test
    fun `a yes by itself doesn't let the Mac in, a pressed one does`() {
        gate.yes(pressed = false)
        assertFalse(gate.open())
        assertFalse(gate.approved())
        gate.yes(pressed = true)
        assertTrue(gate.open())
    }

    @Test
    fun `stop and a new request take a yes back`() {
        gate.requested()
        gate.yes(pressed = true)
        gate.stop()
        assertFalse(gate.approved())
        gate.requested()
        assertFalse(gate.approved())
        gate.yes(pressed = true)
        gate.requested()
        assertFalse(gate.approved())
        if (!gate.open()) fail()
    }
}
