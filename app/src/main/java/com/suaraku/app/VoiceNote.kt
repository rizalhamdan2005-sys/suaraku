package com.suaraku.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/** Pemutar pesan suara: satu yang jalan, tetap ada walau daftar chat digambar ulang. */
object VoicePlayer {
    private var player: MediaPlayer? = null
    var file: File? = null
        private set
    var speed = 1f
        private set
    val played = HashSet<String>()

    val playing get() = try { player?.isPlaying == true } catch (_: Exception) { false }

    fun progress(of: File): Float {
        val p = player ?: return 0f
        return try {
            if (of != file || p.duration <= 0) 0f else p.currentPosition.toFloat() / p.duration
        } catch (_: Exception) {
            0f
        }
    }

    fun toggle(context: Context, target: File) {
        try {
            val p = player
            if (p != null && file == target) {
                if (p.isPlaying) p.pause() else start(p)
                return
            }
            release()
            file = target
            player = MediaPlayer().apply {
                setDataSource(target.absolutePath)
                // harus release() milik VoicePlayer; release() saja = MediaPlayer, lalu crash
                setOnCompletionListener { this@VoicePlayer.release() }
                prepare()
                start(this)
            }
            played.add(target.path)
        } catch (_: Exception) {
            release()
            Toast.makeText(context, "Pesan suara tidak bisa diputar", Toast.LENGTH_SHORT).show()
        }
    }

    private fun start(p: MediaPlayer) {
        p.start()
        p.playbackParams = p.playbackParams.setSpeed(speed)
    }

    fun seek(of: File, fraction: Float) {
        val p = player ?: return
        if (of == file) p.seekTo((p.duration * fraction.coerceIn(0f, 1f)).toInt())
    }

    fun nextSpeed() {
        speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }
        if (playing) player?.let { it.playbackParams = it.playbackParams.setSpeed(speed) }
    }

    fun release() {
        player?.release()
        player = null
        file = null
    }
}

/** Gelembung pesan suara: tombol putar, gelombang bergerak, durasi, dan kecepatan. */
class VoiceNoteView(context: Context, private val audio: File, private val seconds: Int) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private fun label(size: Float) = TextView(context).apply {
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
    }

    private val button = label(16f)
    private val time = label(11f)
    private val speed = label(11f).apply {
        background = GradientDrawable().apply { setColor(0x55000000); cornerRadius = dp(12).toFloat() }
    }

    private val wave = object : View(context) {
        private val random = Random(audio.length())
        private val bars = FloatArray(28) { 0.25f + random.nextFloat() * 0.75f }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val progress = VoicePlayer.progress(audio)
            val active = VoicePlayer.file == audio && VoicePlayer.playing
            val step = width.toFloat() / bars.size
            val phase = System.currentTimeMillis() / 120.0
            for (i in bars.indices) {
                val bounce = if (active) 1f + 0.25f * abs(sin(phase + i * 0.7)).toFloat() else 1f
                val h = bars[i] * height * 0.75f * bounce
                paint.color = if (i < progress * bars.size) Color.parseColor("#00E5FF") else 0x77FFFFFF
                canvas.drawRoundRect(
                    i * step, (height - h) / 2, i * step + step * 0.55f, (height + h) / 2,
                    step, step, paint
                )
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            postDelayed(this, if (VoicePlayer.file == audio && VoicePlayer.playing) 40L else 250L)
        }
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, 0)
        button.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x55000000) }
        button.setOnClickListener {
            VoicePlayer.toggle(context, audio)
            it.scaleX = 0.7f
            it.scaleY = 0.7f
            it.animate().scaleX(1f).scaleY(1f).setDuration(200).start()
            refresh()
        }
        wave.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_UP) VoicePlayer.seek(audio, e.x / v.width)
            true
        }
        speed.setOnClickListener { VoicePlayer.nextSpeed(); refresh() }
        addView(button, LayoutParams(dp(40), dp(40)))
        addView(wave, LayoutParams(dp(130), dp(36)).apply { marginStart = dp(8) })
        addView(time, LayoutParams(dp(38), -2))
        addView(speed, LayoutParams(dp(34), dp(24)))
    }

    private fun refresh() {
        val current = VoicePlayer.file == audio
        button.text = if (current && VoicePlayer.playing) "❚❚" else "▶"
        val show = if (current) (VoicePlayer.progress(audio) * seconds).toInt() else seconds
        time.text = "%d:%02d".format(show / 60, show % 60)
        // titik hijau = belum pernah didengar
        time.setTextColor(if (audio.path in VoicePlayer.played) Color.WHITE else Color.parseColor("#5CFF9D"))
        val rate = VoicePlayer.speed
        speed.text = if (rate == 1.5f) "1.5x" else "${rate.toInt()}x"
        wave.invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(tick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }
}
