package dev.wifiquota.shared

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Human-typed recovery code. It is generated once at setup and shown once.
 * Only a salted SHA-256 digest is stored, inside the already-encrypted preferences file.
 */
object RecoveryCode {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val LENGTH = 20
    private val rng = SecureRandom()

    fun generate(): String {
        // 20 symbols from a 32-symbol alphabet: 100 bits of entropy, no modulo bias.
        val raw = ByteArray(LENGTH).also(rng::nextBytes)
        return group(buildString { raw.forEach { append(ALPHABET[it.toInt() and 31]) } })
    }

    fun normalize(text: String): String = buildString {
        text.uppercase().forEach { c ->
            when (c) {
                'O' -> append('0')
                'I', 'L' -> append('1')
                else -> if (c in ALPHABET) append(c)
            }
        }
    }

    fun valid(text: String): Boolean = normalize(text).length == LENGTH

    fun newSalt(): ByteArray = ByteArray(16).also(rng::nextBytes)

    fun hash(code: String, salt: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        digest.update("dev.wifiquota/recovery/v1\u0000".toByteArray(Charsets.US_ASCII))
        digest.update(normalize(code).toByteArray(Charsets.US_ASCII))
        return digest.digest()
    }

    fun matches(code: String, salt: ByteArray, expected: ByteArray): Boolean =
        valid(code) && MessageDigest.isEqual(expected, hash(code, salt))

    private fun group(body: String) = body.chunked(5).joinToString("-")
}
