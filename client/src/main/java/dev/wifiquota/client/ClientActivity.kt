package dev.wifiquota.client

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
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
    private var hiddenAt = 0L
    private val scanner = registerForActivityResult(ScanContract()) { scanned = it.contents }
    private val alerts = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val foregroundLocation = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        store?.let { QuotaService.start(this) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        store = runCatching { ClientStore.get(this) }.getOrNull()
        setContent {
            QuotaApp("حارس الواي فاي", "واي فاي • تطبيق المستخدم", Icons.Rounded.Wifi) {
                val db = store
                if (db == null) Glass("خطأ في التخزين", "لم يتمكن التطبيق من فتح الإعدادات المشفرة. لم يتم حذف أي بيانات.") {}
                else ClientScreen(db)
            }
        }
    }
    override fun onResume() {
        super.onResume()
        if (hiddenAt != 0L && SystemClock.elapsedRealtime() - hiddenAt > 60_000L) lockedEpoch++
        hiddenAt = 0L
        store?.let { if (it.state.value != null) QuotaService.start(this) }
    }
    override fun onStop() { hiddenAt = SystemClock.elapsedRealtime(); super.onStop() }

    private fun scan() = try {
        scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("وجّه الكاميرا إلى كود التمديد")
            .setBeepEnabled(false).setOrientationLocked(false))
    } catch (_: Exception) { }

    @Composable private fun ClientScreen(db: ClientStore) {
        val plan by db.state.collectAsState()
        val status by db.status.collectAsState()
        val scope = rememberCoroutineScope()
        var page by remember { mutableStateOf("home") }
        var message by remember { mutableStateOf("") }
        var token by remember { mutableStateOf("") }
        var showPair by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        val owner = remember(page, lockedEpoch) { Management(this, db).isOwner }
        LaunchedEffect(lockedEpoch) { if (page == "settings") { page = "home"; showPair = false } }
        LaunchedEffect(scanned) { scanned?.let { token = it.take(160); page = "redeem"; scanned = null } }
        BackHandler(page != "home") { page = "home"; message = ""; token = ""; showPair = false }

        val current = plan
        if (current == null) {
            Form(null, busy) { pin, name, mb, _, estimated ->
                busy = true
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { db.setup(pin, name, checkNotNull(mb), estimated) }.getOrDefault(false) }
                    busy = false
                    message = if (ok) "تم حفظ الإعدادات." else "تعذّر حفظ الإعدادات."
                    if (ok) { QuotaService.start(this@ClientActivity); alerts.launch(Manifest.permission.POST_NOTIFICATIONS) }
                }
            }
        } else when (page) {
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
                ActionButton("رجوع", Icons.AutoMirrored.Rounded.ArrowBack) { page = "home"; message = "" }
            }
            "settings" -> {
                Form(current, busy) { _, name, mb, protection, estimated ->
                    busy = true
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { runCatching { db.change(name, mb, protection, estimated) }.getOrDefault(false) }
                        busy = false
                        message = if (ok) "تم حفظ الإعدادات." else "تعذّر حفظ الإعدادات."
                        if (ok) { QuotaService.start(this@ClientActivity); showPair = false; page = "home" }
                    }
                }
                Glass("ربط تطبيق المشرف", "امسح الرمز بنفسك من جهاز المشرف. أي شخص يحصل عليه يستطيع إصدار أكواد لهذا الجهاز.") {
                    ActionButton(if (showPair) "إخفاء رمز الربط" else "إظهار رمز الربط", Icons.Rounded.QrCode) { showPair = !showPair }
                    if (showPair) remember { db.pairingForAdmin() }?.let { QrPanel(it, "رمز ربط خاص") }
                    CodeText(current.deviceId)
                    Text("آخر رقم مقبول: ${current.lastCounter}", color = Mist)
                }
                Glass("أذونات Android", if (owner) "هذا التطبيق هو Device Owner." else "وضع مراقبة فقط. الحظر يتطلب Device Owner.") {
                    ActionButton("إعدادات الوصول إلى الاستخدام", Icons.Rounded.QueryStats) {
                        runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                    }
                    ActionButton("إذن الموقع", Icons.Rounded.LocationOn) {
                        if (Management(this@ClientActivity, db).grantLocation()) message = "تم تأكيد إذن الموقع. تأكد من تشغيل الموقع نفسه."
                        else foregroundLocation.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                    }
                    ActionButton("إعداد إذن الموقع في الخلفية", Icons.Rounded.ManageAccounts) {
                        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))) }
                    }
                    ActionButton("إذن التنبيهات", Icons.Rounded.Notifications) { alerts.launch(Manifest.permission.POST_NOTIFICATIONS) }
                }
                ActionButton("رجوع", Icons.AutoMirrored.Rounded.ArrowBack) { page = "home"; showPair = false; message = "" }
            }
            "redeem" -> Glass("استخدام كود", "أدخل الكود الذي أعطاه لك المشرف أو امسح رمز QR. لا تحتاج إلى الإنترنت.") {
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
            else -> {
                Glass("الباقة الحالية", "الشبكة: ${current.ssid}") {
                    Gauge(current.quota, current.left)
                    if (current.warning) Text(if (current.left == 0L) "نفد الرصيد التقريبي" else "تنبيه: تم استخدام 80٪ أو أكثر",
                        color = if (current.left == 0L) Rose else Orange)
                    Text(status, color = Aqua)
                    Text("القياس تقريبي. لا يوفر Android عدادًا دقيقًا لكل اسم شبكة.", color = Mist, style = MaterialTheme.typography.bodySmall)
                }
                Glass("إدارة الباقة") {
                    ActionButton("إدخال كود", Icons.Rounded.AddCircle, accent = Aqua) { page = "redeem"; message = "" }
                    ActionButton("مسح QR", Icons.Rounded.QrCodeScanner, accent = Lilac) { scan() }
                    ActionButton("إعدادات المشرف", Icons.Rounded.Settings) { page = "unlock"; message = "" }
                }
            }
        }
        if (message.isNotEmpty()) Text(message, color = Gold)
    }

    @Composable private fun Form(plan: Plan?, busy: Boolean, save: (String, String, Long?, Boolean, Boolean) -> Unit) {
        var code by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf("") }
        var ssid by remember { mutableStateOf(plan?.ssid.orEmpty()) }
        var amount by remember { mutableStateOf("") }
        var unit by remember { mutableStateOf(TokenManager.Unit.MB) }
        var protection by remember { mutableStateOf(plan?.protection ?: true) }
        var estimated by remember { mutableStateOf(plan?.enforceEstimate ?: false) }
        var error by remember { mutableStateOf("") }
        Glass(if (plan == null) "إعداد المشرف لأول مرة" else "تعديل إعدادات الشبكة", "يعمل محليًا على الجهاز. اختر شبكة واحدة بالاسم.") {
            if (plan == null) {
                PinFields(code) { code = it }
                Input("تأكيد كود المشرف", confirm, { confirm = digits(it).take(5) }, Icons.Rounded.Password,
                    androidx.compose.ui.text.input.KeyboardType.NumberPassword, secret = true, ltr = true)
            }
            Input("اسم شبكة الواي فاي (SSID)", ssid, { ssid = it.take(48) }, Icons.Rounded.Wifi)
            if (plan != null) Text("اترك حجم الباقة فارغًا للاحتفاظ بالرصيد الحالي.", color = Mist)
            AmountFields(amount, { amount = it }, unit, { unit = it })
            if (plan != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Switch(protection, { protection = it }); Text("تفعيل المراقبة والحماية")
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Switch(estimated, { estimated = it }); Text("الحظر عند نفاد التقدير")
            }
            Text("اختياري: إحصاءات Android تجمع حركة الواي فاي. قد يخطئ العداد عند تبديل الشبكة أو تأخر وصول القراءات.", color = Mist,
                style = MaterialTheme.typography.bodySmall)
            if (error.isNotEmpty()) Text(error, color = Rose)
            ActionButton("حفظ الإعدادات", Icons.Rounded.Save, enabled = !busy) {
                val mb = if (amount.isBlank() && plan != null) null else runCatching { TokenManager.toMegabytes(amount, unit) }.getOrNull()
                error = when {
                    plan == null && (code.length != 5 || code != confirm) -> "أدخل الكود الخماسي مرتين بشكل متطابق."
                    !ClientStore.validSsid(ssid) -> "أدخل اسم شبكة صالحًا (32 بايت كحد أقصى)."
                    mb == null && (plan == null || amount.isNotBlank()) -> "أدخل حجمًا صحيحًا لا يقل عن ميجابايت بعد التقريب."
                    else -> ""
                }
                if (error.isEmpty()) save(code, ssid, mb, protection, estimated)
            }
        }
    }
}
