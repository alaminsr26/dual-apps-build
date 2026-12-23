package id.alamin.dualmerchant

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Komponen tampilan sederhana, sesuai preview. */
object Ui {
    const val BG = 0xFFF2F3F5.toInt()
    const val INK = 0xFF16191D.toInt()
    const val MUTED = 0xFF5B6470.toInt()
    const val LINE = 0xFFECEEF1.toInt()
    const val GREEN = 0xFF0F6B43.toInt()
    const val GREEN_BG = 0xFFE3F2EA.toInt()
    const val GREEN_TEXT = 0xFF0B5A37.toInt()
    const val GREY_CHIP = 0xFFECEEF1.toInt()
    const val GREY_CHIP_TEXT = 0xFF4A525C.toInt()
    const val AMBER_BG = 0xFFFFF4E5.toInt()
    const val AMBER = 0xFF9A4A06.toInt()
    const val AMBER_TEXT = 0xFF7A3A04.toInt()
    const val RED = 0xFFB42318.toInt()
    const val WHITE = Color.WHITE

    fun Context.dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    fun rounded(ctx: Context, fill: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 0) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = ctx.dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(ctx.dp(strokeDp).coerceAtLeast(1), strokeColor)
        }

    fun card(ctx: Context, fill: Int = WHITE): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(ctx, fill, 16)
        val p = ctx.dp(16)
        setPadding(p, p, p, p)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = ctx.dp(12) }
    }

    fun text(ctx: Context, s: String, sizeSp: Float, color: Int = INK, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            text = s
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setLineSpacing(0f, 1.15f)
        }

    enum class Kind { PRIMARY, OUTLINE, AMBER, WHITE_ON_DARK }

    fun button(ctx: Context, label: String, kind: Kind, onClick: () -> Unit): Button =
        Button(ctx).apply {
            text = label
            isAllCaps = false
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            minHeight = ctx.dp(48)
            minimumHeight = ctx.dp(48)
            stateListAnimator = null
            val ph = ctx.dp(16)
            setPadding(ph, 0, ph, 0)
            when (kind) {
                Kind.PRIMARY -> { background = rounded(ctx, INK, 12); setTextColor(WHITE) }
                Kind.OUTLINE -> { background = rounded(ctx, WHITE, 12, INK, 2); setTextColor(INK) }
                Kind.AMBER -> { background = rounded(ctx, AMBER_BG, 12, AMBER, 2); setTextColor(AMBER_TEXT) }
                Kind.WHITE_ON_DARK -> { background = rounded(ctx, WHITE, 12); setTextColor(INK) }
            }
            setOnClickListener { onClick() }
        }

    fun chip(ctx: Context, label: String, ok: Boolean): TextView = text(
        ctx, label, 11f, if (ok) GREEN_TEXT else GREY_CHIP_TEXT, bold = true
    ).apply {
        background = rounded(ctx, if (ok) GREEN_BG else GREY_CHIP, 999)
        setPadding(ctx.dp(8), ctx.dp(3), ctx.dp(8), ctx.dp(3))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = ctx.dp(6) }
    }

    fun row(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(LINE)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
    }

    fun weight1(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

    fun gapTop(ctx: Context, v: View, dp: Int): View {
        val lp = (v.layoutParams as? LinearLayout.LayoutParams)
            ?: LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = ctx.dp(dp)
        v.layoutParams = lp
        return v
    }
}
