package com.suaraku.app

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/** Layar chat: gelembung pesan, foto, pesan suara, dan kolom ketik di bawah. */
class ChatActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var typing: TextView
    private lateinit var reply: TextView
    private lateinit var input: EditText
    private lateinit var send: TextView

    private var replyTo: String? = null
    private var shown = -1
    private var shownSession: VoiceSession? = null

    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null
    private var recordStart = 0L
    private var mutedForRecord = false
    private var locked = false
    private var downX = 0f
    private var downY = 0f
    private var holding = false

    private val tick = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, 300)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun shape(color: String, radius: Int) = GradientDrawable().apply {
        setColor(Color.parseColor(color))
        cornerRadius = dp(radius).toFloat()
    }

    private fun label(value: String, size: Float, color: String) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(Color.parseColor(color))
    }

    private fun round(value: String, color: String, action: () -> Unit) = label(value, 20f, "#1A1029").apply {
        gravity = Gravity.CENTER
        background = shape(color, 24)
        setOnClickListener { action() }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#2A1450")
        window.navigationBarColor = Color.parseColor("#0F0A1F")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F0A1F"))
        }

        val header = LinearLayout(this).apply {
            setBackgroundColor(Color.parseColor("#2A1450"))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(12), dp(10))
        }
        header.addView(label("‹", 30f, "#FFFFFF").apply {
            gravity = Gravity.CENTER
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(40), dp(44)))
        header.addView(label("👥", 20f, "#1A1029").apply {
            gravity = Gravity.CENTER
            background = shape("#FFE9A3", 22)
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        val names = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        title = label("Chat", 17f, "#FFFFFF")
        subtitle = label("", 12f, "#00E5FF")
        names.addView(title)
        names.addView(subtitle)
        header.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(label("✦ Royal Squad", 12f, "#1A1029").apply {
            gravity = Gravity.CENTER
            background = shape("#E6C068", 17)
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { startActivity(Intent(this@ChatActivity, GrupActivity::class.java)) }
        }, LinearLayout.LayoutParams(-2, dp(34)))
        root.addView(header)

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        typing = label("", 12f, "#BFB3D9").apply { setPadding(dp(16), 0, dp(16), dp(4)) }
        root.addView(typing)
        reply = label("", 12f, "#BFB3D9").apply {
            setPadding(dp(16), dp(6), dp(16), dp(6))
            visibility = View.GONE
            setOnClickListener { clearReply() }
        }
        root.addView(reply)

        val quick = LinearLayout(this).apply { setPadding(dp(12), 0, dp(12), dp(8)) }
        for (word in listOf("GG", "Gas", "Wkwk", "OTW", "🔥")) {
            quick.addView(label(word, 13f, "#FFFFFF").apply {
                gravity = Gravity.CENTER
                background = shape("#211638", 16)
                setOnClickListener { sendText(word) }
            }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        root.addView(quick)

        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), dp(10))
        }
        bar.addView(label("📷", 22f, "#FFFFFF").apply {
            gravity = Gravity.CENTER
            setOnClickListener { pickPhoto() }
        }, LinearLayout.LayoutParams(dp(44), dp(48)))
        input = EditText(this).apply {
            hint = "Tulis pesan"
            maxLines = 4
            filters = arrayOf(InputFilter.LengthFilter(400))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#9A8FBA"))
            background = shape("#211638", 24)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {
                if (!t.isNullOrEmpty()) VoiceService.session?.sendTyping()
                updateSendIcon()
            }
            override fun afterTextChanged(t: Editable?) {}
        })
        bar.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        send = round("🎤", "#FFD777") { onSend() }
        bar.addView(send, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        setupHoldToRecord()
        root.addView(bar)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        main.post(tick)
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        VoiceService.chatVisible = false
        stopRecording(false)
        VoicePlayer.release()
        super.onPause()
    }

    private fun render() {
        VoiceService.chatVisible = true
        val s = VoiceService.session?.takeIf { it.active }
        title.text = if (s != null) "Room ${s.room}" else "Chat"
        subtitle.text = when {
            s == null -> "Belum masuk room"
            s.people < 2 -> "Menunggu teman…"
            else -> "${s.people} orang online"
        }
        typing.text = s?.typing?.let { "$it sedang mengetik…" } ?: ""
        if (recorder != null) {
            val seconds = (System.currentTimeMillis() - recordStart) / 1000
            val dot = if (System.currentTimeMillis() / 500 % 2 == 0L) "🔴" else "⚪"
            val hint = if (locked) "🔒 terkunci · ➤ kirim · 📷 batal" else "‹ geser batal · ↑ kunci"
            typing.text = "$dot %d:%02d   $hint".format(seconds / 60, seconds % 60)
            if (seconds >= 60) stopRecording(true)
        }
        updateSendIcon()

        val chat = s?.chat ?: emptyList<ChatMessage>()
        if (s === shownSession && chat.size == shown) return
        val fresh = if (s === shownSession && shown >= 0) chat.size - shown else 0
        shownSession = s
        shown = chat.size
        list.removeAllViews()
        if (chat.isEmpty()) {
            list.addView(label("Belum ada pesan", 14f, "#BFB3D9").apply { gravity = Gravity.CENTER })
        }
        for (m in chat.takeLast(60)) addBubble(m)
        // animasi hanya untuk pesan yang baru masuk atau baru dikirim
        for (i in max(0, list.childCount - fresh) until list.childCount) {
            list.getChildAt(i).apply {
                alpha = 0f
                scaleX = 0.8f
                scaleY = 0.8f
                translationY = dp(40).toFloat()
                animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f).setDuration(280).start()
            }
        }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun addBubble(m: ChatMessage) {
        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(6))
            background = shape(if (m.mine) "#6D3FC0" else "#2A1F47", 16)
        }
        // ukuran "secukupnya isi" supaya lebar gelembung tidak ikut lebar jam
        if (!m.mine) bubble.addView(label(m.name, 11f, "#00E5FF"), LinearLayout.LayoutParams(-2, -2))
        val file = m.file
        val widest = (resources.displayMetrics.widthPixels * 0.68f).toInt()
        when {
            m.kind == "photo" && file != null -> {
                val image = ImageView(this).apply {
                    adjustViewBounds = true
                    maxWidth = widest
                    maxHeight = dp(280)
                    setImageBitmap(decode(file, 600))
                    setOnClickListener { showPhoto(file) }
                }
                bubble.addView(image, LinearLayout.LayoutParams(-2, -2))
            }
            m.kind == "voice" && file != null -> {
                bubble.addView(VoiceNoteView(this, file, m.seconds), LinearLayout.LayoutParams(-2, -2))
            }
            else -> bubble.addView(label(m.text, 15f, "#FFFFFF").apply {
                maxWidth = widest
                setOnClickListener {
                    val quote = m.text.substringAfterLast("\n").take(40)
                    replyTo = quote
                    reply.text = "↪ Membalas: $quote  (ketuk untuk batal)"
                    reply.visibility = View.VISIBLE
                }
            }, LinearLayout.LayoutParams(-2, -2))
        }
        val clock = SimpleDateFormat("HH.mm", Locale.getDefault()).format(Date(m.time))
        bubble.addView(label(if (m.mine) "$clock ✓" else clock, 10f, "#D9CFF0").apply { gravity = Gravity.END },
            LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
        list.addView(bubble, LinearLayout.LayoutParams(-2, -2).apply {
            topMargin = dp(8)
            gravity = if (m.mine) Gravity.END else Gravity.START
        })
    }

    private fun updateSendIcon() {
        send.text = if (recorder != null || input.text.isNotBlank()) "➤" else "🎤"
    }

    private fun clearReply() {
        replyTo = null
        reply.visibility = View.GONE
    }

    private fun ready(): VoiceSession? {
        val s = VoiceService.session?.takeIf { it.active && it.people > 1 }
        if (s == null) toast("Masuk room dulu dan tunggu teman masuk")
        return s
    }

    private fun sendText(value: String): Boolean {
        val s = ready() ?: return false
        val quote = replyTo
        if (!s.sendChat(if (quote != null) "↪ $quote\n$value" else value)) return false
        clearReply()
        val prefs = getSharedPreferences("suaraku", MODE_PRIVATE)
        prefs.edit().putInt("xp", prefs.getInt("xp", 0) + 1).apply()
        return true
    }

    private fun onSend() {
        val value = input.text.toString().trim()
        when {
            recorder != null -> stopRecording(true)
            value.isNotEmpty() -> if (sendText(value)) input.setText("")
            else -> Unit // rekam dengan menahan tombol mic
        }
    }

    // ---------------------------------------------------------------- pesan suara

    /** Tahan untuk merekam, lepas untuk kirim, geser kiri batal, geser atas kunci. */
    private fun setupHoldToRecord() {
        send.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    holding = recorder == null && input.text.isBlank()
                    if (holding) {
                        downX = e.rawX
                        downY = e.rawY
                        locked = false
                        startRecording()
                        if (recorder != null) v.animate().scaleX(1.4f).scaleY(1.4f).setDuration(150).start()
                    }
                }
                MotionEvent.ACTION_MOVE -> if (holding && recorder != null && !locked) {
                    if (e.rawX - downX < -dp(90)) {
                        holding = false
                        stopRecording(false)
                        toast("Rekaman dibatalkan")
                    } else if (e.rawY - downY < -dp(70)) {
                        locked = true
                        v.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (holding) {
                    holding = false
                    if (recorder != null && !locked) {
                        val short = System.currentTimeMillis() - recordStart < 700
                        stopRecording(e.actionMasked == MotionEvent.ACTION_UP && !short)
                        if (short) toast("Tahan tombol mic untuk merekam")
                    }
                    return@setOnTouchListener true
                }
            }
            // selain mode tahan, tombol bekerja seperti biasa (kirim)
            holding
        }
    }

    private fun startRecording() {
        val s = ready() ?: return
        try {
            val folder = File(cacheDir, "chat").apply { mkdirs() }
            val file = File.createTempFile("suara", ".m4a", folder)
            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
            recorder = r
            recordFile = file
            // selama merekam, mic di room dimatikan dulu
            if (!s.muted) {
                s.toggleMute()
                mutedForRecord = true
            }
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(16000)
            r.setAudioEncodingBitRate(32000)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
            recordStart = System.currentTimeMillis()
        } catch (e: Exception) {
            stopRecording(false)
            toast("Tidak bisa merekam")
        }
    }

    private fun stopRecording(keep: Boolean) {
        val r = recorder ?: return
        recorder = null
        send.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
        var ok = keep
        try {
            r.stop()
        } catch (_: Exception) {
            ok = false
        }
        r.release()
        if (mutedForRecord) {
            mutedForRecord = false
            VoiceService.session?.takeIf { it.muted }?.toggleMute()
        }
        val file = recordFile ?: return
        val seconds = max(1, ((System.currentTimeMillis() - recordStart) / 1000).toInt())
        if (ok) ready()?.sendFile("voice", file, seconds) else file.delete()
    }

    // ---------------------------------------------------------------- foto

    private fun pickPhoto() {
        if (recorder != null) {
            stopRecording(false)
            return
        }
        if (ready() == null) return
        try {
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), 7)
        } catch (_: Exception) {
            toast("Tidak ada aplikasi galeri")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != 7 || resultCode != RESULT_OK || uri == null) return
        toast("Mengirim foto…")
        Thread {
            val file = try {
                shrink(uri)
            } catch (_: Throwable) {
                null
            }
            main.post {
                if (file == null || ready()?.sendFile("photo", file, 0) != true) toast("Foto gagal dikirim")
            }
        }.start()
    }

    /** Perkecil foto (sisi terpanjang 1280) supaya cepat terkirim. */
    private fun shrink(uri: Uri): File {
        val bitmap: Bitmap = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                val longest = max(info.size.width, info.size.height)
                if (longest > 1280) {
                    decoder.setTargetSize(info.size.width * 1280 / longest, info.size.height * 1280 / longest)
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, options) }!!
            val turn = contentResolver.openInputStream(uri)!!.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                    3 -> 180f
                    6 -> 90f
                    8 -> 270f
                    else -> 0f
                }
            }
            if (turn == 0f) raw else Bitmap.createBitmap(
                raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(turn) }, true
            )
        }
        val folder = File(cacheDir, "chat").apply { mkdirs() }
        val file = File.createTempFile("foto", ".jpg", folder)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 75, it) }
        return file
    }

    private fun decode(file: File, limit: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > limit * 2) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun showPhoto(file: File) {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.setContentView(ImageView(this).apply {
            setImageBitmap(decode(file, 1280))
            setOnClickListener { dialog.dismiss() }
        })
        dialog.show()
    }
}
