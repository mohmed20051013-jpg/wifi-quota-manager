package dev.wifiquota.shared

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

// Android Keystore holds the AES key; no reusable PIN or shared secret ships in source.
@Suppress("DEPRECATION")
fun encryptedStore(context: Context, name: String): SharedPreferences = EncryptedSharedPreferences.create(
    context, name, MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
)

fun digits(value: String) = value.mapNotNull { c -> Character.digit(c, 10).takeIf { it >= 0 }?.digitToChar() }.joinToString("")

class PinGuard(private val context: Context, private val preferences: SharedPreferences) {
    sealed interface Check {
        data object OK : Check
        data class Wrong(val attemptsLeft: Int) : Check
        data class Locked(val seconds: Long) : Check
        data object StorageError : Check
    }
    companion object {
        private const val LOCK_MS = 30L * 60 * 1000
        private val format = Regex("[0-9]{5}")
        private val mutex = Any()
    }
    val configured get() = preferences.contains("pin_hash")
    private fun boot() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    fun set(pin: String, edit: SharedPreferences.Editor = preferences.edit()): Boolean = synchronized(mutex) {
        if (!format.matches(pin) || configured) return false
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val enc = Base64.getEncoder()
        edit.putString("pin_salt", enc.encodeToString(salt))
            .putString("pin_hash", enc.encodeToString(hash(pin, salt))).commit()
    }
    /** Recovery path only: the caller has already proven the recovery code. */
    fun reset(pin: String): Boolean = synchronized(mutex) {
        if (!format.matches(pin)) return false
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val enc = Base64.getEncoder()
        preferences.edit().putString("pin_salt", enc.encodeToString(salt))
            .putString("pin_hash", enc.encodeToString(hash(pin, salt)))
            .remove("pin_failures").remove("pin_until_wall").remove("pin_until_elapsed").remove("pin_boot")
            .commit()
    }

    fun verify(pin: String): Check = synchronized(mutex) {
        try {
            val elapsed = SystemClock.elapsedRealtime()
            val now = System.currentTimeMillis()
            val deadline = preferences.getLong("pin_until_wall", 0L)
            val currentBoot = boot()
            val elapsedLeft = if (currentBoot >= 0 && currentBoot == preferences.getInt("pin_boot", -2)) {
                preferences.getLong("pin_until_elapsed", 0L) - elapsed
            } else 0L
            val left = if (currentBoot >= 0 && currentBoot == preferences.getInt("pin_boot", -2)) elapsedLeft else deadline - now
            if (left > 0L) return Check.Locked((left + 999L) / 1000L)
            val dec = Base64.getDecoder()
            val salt = dec.decode(preferences.getString("pin_salt", null) ?: return Check.StorageError)
            val expected = dec.decode(preferences.getString("pin_hash", null) ?: return Check.StorageError)
            val match = format.matches(pin) && MessageDigest.isEqual(expected, hash(pin, salt))
            val edit = preferences.edit().remove("pin_until_wall").remove("pin_until_elapsed").remove("pin_boot")
            if (match) return if (edit.remove("pin_failures").commit()) Check.OK else Check.StorageError
            val count = (if (deadline > 0L) 0 else preferences.getInt("pin_failures", 0)) + 1
            if (count >= 3) {
                if (!edit.putInt("pin_failures", 0).putLong("pin_until_wall", now + LOCK_MS)
                        .putLong("pin_until_elapsed", elapsed + LOCK_MS).putInt("pin_boot", currentBoot).commit()) return Check.StorageError
                return Check.Locked(LOCK_MS / 1000L)
            }
            if (edit.putInt("pin_failures", count).commit()) Check.Wrong(3 - count) else Check.StorageError
        } catch (_: Exception) { Check.StorageError }
    }
    private fun hash(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 210_000, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }
}
