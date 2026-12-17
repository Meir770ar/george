package app.george.phone.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Against the Mac's own code rather than a stand-in. How to run it is in phone.rs, at `a_door_for_the_phone`. */
class RealMacTest {
    /** A network that won't have us, as a VPN that can't be gone around. */
    private object NoWay : SocketFactory() {
        override fun createSocket(): Socket = throw IOException("not allowed")
        override fun createSocket(host: String, port: Int): Socket = createSocket()
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = createSocket()
        override fun createSocket(host: InetAddress, port: Int): Socket = createSocket()
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = createSocket()
    }

    @Test
    fun `pairs and connects, by the second way when the first is closed`() {
        val link = System.getenv("REAL_MAC")
        assumeTrue(link != null)
        val loop = Executors.newSingleThreadScheduledExecutor()
        val states = LinkedBlockingQueue<Connection>()
        var saved: Pairing? = null
        val store = object : PairingStore {
            override fun load() = saved
            override fun save(pairing: Pairing) {
                saved = pairing
            }

            override fun forget() {
                saved = null
            }

            override var always = false
        }
        val listener = object : PhoneClient.Listener {
            override fun connection(state: Connection) {
                states += state
            }

            override fun message(message: JSONObject) = Unit
        }
        val client = PhoneClient(store, HostPolicy(loopback = true), loop, listener, sockets = { listOf(NoWay, null) })
        val done = LinkedBlockingQueue<Paired>()
        client.start()
        client.pair(Invitation.parse(link!!, HostPolicy(loopback = true))!!, "Interop") { done += it }
        assertEquals(Paired.Yes, done.poll(15, TimeUnit.SECONDS))
        while (true) {
            val state = states.poll(10, TimeUnit.SECONDS) ?: throw AssertionError("never connected")
            if (state is Connection.Ready) break
        }
        client.stop()
        loop.shutdown()
    }
}
