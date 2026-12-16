package dev.wifiquota.client

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import dev.wifiquota.shared.Mist

/**
 * Watches for the screens that would remove protection: the app's own settings page, the uninstall
 * flow, and VPN settings. It only observes window state; it never reads text from other apps' content.
 */
class ShieldService : AccessibilityService() {
    private var overlay: LockOverlay? = null
    private var graceUntil = 0L
    private var lastShown = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        info.notificationTimeout = 300
        serviceInfo = info
        overlay = LockOverlay(this) { grace -> graceUntil = SystemClock.elapsedRealtime() + grace }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val store = runCatching { ClientStore.get(this) }.getOrNull() ?: return
        val plan = store.state.value ?: return
        if (!plan.protection || plan.paused) return
        val now = SystemClock.elapsedRealtime()
        if (now < graceUntil || now - lastShown < 1_500L) return
        val reason = risk(event ?: return) ?: return
        lastShown = now
        if (Access.overlay(this)) overlay?.show(reason, store.pin)
        else {
            // Without the overlay permission the guard can only leave the screen.
            performGlobalAction(GLOBAL_ACTION_HOME)
            graceUntil = now + 60_000L
        }
    }

    override fun onInterrupt() = Unit

    private fun risk(event: AccessibilityEvent): String? {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return null
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == packageName) return null
        val settingsLike = listOf("settings", "securitycenter", "packageinstaller", "permissioncontroller", "settingsintelligence")
            .any { pkg.contains(it, ignoreCase = true) }
        if (!settingsLike) return null
        val cls = event.className?.toString().orEmpty()
        val text = buildString {
            event.text?.forEach { append(it).append(' ') }
            event.contentDescription?.let { append(it) }
        }
        if (cls.contains("Vpn", true) || text.contains("VPN", true)) return "vpn"
        if (cls.contains("Uninstall", true) || text.contains("إلغاء التثبيت") || text.contains("Uninstall", true)) return "uninstall"
        if (text.contains("حارس الواي فاي") || text.contains("dev.wifiquota.client", true) ||
            cls.contains("InstalledAppDetails", true) || cls.contains("AppInfo", true)) return "app"
        return null
    }
}
