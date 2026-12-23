package com.suaraku.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Bunyi pendek saat orang masuk (nada naik) atau keluar (nada turun). Dibuat langsung, tanpa file suara. */
object Sound {
    private const val RATE = 44100

    fun join() = play(doubleArrayOf(523.25, 783.99))

    fun leave() = play(doubleArrayOf(783.99, 523.25))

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
