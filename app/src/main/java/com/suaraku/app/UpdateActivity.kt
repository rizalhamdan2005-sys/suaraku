package com.suaraku.app

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** Layar wajib update: menutupi aplikasi sampai versi baru terpasang. */
class UpdateActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var action: Button
    private lateinit var art: Art
    // pasang otomatis cukup sekali; kalau dibatalkan, pakai tombol
    private var autoInstalled = false

    private val tick = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, 200)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#3B1670")
        window.navigationBarColor = Color.parseColor("#07060D")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun label(value: String, size: Float, color: String) = TextView(this).apply {
            text = value
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(color))
        }

        art = Art(this)
        status = label("", 15f, "#BFB3D9")
        action = Button(this).apply {
            isAllCaps = false
            textSize = 16f
            setTextColor(Color.parseColor("#1A1029"))
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#C9962E"), Color.parseColor("#FFE9A3"))
            ).apply { cornerRadius = 16 * d }
            setOnClickListener { onAction() }
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(28), dp(28), dp(28))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#3B1670"), Color.parseColor("#150C2E"), Color.parseColor("#07060D"))
            )
            addView(art, LinearLayout.LayoutParams(-1, dp(300)))
            addView(label("VOICE GLOBAL", 26f, "#FFE9A3"), LinearLayout.LayoutParams(-1, -2))
            addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            addView(action, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(24) })
        })
        Updater.download(this)
    }

    override fun onResume() {
        super.onResume()
        // proses sempat dimatikan sistem: kembali ke halaman utama supaya dicek ulang
        if (!Updater.pending) {
            finish()
            return
        }
        Updater.download(this)
        main.post(tick)
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        moveTaskToBack(true)
    }

    private fun render() {
        art.percent = Updater.percent
        if (Updater.state == Updater.State.READY && !autoInstalled &&
            (Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls())
        ) {
            autoInstalled = true
            Updater.install(this)
        }
        val s = Updater.state
        status.text = when (s) {
            Updater.State.DOWNLOADING -> "Lagi upgrade, tunggu bentar ya\n${Updater.percent}%"
            Updater.State.READY -> "Update siap, pasang dulu baru mabar"
            Updater.State.INSTALLING -> "Memasang…"
            Updater.State.FAILED -> "Update gagal: ${Updater.error}"
        }
        action.visibility = if (s == Updater.State.DOWNLOADING) View.INVISIBLE else View.VISIBLE
        action.text = if (s == Updater.State.FAILED) "Coba lagi" else "Pasang sekarang"
    }

    private fun onAction() {
        if (Updater.state == Updater.State.FAILED) {
            Updater.retry(this)
            return
        }
        // sekali saja: Android minta izin memasang dari aplikasi ini
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
            )
            return
        }
        Updater.install(this)
    }

    /** Mikrofon dengan cincin berputar, gelombang, ekualiser, partikel, dan bar progres. */
    private class Art(context: Context) : View(context) {
        var percent = 0
        private var time = 0f
        private val d = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val matrix2 = Matrix()
        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            var last = System.nanoTime()
            addUpdateListener {
                val now = System.nanoTime()
                time += (now - last) / 1_000_000_000f
                last = now
                invalidate()
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            animator.start()
        }

        override fun onDetachedFromWindow() {
            animator.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = 110 * d
            val r = 60 * d

            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#FFE9A3")
            for (i in 0 until 12) {
                val p = (time / 4f + i * 0.137f) % 1f
                paint.alpha = ((1f - p) * 180).toInt()
                canvas.drawCircle(width * ((i * 0.29f + 0.05f) % 1f), height * (1f - p), 2.5f * d, paint)
            }

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2 * d
            paint.color = Color.parseColor("#00E5FF")
            for (i in 0..1) {
                val p = (time / 2f + i * 0.5f) % 1f
                paint.alpha = ((1f - p) * 200).toInt()
                canvas.drawCircle(cx, cy, r * (1f + p * 0.7f), paint)
            }
            paint.alpha = 255

            val sweep = SweepGradient(
                cx, cy,
                intArrayOf(
                    Color.parseColor("#00E5FF"), Color.parseColor("#7B45B8"),
                    Color.parseColor("#FFE9A3"), Color.parseColor("#00E5FF")
                ), null
            )
            matrix2.setRotate(time * 150f, cx, cy)
            sweep.setLocalMatrix(matrix2)
            paint.shader = sweep
            paint.strokeWidth = 7 * d
            canvas.drawCircle(cx, cy, r, paint)
            paint.shader = null

            // mikrofon
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#FFE9A3")
            rect.set(cx - 11 * d, cy - 28 * d, cx + 11 * d, cy + 8 * d)
            canvas.drawRoundRect(rect, 11 * d, 11 * d, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 4 * d
            rect.set(cx - 19 * d, cy - 20 * d, cx + 19 * d, cy + 18 * d)
            canvas.drawArc(rect, 0f, 180f, false, paint)
            canvas.drawLine(cx, cy + 18 * d, cx, cy + 30 * d, paint)

            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#00E5FF")
            val base = 232 * d
            for (i in 0 until 9) {
                val h = (6 + 30 * abs(sin(time * 3.5f + i * 0.8f))) * d
                val x = cx + (i - 4) * 11 * d
                rect.set(x - 3 * d, base - h / 2, x + 3 * d, base + h / 2)
                canvas.drawRoundRect(rect, 3 * d, 3 * d, paint)
            }

            val top = 270 * d
            rect.set(0f, top, width.toFloat(), top + 12 * d)
            paint.color = Color.parseColor("#3A2B5C")
            canvas.drawRoundRect(rect, 6 * d, 6 * d, paint)
            val w = width * min(percent, 100) / 100f
            if (w > 0) {
                paint.shader = LinearGradient(
                    0f, 0f, width.toFloat(), 0f,
                    Color.parseColor("#B8862B"), Color.parseColor("#FFF1B8"), Shader.TileMode.CLAMP
                )
                rect.set(0f, top, w, top + 12 * d)
                canvas.drawRoundRect(rect, 6 * d, 6 * d, paint)
                paint.shader = null
            }
        }
    }
}
