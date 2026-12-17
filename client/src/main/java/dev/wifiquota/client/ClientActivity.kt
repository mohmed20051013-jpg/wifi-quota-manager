package dev.wifiquota.client

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dev.wifiquota.shared.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ClientActivity : ComponentActivity() {
    private var store: ClientStore? = null
    private var scanned by mutableStateOf<String?>(null)
    private var lockedEpoch by mutableIntStateOf(0)
    private var tick by mutableIntStateOf(0)
    private var hiddenAt = 0L
    private val scanner = registerForActivityResult(ScanContract()) { scanned = it.contents }
    private val alerts = registerForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    private val location = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { tick++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        store = runCatching { ClientStore.get(this) }.getOrNull()
        setContent {
            QuotaApp("حارس الواي فاي", "واي فاي • تطبيق المستخدم", Icons.Rounded.Wifi) {
                tick
                val db = store
                if (db == null) Glass("خطأ في التخزين", "لم يتمكن التطبيق من فتح الإعدادات المشفرة. لم يتم حذف أي بيانات.") {}
                else ClientScreen(db)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        tick++
        if (hiddenAt != 0L && SystemClock.elapsedRealtime() - hiddenAt > 60_000L) lockedEpoch++
        hiddenAt = 0L
        store?.let { if (it.state.value != null) QuotaService.start(this) }
    }

    override fun onStop() { hiddenAt = SystemClock.elapsedRealtime(); super.onStop() }

    private fun scan() = try {
        scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("وجّه الكاميرا إلى كود التمديد")
            .setBeepEnabled(false).setOrientationLocked(false))
    } catch (_: Exception) { }

    /** One tap, then one system screen at a time until everything the app needs is granted. */
    private fun grantNext() {
        val ready = Access.usage(this) && Access.location(this) && Access.vpn(this) && Access.accessibility(this) &&
            Access.overlay(this) && Access.notifications(this)
        if (ready) return
        when {
            !Access.usage(this) -> Access.request(this, "usage")
            !Access.location(this) -> location.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            !Access.vpn(this) -> runCatching { VpnService.prepare(this) }.getOrNull()?.let { consent.launch(it) }
            !Access.accessibility(this) -> Access.request(this, "accessibility")
            !Access.overlay(this) -> Access.request(this, "overlay")
            !Access.notifications(this) -> alerts.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun copy(value: String, label: String) {
        val clip = ClipData.newPlainText(label, value)
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }

    @Composable private fun ClientScreen(db: ClientStore) {
        val plan by db.state.collectAsState()
        val status by db.status.collectAsState()
        val scope = rememberCoroutineScope()
        var page by remember { mutableStateOf(if (plan == null) "setup" else "home") }
        var message by remember { mutableStateOf("") }
        var token by remember { mutableStateOf("") }
        var recovery by remember { mutableStateOf("") }
        var showPair by remember { mutableStateOf(false) }
        var accessDone by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        LaunchedEffect(lockedEpoch) { if (page == "settings" || page == "recover") { page = "home"; showPair = false } }
        LaunchedEffect(scanned) { scanned?.let { token = it.take(160); page = "redeem"; scanned = null } }
        BackHandler(page != "home" && page != "recovery") { page = "home"; message = ""; token = ""; showPair = false }

        val current = plan
        when {
            page == "setup" && current == null -> {
                val canContinue = Access.usage(this) && Access.location(this)
                if (!accessDone) AccessScreen(busy, canContinue, { accessDone = true }) { grantNext() }
                else SetupForm(busy) { pin, ssid, mb ->
                    busy = true
                    scope.launch {
                        val code = withContext(Dispatchers.IO) { runCatching { db.setup(pin, ssid, mb) }.getOrNull() }
                        busy = false
                        if (code == null) message = "تعذّر حفظ الإعدادات."
                        else { recovery = code; page = "recovery"; message = "" }
                    }
                }
            }
            page == "recovery" -> Glass("كود الاسترداد", "يُعرض مرة واحدة فقط. اكتبه أو صوّره الآن واحفظه عند المشرف.") {
                CodeText(recovery)
                ActionButton("نسخ كود الاسترداد", Icons.Rounded.ContentCopy, accent = Aqua) { copy(recovery, "Wi-Fi quota recovery code"); message = "تم النسخ." }
                Text("بدون هذا الكود وبدون كود المشرف لا توجد طريقة لاستعادة الإعدادات داخل التطبيق. الحل الأخير هو مسح بيانات التطبيق من إعدادات Android أو إعادة التثبيت.", color = Mist,
                    style = MaterialTheme.typography.bodySmall)
                ActionButton("حفظته، متابعة", Icons.Rounded.LockOpen) {
                    recovery = ""
                    QuotaService.start(this@ClientActivity)
                    page = "home"
                }
            }
            current == null -> Glass("جارٍ التحضير", "أعد فتح التطبيق.") {}
            else -> when (page) {
                "unlock" -> Glass("إعدادات المشرف", "يلزم كود المشرف لتغيير الباقة أو إعدادات الحماية.") {
                    var pin by remember { mutableStateOf("") }
                    PinFields(pin) { pin = it }
                    ActionButton("فتح الإعدادات", Icons.Rounded.LockOpen, enabled = pin.length == 5 && !busy) {
                        busy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { db.pin.verify(pin) }
                            message = result.message(); pin = ""; busy = false
                            if (result == PinGuard.Check.OK) page = "settings"
                        }
                    }
                    ActionButton("نسيت الكود؟ استرداد", Icons.Rounded.Password, accent = Lilac) { page = "recover"; message = "" }
                    ActionButton("رجوع", Icons.AutoMirrored.Rounded.ArrowBack) { page = "home"; message = "" }
                }
                "recover" -> RecoverForm(busy, { code, pin -> db.recover(code, pin) }) { ok ->
                    message = if (ok) "تم تعيين كود جديد وإيقاف الحماية. افتح الإعدادات لتفعيلها من جديد." else "كود الاسترداد غير صحيح."
                    if (ok) { page = "home"; QuotaService.start(this@ClientActivity) }
                }
                "settings" -> {
                    SettingsForm(current, busy, db, { ssid, mb, protection -> db.change(ssid, mb, protection) }) { ok ->
                        message = if (ok) "تم حفظ الإعدادات." else "تعذّر حفظ الإعدادات."
                        if (ok) { QuotaService.start(this@ClientActivity); showPair = false; page = "home" }
                    }
                    Glass("ربط تطبيق المشرف", "امسح الرمز من جهاز المشرف. من يحصل عليه يستطيع إصدار أكواد لهذا الجهاز.") {
                        ActionButton(if (showPair) "إخفاء رمز الربط" else "إظهار رمز الربط", Icons.Rounded.QrCode) { showPair = !showPair }
                        if (showPair) remember { db.pairingForAdmin() }?.let { QrPanel(it, "رمز ربط خاص") }
                        CodeText(current.deviceId)
                        Text("آخر رقم مقبول: ${current.lastCounter}", color = Mist)
                    }
                    AccessScreen(busy) { grantNext() }
                    ActionButton("رجوع", Icons.AutoMirrored.Rounded.ArrowBack) { page = "home"; showPair = false; message = "" }
                }
                "redeem" -> Glass("استخدام كود", "أدخل الكود من المشرف أو امسح رمزه. لا يحتاج إنترنت.") {
                    Input("الكود", token, { token = it.take(160) }, Icons.Rounded.VpnKey, ltr = true)
                    ActionButton("مسح QR", Icons.Rounded.QrCodeScanner, enabled = !busy, accent = Aqua) { scan() }
                    ActionButton("تطبيق الكود", Icons.Rounded.AddCircle, enabled = !busy && token.isNotBlank()) {
                        busy = true
                        scope.launch {
                            message = withContext(Dispatchers.IO) { runCatching { db.redeem(token) }.getOrDefault("تعذّر حفظ الكود.") }
                            busy = false; token = ""; QuotaService.start(this@ClientActivity)
                        }
                    }
                    ActionButton("رجوع", Icons.AutoMirrored.Rounded.ArrowBack, enabled = !busy) { page = "home"; token = ""; message = "" }
                }
                else -> Home(current, status, busy, db) { next -> page = next; message = "" }
            }
        }
        if (message.isNotEmpty()) Text(message, color = Gold)
    }

    @Composable private fun Home(plan: Plan, status: String, busy: Boolean, db: ClientStore, open: (String) -> Unit) {
        val scope = rememberCoroutineScope()
        val tunnelReady = Access.vpn(this)
        val usageOk = Access.usage(this)
        Glass("الباقة الحالية", "الشبكة المستهدفة: ${plan.ssid}") {
            Gauge(plan.quota, plan.left)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    !plan.protection -> StatusPill("الحماية متوقفة", Rose)
                    plan.paused -> StatusPill("إيقاف مؤقت", Orange)
                    plan.exhausted -> StatusPill("محجوب", Rose)
                    plan.warning -> StatusPill("80٪ مستخدم", Orange)
                    else -> StatusPill("سليم", Mint)
                }
                StatusPill(if (tunnelReady) "نفق محلي جاهز" else "إذن VPN مطلوب", if (tunnelReady) Mint else Orange)
            }
            if (!usageOk) StatusPill("بدون عدّ: إحصائيات الاستخدام ممنوعة", Rose)
            Text(status, color = Aqua)
            if (plan.paused) Text("ينتهي الإيقاف المؤقت الساعة ${clock(plan.pausedUntil)}", color = Orange)
            Text("القياس تقريبي: Android يجمع حركة الواي فاي ولا يعطي عدادًا لكل اسم شبكة.", color = Mist,
                style = MaterialTheme.typography.bodySmall)
        }
        Glass("إدارة الباقة") {
            ActionButton("إدخال كود", Icons.Rounded.AddCircle, accent = Aqua) { open("redeem") }
            ActionButton("مسح QR", Icons.Rounded.QrCodeScanner, accent = Lilac) { scan() }
            if (plan.paused) ActionButton("استئناف الحجب الآن", Icons.Rounded.LockOpen, accent = Orange) {
                scope.launch { db.resume(); QuotaService.start(this@ClientActivity) }
            }
            ActionButton("إعدادات المشرف", Icons.Rounded.Settings) { open("unlock") }
        }
        AccessScreen(busy) { grantNext() }
    }

    @Composable private fun AccessScreen(busy: Boolean, canContinue: Boolean = false, next: (() -> Unit)? = null, grant: () -> Unit) {
        val usage = Access.usage(this); val location = Access.location(this); val access = Access.accessibility(this)
        val overlay = Access.overlay(this); val alerts = Access.notifications(this); val vpn = Access.vpn(this)
        Glass("الصلاحيات", "صلاحية واحدة لكل شاشة يطلبها النظام. لا شيء يعمل عبر الحاسوب أو adb.") {
            Text("إن كان المفتاح مقفولًا أو ظهرت «هذه الخدمة معطّلة»: افتح معلومات التطبيق ← القائمة ⋮ ← «السماح بالإعدادات المقيّدة»، ثم عُد وأعد المحاولة. هذا شرط أندرويد لأي تطبيق لا يأتي من المتجر.",
                color = Gold, style = MaterialTheme.typography.bodySmall)
            ActionButton("فتح معلومات التطبيق (السماح بالإعدادات المقيّدة)", Icons.Rounded.Settings, accent = Lilac) {
                Access.request(this@ClientActivity, "app")
            }
            PermissionRow("إحصائيات الاستخدام — مطلوبة", "لقراءة عداد الواي فاي من NetworkStatsManager. بدونها لا عدّ.", usage) {
                Access.request(this@ClientActivity, "usage")
            }
            PermissionRow("الموقع — مطلوب", "لازم لقراءة اسم الشبكة (SSID) فقط، لا يُستخدم للتتبع.", location) { grant() }
            PermissionRow("إذن VPN — مطلوب للحجب", "لإنشاء النفق المحلي الذي يحجب عند نفاد الرصيد.", vpn) { grant() }
            PermissionRow("إمكانية الوصول — اختيارية", "لرصد صفحات الحذف وإعدادات VPN وحمايتها بشاشة القفل.", access) {
                Access.request(this@ClientActivity, "accessibility")
            }
            PermissionRow("العرض فوق التطبيقات — اختياري", "لإظهار شاشة القفل فوق الإعدادات.", overlay) {
                Access.request(this@ClientActivity, "overlay")
            }
            PermissionRow("التنبيهات — اختيارية", "تنبيه 80٪ ونفاد الباقة.", alerts) { grant() }
            ActionButton("منح الصلاحيات المتبقية", Icons.Rounded.Tune, enabled = !busy, accent = Gold) { grant() }
            if (next != null) {
                ActionButton("متابعة إلى إعداد المشرف", Icons.Rounded.LockOpen, enabled = canContinue && !busy, accent = Aqua) { next() }
                if (!canContinue) Text("المتابعة تحتاج إحصائيات الاستخدام والموقع فقط؛ الباقي يمكن إكماله لاحقًا.",
                    color = Mist, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    @Composable private fun SetupForm(busy: Boolean, save: (String, String, Long) -> Unit) {
        var code by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf("") }
        var ssid by remember { mutableStateOf("") }
        var amount by remember { mutableStateOf("") }
        var unit by remember { mutableStateOf(TokenManager.Unit.MB) }
        var error by remember { mutableStateOf("") }
        Glass("إعداد المشرف لأول مرة", "كود من 5 أرقام، اسم الشبكة المستهدفة، والباقة الأولى.") {
            PinFields(code) { code = it }
            Input("تأكيد كود المشرف", confirm, { confirm = digits(it).take(5) }, Icons.Rounded.Password,
                KeyboardType.NumberPassword, secret = true, ltr = true)
            Input("اسم شبكة الواي فاي (SSID)", ssid, { ssid = it.take(48) }, Icons.Rounded.Wifi)
            AmountFields(amount, { amount = it }, unit, { unit = it })
            Text("سيُحفظ الكود بدالة SHA-256 عبر PBKDF2 داخل EncryptedSharedPreferences، مع قفل 30 دقيقة بعد 3 محاولات خاطئة.",
                color = Mist, style = MaterialTheme.typography.bodySmall)
            if (error.isNotEmpty()) Text(error, color = Rose)
            ActionButton("حفظ ومتابعة", Icons.Rounded.Save, enabled = !busy) {
                val mb = runCatching { TokenManager.toMegabytes(amount, unit) }.getOrNull()
                error = when {
                    code.length != 5 || code != confirm -> "أدخل الكود الخماسي مرتين بشكل متطابق."
                    !ClientStore.validSsid(ssid) -> "أدخل اسم شبكة صالحًا (32 بايت كحد أقصى)."
                    mb == null -> "أدخل حجمًا صحيحًا لا يقل عن ميجابايت بعد التقريب."
                    else -> ""
                }
                if (error.isEmpty()) save(code, ssid, mb!!)
            }
        }
    }

    @Composable private fun SettingsForm(plan: Plan, busy: Boolean, db: ClientStore,
                                         save: (String, Long?, Boolean) -> Boolean, done: (Boolean) -> Unit) {
        var ssid by remember { mutableStateOf(plan.ssid) }
        var amount by remember { mutableStateOf("") }
        var unit by remember { mutableStateOf(TokenManager.Unit.MB) }
        var protection by remember { mutableStateOf(plan.protection) }
        var error by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        Glass("تعديل إعدادات الشبكة", "اترك الحجم فارغًا للاحتفاظ بالرصيد الحالي.") {
            Input("اسم شبكة الواي فاي (SSID)", ssid, { ssid = it.take(48) }, Icons.Rounded.Wifi)
            AmountFields(amount, { amount = it }, unit, { unit = it })
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Switch(protection, { protection = it }); Text("تفعيل المراقبة والحجب")
            }
            if (error.isNotEmpty()) Text(error, color = Rose)
            ActionButton("حفظ الإعدادات", Icons.Rounded.Save, enabled = !busy) {
                val mb = if (amount.isBlank()) null else runCatching { TokenManager.toMegabytes(amount, unit) }.getOrNull()
                error = when {
                    !ClientStore.validSsid(ssid) -> "أدخل اسم شبكة صالحًا (32 بايت كحد أقصى)."
                    mb == null && amount.isNotBlank() -> "أدخل حجمًا صحيحًا لا يقل عن ميجابايت بعد التقريب."
                    else -> ""
                }
                if (error.isEmpty()) scope.launch { done(withContext(Dispatchers.IO) { save(ssid, mb, protection) }) }
            }
        }
    }

    @Composable private fun RecoverForm(busy: Boolean, recover: (String, String) -> Boolean, done: (Boolean) -> Unit) {
        var code by remember { mutableStateOf("") }
        var pin by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf("") }
        var error by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        Glass("الاسترداد بكود الاسترداد", "الكود الذي ظهر مرة واحدة عند الإعداد. يعيّن كودًا جديدًا ويوقف الحماية حتى تُعيد تفعيلها.") {
            Input("كود الاسترداد", code, { code = it.uppercase().take(29) }, Icons.Rounded.VpnKey, ltr = true)
            PinFields(pin) { pin = it }
            Input("تأكيد الكود الجديد", confirm, { confirm = digits(it).take(5) }, Icons.Rounded.Password,
                KeyboardType.NumberPassword, secret = true, ltr = true)
            if (error.isNotEmpty()) Text(error, color = Rose)
            ActionButton("تطبيق الاسترداد", Icons.Rounded.LockOpen, enabled = !busy) {
                error = when {
                    !RecoveryCode.valid(code) -> "كود الاسترداد غير مكتمل."
                    pin.length != 5 || pin != confirm -> "أدخل الكود الخماسي الجديد مرتين بشكل متطابق."
                    else -> ""
                }
                if (error.isEmpty()) scope.launch { done(withContext(Dispatchers.IO) { recover(code, pin) }) }
            }
        }
    }

    private fun clock(at: Long) = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).format(java.util.Date(at))
}
