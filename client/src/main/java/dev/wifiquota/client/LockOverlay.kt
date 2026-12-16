package dev.wifiquota.client

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import dev.wifiquota.shared.Mist
import dev.wifiquota.shared.PinGuard
import dev.wifiquota.shared.message

/**
 * Full-screen colored lock drawn with a system overlay. It covers the settings screen that would
 * otherwise let someone uninstall the app, clear its data or switch the VPN off.
 */
internal class LockOverlay(private val context: Context, private val dismiss: (Long) -> Unit) {
    companion object {
        const val GRACE_ON_PIN = 5 * 60_000L
        const val GRACE_ON_CLOSE = 60_000L
    }

    private val manager = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var root: View? = null

    fun show(reason: String, pin: PinGuard) {
        if (root != null || manager == null) return
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(56, 64, 56, 64)
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
                0xF2251240.toInt(), 0xF2131B3D.toInt(), 0xF23A1030.toInt())).apply { cornerRadius = 56f }
        }
        card.addView(text("الجهاز محمي", 34f, 0xFFFFCC77.toInt(), true))
        card.addView(text(reasonText(reason), 17f, 0xFFD9C9FF.toInt(), false))
        card.addView(space(28))
        val input = EditText(context).apply {
            hint = "كود المشرف (5 أرقام)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(5))
            gravity = Gravity.CENTER
            textSize = 24f
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF8C93B8.toInt())
            letterSpacing = 0.4f
            background = GradientDrawable().apply {
                setColor(0xFF1A2040.toInt()); cornerRadius = 28f; setStroke(3, 0xFF6240B2.toInt())
            }
            setPadding(28, 26, 28, 26)
        }
        card.addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val status = text("", 15f, 0xFFFF607E.toInt(), false)
        card.addView(status)
        card.addView(space(18))
        val unlock = button("فتح", 0xFF463484.toInt(), 0xFFFFCC77.toInt())
        card.addView(unlock)
        card.addView(space(10))
        val close = button("إغلاق مؤقت (دقيقة)", 0xFF233967.toInt(), 0xFFBCC5E5.toInt())
        card.addView(close)
        card.addView(space(12))
        card.addView(text("نسيت الكود؟ استخدم كود الاسترداد من داخل التطبيق.", 13f, 0xFFBCC5E5.toInt(), false))

        val screen = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(40, 40, 40, 40)
            background = GradientDrawable(GradientDrawable.Orientation.BL_TR, intArrayOf(
                0xFF172C57.toInt(), 0xFF11152F.toInt(), 0xFF251538.toInt()))
            isClickable = true
            isFocusable = true
            addView(card)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.CENTER }
        if (Build.VERSION.SDK_INT >= 28) params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES

        unlock.setOnClickListener {
            val value = input.text.toString()
            status.text = "جارٍ التحقق..."
            status.setTextColor(0xFFD9C9FF.toInt())
            Thread {
                val check = pin.verify(value)
                handler.post {
                    if (check == PinGuard.Check.OK) { hide(); dismiss(GRACE_ON_PIN) }
                    else { status.setTextColor(0xFFFF607E.toInt()); status.text = check.message(); input.setText("") }
                }
            }.start()
        }
        close.setOnClickListener { hide(); dismiss(GRACE_ON_CLOSE) }

        runCatching { manager?.addView(screen, params) }.onSuccess { root = screen }
        input.requestFocus()
    }

    fun hide() {
        root?.let { runCatching { manager?.removeView(it) } }
        root = null
    }

    private fun reasonText(reason: String) = when (reason) {
        "uninstall" -> "لا يمكن إلغاء تثبيت التطبيق قبل إضافة رصيد أو إدخال كود المشرف."
        "vpn" -> "إعدادات الشبكة الخاصة (VPN) محمية أثناء سريان الباقة."
        else -> "صفحة إعدادات التطبيق أو صلاحياته محمية أثناء سريان الباقة."
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, 10, 0, 10)
    }

    private fun button(label: String, fill: Int, color: Int) = Button(context).apply {
        text = label
        textSize = 17f
        setTextColor(color)
        background = GradientDrawable().apply { setColor(fill); cornerRadius = 30f }
        setPadding(30, 18, 30, 18)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    private fun space(height: Int) = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, height)
    }
}
