package dev.bikescreen

import android.content.Context
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Apex's own link security, so neither phone shows Android's Bluetooth pairing prompts.
 *
 * The bike's QR carries a random 128-bit key (the camera is the private channel). Each connection:
 *   main → bike  [1][Nm 16]                    a fresh random number
 *   bike → main  [2][Nb 16][proof("bike") 16]  the bike shows it knows the key
 *   main → bike  [3][proof("main") 16]         the phone shows it knows the key
 * Then both derive one key per direction from (key, Nm, Nb), and every message is AES-GCM sealed
 * with a counter nonce: tampered, replayed or foreign packets don't open, and fresh keys per
 * connection mean a counter is never reused under the same key.
 */
class Link(key: ByteArray, nm: ByteArray, nb: ByteArray, isMain: Boolean) {
    private val sendKey = SecretKeySpec(derive(key, if (isMain) "m2b" else "b2m", nm, nb), "AES")
    private val recvKey = SecretKeySpec(derive(key, if (isMain) "b2m" else "m2b", nm, nb), "AES")
    private var sent = 0L
    private var received = 0L

    fun seal(plain: ByteArray): ByteArray = gcm(Cipher.ENCRYPT_MODE, sendKey, sent++).doFinal(plain)

    /** The radio refused the last sealed packet: its number goes again. */
    fun undo() { sent-- }

    /** The message, or null if it's forged, out of order or from another key. */
    fun open(sealed: ByteArray): ByteArray? =
        runCatching { gcm(Cipher.DECRYPT_MODE, recvKey, received).doFinal(sealed) }.getOrNull()?.also { received++ }

    private fun gcm(mode: Int, k: SecretKeySpec, n: Long) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, k, GCMParameterSpec(TAG * 8, ByteBuffer.allocate(12).putLong(4, n).array()))
    }

    companion object {
        const val TAG = 16 // bytes each sealed packet grows by
        const val HELLO: Byte = 1
        const val REPLY: Byte = 2
        const val PROOF: Byte = 3

        fun random16() = ByteArray(16).also { SecureRandom().nextBytes(it) }

        /** What a side sends to show it holds the key, bound to this connection's two random numbers. */
        fun proof(key: ByteArray, who: String, nm: ByteArray, nb: ByteArray) = derive(key, who, nm, nb)

        private fun derive(key: ByteArray, label: String, nm: ByteArray, nb: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(key, "HmacSHA256"))
                update(label.toByteArray()); update(nm); update(nb)
                doFinal().copyOf(16)
            }

        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        fun unhex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}

/** The bike's link key, made once; it goes in the pairing QR. */
fun linkKeyHex(ctx: Context): String {
    val prefs = ctx.getSharedPreferences("bikescreen", Context.MODE_PRIVATE)
    return prefs.getString("linkKey", null)
        ?: Link.hex(Link.random16()).also { prefs.edit().putString("linkKey", it).apply() }
}
