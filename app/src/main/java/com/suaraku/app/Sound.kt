package com.suaraku.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/** Bunyi pendek saat orang masuk (nada naik) atau keluar (nada turun). Dibuat langsung, tanpa file suara. */
object Sound {
    private const val RATE = 44100

    fun join() = play(doubleArrayOf(523.25, 783.99))

    fun leave() = play(doubleArrayOf(783.99, 523.25))

    /** Lama menunggu teman sebelum panggilan mati sendiri. */
    const val NO_ANSWER_MS = 45_000L

    private var ringing: AudioTrack? = null

    /** Dering berulang selama menunggu teman, sampai ringStop(). */
    fun ringStart() {
        if (ringing != null) return
        try {
            val data = ringData()
            val track = AudioTrack(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
                AudioFormat.Builder()
                    .setSampleRate(RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
                data.size * 2,
                AudioTrack.MODE_STATIC,
                0
            )
            ringing = track
            track.write(data, 0, data.size)
            track.setLoopPoints(0, data.size, -1)
            track.play()
        } catch (_: Exception) {
            ringStop()
        }
    }

    fun ringStop() {
        try {
            ringing?.release()
        } catch (_: Exception) {
        }
        ringing = null
    }

    /** Dua kali "kring", lalu jeda. */
    private fun ringData(): ShortArray {
        val note = RATE * 6 / 100
        val burst = note * 8
        val gap = RATE / 10
        val data = ShortArray(burst * 2 + gap + RATE * 3 / 2)
        for (start in intArrayOf(0, burst + gap)) {
            for (n in 0 until 8) {
                val freq = if (n % 2 == 0) 1318.0 else 1568.0
                for (i in 0 until note) {
                    val t = i.toDouble() / RATE
                    val edge = min(1.0, min(i / (RATE * 0.005), (note - i) / (RATE * 0.02)))
                    val phase = 2 * PI * freq * t
                    val wave = sin(phase) + 0.35 * sin(2.76 * phase) + 0.12 * sin(5.4 * phase)
                    data[start + n * note + i] = (wave * edge * exp(-6 * t) * 7000).toInt().toShort()
                }
            }
        }
        return data
    }

    private fun play(notes: DoubleArray) {
        try {
            val perNote = RATE * 11 / 100
            val fade = RATE / 100
            val data = ShortArray(perNote * notes.size)
            for ((n, freq) in notes.withIndex()) {
                for (i in 0 until perNote) {
                    val envelope = min(1.0, min(i, perNote - i).toDouble() / fade)
                    data[n * perNote + i] = (sin(2 * PI * freq * i / RATE) * envelope * 9000).toInt().toShort()
                }
            }
            val track = AudioTrack(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
                AudioFormat.Builder()
                    .setSampleRate(RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
                data.size * 2,
                AudioTrack.MODE_STATIC,
                0 // AudioManager.AUDIO_SESSION_ID_GENERATE
            )
            track.write(data, 0, data.size)
            track.play()
            Handler(Looper.getMainLooper()).postDelayed({ track.release() }, 600)
        } catch (_: Exception) {
        }
    }
}
