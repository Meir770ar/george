package app.george.phone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.george.phone.core.Pairing
import app.george.phone.core.PairingStore
import app.george.phone.core.Proof
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The pairing key, encrypted with one that never leaves the phone's secure hardware.
 * The addresses and device id are bound to it, so they can't be changed without the key.
 *
 * `host` holds them all, the one that worked last first, with commas between. Version 0.1 knew
 * of one address only, and what it saved reads the same.
 */
class KeyStorePairing(context: Context) : PairingStore {
    private val prefs = context.getSharedPreferences("pairing", Context.MODE_PRIVATE)

    override fun load(): Pairing? {
        val host = prefs.getString("host", null) ?: return null
        val device = prefs.getString("device", null) ?: return null
        val port = prefs.getInt("port", 0)
        val iv = prefs.getString("iv", null)?.let(Proof::decode) ?: return null
        val sealed = prefs.getString("key", null)?.let(Proof::decode) ?: return null
        return try {
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, wrapping(create = false) ?: return null, GCMParameterSpec(128, iv))
            cipher.updateAAD("$host|$port|$device".toByteArray())
            Pairing(host.split(','), port, device, cipher.doFinal(sealed))
        } catch (_: GeneralSecurityException) {
            // Can't be read any more, so it's as good as gone: the phone has to be paired again.
            null
        }
    }

    override fun save(pairing: Pairing) {
        val host = pairing.hosts.joinToString(",")
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, wrapping(create = true))
        cipher.updateAAD("$host|${pairing.port}|${pairing.device}".toByteArray())
        val sealed = cipher.doFinal(pairing.key)
        val kept = prefs.edit()
            .putString("host", host)
            .putInt("port", pairing.port)
            .putString("device", pairing.device)
            .putString("iv", Proof.encode(cipher.iv))
            .putString("key", Proof.encode(sealed))
            .commit()
        check(kept)
    }

    /** Kept with the device id it was pressed for, so it can't pass to another computer. */
    override var always: Boolean
        get() = prefs.getString("always", null)?.let { it == prefs.getString("device", null) } == true
        set(value) {
            prefs.edit().apply { if (value) putString("always", prefs.getString("device", null)) else remove("always") }.commit()
        }

    override fun forget() {
        prefs.edit().clear().commit()
        runCatching { KeyStore.getInstance(STORE).apply { load(null) }.deleteEntry(NAME) }
    }

    private fun wrapping(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(NAME, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val maker = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
        maker.init(
            KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return maker.generateKey()
    }

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val NAME = "george-pairing"
        const val CIPHER = "AES/GCM/NoPadding"
    }
}
