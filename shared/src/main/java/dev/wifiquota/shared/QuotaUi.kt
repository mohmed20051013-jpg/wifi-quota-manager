package dev.wifiquota.shared

import android.graphics.Bitmap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.Locale
import kotlin.math.ceil

val Ink = Color(0xFF0C1126)
val Lilac = Color(0xFFD9C9FF)
val Mist = Color(0xFFBCC5E5)
val Gold = Color(0xFFFFCC77)
val Orange = Color(0xFFFFAD67)
val Rose = Color(0xFFFF607E)
val Aqua = Color(0xFF68E8D0)
val Mint = Color(0xFF4CE0A0)
val Royal = Color(0xFF5B8CFF)
private val theme = darkColorScheme(primary = Lilac, onPrimary = Color(0xFF250E53), secondary = Gold,
    background = Ink, onBackground = Color(0xFFF6F3FF), surface = Color(0xFF1A2040), onSurface = Color(0xFFF6F3FF), error = Rose)

@Composable
fun QuotaApp(title: String, tag: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    MaterialTheme(colorScheme = theme) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(color = Ink) {
                Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF172C57), Color(0xFF11152F), Color(0xFF251538))))) {
                    Box(Modifier.matchParentSize().background(Brush.radialGradient(listOf(Color(0x503D58BB), Color.Transparent), radius = 850f)))
                    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Column(Modifier.widthIn(max = 550.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                                Box(Modifier.size(53.dp).background(Brush.linearGradient(listOf(Color(0xFF6240B2), Color(0xFF293F85))), RoundedCornerShape(17.dp)), contentAlignment = Alignment.Center) {
                                    Icon(icon, null, tint = Gold, modifier = Modifier.size(27.dp))
                                }
                                Column {
                                    Text(tag, color = Gold, style = MaterialTheme.typography.labelLarge)
                                    Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall)
                                }
                            }
                            content()
                        }
                    }
                }
            }
        }
    }
}

@Composable fun Glass(title: String, subtitle: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(25.dp)
    Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0x572B4080), Color(0x4C33234D))), shape)
        .border(1.dp, Color(0x45C8BBFA), shape).padding(18.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        subtitle?.let { Text(it, color = Mist, style = MaterialTheme.typography.bodyMedium) }
        content()
    }
}

@Composable fun ActionButton(label: String, icon: ImageVector, enabled: Boolean = true, accent: Color = Gold, action: () -> Unit) {
    val shape = RoundedCornerShape(15.dp)
    Button(onClick = action, enabled = enabled, shape = shape, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        .background(if (enabled) Brush.linearGradient(listOf(Color(0xFF463484), Color(0xFF233967))) else Brush.linearGradient(listOf(Color(0xFF22253A), Color(0xFF22253A))), shape),
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Color.White, disabledContainerColor = Color.Transparent, disabledContentColor = Mist)) {
        Icon(icon, null, tint = if (enabled) accent else Mist)
        Spacer(Modifier.width(9.dp))
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable fun Input(label: String, value: String, update: (String) -> Unit, icon: ImageVector,
                      keyboard: KeyboardType = KeyboardType.Text, secret: Boolean = false, ltr: Boolean = false) {
    OutlinedTextField(value, update, label = { Text(label) }, leadingIcon = { Icon(icon, null, tint = Lilac) },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = if (ltr) androidx.compose.ui.text.style.TextDirection.Ltr else androidx.compose.ui.text.style.TextDirection.Content),
        shape = RoundedCornerShape(13.dp))
}

@Composable fun PinFields(value: String, change: (String) -> Unit) = Input("كود المشرف (5 أرقام)", value,
    { change(digits(it).take(5)) }, Icons.Rounded.Lock, KeyboardType.NumberPassword, secret = true, ltr = true)

@Composable fun AmountFields(value: String, change: (String) -> Unit, unit: TokenManager.Unit, unitChange: (TokenManager.Unit) -> Unit) {
    Input("الحجم", value, { change(it.take(22)) }, Icons.Rounded.DataUsage, KeyboardType.Decimal, ltr = true)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TokenManager.Unit.entries.forEach { item -> FilterChip(selected = unit == item, onClick = { unitChange(item) },
            label = { Text(if (item == TokenManager.Unit.MB) "ميجابايت (MB)" else "جيجابايت (GB)") }) }
    }
}

/** Small colored status chip used for permissions and blocking state. */
@Composable fun StatusPill(text: String, color: Color) {
    Box(Modifier.background(color.copy(alpha = .16f), RoundedCornerShape(50)).border(1.dp, color.copy(alpha = .5f), RoundedCornerShape(50))
        .padding(horizontal = 12.dp, vertical = 5.dp)) {
        Text(text, color = color, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    }
}

/** One permission line: label, current state, and the button that asks for it. */
@Composable fun PermissionRow(label: String, detail: String, granted: Boolean, action: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            StatusPill(if (granted) "ممنوح" else "مطلوب", if (granted) Mint else Orange)
        }
        Text(detail, color = Mist, style = MaterialTheme.typography.bodySmall)
        ActionButton(if (granted) "فتح الإعداد للتأكد" else "منح الصلاحية", Icons.Rounded.Tune, accent = if (granted) Mint else Gold, action = action)
    }
}

/**
 * Animated remaining-quota gauge. Green and blue while the plan is healthy, orange at 80% used,
 * a pulsing red glow once the balance is spent.
 */
@Composable fun Gauge(total: Long, remaining: Long) {
    val portion = if (total > 0L) (remaining.toDouble() / total).coerceIn(0.0, 1.0).toFloat() else 0f
    val animated by animateFloatAsState(portion, tween(750), label = "quota progress")
    val exhausted = remaining == 0L
    val warning = !exhausted && portion <= .2f
    val colors = when {
        exhausted -> listOf(Rose, Color(0xFFFF9DB0), Rose)
        warning -> listOf(Orange, Gold, Orange)
        else -> listOf(Mint, Royal, Aqua)
    }
    val glow by rememberInfiniteTransition(label = "glow").animateFloat(
        if (exhausted) 0.18f else 0f, if (exhausted) 0.65f else 0f,
        infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Reverse), label = "glow strength")
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.size(220.dp).semantics { progressBarRangeInfo = ProgressBarRangeInfo(portion, 0f..1f) }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val padding = 15.dp.toPx()
                val arcSize = Size(size.width - 2 * padding, size.height - 2 * padding)
                val position = Offset(padding, padding)
                val stroke = Stroke(12.dp.toPx(), cap = StrokeCap.Round)
                if (exhausted) {
                    drawCircle(Rose.copy(alpha = glow), size.width / 2)
                    drawCircle(Brush.radialGradient(listOf(Rose.copy(alpha = glow * .7f), Color.Transparent), radius = size.width / 2), size.width / 2)
                } else {
                    drawCircle(Brush.radialGradient(listOf(colors.first().copy(alpha = .13f), Color.Transparent), radius = size.width / 2), size.width / 2)
                }
                drawArc(Color(0xFF3E4A73), 135f, 270f, false, position, arcSize, style = stroke)
                if (exhausted) {
                    drawArc(Rose.copy(alpha = .23f), 135f, 270f, false, position, arcSize, style = Stroke(23.dp.toPx(), cap = StrokeCap.Round))
                    drawArc(Rose, 135f, 270f, false, position, arcSize, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
                } else drawArc(Brush.sweepGradient(colors), 135f, 270f * animated, false, position, arcSize, style = stroke)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("متبقي", color = Mist, style = MaterialTheme.typography.labelLarge)
                Text(formatBytes(remaining), color = colors.first(), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineMedium)
                Text("من ${formatBytes(total)}", color = Mist, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

fun formatBytes(bytes: Long): String {
    val mi = bytes.toDouble() / TokenManager.BYTES_PER_MB
    return if (mi >= 1024) String.format(Locale.ROOT, "%.2f GB", mi / 1024) else String.format(Locale.ROOT, "%.2f MB", mi)
}

@Composable fun QrPanel(value: String, caption: String) {
    val image = remember(value) {
        val size = 432
        val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M))
        val pixels = IntArray(matrix.width * matrix.height) { i -> if (matrix[i % matrix.width, i / matrix.width]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Image(image, caption, Modifier.size(216.dp)) }
}

@Composable fun CodeText(value: String) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Text(value, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontFamily = FontFamily.Monospace, color = Lilac,
        style = MaterialTheme.typography.bodyMedium)
}

fun PinGuard.Check.message(): String = when (this) {
    PinGuard.Check.OK -> ""
    is PinGuard.Check.Wrong -> "الكود غير صحيح. المحاولات المتبقية: $attemptsLeft"
    is PinGuard.Check.Locked -> "المحاولات مقفلة. حاول بعد ${ceil(seconds / 60.0).toInt()} دقيقة."
    PinGuard.Check.StorageError -> "تعذّر التحقق من الكود أو حفظ النتيجة."
}
