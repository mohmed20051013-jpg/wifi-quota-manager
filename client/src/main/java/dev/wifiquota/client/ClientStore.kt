package dev.wifiquota.client

import android.content.Context
import android.content.SharedPreferences
import dev.wifiquota.shared.PinGuard
import dev.wifiquota.shared.TokenManager
import dev.wifiquota.shared.encryptedStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class Plan(val deviceId: String, val ssid: String, val quota: Long, val used: Long, val lastCounter: Long,
    val protection: Boolean, val enforceEstimate: Boolean, val revision: Long) {
    val left get() = (quota - used).coerceAtLeast(0)
    val warning get() = left <= quota / 5L
}

internal class ClientStore private constructor(context: Context) {
    private val prefs = encryptedStore(context, "client_sec_v1")
    val pin = PinGuard(context, prefs)
    private val current = MutableStateFlow(read())
    val state = current.asStateFlow()
    val status = MutableStateFlow("في انتظار تشغيل المراقبة")
    private fun pairing() = prefs.getString("pair", null)?.let(TokenManager::importPairing)

    companion object {
        @Volatile private var instance: ClientStore? = null
        fun get(context: Context): ClientStore = instance ?: synchronized(this) {
            instance ?: ClientStore(context.applicationContext).also { instance = it }
        }
        fun validSsid(ssid: String) = ssid.isNotBlank() && ssid != "<unknown ssid>" && ssid.toByteArray(Charsets.UTF_8).size in 1..32
    }

    private fun read(): Plan? = pairing()?.let {
        Plan(it.deviceId, prefs.getString("ssid", "").orEmpty(), prefs.getLong("quota", 0), prefs.getLong("used", 0),
            prefs.getLong("counter", 0), prefs.getBoolean("protection", false), prefs.getBoolean("enforced", false), prefs.getLong("revision", 0))
    }
    private fun save(edit: SharedPreferences.Editor): Boolean = edit.commit().also { if (it) current.value = read() }

    @Synchronized fun setup(code: String, ssid: String, mb: Long, enforced: Boolean): Boolean {
        require(!pin.configured && validSsid(ssid) && mb in 1..TokenManager.MAX_MB)
        return pin.set(code, prefs.edit().putString("ssid", ssid).putString("pair", TokenManager.exportPairing(TokenManager.newPairing()))
            .putLong("quota", mb * TokenManager.BYTES_PER_MB).putBoolean("protection", true).putBoolean("enforced", enforced)
            .putLong("revision", 1)).also { if (it) current.value = read() }
    }
    @Synchronized fun pairingForAdmin() = pairing()?.let(TokenManager::exportPairing)
    @Synchronized fun managedSsid(): String? = prefs.getString("blocked_ssid", null)
    @Synchronized fun saveManagedSsid(value: String?): Boolean = prefs.edit().putString("blocked_ssid", value).commit()

    @Synchronized fun appliedAppControl(): Boolean = prefs.getBoolean("app_control_owned", false)
    @Synchronized fun saveAppControl(value: Boolean): Boolean = prefs.edit().putBoolean("app_control_owned", value).commit()

    @Synchronized fun change(ssid: String, quotaMb: Long?, protection: Boolean, enforced: Boolean): Boolean {
        val old = current.value ?: return false
        require(validSsid(ssid) && (quotaMb == null || quotaMb in 1..TokenManager.MAX_MB))
        val edit = prefs.edit().putString("ssid", ssid).putBoolean("protection", protection).putBoolean("enforced", enforced)
            .putLong("revision", old.revision + 1)
        if (quotaMb != null) edit.putLong("quota", quotaMb * TokenManager.BYTES_PER_MB).putLong("used", 0)
        return save(edit)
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
                TokenManager.Error.REUSED_COUNTER -> "الكود مستخدم من قبل أو أقدم من آخر كود تم قبوله."
                TokenManager.Error.BAD_SIGNATURE -> "توقيع الكود غير صحيح أو تم تغيير محتواه."
                TokenManager.Error.INVALID_CODE -> "صيغة الكود غير صحيحة."
            }
            is TokenManager.Result.Valid -> {
                val cmd = check.command
                val edit = prefs.edit().putLong("counter", cmd.counter).putLong("revision", old.revision + 1)
                val bytes = cmd.megabytes * TokenManager.BYTES_PER_MB
                when (cmd.action) {
                    TokenManager.Action.ADD -> {
                        if (old.quota + bytes > TokenManager.MAX_MB * TokenManager.BYTES_PER_MB) return "الرصيد يتجاوز الحد المسموح. اطلب كود إعادة ضبط."
                        edit.putLong("quota", old.quota + bytes)
                    }
                    TokenManager.Action.RESET -> edit.putLong("quota", bytes).putLong("used", 0)
                    TokenManager.Action.RELEASE -> edit.putBoolean("protection", false)
                }
                if (!save(edit)) "تعذّر حفظ الكود. حاول مرة أخرى."
                else when (cmd.action) {
                    TokenManager.Action.ADD -> "تمت إضافة الرصيد."
                    TokenManager.Action.RESET -> "تم ضبط الباقة وبدأت من جديد."
                    TokenManager.Action.RELEASE -> "تم إلغاء حماية التطبيق. لا يزيل هذا الإجراء صفة Device Owner."
                }
            }
        }
    }
}
