package dev.wifiquota.client

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.FileInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * A real local TUN interface with a default route that has no upstream. Every packet that enters it is
 * read and thrown away, so apps get no answers. It never forwards, logs or inspects traffic, and the app
 * holds no INTERNET permission of its own.
 */
class VpnBlockService : VpnService() {
    companion object {
        const val ACTION_STOP = "dev.wifiquota.client.STOP_BLOCK"
        private const val CHANNEL = "wifi_quota_block"
        private const val NOTIFICATION = 93
        private const val ADDRESS = "10.111.222.1"
        private const val ADDRESS_V6 = "fd00:1:fd00:1:fd00:1:fd00:1"

        @Volatile internal var running = false

        internal fun start(context: Context): Boolean = runCatching {
            context.startForegroundService(Intent(context, VpnBlockService::class.java))
        }.isSuccess

        internal fun halt(context: Context) {
            runCatching { context.startService(Intent(context, VpnBlockService::class.java).setAction(ACTION_STOP)) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunnel: ParcelFileDescriptor? = null
    private var pump: Job? = null
    private var watchdog: Job? = null

    private val notifications get() = getSystemService(NotificationManager::class.java)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "حجب الباقة", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, NOTIFICATION, notification("جارٍ تفعيل الحجب المحلي"),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        val store = runCatching { ClientStore.get(this) }.getOrNull()
        val plan = store?.state?.value
        if (plan == null || !plan.blocking || !Access.onTarget(this, plan)) {
            shutdown()
            return START_NOT_STICKY
        }
        if (establish()) {
            running = true
            notifications.notify(NOTIFICATION, notification("الحجب فعّال على «${plan.ssid}» حتى إضافة رصيد"))
            watch(store)
        } else {
            notifications.notify(NOTIFICATION, notification("تعذّر إنشاء نفق الحجب. تحقق من إذن VPN"))
            shutdown()
        }
        return START_STICKY
    }

    private fun establish(): Boolean {
        if (tunnel != null) return true
        if (prepare(this) != null) return false
        val builder = Builder()
            .setSession("Wi-Fi quota block")
            .setMtu(1500)
            .addAddress(ADDRESS, 32)
            .addRoute("0.0.0.0", 0)
            .addAddress(ADDRESS_V6, 128)
            .addRoute("::", 0)
            .setBlocking(true)
        // The dialer and telephony packages stay outside the tunnel so calls, including emergency calls, are untouched.
        excluded().forEach { name -> runCatching { builder.addDisallowedApplication(name) } }
        val established = runCatching { builder.establish() }.getOrNull() ?: return false
        tunnel = established
        pump = scope.launch { drop(established) }
        return true
    }

    private fun excluded(): List<String> {
        val names = linkedSetOf("com.android.phone", "com.android.server.telecom", "com.android.emergency")
        runCatching { getSystemService(android.telecom.TelecomManager::class.java)?.defaultDialerPackage }.getOrNull()?.let(names::add)
        runCatching { packageManager.queryIntentActivities(Intent(Intent.ACTION_DIAL), 0) }
            .getOrDefault(emptyList()).forEach { names += it.activityInfo.packageName }
        return names.filter { it != packageName }
    }

    /** Reads and discards every packet. Nothing is forwarded, resolved or logged. */
    private suspend fun drop(descriptor: ParcelFileDescriptor) {
        val stream = runCatching { FileInputStream(descriptor.fileDescriptor) }.getOrNull() ?: return
        val buffer = ByteArray(32 * 1024)
        while (currentCoroutineContext().isActive) {
            val read = runCatching { stream.read(buffer) }.getOrNull() ?: break
            if (read < 0) break
        }
    }

    /** Stops the tunnel the moment the phone leaves the target network or the plan no longer blocks. */
    private fun watch(store: ClientStore) {
        watchdog = scope.launch {
            while (isActive) {
                delay(10_000)
                val plan = store.state.value
                if (plan == null || !plan.blocking || !Access.onTarget(this@VpnBlockService, plan)) {
                    shutdown()
                    break
                }
            }
        }
    }

    override fun onRevoke() {
        // The user revoked VPN consent in the system dialog; nothing here can override that.
        shutdown()
        super.onRevoke()
    }

    override fun onDestroy() {
        running = false
        runCatching { tunnel?.close() }
        tunnel = null
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun shutdown() {
        running = false
        watchdog?.cancel()
        pump?.cancel()
        runCatching { tunnel?.close() }
        tunnel = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun notification(text: String) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_quota)
        .setContentTitle("حارس الواي فاي")
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, ClientActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        .setOngoing(true)
        .build()
}
