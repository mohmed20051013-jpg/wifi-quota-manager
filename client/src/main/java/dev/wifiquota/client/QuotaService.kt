package dev.wifiquota.client

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Measures the target network only and asks [Blocker] to raise or drop the local tunnel. */
class QuotaService : Service() {
    companion object {
        private const val SERVICE_CHANNEL = "wifi_quota_service"
        private const val ALERT_CHANNEL = "wifi_quota_alert"
        private const val SERVICE_NOTIFICATION = 91
        private const val LOW_NOTIFICATION = 92
        internal fun start(context: Context): Boolean = runCatching {
            context.startForegroundService(Intent(context, QuotaService::class.java))
        }.isSuccess
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val seen = WifiPresence()
    private lateinit var store: ClientStore
    private lateinit var connectivity: ConnectivityManager
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var running: Job? = null
    private var callbackRegistered = false
    private var previous: Sample? = null
    private var lastQuery = 0L
    private var lastMessage = ""
    private var warned = false

    private val callback = object : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
        override fun onAvailable(network: Network) { seen.update(network, null); signal.trySend(Unit) }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val info = caps.transportInfo as? WifiInfo
            val ssid = info?.ssid?.removeSurrounding("\"")?.takeUnless { it == "<unknown ssid>" || it.isEmpty() }
            if (seen.update(network, ssid)) signal.trySend(Unit)
        }
        override fun onLost(network: Network) { seen.remove(network); signal.trySend(Unit) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(NotificationChannel(SERVICE_CHANNEL, "مراقبة الواي فاي", NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "تنبيهات الباقة", NotificationManager.IMPORTANCE_DEFAULT))
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, SERVICE_NOTIFICATION, notification("جارٍ فحص الإعدادات"), type)
        store = runCatching { ClientStore.get(this) }.getOrElse { stopSelf(); return }
        connectivity = getSystemService(ConnectivityManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!::store.isInitialized || store.state.value == null) { stopSelf(startId); return START_NOT_STICKY }
        if (running?.isActive != true) {
            callbackRegistered = runCatching {
                connectivity.registerNetworkCallback(
                    NetworkRequest.Builder().clearCapabilities().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
            }.isSuccess
            running = scope.launch { monitor() }
        }
        signal.trySend(Unit)
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        if (callbackRegistered) runCatching { connectivity.unregisterNetworkCallback(callback) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private data class Sample(val generation: Long, val revision: Long, val from: Long, val wall: Long, val bytes: Long)

    private suspend fun monitor() {
        while (currentCoroutineContext().isActive) {
            val plan = store.state.value ?: break
            val present = seen.snapshot(plan.ssid)
            when {
                !plan.protection -> {
                    Blocker.sync(this, plan, false)
                    updateStatus("الحماية متوقفة. لا عدّ ولا حجب.")
                }
                !callbackRegistered -> updateStatus("تعذّرت مراقبة اتصالات الواي فاي.")
                !present.onlyTarget -> {
                    previous = null
                    Blocker.sync(this, plan, false)
                    updateStatus(if (present.unknown) "اسم الشبكة غير متاح. تحقق من إذن الموقع."
                        else "لست على الشبكة المستهدفة. لا حجب ولا عدّ.")
                }
                else -> {
                    if (plan.left > 0L && SystemClock.elapsedRealtime() - lastQuery >= 12_000) measure(plan, present)
                    if (plan.exhausted) {
                        if (!Access.vpn(this)) updateStatus("نفد الرصيد، لكن إذن VPN غير ممنوح. افتح التطبيق وامنحه.")
                        else if (plan.paused) updateStatus("نفد الرصيد. الحجب موقوف مؤقتًا حتى ${clock(plan.pausedUntil)}.")
                        else updateStatus("نفد الرصيد. الحجب المحلي فعّال على «${plan.ssid}».")
                    } else if (plan.paused) updateStatus("الحجب موقوف مؤقتًا حتى ${clock(plan.pausedUntil)}.")
                    Blocker.sync(this, plan, present.onlyTarget)
                }
            }
            warn(plan)
            withTimeoutOrNull(12_000) { signal.receive() }
        }
    }

    private fun measure(plan: Plan, present: WifiPresence.Presence) {
        lastQuery = SystemClock.elapsedRealtime()
        // Ignore a short settling period after any SSID or capability transition. OEM batching can still delay reads.
        if (lastQuery - present.since < 25_000L) { previous = null; updateStatus("تم الاتصال؛ في انتظار تثبيت القياس"); return }
        val now = System.currentTimeMillis()
        val prior = previous?.takeIf {
            it.generation == present.generation && it.revision == plan.revision && now >= it.wall && now - it.from < TimeUnit.DAYS.toMillis(8)
        }
        val from = prior?.from ?: now - TimeUnit.DAYS.toMillis(2)
        val total = wifiTotal(from, now)
        if (total == null) { previous = null; updateStatus("إحصاءات الواي فاي غير متاحة. تحقق من إذن الوصول إلى الاستخدام."); return }
        if (seen.snapshot(plan.ssid).generation != present.generation) { previous = null; return }
        if (plan.paused) updateStatus("الحجب موقوف مؤقتًا حتى ${clock(plan.pausedUntil)}")
        else updateStatus("متصل بالشبكة المستهدفة • قياس تقريبي")
        if (prior != null && total > prior.bytes && store.record(total - prior.bytes, plan.revision) == null) {
            updateStatus("لم تُحفظ القراءة. سيتم التحقق في الدورة التالية.")
            return
        }
        previous = Sample(present.generation, plan.revision, from, now, total)
    }

    private fun warn(plan: Plan) {
        val ready = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!plan.warning) { warned = false; notifications.cancel(LOW_NOTIFICATION); return }
        if (warned || !ready) return
        warned = true
        val message = if (plan.exhausted) "نفد الرصيد التقريبي." else "تم استخدام 80٪ أو أكثر من الباقة التقريبية."
        notifications.notify(LOW_NOTIFICATION, NotificationCompat.Builder(this, ALERT_CHANNEL).setSmallIcon(R.drawable.ic_quota)
            .setContentTitle("تنبيه الباقة").setContentText(message).setContentIntent(openApp()).setAutoCancel(true).build())
    }

    @Suppress("DEPRECATION")
    private fun wifiTotal(from: Long, until: Long): Long? = runCatching {
        getSystemService(NetworkStatsManager::class.java).querySummaryForDevice(ConnectivityManager.TYPE_WIFI, null, from, until)
            ?.let { Math.addExact(it.rxBytes, it.txBytes).takeIf { bytes -> bytes >= 0L } }
    }.getOrNull()

    private fun clock(at: Long) = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(at))

    private fun updateStatus(message: String) {
        store.status.value = message
        if (message != lastMessage) { lastMessage = message; notifications.notify(SERVICE_NOTIFICATION, notification(message)) }
    }

    private fun openApp() = PendingIntent.getActivity(this, 0, Intent(this, ClientActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notification(message: String): android.app.Notification =
        NotificationCompat.Builder(this, SERVICE_CHANNEL).setSmallIcon(R.drawable.ic_quota)
            .setContentTitle("حارس الواي فاي").setContentText(message).setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(openApp()).setOngoing(true).build()
}

private class WifiPresence {
    private val entries = mutableMapOf<Network, String?>()
    private var generation = 0L
    private var since = 0L
    data class Presence(val onlyTarget: Boolean, val unknown: Boolean, val generation: Long, val since: Long)
    @Synchronized fun update(network: Network, ssid: String?): Boolean {
        if (entries.containsKey(network) && entries[network] == ssid) return false
        entries[network] = ssid
        changed()
        return true
    }
    @Synchronized fun remove(network: Network) { if (entries.containsKey(network)) { entries.remove(network); changed() } }
    @Synchronized fun snapshot(target: String) =
        Presence(entries.size == 1 && entries.values.single() == target, entries.containsValue(null), generation, since)
    private fun changed() { generation++; since = SystemClock.elapsedRealtime() }
}
