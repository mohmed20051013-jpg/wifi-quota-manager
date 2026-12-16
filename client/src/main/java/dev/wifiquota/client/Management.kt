package dev.wifiquota.client

import android.Manifest
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.app.admin.WifiSsidPolicy
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiSsid

class QuotaAdminReceiver : DeviceAdminReceiver()

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) QuotaService.start(context)
    }
}

internal class Management(private val context: Context, private val store: ClientStore) {
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(context, QuotaAdminReceiver::class.java)
    val isOwner get() = dpm.isDeviceOwnerApp(context.packageName)

    fun grantLocation(): Boolean {
        if (!isOwner) return false
        return runCatching {
            listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION).forEach { permission ->
                if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                    dpm.setPermissionGrantState(admin, context.packageName, permission, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
                }
            }
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
                context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    @Synchronized fun sync(plan: Plan): String? {
        if (!isOwner) return if (plan.enforceEstimate) "الحظر يتطلب تفعيل Device Owner." else null
        val desired = if (plan.protection && plan.enforceEstimate && plan.left == 0L) plan.ssid else null
        return try {
            dpm.setUninstallBlocked(admin, context.packageName, plan.protection)
            syncOwnAppControls(plan.protection)
            val marker = store.managedSsid()
            val live = dpm.wifiSsidPolicy
            if (live != null && (marker == null || !matches(live, marker))) {
                return "هناك سياسة واي فاي أخرى. لم يغيّر التطبيق أي شبكة."
            }
            if (desired != marker || (desired != null && live == null)) {
                if (desired == null) {
                    if (live != null) dpm.setWifiSsidPolicy(null)
                    check(store.saveManagedSsid(null))
                } else {
                    // Remove the old policy before changing the marker, so recovery can identify the owned policy.
                    if (live != null) dpm.setWifiSsidPolicy(null)
                    check(store.saveManagedSsid(desired))
                    dpm.setWifiSsidPolicy(WifiSsidPolicy(WifiSsidPolicy.WIFI_SSID_POLICY_TYPE_DENYLIST, setOf(wifiSsid(desired))))
                    if (!matches(dpm.wifiSsidPolicy, desired)) return "لم يؤكد Android تفعيل حظر الشبكة المستهدفة."
                }
            }
            null
        } catch (_: Exception) { "تعذّر تطبيق سياسة الإدارة أو رفعها على الجهاز." }
    }

    private fun syncOwnAppControls(protect: Boolean) {
        val pkg = context.packageName
        val current = dpm.getUserControlDisabledPackages(admin)
        if (protect && pkg !in current) {
            check(store.saveAppControl(true))
            dpm.setUserControlDisabledPackages(admin, current + pkg)
        } else if (!protect && store.appliedAppControl()) {
            if (pkg in current) dpm.setUserControlDisabledPackages(admin, current - pkg)
            check(store.saveAppControl(false))
        }
    }

    private fun wifiSsid(text: String) = WifiSsid.fromBytes(text.toByteArray(Charsets.UTF_8))
    private fun matches(policy: WifiSsidPolicy?, ssid: String) = policy != null &&
        policy.policyType == WifiSsidPolicy.WIFI_SSID_POLICY_TYPE_DENYLIST && policy.ssids == setOf(wifiSsid(ssid))
}
