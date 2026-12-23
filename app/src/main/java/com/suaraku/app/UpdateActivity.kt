package com.suaraku.app

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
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
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.random.Random

/** Layar wajib update: menutupi aplikasi sampai versi baru terpasang. */
class UpdateActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var action: Button
    private lateinit var art: Art
    // pasang otomatis cukup sekali; kalau dibatalkan, pakai tombol
    private var autoInstalled = false
    private val music = UpdateMusic()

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
        music.start()
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        music.stop()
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

    /** Kucing joget, not musik melayang, dan bar progres. */
    private class Art(context: Context) : View(context) {
        var percent = 0
        private var time = 0f
        private val d = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rect = RectF()
        private val cat = BitmapFactory.decodeResource(
            resources, R.drawable.update_cat, BitmapFactory.Options().apply { inScaled = false }
        )
        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            var last = 0L
            addUpdateListener {
                val now = System.nanoTime()
                if (last != 0L) time += (now - last) / 1_000_000_000f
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
            val beat = 60f / 132f
            val phase = (time / beat) % 1f
            val hop = sin(PI.toFloat() * phase)
            val sway = sin(PI.toFloat() * time / beat)
            val squash = max(0f, 1f - hop * 3f) * 0.07f

            // bayangan
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#99000000")
            rect.set(cx - (70 - hop * 14) * d, 246 * d, cx + (70 - hop * 14) * d, 262 * d)
            canvas.drawOval(rect, paint)

            // kucing: lompat, goyang, dan gepeng saat mendarat
            val tall = 222 * d * (1f - squash)
            val wide = 222 * d * cat.width / cat.height * (1f + squash)
            val x = cx + 7 * d * sway
            val bottom = (252 - hop * 22) * d
            paint.color = Color.WHITE
            canvas.save()
            canvas.rotate(-9f * sway, x, bottom - tall / 2)
            rect.set(x - wide / 2, bottom - tall, x + wide / 2, bottom)
            canvas.drawBitmap(cat, null, rect, paint)
            canvas.restore()

            // not musik melayang
            paint.textSize = 28 * d
            paint.textAlign = Paint.Align.CENTER
            val colors = arrayOf("#FFE9A3", "#00E5FF", "#ED93B1")
            for (i in 0 until 6) {
                val p = (time / 3f + i / 6f) % 1f
                paint.color = Color.parseColor(colors[i % 3])
                paint.alpha = ((1f - p) * 255).toInt()
                val side = if (i % 2 == 0) 0.11f else 0.89f
                canvas.drawText(
                    if (i % 3 == 0) "♫" else "♪",
                    width * side + 10 * d * sin(p * 9f + i), (250 - p * 220) * d, paint
                )
            }
            paint.alpha = 255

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

/** Musik lucu (dengan suara meong) yang diputar berulang selama layar update. */
private class UpdateMusic {
    private val rate = 32000
    private val unit = 60.0 / 132 / 2
    private var track: AudioTrack? = null
    private var playing = false

    fun start() {
        if (playing) return
        playing = true
        Thread {
            try {
                val data = compose()
                synchronized(this) {
                    if (!playing || track != null) return@Thread
                    val t = AudioTrack(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                        AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                        data.size * 2,
                        AudioTrack.MODE_STATIC,
                        0
                    )
                    t.write(data, 0, data.size)
                    t.setLoopPoints(0, data.size, -1)
                    t.play()
                    track = t
                }
            } catch (_: Exception) {
                // musik gagal tidak boleh mengganggu update
            }
        }.start()
    }

    fun stop() {
        synchronized(this) {
            playing = false
            track?.release()
            track = null
        }
    }

    private fun freq(note: Int) = 440.0 * 2.0.pow((note - 69) / 12.0)
    private fun wave(note: Int, t: Double) = sin(2 * PI * freq(note) * t)
    private fun square(note: Int, t: Double) = sign(wave(note, t))

    private fun compose(): ShortArray {
        val out = DoubleArray((rate * unit * 64).toInt())
        val random = Random(7)

        /** Tambahkan satu bunyi mulai pada ketukan ke-[at], dengan awal dan akhir yang halus. */
        fun put(at: Double, length: Double, gain: Double, attack: Double = 0.005,
                release: Double = 0.03, sample: (Double) -> Double) {
            val begin = (rate * at * unit).toInt()
            val n = (rate * length).toInt()
            for (i in 0 until n) {
                if (begin + i >= out.size) break
                val edge = min(1.0, min(i / (rate * attack), (n - i) / (rate * release)))
                out[begin + i] += sample(i.toDouble() / rate) * edge * gain
            }
        }

        fun meow(at: Double, note: Int, gain: Double) {
            val length = 0.42
            var phase = 0.0
            put(at, length, gain, 0.04, 0.1) { t ->
                val p = t / length
                phase += 2 * PI * freq(note) * (1 + 0.35 * sin(PI * p) - 0.15 * p) / rate
                val open = sin(PI * p)
                sin(phase) + 0.6 * open * sin(2 * phase) + 0.45 * open * open * sin(3 * phase)
            }
        }

        val roots = intArrayOf(48, 53, 55, 48)
        // 0 berarti diam
        val melody = arrayOf(
            intArrayOf(76, 79, 76, 72, 74, 76, 72, 0),
            intArrayOf(77, 81, 77, 72, 74, 77, 81, 0),
            intArrayOf(79, 83, 86, 83, 79, 77, 74, 0),
            intArrayOf(76, 72, 74, 71, 72, 0, 0, 0)
        )
        for (bar in 0 until 8) {
            val o = bar * 8.0
            val root = roots[bar % 4]
            for (i in 0 until 8 step 2) {
                val low = if (i % 4 == 0) root - 12 else root - 5
                put(o + i, unit * 0.8, 0.35, 0.01, 0.05) { wave(low, it) + 0.3 * square(low, it) }
                put(o + i + 1, unit * 0.35, 0.07) { square(root + 16, it) + square(root + 19, it) }
                put(o + i + 1, 0.06, 0.15) { (random.nextDouble() * 2 - 1) * exp(-it * 70) }
            }
            for ((i, note) in melody[bar % 4].withIndex()) {
                if (note == 0) continue
                put(o + i, unit * 0.7, 0.33, 0.005, 0.04) { (wave(note, it) + 0.25 * square(note, it)) * exp(-it * 3) }
            }
            if (bar % 4 == 1) meow(o + 7, 74, 0.45)
            if (bar % 4 == 3) {
                meow(o + 5, 76, 0.45)
                // siulan naik
                val length = unit * 1.2
                var phase = 0.0
                put(o + 6.7, length, 0.25) { t ->
                    val f = freq(60) * (freq(84) / freq(60)).pow(t / length)
                    phase += 2 * PI * f * (1 + 0.02 * sin(2 * PI * 7 * t)) / rate
                    sin(phase)
                }
            }
        }
        var peak = 0.001
        for (v in out) peak = max(peak, kotlin.math.abs(v))
        return ShortArray(out.size) { (out[it] / peak * 0.85 * 32767).toInt().toShort() }
    }
}
