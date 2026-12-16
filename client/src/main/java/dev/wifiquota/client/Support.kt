package dev.wifiquota.client

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AppOpsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.net.wifi.WifiInfo
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.view.accessibility.AccessibilityManager

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            runCatching { QuotaService.start(context) }
        }
    }
}

/** What the app can actually see right now. Everything here is a permission the user grants, never adb. */
internal object Access {
    fun usage(context: Context): Boolean = runCatching {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun accessibility(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(AccessibilityManager::class.java) ?: return false
        manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo.serviceInfo.packageName == context.packageName }
    }.getOrDefault(false)

    fun overlay(context: Context): Boolean = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    fun location(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun notifications(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** True once the user has agreed to the system VPN consent dialog. */
    fun vpn(context: Context): Boolean = runCatching { VpnService.prepare(context) == null }.getOrDefault(false)

    fun currentSsid(context: Context): String? = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val capabilities = manager.activeNetwork?.let(manager::getNetworkCapabilities) ?: return null
        if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        val info = capabilities.transportInfo as? WifiInfo ?: return null
        info.ssid?.removeSurrounding("\"")?.takeUnless { it.isEmpty() || it == "<unknown ssid>" }
    }.getOrNull()

    fun onTarget(context: Context, plan: Plan): Boolean = currentSsid(context) == plan.ssid

    /** Opens the one system screen that grants each permission. */
    fun request(context: Context, which: String) {
        val intent = when (which) {
            "usage" -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "overlay" -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${context.packageName}"))
            "vpn" -> Intent(Settings.ACTION_VPN_SETTINGS)
            "notifications" -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))
        }
        if (Build.VERSION.SDK_INT < 34) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

/** Decides whether the local tunnel should exist, and keeps the request rate low. */
internal object Blocker {
    @Volatile private var lastAttempt = 0L

    fun sync(context: Context, plan: Plan, onTarget: Boolean) {
        val wanted = plan.blocking && onTarget
        if (!wanted) {
            if (VpnBlockService.running) VpnBlockService.halt(context)
            return
        }
        if (VpnBlockService.running) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastAttempt < 60_000L) return
        lastAttempt = now
        VpnBlockService.start(context)
    }
}
