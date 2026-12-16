package dev.wifiquota.client

import android.content.Context
import android.content.SharedPreferences
import dev.wifiquota.shared.PinGuard
import dev.wifiquota.shared.RecoveryCode
import dev.wifiquota.shared.TokenManager
import dev.wifiquota.shared.encryptedStore
import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class Plan(
    val deviceId: String,
    val ssid: String,
    val quota: Long,
    val used: Long,
    val lastCounter: Long,
    val protection: Boolean,
    val pausedUntil: Long,
    val revision: Long
) {
    val left: Long get() = (quota - used).coerceAtLeast(0)
    val paused: Boolean get() = pausedUntil > System.currentTimeMillis()
    val warning: Boolean get() = quota > 0 && left <= quota / 5L
    val exhausted: Boolean get() = left == 0L

    /** The tunnel may exist only while protection is on, no pause is active, and the balance is spent. */
    val blocking: Boolean get() = protection && !paused && exhausted
}

internal class ClientStore private constructor(context: Context) {
    private val prefs = encryptedStore(context, "client_sec_v1")
    val pin = PinGuard(context, prefs)
    private val current = MutableStateFlow(read())
    val state = current.asStateFlow()
    val status = MutableStateFlow("في انتظار التشغيل")

    companion object {
        @Volatile private var instance: ClientStore? = null
        fun get(context: Context): ClientStore = instance ?: synchronized(this) {
            instance ?: ClientStore(context.applicationContext).also { instance = it }
        }
        fun validSsid(ssid: String) = ssid.isNotBlank() && ssid != "<unknown ssid>" &&
            ssid.toByteArray(Charsets.UTF_8).size in 1..32
        private val encoder = Base64.getEncoder()
        private val decoder = Base64.getDecoder()
    }

    private fun pairing() = prefs.getString("pair", null)?.let(TokenManager::importPairing)

    private fun read(): Plan? = pairing()?.let {
        Plan(it.deviceId, prefs.getString("ssid", "").orEmpty(), prefs.getLong("quota", 0), prefs.getLong("used", 0),
            prefs.getLong("counter", 0), prefs.getBoolean("protection", false), prefs.getLong("paused_until", 0),
            prefs.getLong("revision", 0))
    }

    private fun save(edit: SharedPreferences.Editor): Boolean = edit.commit().also { if (it) current.value = read() }

    val configured: Boolean get() = pairing() != null && pin.configured
    val hasRecovery: Boolean get() = prefs.contains("recovery_hash")

    /** First run: PIN, target SSID and opening balance. Returns the recovery code that is shown once. */
    @Synchronized fun setup(pinCode: String, ssid: String, megabytes: Long): String? {
        if (pin.configured || !validSsid(ssid) || megabytes !in 1..TokenManager.MAX_MB) return null
        val recovery = RecoveryCode.generate()
        val salt = RecoveryCode.newSalt()
        val edit = prefs.edit()
            .putString("ssid", ssid)
            .putString("pair", TokenManager.exportPairing(TokenManager.newPairing()))
            .putLong("quota", megabytes * TokenManager.BYTES_PER_MB).putLong("used", 0)
            .putBoolean("protection", true).putLong("paused_until", 0).putLong("revision", 1)
            .putString("recovery_salt", encoder.encodeToString(salt))
            .putString("recovery_hash", encoder.encodeToString(RecoveryCode.hash(recovery, salt)))
        if (!pin.set(pinCode, edit)) return null
        current.value = read()
        return recovery
    }

    /** Recovery path: proves the recovery code, sets a fresh PIN and lifts protection so the phone stays usable. */
    @Synchronized fun recover(code: String, newPin: String): Boolean {
        val salt = prefs.getString("recovery_salt", null)?.let { runCatching { decoder.decode(it) }.getOrNull() } ?: return false
        val expected = prefs.getString("recovery_hash", null)?.let { runCatching { decoder.decode(it) }.getOrNull() } ?: return false
        if (!RecoveryCode.matches(code, salt, expected)) return false
        if (!pin.reset(newPin)) return false
        return save(prefs.edit().putBoolean("protection", false).putLong("paused_until", 0)
            .putLong("revision", (current.value?.revision ?: 0) + 1))
    }

    @Synchronized fun pairingForAdmin() = pairing()?.let(TokenManager::exportPairing)

    @Synchronized fun change(ssid: String, quotaMb: Long?, protection: Boolean, pauseMinutes: Long = 0): Boolean {
        val old = current.value ?: return false
        require(validSsid(ssid) && (quotaMb == null || quotaMb in 1..TokenManager.MAX_MB))
        val edit = prefs.edit().putString("ssid", ssid).putBoolean("protection", protection)
            .putLong("revision", old.revision + 1)
        if (pauseMinutes > 0) edit.putLong("paused_until", System.currentTimeMillis() + pauseMinutes * 60_000L)
        if (quotaMb != null) edit.putLong("quota", quotaMb * TokenManager.BYTES_PER_MB).putLong("used", 0)
        return save(edit)
    }

    @Synchronized fun resume(): Boolean {
        val old = current.value ?: return false
        return save(prefs.edit().putLong("paused_until", 0).putLong("revision", old.revision + 1))
    }

    @Synchronized fun record(bytes: Long, revision: Long): Plan? {
        val old = current.value ?: return null
        if (revision != old.revision || !old.protection) return null
        if (bytes <= 0L || old.left == 0L) return old
        val updated = old.used + bytes.coerceAtMost(old.left)
        return if (save(prefs.edit().putLong("used", updated))) current.value else null
    }

    @Synchronized fun redeem(token: String): String {
        val old = current.value ?: return "أكمل إعداد التطبيق أولاً."
        val device = pairing() ?: return "بيانات الربط غير متاحة."
        return when (val check = TokenManager.verify(token, device.secret, old.deviceId, old.lastCounter)) {
            is TokenManager.Result.Rejected -> when (check.error) {
                TokenManager.Error.WRONG_DEVICE -> "الكود لجهاز آخر."
                TokenManager.Error.REUSED_COUNTER -> "الكود مستخدم من قبل أو أقدم من آخر كود قُبل."
                TokenManager.Error.BAD_SIGNATURE -> "توقيع الكود غير صحيح أو تم تغيير محتواه."
                TokenManager.Error.INVALID_CODE -> "صيغة الكود غير صحيحة."
            }
            is TokenManager.Result.Valid -> {
                val cmd = check.command
                val edit = prefs.edit().putLong("counter", cmd.counter).putLong("revision", old.revision + 1)
                val bytes = cmd.megabytes * TokenManager.BYTES_PER_MB
                when (cmd.action) {
                    TokenManager.Action.ADD -> {
                        if (old.quota + bytes > TokenManager.MAX_MB * TokenManager.BYTES_PER_MB) {
                            return "الرصيد يتجاوز الحد المسموح. اطلب كود إعادة ضبط."
                        }
                        edit.putLong("quota", old.quota + bytes)
                    }
                    TokenManager.Action.RESET -> edit.putLong("quota", bytes).putLong("used", 0)
                    TokenManager.Action.RELEASE -> edit.putBoolean("protection", false).putLong("paused_until", 0)
                    TokenManager.Action.PAUSE -> edit.putLong("paused_until", System.currentTimeMillis() + cmd.megabytes * 60_000L)
                }
                if (!save(edit)) "تعذّر حفظ الكود. حاول مرة أخرى."
                else when (cmd.action) {
                    TokenManager.Action.ADD -> "تمت إضافة الرصيد."
                    TokenManager.Action.RESET -> "تم ضبط الباقة وبدأت من جديد."
                    TokenManager.Action.RELEASE -> "تم إلغاء الحماية. لا حجب ولا مراقبة حتى يفعّلها المشرف من جديد."
                    TokenManager.Action.PAUSE -> "تم إيقاف الحجب مؤقتًا لمدة ${cmd.megabytes} دقيقة."
                }
            }
        }
    }
}
