package dev.wifiquota.admin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import dev.wifiquota.shared.*
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AdminActivity : ComponentActivity() {
    private var scanned by mutableStateOf<String?>(null)
    private var lock by mutableIntStateOf(0)
    private var hiddenAt = 0L
    private val scanner = registerForActivityResult(ScanContract()) { scanned = it.contents }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val data = runCatching { AdminStore(this) }.getOrNull()
        setContent {
            QuotaApp("لوحة المشرف", "واي فاي • إدارة محلية", Icons.Rounded.AdminPanelSettings) {
                if (data == null) Glass("خطأ في التخزين", "لم يتمكن التطبيق من فتح الإعدادات المشفرة.") {}
                else Panel(data)
            }
        }
    }
    override fun onStart() {
        super.onStart()
        if (hiddenAt != 0L && SystemClock.elapsedRealtime() - hiddenAt > 60_000L) lock++
        hiddenAt = 0L
    }
    override fun onStop() { hiddenAt = SystemClock.elapsedRealtime(); super.onStop() }

    @Composable private fun Panel(db: AdminStore) {
        val scope = rememberCoroutineScope()
        var loggedIn by remember(lock) { mutableStateOf(false) }
        var pin by remember(lock) { mutableStateOf("") }
        var confirmation by remember(lock) { mutableStateOf("") }
        var notice by remember(lock) { mutableStateOf("") }
        var busy by remember(lock) { mutableStateOf(false) }
        var devices by remember(lock) { mutableStateOf(db.devices()) }
        var selected by remember(lock) { mutableStateOf(devices.firstOrNull().orEmpty()) }
        var token by remember(lock) { mutableStateOf("") }
        var showQr by remember(lock) { mutableStateOf(false) }
        var amount by remember(lock) { mutableStateOf("") }
        var unit by remember(lock) { mutableStateOf(TokenManager.Unit.MB) }
        var action by remember(lock) { mutableStateOf(TokenManager.Action.ADD) }
        var minutes by remember(lock) { mutableStateOf("60") }
        var confirmRelease by remember(lock) { mutableStateOf(false) }
        var counterText by remember(lock) { mutableStateOf("") }
        LaunchedEffect(scanned, loggedIn) {
            val value = scanned ?: return@LaunchedEffect
            if (!loggedIn) { scanned = null; return@LaunchedEffect }
            val pairing = TokenManager.importPairing(value)
            if (pairing == null) { scanned = null; notice = "هذا ليس رمز ربط صالحًا."; return@LaunchedEffect }
            if (withContext(Dispatchers.IO) { db.pair(pairing) }) {
                devices = db.devices(); selected = pairing.deviceId; token = ""; showQr = false
                notice = "تم ربط الجهاز."
            } else notice = "تعذّر الربط. لا يستبدل التطبيق مفتاح جهاز سبق ربطه."
            scanned = null
        }

        if (!loggedIn) {
            val configured = db.pin.configured
            Glass(if (configured) "دخول المشرف" else "إعداد كود المشرف", if (configured) "أدخل كودك الخماسي لفتح إدارة الأجهزة." else "عيّن نفس كود المشرف الذي اخترته في تطبيق المستخدم. يُحفظ محليًا.") {
                PinFields(pin) { pin = it }
                if (!configured) Input("تأكيد كود المشرف", confirmation, { confirmation = digits(it).take(5) }, Icons.Rounded.Password,
                    androidx.compose.ui.text.input.KeyboardType.NumberPassword, secret = true, ltr = true)
                ActionButton(if (configured) "فتح اللوحة" else "حفظ الكود", Icons.Rounded.LockOpen, pin.length == 5 && !busy) {
                    if (!configured && pin != confirmation) { notice = "الكودان غير متطابقين."; return@ActionButton }
                    busy = true
                    scope.launch {
                        val check = withContext(Dispatchers.IO) {
                            if (configured) db.pin.verify(pin)
                            else if (runCatching { db.pin.set(pin) }.getOrDefault(false)) PinGuard.Check.OK else PinGuard.Check.StorageError
                        }
                        pin = ""; confirmation = ""; busy = false; notice = check.message()
                        loggedIn = check == PinGuard.Check.OK
                    }
                }
            }
        } else {
            Glass("أجهزة المستخدم", "افتح إعدادات المشرف على جهاز المستخدم واعرض رمز الربط الخاص به، ثم امسحه هنا.") {
                ActionButton("مسح رمز ربط جهاز", Icons.Rounded.QrCodeScanner, accent = Aqua) {
                    try { scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false)
                        .setOrientationLocked(false).setPrompt("امسح رمز الربط من جهاز المستخدم")) }
                    catch (_: Exception) { notice = "الكاميرا غير متاحة." }
                }
                if (devices.isNotEmpty()) {
                    var expand by remember { mutableStateOf(false) }
                    Box {
                        ActionButton("اختيار الجهاز (${devices.size})", Icons.Rounded.Devices) { expand = true }
                        DropdownMenu(expanded = expand, onDismissRequest = { expand = false }) {
                            devices.forEach { id -> DropdownMenuItem(text = { CodeText(id) }, onClick = {
                                selected = id; expand = false; token = ""; showQr = false; counterText = ""; notice = ""
                            }) }
                        }
                    }
                    if (selected.isNotBlank()) CodeText(selected)
                } else Text("لم يتم ربط أي جهاز بعد.", color = Mist)
            }
            if (selected.isNotBlank()) Glass("إصدار كود أوفلاين", "الكود صالح للجهاز المحدد فقط. بعد استخدام كود أحدث لا يمكن استخدام الأكواد الأقدم.") {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val labels = mapOf(TokenManager.Action.ADD to "تمديد", TokenManager.Action.RESET to "إعادة ضبط",
                        TokenManager.Action.PAUSE to "إيقاف مؤقت", TokenManager.Action.RELEASE to "إلغاء الحماية")
                    TokenManager.Action.entries.forEach { item -> FilterChip(action == item, { action = item; token = ""; showQr = false },
                        label = { Text(labels.getValue(item), style = MaterialTheme.typography.labelSmall) }) }
                }
                when (action) {
                    TokenManager.Action.ADD, TokenManager.Action.RESET -> AmountFields(amount, { amount = it }, unit, { unit = it })
                    TokenManager.Action.PAUSE -> {
                        Input("مدة الإيقاف بالدقائق", minutes, { minutes = digits(it).take(5) }, Icons.Rounded.Tune,
                            androidx.compose.ui.text.input.KeyboardType.Number, ltr = true)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(30L, 60L, 180L, 720L).forEach { value ->
                                FilterChip(minutes == value.toString(), { minutes = value.toString() },
                                    label = { Text(if (value >= 60) "${value / 60} ساعة" else "$value دقيقة", style = MaterialTheme.typography.labelSmall) })
                            }
                        }
                    }
                    else -> Text("إلغاء الحماية يوقف المراقبة والحجب حتى يعيد المشرف تفعيلهما بكوده.", color = Mist,
                        style = MaterialTheme.typography.bodySmall)
                }
                var advanced by remember { mutableStateOf(false) }
                if (advanced) Input("آخر رقم مقبول على الجهاز (اختياري)", counterText, { counterText = digits(it).take(19) }, Icons.Rounded.Numbers,
                    androidx.compose.ui.text.input.KeyboardType.Number, ltr = true)
                ActionButton(if (advanced) "إخفاء خيارات العداد" else "استعادة العداد بعد إعادة تثبيت المشرف", Icons.Rounded.Tune, enabled = !busy) { advanced = !advanced }
                fun generate() {
                    busy = true; token = ""; showQr = false
                    val floor = counterText.toLongOrNull() ?: 0L
                    if (counterText.isNotBlank() && floor <= 0L) { busy = false; notice = "أدخل رقم عداد صحيحًا."; return }
                    scope.launch {
                        token = withContext(Dispatchers.IO) {
                            runCatching { db.issue(selected, action, amount, unit, minutes.toLongOrNull() ?: 0L, floor) }.getOrDefault("")
                        }
                        busy = false
                        notice = if (token.isNotEmpty()) "تم إصدار الكود." else "تعذّر إصدار الكود. تحقق من حجم الباقة ورقم العداد."
                    }
                }
                ActionButton("توليد الكود", Icons.Rounded.VpnKey, enabled = !busy) {
                    if (action == TokenManager.Action.RELEASE) confirmRelease = true else generate()
                }
                if (confirmRelease) AlertDialog(onDismissRequest = { confirmRelease = false },
                    title = { Text("إلغاء حماية الجهاز؟") }, text = { Text("عند استخدام الكود تتوقف المراقبة ويُرفع الحجب، ويبقى ذلك حتى يعيد المشرف التفعيل بكوده.") },
                    confirmButton = { TextButton(onClick = { confirmRelease = false; generate() }) { Text("توليد الكود") } },
                    dismissButton = { TextButton(onClick = { confirmRelease = false }) { Text("رجوع") } })
                if (token.isNotBlank()) {
                    CodeText(token)
                    ActionButton("نسخ الكود", Icons.Rounded.ContentCopy) {
                        val clip = ClipData.newPlainText("Wi-Fi quota code", token)
                        clip.description.extras = android.os.PersistableBundle().apply {
                            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                        notice = "تم النسخ."
                    }
                    ActionButton("مشاركة عبر البلوتوث أو تطبيق آخر", Icons.Rounded.Bluetooth, accent = Lilac) {
                        notice = if (share(token)) "اختر البلوتوث إذا كان ظاهرًا في قائمة المشاركة." else "تعذّرت مشاركة الكود."
                    }
                    ActionButton(if (showQr) "إخفاء QR" else "عرض QR", Icons.Rounded.QrCode, accent = Aqua) { showQr = !showQr }
                    if (showQr) QrPanel(token, "رمز كود الباقة")
                }
            }
            ActionButton("قفل لوحة المشرف", Icons.Rounded.Lock, enabled = !busy) { lock++ }
        }
        if (notice.isNotBlank()) Text(notice, color = Gold)
    }

    private fun share(token: String): Boolean = runCatching {
        val directory = File(cacheDir, "tokens").apply { mkdirs() }
        directory.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86_400_000L }?.forEach { it.delete() }
        val file = File.createTempFile("wifi-quota-", ".txt", directory).apply { writeText(token) }
        val uri = FileProvider.getUriForFile(this, "$packageName.share", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            setType("text/plain")
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(contentResolver, "Wi-Fi quota code", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "مشاركة كود الباقة"))
    }.isSuccess
}

private class AdminStore(context: android.content.Context) {
    private val database = encryptedStore(context, "admin_sec_v1")
    val pin = PinGuard(context, database)
    fun devices(): List<String> = database.getStringSet("device_ids", emptySet()).orEmpty().sorted()
    @Synchronized fun pair(pair: TokenManager.Pairing): Boolean {
        val record = TokenManager.exportPairing(pair)
        val existing = database.getString("pair_${pair.deviceId}", null)
        if (existing != null) return existing == record
        return database.edit().putStringSet("device_ids", devices().toSet() + pair.deviceId).putString("pair_${pair.deviceId}", record).commit()
    }
    @Synchronized fun issue(id: String, action: TokenManager.Action, amount: String, unit: TokenManager.Unit,
                            minutes: Long, floor: Long): String {
        val pair = database.getString("pair_$id", null)?.let(TokenManager::importPairing) ?: return ""
        val key = "issued_$id"
        val next = Math.addExact(maxOf(floor, database.getLong(key, 0L)), 1L)
        val code = if (action == TokenManager.Action.PAUSE) TokenManager.pause(pair.secret, pair.deviceId, minutes, next)
        else TokenManager.generate(pair.secret, pair.deviceId, action, amount, unit, next)
        return if (database.edit().putLong(key, next).commit()) code else ""
    }
}
