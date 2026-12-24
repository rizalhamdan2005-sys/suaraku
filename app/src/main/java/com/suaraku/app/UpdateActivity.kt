package com.suaraku.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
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
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.VideoView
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
    private lateinit var bar: Bar
    private lateinit var video: VideoView
    private val music = UpdateMusic()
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
        window.statusBarColor = Color.parseColor("#4A1E8C")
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

        bar = Bar(this)
        video = VideoView(this).apply {
            // video tanpa suara: jangan hentikan musik dari aplikasi lain
            if (Build.VERSION.SDK_INT >= 26) setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
            setVideoURI(Uri.parse("android.resource://$packageName/${R.raw.update_video}"))
            setOnPreparedListener { it.isLooping = true }
            setOnErrorListener { _, _, _ -> true }
        }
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

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), 0, dp(28), 0)
            addView(bar, LinearLayout.LayoutParams(-1, dp(12)).apply { bottomMargin = dp(16) })
            addView(label("VOICE GLOBAL", 26f, "#FFE9A3"), LinearLayout.LayoutParams(-1, -2))
            addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            addView(action, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(24) })
        }
        // video 540x1200 (kucing + latar) dibuat memenuhi layar, kelebihannya terpotong
        val screen = resources.displayMetrics
        val scale = maxOf(screen.widthPixels / 540f, screen.heightPixels / 1200f)

        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#1B0E3E"))
            addView(video, FrameLayout.LayoutParams((540 * scale).toInt(), (1200 * scale).toInt(), Gravity.CENTER))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(View(context), LinearLayout.LayoutParams(-1, 0, 65f))
                addView(content, LinearLayout.LayoutParams(-1, 0, 35f))
            }, FrameLayout.LayoutParams(-1, -1))
        })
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
        video.start()
        music.start()
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        video.pause()
        music.stop()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (Updater.testing) {
            Updater.endTest()
            finish()
        } else {
            moveTaskToBack(true)
        }
    }

    private fun render() {
        if (Updater.state == Updater.State.DOWNLOADING) Updater.poll(this)
        bar.percent = Updater.percent
        if (Updater.state == Updater.State.READY && !autoInstalled &&
            (Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls())
        ) {
            autoInstalled = true
            Updater.install(this)
        }
        val s = Updater.state
        status.text = when (s) {
            Updater.State.DOWNLOADING -> if (Updater.waiting) "Menunggu koneksi internet…\n${Updater.percent}%"
                else "Lagi upgrade, tunggu bentar ya\n${Updater.percent}%"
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

    /** Bar progres. */
    private class Bar(context: Context) : View(context) {
        var percent = 0
            set(value) {
                field = value
                invalidate()
            }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            paint.shader = null
            paint.color = Color.parseColor("#3A2B5C")
            canvas.drawRoundRect(rect, r, r, paint)
            val w = width * min(percent, 100) / 100f
            if (w > 0) {
                paint.shader = LinearGradient(
                    0f, 0f, width.toFloat(), 0f,
                    Color.parseColor("#B8862B"), Color.parseColor("#FFF1B8"), Shader.TileMode.CLAMP
                )
                rect.set(0f, 0f, w, height.toFloat())
                canvas.drawRoundRect(rect, r, r, paint)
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
