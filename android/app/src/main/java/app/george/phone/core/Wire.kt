package app.george.phone.core

import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

const val DEFAULT_PORT = 7430
const val BIGGEST_FRAME = 8 * 1024 * 1024

/** A message as JSON, or null if it isn't one. */
fun parse(text: String): JSONObject? = try {
    JSONObject(text)
} catch (_: JSONException) {
    null
}

object Proof {
    fun of(key: ByteArray, text: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(text.toByteArray(Charsets.UTF_8))
    }

    fun text(key: ByteArray, text: String): String = encode(of(key, text))

    /** Compared in constant time. */
    fun matches(key: ByteArray, text: String, proof: String): Boolean {
        val theirs = decode(proof) ?: return false
        return MessageDigest.isEqual(of(key, text), theirs)
    }

    fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun decode(text: String): ByteArray? = try {
        Base64.getDecoder().decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * Seals or opens what goes one way over one connection: AES-256-GCM, with a key of its own
 * and the messages so far as the nonce. So nothing opens twice, out of order, changed, or
 * on the other side's behalf. Not for several threads at once.
 */
class Seal(key: ByteArray, who: String, nonces: String) {
    private val key = SecretKeySpec(Proof.of(key, "$who-seals:$nonces"), "AES")
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private var count = 0L
    private var broken = false

    private fun next(mode: Int) {
        // 4 zero bytes, then the count in 8.
        cipher.init(mode, key, GCMParameterSpec(TAG * 8, ByteBuffer.allocate(12).putLong(4, count).array()))
        count++
    }

    fun close(plain: ByteArray): ByteArray {
        next(Cipher.ENCRYPT_MODE)
        return cipher.doFinal(plain)
    }

    /** Null if it wasn't sealed by the other side as its next message. Nothing opens after that. */
    fun open(sealed: ByteArray): ByteArray? {
        if (broken) return null
        return try {
            next(Cipher.DECRYPT_MODE)
            cipher.doFinal(sealed)
        } catch (_: GeneralSecurityException) {
            broken = true
            null
        }
    }

    companion object {
        const val TAG = 16
    }
}

/** Which addresses the app will talk to: private ones and the tailnet's, written as numbers. */
class HostPolicy(private val loopback: Boolean) {
    fun allows(host: String): Boolean {
        val (a, b) = octets(host) ?: return false
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || isTailnet(host) || (loopback && a == 127)
    }

    companion object {
        /** No Mac has more than a few; a list longer than this isn't from one. */
        const val MOST = 8

        /** 100.64.0.0/10, which Tailscale hands out. */
        fun isTailnet(host: String): Boolean = octets(host)?.let { (a, b) -> a == 100 && b in 64..127 } == true

        /** The four numbers of a plain dotted address. Names and odd spellings aren't addresses. */
        fun octets(host: String): List<Int>? {
            val parts = host.split('.')
            if (parts.size != 4) return null
            return parts.map { part ->
                val plain = part.length in 1..3 && part.all { it in '0'..'9' } && (part == "0" || part[0] != '0')
                if (!plain) return null
                part.toInt().also { if (it > 255) return null }
            }
        }
    }
}

/** What a pairing code says: where the Mac may be, best first, and the code to prove itself with. */
data class Invitation(val hosts: List<String>, val port: Int, val code: String) {
    override fun toString() = "Invitation($hosts:$port)"

    companion object {
        /** `george://pair?host=192.168.1.20,100.x.y.z&port=7430&code=ABCD2345EFGH6789`, or null if it's anything else. */
        fun parse(link: String, policy: HostPolicy): Invitation? {
            val uri = try {
                URI(link.trim())
            } catch (_: URISyntaxException) {
                return null
            }
            if (!uri.scheme.equals("george", ignoreCase = true) || uri.host != "pair" || uri.port != -1) return null
            if (uri.userInfo != null || !(uri.path.isNullOrEmpty() || uri.path == "/")) return null
            val fields = HashMap<String, String>()
            for (pair in (uri.rawQuery ?: return null).split('&')) {
                val at = pair.indexOf('=')
                if (at <= 0) continue
                val value = try {
                    URLDecoder.decode(pair.substring(at + 1), "UTF-8")
                } catch (_: IllegalArgumentException) {
                    return null
                }
                // The same thing said twice: one of them isn't what the user is shown.
                if (fields.put(pair.substring(0, at), value) != null) return null
            }
            return of(fields["host"] ?: return null, fields["port"] ?: "$DEFAULT_PORT", fields["code"] ?: return null, policy)
        }

        /** The values typed by hand. */
        fun of(host: String, port: String, code: String, policy: HostPolicy): Invitation? {
            val hosts = host.split(',', ' ', '\n').filter { it.isNotEmpty() }.distinct().take(HostPolicy.MOST)
            val number = port.trim().takeIf { p -> p.length in 1..5 && p.all { it in '0'..'9' } }?.toInt() ?: return null
            // One that isn't allowed spoils the rest: it isn't a link from George.
            if (hosts.isEmpty() || !hosts.all(policy::allows) || number !in 1..65535) return null
            val plain = plainCode(code)
            if (plain.length != CODE_LENGTH || plain.any { it !in CODE_LETTERS }) return null
            return Invitation(hosts, number, plain)
        }

        const val CODE_LENGTH = 16
        const val CODE_LETTERS = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        /** As the Mac has it, however it was typed. Letters that aren't in any code are left in. */
        fun plainCode(typed: String): String = buildString {
            for (c in typed.uppercase(Locale.ROOT)) {
                when {
                    c == 'O' -> append('0')
                    c == 'I' || c == 'L' -> append('1')
                    c.isLetterOrDigit() -> append(c)
                }
            }
        }

        /** 4-4-4-4, as it's shown. */
        fun shownCode(typed: String): String = plainCode(typed).take(CODE_LENGTH).chunked(4).joinToString("-")
    }
}

/** A Mac this phone is paired with, and its addresses: the one that worked last comes first. */
class Pairing(val hosts: List<String>, val port: Int, val device: String, val key: ByteArray) {
    override fun toString() = "Pairing($hosts:$port)"
}

/**
 * The way in, from the phone's side, for one connection: three messages in clear, in which
 * the Mac proves first that it has the key. What follows is sealed with [Keys].
 */
class Handshake(private val device: String, private val key: ByteArray, random: SecureRandom = SecureRandom()) {
    class Keys(val ours: Seal, val theirs: Seal)

    sealed interface Step
    /** Send this in clear, and nothing in clear after it. */
    class In(val proof: JSONObject, val keys: Keys) : Step
    /** Not our Mac, or not behaving like it: close. */
    data class Fail(val why: Why) : Step
    data object Ignore : Step

    enum class Why { WRONG_PROOF, UNKNOWN_HERE, REFUSED, OUT_OF_ORDER }

    private val nonce = Proof.encode(ByteArray(32).also(random::nextBytes))
    private var over = false

    val hello: JSONObject = JSONObject().put("t", "hello").put("v", 2).put("device", device).put("nonce", nonce)

    /** What came as text. */
    fun hear(message: JSONObject): Step {
        if (over) return Fail(Why.OUT_OF_ORDER)
        return when (message.optString("t")) {
            "challenge" -> {
                over = true
                val theirs = message.optString("nonce")
                val nonces = "$nonce:$theirs"
                when {
                    Proof.decode(theirs)?.size != 32 -> Fail(Why.OUT_OF_ORDER)
                    !Proof.matches(key, "mac:$nonces", message.optString("proof")) -> Fail(Why.WRONG_PROOF)
                    else -> In(
                        JSONObject().put("t", "proof").put("proof", Proof.text(key, "phone:$nonces")),
                        Keys(ours = Seal(key, "phone", nonces), theirs = Seal(key, "mac", nonces)),
                    )
                }
            }
            // Whoever this is hasn't proved anything, so it isn't a reason to forget the key,
            // nor are its words for showing.
            "unpaired" -> fail(Why.UNKNOWN_HERE)
            "refused" -> fail(Why.REFUSED)
            "ready", "do", "confirm", "heard", "status", "answer", "paired" -> fail(Why.OUT_OF_ORDER)
            else -> Ignore
        }
    }

    private fun fail(why: Why): Step {
        over = true
        return Fail(why)
    }
}

/** 1 s, doubling, at most 30 s. */
class Backoff(private val first: Long = 1_000, val most: Long = 30_000) {
    private var next = first

    fun next(): Long = next.also { next = (next * 2).coerceAtMost(most) }

    fun reset() {
        next = first
    }
}
