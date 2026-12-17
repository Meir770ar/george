package app.george.phone.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WireTest {
    private val tailnet = HostPolicy(loopback = false)
    private val debug = HostPolicy(loopback = true)

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `proofs are HMAC-SHA256, as in RFC 4231`() {
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", hex(Proof.of("Jefe".toByteArray(), "what do ya want for nothing?")))
        assertEquals("b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7", hex(Proof.of(ByteArray(20) { 0x0b }, "Hi There")))
    }

    @Test
    fun `proofs are checked`() {
        val key = ByteArray(32) { it.toByte() }
        val good = Proof.text(key, "mac:abc")
        assertTrue(Proof.matches(key, "mac:abc", good))
        assertFalse(Proof.matches(key, "phone:abc", good))
        assertFalse(Proof.matches(ByteArray(32), "mac:abc", good))
        for (bad in listOf("", "not base64!", good.drop(4))) assertFalse(Proof.matches(key, "mac:abc", bad))
    }

    private val key = ByteArray(32) { (it * 7).toByte() }
    private val nonceB = Proof.encode(ByteArray(32) { 9 })

    private fun challenge(hello: JSONObject, with: ByteArray = key, who: String = "mac", b: String = nonceB) =
        JSONObject().put("t", "challenge").put("nonce", b).put("proof", Proof.text(with, "$who:${hello.getString("nonce")}:$b"))

    @Test
    fun `the way in goes as agreed`() {
        val shake = Handshake("dev1", key)
        assertEquals("hello", shake.hello.getString("t"))
        assertEquals(2, shake.hello.getInt("v"))
        assertEquals("dev1", shake.hello.getString("device"))
        val nonceA = shake.hello.getString("nonce")
        assertEquals(32, Proof.decode(nonceA)!!.size)
        val step = shake.hear(challenge(shake.hello)) as Handshake.In
        assertEquals("proof", step.proof.getString("t"))
        assertEquals(Proof.text(key, "phone:$nonceA:$nonceB"), step.proof.getString("proof"))
        // Each side's seals are the other's to open.
        val nonces = "$nonceA:$nonceB"
        assertEquals("hi", String(Seal(key, "phone", nonces).open(step.keys.ours.close("hi".toByteArray()))!!))
        assertEquals("yo", String(step.keys.theirs.open(Seal(key, "mac", nonces).close("yo".toByteArray()))!!))
        assertEquals("only once", Handshake.Fail(Handshake.Why.OUT_OF_ORDER), shake.hear(challenge(shake.hello)))
    }

    @Test
    fun `no proof goes to a Mac without the key`() {
        fun refused(answer: (JSONObject) -> JSONObject): Handshake.Step = Handshake("dev1", key).let { it.hear(answer(it.hello)) }
        val wrong = Handshake.Fail(Handshake.Why.WRONG_PROOF)
        assertEquals(wrong, refused { challenge(it, with = ByteArray(32)) })
        assertEquals("its own kind of proof, sent back", wrong, refused { challenge(it, who = "phone") })
        assertEquals("for another hello", wrong, refused { challenge(Handshake("dev1", key).hello) })
        assertEquals("with another nonce", wrong, refused { challenge(it).put("nonce", Proof.encode(ByteArray(32) { 8 })) })
        assertEquals(Handshake.Fail(Handshake.Why.OUT_OF_ORDER), refused { challenge(it, b = Proof.encode(ByteArray(8))) })
    }

    @Test
    fun `nothing else counts in clear`() {
        for (early in listOf("ready", "do", "confirm", "answer", "paired")) {
            assertEquals(Handshake.Fail(Handshake.Why.OUT_OF_ORDER), Handshake("d", key).hear(JSONObject().put("t", early)))
        }
        assertEquals(Handshake.Ignore, Handshake("d", key).hear(JSONObject("""{"t":"something new"}""")))
        assertEquals(Handshake.Fail(Handshake.Why.UNKNOWN_HERE), Handshake("d", key).hear(JSONObject("""{"t":"unpaired"}""")))
        assertEquals(Handshake.Fail(Handshake.Why.REFUSED), Handshake("d", key).hear(JSONObject("""{"t":"refused","why":"call this number"}""")))
    }

    private val agreed = Proof.encode(ByteArray(32) { 1 }) + ":" + Proof.encode(ByteArray(32) { 2 })
    private fun seal(who: String = "mac") = Seal(ByteArray(32), who, agreed)
    private val ready = """{"t":"ready"}""".toByteArray()

    @Test
    fun `the first sealed message is the one in PHONE md`() {
        val sealed = seal().close(ready)
        assertEquals("c02f7ea16704c4ac3d45f9c8e67c1ef6980d7b7a34a2bc85e46a490c9c", hex(sealed))
        assertEquals(String(ready), String(seal().open(sealed)!!))
    }

    @Test
    fun `what is sealed opens once, in order, unchanged and from the other side`() {
        val mac = seal()
        val (one, two, three) = List(3) { mac.close(ready) }
        assertFalse(one.contentEquals(two))
        seal().let {
            assertNotNull(it.open(one))
            assertNotNull(it.open(two))
            assertNull("twice", it.open(two))
            assertNull("and it's over", it.open(three))
        }
        assertNull("out of order", seal().open(two))
        seal().let {
            assertNotNull(it.open(one))
            assertNull("one is missing", it.open(three))
        }
        for (at in one.indices) assertNull("byte $at", seal().open(one.clone().also { it[at] = (it[at].toInt() xor 1).toByte() }))
        assertNull("cut short", seal().open(one.copyOf(one.size - 1)))
        for (n in listOf(0, 1, 15, 16)) assertNull(seal().open(ByteArray(n)))
        assertNull("the phone's own, sent back", seal().open(seal("phone").close(ready)))
        assertNull("from another connection", Seal(ByteArray(32), "mac", agreed.reversed()).open(one))
    }

    private val code = "ABCD2345EFGH6789"

    @Test
    fun `pairing links`() {
        val good = Invitation.parse("george://pair?host=192.168.1.20,100.101.2.3&port=7430&code=$code", tailnet)
        assertEquals(Invitation(listOf("192.168.1.20", "100.101.2.3"), 7430, code), good)
        assertEquals(good, Invitation.parse("george://pair?host=192.168.1.20%2C100.101.2.3&port=7430&code=$code", tailnet))
        assertEquals(7430, Invitation.parse("george://pair?host=100.101.2.3&code=$code", tailnet)!!.port)
        assertFalse("the code isn't printed", good.toString().contains(code))
        val many = (1..20).joinToString(",") { "10.0.0.$it" }
        assertEquals(8, Invitation.parse("george://pair?host=$many&port=7430&code=$code", tailnet)!!.hosts.size)
        for (
        bad in listOf(
            "https://pair?host=100.101.2.3&port=7430&code=$code",
            "george://other?host=100.101.2.3&port=7430&code=$code",
            "george://pair@evil?host=100.101.2.3&port=7430&code=$code",
            "george://x@pair?host=100.101.2.3&port=7430&code=$code",
            "george://pair/deeper?host=100.101.2.3&port=7430&code=$code",
            "george://pair?host=100.101.2.3&port=7430&code=12345678",
            "george://pair?host=100.101.2.3&port=7430&code=${code}0",
            "george://pair?host=100.101.2.3&port=7430&code=UBCD2345EFGH6789",
            "george://pair?host=100.101.2.3&port=0&code=$code",
            "george://pair?host=100.101.2.3&port=70000&code=$code",
            "george://pair?host=100.101.2.3&port=-1&code=$code",
            "george://pair?host=evil.com&port=7430&code=$code",
            "george://pair?host=192.168.1.20,8.8.8.8&port=7430&code=$code",
            "george://pair?host=,&port=7430&code=$code",
            "george://pair?host=100.101.2.3&host=100.101.2.4&port=7430&code=$code",
            "george://pair?host=100.101.2.3%40evil.com&port=7430&code=$code",
            "george://pair?port=7430&code=$code",
            "george://pair", "", "nonsense",
        )
        ) {
            assertNull(bad, Invitation.parse(bad, tailnet))
        }
    }

    @Test
    fun `values typed by hand`() {
        for (typed in listOf("abcd-2345-efgh-6789", " ABCD 2345 EFGH 6789 ", "abcd2345efgh6789", "ABCD–2345–EFGH–6789")) {
            assertEquals(Invitation(listOf("192.168.1.20"), 7430, code), Invitation.of(" 192.168.1.20 ", "7430", typed, tailnet))
        }
        assertEquals("0110000000000000", Invitation.of("10.0.0.1", "7430", "oIlo-oooo-0000-0000", tailnet)!!.code)
        assertEquals(listOf("192.168.1.20", "100.64.0.1"), Invitation.of("192.168.1.20, 100.64.0.1", "7430", code, tailnet)!!.hosts)
        assertNull(Invitation.of("100.64.0.1", "", code, tailnet))
        assertNull(Invitation.of("", "7430", code, tailnet))
        assertNull(Invitation.of("100.64.0.1", "7430", "ABCD2345EFGH678١", tailnet))
        assertEquals("ABCD-2", Invitation.shownCode("abcd2"))
        assertEquals("ABCD", Invitation.shownCode("abcd-"))
        assertEquals("ABCD-2345-EFGH-6789", Invitation.shownCode(code + "XX"))
    }

    @Test
    fun `only private addresses and the tailnet's`() {
        for (
        host in listOf(
            "100.64.0.0", "100.90.12.34", "100.127.255.255", "10.0.0.1", "10.255.255.255", "172.16.0.1", "172.31.255.255", "192.168.0.1", "192.168.255.255",
        )
        ) {
            assertTrue(host, tailnet.allows(host))
        }
        for (
        host in listOf(
            "100.63.255.255", "100.128.0.0", "9.255.255.255", "11.0.0.0", "172.15.255.255", "172.32.0.0", "192.167.1.1", "192.169.1.1", "169.254.1.1", "8.8.8.8",
            "0.0.0.0", "224.0.0.251", "255.255.255.255", "127.0.0.1", "localhost", "0x64.64.0.1", "100.064.0.1", "010.0.0.1", "100.64.0.256", "192.168.1", "3232235777",
            "100.64.1", "100.64.0.1.", " 100.64.0.1", "100.64.0.1.evil.com", "::ffff:100.64.0.1", "",
        )
        ) {
            assertFalse(host, tailnet.allows(host))
        }
        assertTrue(debug.allows("127.0.0.1"))
        assertFalse(debug.allows("8.8.8.8"))
        assertFalse(debug.allows("localhost"))
        assertTrue(HostPolicy.isTailnet("100.64.0.1"))
        assertFalse(HostPolicy.isTailnet("10.64.0.1"))
    }

    @Test
    fun `waits double up to half a minute`() {
        val backoff = Backoff()
        assertEquals(listOf(1, 2, 4, 8, 16, 30, 30), List(7) { (backoff.next() / 1000).toInt() })
        backoff.reset()
        assertEquals(1000, backoff.next())
    }

    @Test
    fun `recordings say what they are`() {
        val wav = Wav.of(ByteArray(320))
        assertEquals(364, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals(16_000, java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(24))
        assertTrue("the longest fits in a message", (Wav.MOST_BYTES + 44) / 3 * 4 + 1_000 < BIGGEST_FRAME)
        assertNotNull(parse("""{"t":"x"}"""))
        assertNull(parse("nope"))
    }
}
