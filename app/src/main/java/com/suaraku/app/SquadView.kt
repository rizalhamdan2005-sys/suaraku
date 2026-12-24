package com.suaraku.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.sin

data class Member(val name: String, val talking: Boolean, val muted: Boolean, val linked: Boolean)

/** Gelombang suara neon yang bergerak selama pemain bicara. */
private class WaveView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    override fun onDraw(canvas: Canvas) {
        val step = width / 7f
        paint.strokeWidth = step * 0.45f
        val t = SystemClock.uptimeMillis() / 130.0
        for (i in 0 until 7) {
            paint.color = Color.parseColor(if (i % 2 == 0) "#22E4FF" else "#A56BFF")
            val h = height * (0.15f + 0.7f * abs(sin(t + i * 0.9)).toFloat())
            val x = step * i + step / 2
            canvas.drawLine(x, (height - h) / 2, x, (height + h) / 2, paint)
        }
        postInvalidateOnAnimation()
    }
}

/** Satu baris pemain bergaya Neon cyber. */
fun memberRow(context: Context, m: Member): View {
    val d = context.resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    val edge = Color.parseColor(if (m.muted) "#FF4D7D" else if (m.talking) "#7C6CF6" else "#3D3A66")
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(8), dp(14), dp(8))
        background = GradientDrawable().apply {
            cornerRadius = dp(40).toFloat()
            setColor(Color.parseColor("#171A36"))
            setStroke(dp(2), edge)
        }
    }

    val icon = TextView(context).apply {
        text = if (m.muted) "🔇" else if (m.talking) "⚡" else "🎤"
        textSize = 18f
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#0B0D22"))
            setStroke(dp(if (m.talking) 3 else 2), edge)
        }
    }
    row.addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)))

    val label = TextView(context).apply {
        val state = when {
            m.muted -> "Mic mati"
            m.talking -> "Lagi ngomong"
            m.linked -> "Diam"
            else -> "Menghubungkan…"
        }
        text = "${m.name}\n$state"
        textSize = 14f
        setTextColor(Color.WHITE)
    }
    row.addView(label, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })

    if (m.talking) row.addView(WaveView(context), LinearLayout.LayoutParams(dp(48), dp(28)))
    return row
}
