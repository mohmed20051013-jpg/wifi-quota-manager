package dev.wifiquota.shared

import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.US_ASCII
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** A signed, authenticated command. The payload is readable, not encrypted. */
object TokenManager {
    enum class Unit { MB, GB }
    enum class Action(val code: Byte) { ADD(1), RESET(2), RELEASE(3), PAUSE(4) }
    enum class Error { INVALID_CODE, BAD_SIGNATURE, WRONG_DEVICE, REUSED_COUNTER }
    data class Command(val deviceId: String, val action: Action, val megabytes: Long, val counter: Long)
    data class Pairing(val deviceId: String, val secret: ByteArray)
    sealed interface Result {
        data class Valid(val command: Command) : Result
        data class Rejected(val error: Error) : Result
    }

    const val BYTES_PER_MB = 1_048_576L
    const val MAX_MB = 1_048_576L
    /** A pause code carries minutes in the amount field; a week is the ceiling. */
    const val MAX_PAUSE_MINUTES = 10_080L
    private const val KEY_BYTES = 32
    private const val PAYLOAD_BYTES = 50
    private val ids = Regex("[0-9a-f]{32}")
    private val numeric = Regex("[0-9]{1,10}(?:[.,][0-9]{1,9})?")
    private val rng = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    /** Quota uses binary units; round half up to the nearest whole MiB after conversion. */
    fun toMegabytes(amount: String, unit: Unit): Long {
        val clean = buildString {
            amount.trim().forEach { c -> append(when (c) {
                in '٠'..'٩', in '۰'..'۹' -> Character.digit(c, 10).digitToChar()
                '٫' -> '.'
                else -> c
            }) }
        }
        require(numeric.matches(clean))
        val multiplier = if (unit == Unit.GB) BigDecimal(1024) else BigDecimal.ONE
        return BigDecimal(clean.replace(',', '.')).multiply(multiplier)
            .setScale(0, RoundingMode.HALF_UP).longValueExact().also { require(it in 1..MAX_MB) }
    }

    fun newPairing(): Pairing {
        val id = ByteArray(16).also(rng::nextBytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        return Pairing(id, ByteArray(KEY_BYTES).also(rng::nextBytes))
    }
    fun exportPairing(pairing: Pairing): String {
        require(ids.matches(pairing.deviceId) && pairing.secret.size == KEY_BYTES)
        return "WQP1.${pairing.deviceId}.${encoder.encodeToString(pairing.secret)}"
    }
    fun importPairing(text: String): Pairing? {
        val parts = text.trim().takeIf { it.length <= 96 }?.split('.') ?: return null
        if (parts.size != 3 || parts[0] != "WQP1" || !ids.matches(parts[1])) return null
        val secret = decodeCanonical(parts[2]) ?: return null
        return if (secret.size == KEY_BYTES) Pairing(parts[1], secret) else null
    }

    fun generate(secret: ByteArray, deviceId: String, action: Action, amount: String, unit: Unit, counter: Long): String =
        generate(secret, Command(deviceId, action,
            if (action == Action.ADD || action == Action.RESET) toMegabytes(amount, unit) else 0L, counter))

    /** A pause command carries whole minutes of suspended blocking. */
    fun pause(secret: ByteArray, deviceId: String, minutes: Long, counter: Long): String =
        generate(secret, Command(deviceId, Action.PAUSE, minutes, counter))

    fun generate(secret: ByteArray, command: Command): String {
        require(secret.size == KEY_BYTES && valid(command))
        val payload = ByteBuffer.allocate(PAYLOAD_BYTES).put(1).put(command.action.code)
            .put(command.deviceId.toByteArray(US_ASCII)).putLong(command.megabytes).putLong(command.counter).array()
        return "WQT1.${encoder.encodeToString(payload)}.${encoder.encodeToString(mac(secret, payload))}"
    }

    /** The caller must commit the accepted counter and command result in a *single* transaction. */
    fun verify(code: String, secret: ByteArray, expectedDeviceId: String, lastCounter: Long): Result {
        fun reject(error: Error) = Result.Rejected(error)
        val values = code.trim().takeIf { it.length == 116 }?.split('.') ?: return reject(Error.INVALID_CODE)
        if (values.size != 3 || values[0] != "WQT1" || secret.size != KEY_BYTES) return reject(Error.INVALID_CODE)
        val payload = decodeCanonical(values[1])?.takeIf { it.size == PAYLOAD_BYTES } ?: return reject(Error.INVALID_CODE)
        val encodedMac = decodeCanonical(values[2])?.takeIf { it.size == KEY_BYTES } ?: return reject(Error.INVALID_CODE)
        val buffer = ByteBuffer.wrap(payload)
        if (buffer.get() != 1.toByte()) return reject(Error.INVALID_CODE)
        val action = buffer.get().let { tag -> Action.entries.find { it.code == tag } } ?: return reject(Error.INVALID_CODE)
        val id = ByteArray(32).also { buffer.get(it) }.toString(US_ASCII)
        if (!ids.matches(id)) return reject(Error.INVALID_CODE)
        if (id != expectedDeviceId) return reject(Error.WRONG_DEVICE)
        if (!MessageDigest.isEqual(encodedMac, mac(secret, payload))) return reject(Error.BAD_SIGNATURE)
        val command = Command(id, action, buffer.long, buffer.long)
        if (!valid(command)) return reject(Error.INVALID_CODE)
        if (command.counter <= lastCounter) return reject(Error.REUSED_COUNTER)
        return Result.Valid(command)
    }

    private fun valid(command: Command) = ids.matches(command.deviceId) && command.counter > 0 && when (command.action) {
        Action.ADD, Action.RESET -> command.megabytes in 1..MAX_MB
        Action.RELEASE -> command.megabytes == 0L
        Action.PAUSE -> command.megabytes in 1..MAX_PAUSE_MINUTES
    }

    private fun decodeCanonical(text: String): ByteArray? = runCatching { decoder.decode(text) }.getOrNull()
        ?.takeIf { encoder.encodeToString(it) == text }

    private fun mac(secret: ByteArray, payload: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(secret, "HmacSHA256"))
        update("dev.wifiquota/token/v1\u0000".toByteArray(US_ASCII))
        doFinal(payload)
    }
}
