package com.suaraku.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import java.io.File
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Chat grup untuk semua pengguna aplikasi. */
class GrupActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var send: TextView
    private var shown = ""
    private lateinit var banner: TextView
    private var bannerTimer = -1L
    private lateinit var online: TextView
    private var group = ""          // kosong = Royal Squad
    private var groupName = ""
    private lateinit var cancel: TextView
    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null
    private var recordStart = 0L
    private var mutedForRecord = false
    private var downloads = 0       // naik tiap unduhan selesai, supaya digambar ulang

    private val day = 24L * 60 * 60 * 1000
    private val timerNames = arrayOf("Mati", "24 jam", "7 hari", "90 hari")
    private val timerValues = longArrayOf(0L, day, 7 * day, 90 * day)

    private val tick = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, 1000)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun prefs() = getSharedPreferences("chatgrup", MODE_PRIVATE)

    private fun shape(start: String, end: String, radius: Int, line: String? = null) =
        GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor(start), Color.parseColor(end))
        ).apply {
            cornerRadius = dp(radius).toFloat()
            if (line != null) setStroke(dp(1), Color.parseColor(line))
        }

    private fun label(value: String, size: Float, color: String) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(Color.parseColor(color))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Push.joinGroup()
        group = intent.getStringExtra("group").orEmpty()
        groupName = intent.getStringExtra("groupName").orEmpty()
        window.statusBarColor = Color.parseColor("#140E24")
        window.navigationBarColor = Color.parseColor("#07060D")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape("#140E24", "#07060D", 0)
        }

        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(12), dp(14), dp(12))
        }
        header.addView(label("‹", 30f, "#E6C068").apply {
            gravity = Gravity.CENTER
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(40), dp(44)))
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        names.addView(label(if (group.isEmpty()) "✦ ROYAL SQUAD ✦" else "✦ $groupName ✦", 17f, "#E6C068").apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(Typeface.SERIF, Typeface.BOLD)
            letterSpacing = 0.08f
            paint.shader = LinearGradient(
                0f, 0f, dp(220).toFloat(), 0f,
                intArrayOf(Color.parseColor("#B8862B"), Color.parseColor("#FFF1B8"), Color.parseColor("#B8862B")),
                null, Shader.TileMode.CLAMP
            )
        })
        online = label("Lounge para player", 12f, "#8F86A8").apply {
            setOnClickListener { showMembers() }
        }
        names.addView(online)
        header.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(NeonButton(this).apply {
            contentDescription = "Anggota grup"
            setOnClickListener { showMembers() }
        }, LinearLayout.LayoutParams(dp(80), dp(40)).apply { marginEnd = dp(6) })
        header.addView(label("☰", 18f, "#E6C068").apply {
            gravity = Gravity.CENTER
            contentDescription = "Daftar grup"
            background = shape("#1C1530", "#1C1530", 20, "#66E6C068")
            setOnClickListener { showGroups() }
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(6) })
        header.addView(label("⏱", 18f, "#E6C068").apply {
            gravity = Gravity.CENTER
            background = shape("#1C1530", "#1C1530", 20, "#66E6C068")
            setOnClickListener { chooseTimer() }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        root.addView(header)
        root.addView(View(this).apply { setBackgroundColor(Color.parseColor("#33E6C068")) },
            LinearLayout.LayoutParams(-1, dp(1)))

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        banner = label("", 12f, "#B7AFCB").apply {
            gravity = Gravity.CENTER
            background = shape("#1C1530", "#1C1530", 14, "#44E6C068")
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { chooseTimer() }
        }
        root.addView(banner, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(24), dp(4), dp(24), dp(2)) })

        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(12))
        }
        input = EditText(this).apply {
            hint = "Tulis pesan…"
            textSize = 15f
            maxLines = 4
            filters = arrayOf(InputFilter.LengthFilter(400))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6F6785"))
            background = shape("#1C1530", "#1C1530", 24, "#44E6C068")
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        cancel = label("✕", 20f, "#FF6B7A").apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            contentDescription = "Batal rekam"
            setOnClickListener { stopRecording(false) }
        }
        bar.addView(cancel, LinearLayout.LayoutParams(dp(40), dp(48)))
        bar.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) = updateSendIcon()
            override fun afterTextChanged(t: Editable?) {}
        })
        send = label("🎤", 19f, "#1A1029").apply {
            gravity = Gravity.CENTER
            background = shape("#C9962E", "#FFE9A3", 24)
            setOnClickListener { onSend() }
        }
        bar.addView(send, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(10) })
        root.addView(bar)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        ChatStore.visible = true
        ChatStore.openGroup = group
        main.post(tick)
        if (group.isNotEmpty()) main.post(checkGroup)
    }

    override fun onPause() {
        ChatStore.visible = false
        main.removeCallbacks(tick)
        main.removeCallbacks(checkGroup)
        stopRecording(false)
        VoicePlayer.release()
        super.onPause()
    }

    private fun myName() =
        getSharedPreferences("suaraku", MODE_PRIVATE).getString("name", "").orEmpty().ifEmpty { "Tamu" }

    // ---------------------------------------------------------------- permintaan ke server

    private fun request() = JSONObject().put("name", myName()).put("token", Account.token(this))

    private fun post(path: String, body: JSONObject, done: (Int, JSONObject) -> Unit) {
        Thread {
            var code = 0
            var reply = JSONObject()
            try {
                val c = URL("https://suaraku-beta.vercel.app/$path").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 10000
                c.readTimeout = 30000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                code = c.responseCode
                val stream = if (code < 400) c.inputStream else c.errorStream
                reply = JSONObject(stream.bufferedReader().use { it.readText() })
            } catch (_: Exception) {
                if (code == 200) code = 0
            }
            main.post { done(code, reply) }
        }.start()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun fail(code: Int, reply: JSONObject) = toast(
        if (code == 401) "Sesi habis, keluar akun lalu masuk lagi"
        else reply.optString("error").ifEmpty { "Gagal, coba lagi" }
    )

    // ---------------------------------------------------------------- daftar grup

    /** Grup bisa dihapus saat layarnya masih terbuka: cek berkala, lalu balik ke Royal Squad. */
    private val checkGroup: Runnable = object : Runnable {
        override fun run() {
            post("group", request().put("action", "list")) { code, reply ->
                if (code != 200 || isFinishing || !ChatStore.visible || ChatStore.openGroup != group) return@post
                val list = reply.optJSONArray("groups") ?: return@post
                if ((0 until list.length()).none { list.getJSONObject(it).optString("id") == group }) {
                    toast("Grup sudah dihapus")
                    ChatStore.save(this@GrupActivity, emptyList(), group)
                    open("", "")
                }
            }
            main.postDelayed(this, 8000)
        }
    }

    private fun open(id: String, name: String) {
        if (id == group) return
        startActivity(Intent(this, GrupActivity::class.java).putExtra("group", id).putExtra("groupName", name))
        finish()
    }

    private fun showGroups() {
        post("group", request().put("action", "list")) { code, reply ->
            if (isFinishing) return@post
            if (code != 200) return@post fail(code, reply)
            val rows = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(8), dp(20), dp(8))
            }
            val dialog = AlertDialog.Builder(this, R.style.RedDialog)
                .setTitle("Pilih grup")
                .setView(ScrollView(this).apply { addView(rows) })
                .setPositiveButton("+ Grup baru") { _, _ -> newGroup() }
                .setNegativeButton("Tutup", null)
                .create()
            fun row(id: String, name: String, canDelete: Boolean) {
                val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                line.addView(label((if (id == group) "● " else "") + name, 16f, "#FFFFFF").apply {
                    setPadding(0, dp(12), 0, dp(12))
                    setOnClickListener {
                        dialog.dismiss()
                        open(id, name)
                    }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                if (canDelete) line.addView(label("Hapus", 13f, "#FFD777").apply {
                    setPadding(dp(14), dp(12), 0, dp(12))
                    setOnClickListener {
                        dialog.dismiss()
                        confirmDelete(id, name)
                    }
                })
                rows.addView(line)
            }
            row("", "✦ Royal Squad", false)
            val list = reply.getJSONArray("groups")
            for (i in 0 until list.length()) {
                val g = list.getJSONObject(i)
                row(g.getString("id"), g.getString("name"), g.optBoolean("canDelete"))
            }
            dialog.show()
        }
    }

    private fun newGroup() {
        val field = EditText(this).apply {
            hint = "Nama grup"
            filters = arrayOf(InputFilter.LengthFilter(30))
            setTextColor(Color.WHITE)
        }
        AlertDialog.Builder(this, R.style.RedDialog)
            .setTitle("Grup baru")
            .setView(field)
            .setPositiveButton("Buat") { _, _ ->
                val title = field.text.toString().trim()
                if (title.isNotEmpty()) {
                    post("group", request().put("action", "add").put("title", title)) { code, reply ->
                        if (code == 200) showGroups() else fail(code, reply)
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun confirmDelete(id: String, name: String) {
        AlertDialog.Builder(this, R.style.RedDialog)
            .setTitle("Hapus grup $name?")
            .setMessage("Grup hilang untuk semua orang.")
            .setPositiveButton("Hapus") { _, _ ->
                post("group", request().put("action", "del").put("id", id)) { code, reply ->
                    if (code != 200) fail(code, reply) else if (id == group) open("", "") else toast("Grup dihapus")
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // ---------------------------------------------------------------- pesan suara

    private fun voiceFile(id: String) =
        File(File(cacheDir, "vn").apply { mkdirs() }, id.filter { it.isLetterOrDigit() } + ".m4a")

    private fun updateSendIcon() {
        send.text = if (recorder != null || input.text.isNotBlank()) "➤" else "🎤"
    }

    private fun showRecording() {
        if (recorder == null) return
        val seconds = (System.currentTimeMillis() - recordStart) / 1000
        input.hint = "🔴 Merekam %d:%02d".format(seconds / 60, seconds % 60)
        if (seconds >= 60) stopRecording(true)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 5 && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            toast("Ketuk mic lagi untuk merekam")
        }
    }

    private fun startRecording() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 5)
            return
        }
        VoicePlayer.release()
        try {
            val file = File.createTempFile("rekam", ".m4a", cacheDir)
            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
            recorder = r
            recordFile = file
            // selama merekam, mic di room dimatikan dulu
            VoiceService.session?.takeIf { it.active && !it.muted }?.let {
                it.toggleMute()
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
            cancel.visibility = View.VISIBLE
            input.isEnabled = false
            updateSendIcon()
            showRecording()
        } catch (_: Exception) {
            stopRecording(false)
            toast("Tidak bisa merekam")
        }
    }

    private fun stopRecording(keep: Boolean) {
        val r = recorder ?: return
        recorder = null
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
        cancel.visibility = View.GONE
        input.isEnabled = true
        input.hint = "Tulis pesan…"
        updateSendIcon()
        val file = recordFile ?: return
        recordFile = null
        val length = System.currentTimeMillis() - recordStart
        if (!ok || length < 700) {
            file.delete()
            return
        }
        val body = request()
            .put("action", "send")
            .put("group", group)
            .put("sender", ChatStore.myId(this))
            .put("seconds", (length / 1000).coerceIn(1, 60))
            .put("data", Base64.encodeToString(file.readBytes(), Base64.NO_WRAP))
        toast("Mengirim pesan suara…")
        post("voice", body) { code, reply ->
            if (code == 200) {
                file.renameTo(voiceFile(reply.optString("id")))
                downloads++
            } else {
                file.delete()
                fail(code, reply)
            }
        }
    }

    private fun addVoice(m: JSONObject, mine: Boolean, time: String) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background =
                if (mine) shape("#5B3696", "#3B1F6B", 18)
                else shape("#1C1530", "#1C1530", 18, "#44E6C068")
            setPadding(dp(14), dp(9), dp(14), dp(9))
        }
        if (!mine) box.addView(label(m.optString("name"), 12f, "#E6C068"), LinearLayout.LayoutParams(-2, -2))
        val id = m.optString("voice")
        val file = voiceFile(id)
        if (file.exists()) {
            box.addView(VoiceNoteView(this, file, m.optInt("sec", 1)), LinearLayout.LayoutParams(-2, -2))
        } else {
            val seconds = m.optInt("sec", 1)
            box.addView(label("⬇ Pesan suara %d:%02d".format(seconds / 60, seconds % 60), 15f, "#FFFFFF").apply {
                setPadding(0, dp(8), 0, dp(8))
                setOnClickListener {
                    isEnabled = false
                    text = "Mengunduh…"
                    post("voice", request().put("action", "get").put("id", id)) { code, reply ->
                        if (code == 200) {
                            try {
                                file.writeBytes(Base64.decode(reply.getString("data"), Base64.NO_WRAP))
                            } catch (_: Exception) {
                                toast("Gagal menyimpan")
                            }
                        } else {
                            fail(code, reply)
                        }
                        downloads++
                    }
                }
            }, LinearLayout.LayoutParams(-2, -2))
        }
        box.addView(label(time, 10f, "#B7AFCB"), LinearLayout.LayoutParams(-2, -2))
        list.addView(box, LinearLayout.LayoutParams(-2, -2).apply {
            topMargin = dp(8)
            gravity = if (mine) Gravity.END else Gravity.START
        })
    }

    // ---------------------------------------------------------------- anggota

    private fun showOnline() {
        val names = Presence.members.filter { it.online && !it.me }.map { it.name }
        online.text = when {
            !Presence.available -> "Lounge para player"
            names.isEmpty() -> "Belum ada teman online"
            else -> {
                // kalau yang online lebih dari satu, namanya bergantian tiap 3 detik
                val name = names[((System.currentTimeMillis() / 3000) % names.size).toInt()]
                SpannableStringBuilder("●  $name online").apply {
                    setSpan(ForegroundColorSpan(Color.parseColor("#3DCB85")), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        online.maxLines = 1
        online.ellipsize = TextUtils.TruncateAt.END
    }

    private fun showMembers() {
        Presence.send() // ambil daftar terbaru begitu dibuka
        val dialog = android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape("#241845", "#0E0A1B", 28, "#88E6C068")
            setPadding(dp(18), dp(20), dp(18), dp(18))
        }
        box.addView(label("✦ Anggota Squad", 20f, "#E6C068").apply {
            setTypeface(Typeface.SERIF, Typeface.BOLD)
        })
        val summary = label("", 12f, "#8F86A8")
        box.addView(summary)

        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var shown: List<Presence.Member>? = null
        fun fill() {
            // gambar ulang hanya kalau daftarnya berubah
            if (shown == Presence.members) return
            shown = Presence.members
            val members = Presence.members.sortedByDescending { it.online }
            summary.text = "${members.count { it.online }} online dari ${members.size}"
            rows.removeAllViews()
            for (m in members) {
                val row = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    background = shape("#1C1530", "#1C1530", 18)
                    setPadding(dp(10), dp(8), dp(12), dp(8))
                    alpha = if (m.online) 1f else 0.55f
                }
                row.addView(label(m.name.take(1).uppercase(), 16f, "#1A1029").apply {
                    gravity = Gravity.CENTER
                    setTypeface(typeface, Typeface.BOLD)
                    background = shape("#C9962E", "#FFE9A3", 20)
                }, LinearLayout.LayoutParams(dp(40), dp(40)))
                row.addView(
                    label(m.name + if (m.me) " (kamu)" else "", 15f, "#FFFFFF"),
                    LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) }
                )
                row.addView(label(if (m.online) "● online" else "offline", 12f, if (m.online) "#3DCB85" else "#8F86A8"))
                if (Presence.dev && !m.me) {
                    row.addView(label("Hapus", 12f, "#FF6B7A").apply {
                        setPadding(dp(14), dp(10), dp(4), dp(10))
                        setOnClickListener { confirmKick(m.name, dialog) }
                    })
                }
                rows.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            }
            if (members.isEmpty()) rows.addView(label("Daftar anggota belum tersedia.", 14f, "#B7AFCB"))
        }
        fill()
        // daftar panjang bisa digulir, tombol Tutup tetap terlihat
        val height = if (Presence.members.size > 5) dp(320) else -2
        box.addView(ScrollView(this).apply { addView(rows) },
            LinearLayout.LayoutParams(-1, height).apply { topMargin = dp(8) })

        box.addView(label("Tutup", 15f, "#1A1029").apply {
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            background = shape("#C9962E", "#FFE9A3", 22)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(16) })

        dialog.setContentView(box)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        val refresh = object : Runnable {
            override fun run() {
                fill()
                main.postDelayed(this, 1000)
            }
        }
        dialog.setOnDismissListener { main.removeCallbacks(refresh) }
        dialog.show()
        main.post(refresh)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.88f).toInt(), -2)
    }

    private fun confirmKick(name: String, members: android.app.Dialog) {
        AlertDialog.Builder(this, R.style.RedDialog)
            .setTitle("Hapus $name?")
            .setMessage("Dia keluar dari room dan harus masuk lagi.")
            .setPositiveButton("Hapus") { _, _ ->
                val body = JSONObject().put("action", "kick").put("name", myName())
                    .put("token", Account.token(this)).put("target", name)
                Account.call(body) { code, reply ->
                    if (code == 200) {
                        Presence.remove(name)
                        members.dismiss()
                        Toast.makeText(this, "$name dihapus", Toast.LENGTH_SHORT).show()
                    } else {
                        val error = reply.optString("error").ifEmpty { "Server belum bisa dihubungi" }
                        Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // ---------------------------------------------------------------- pesan sementara

    private fun chooseTimer() {
        val current = timerValues.indexOf(prefs().getLong("timer", 0L)).coerceAtLeast(0)
        AlertDialog.Builder(this, R.style.RedDialog)
            .setTitle("Pesan sementara (di HP ini)")
            .setSingleChoiceItems(timerNames, current) { dialog, index ->
                cleanUp()
                prefs().edit()
                    .putLong("timer", timerValues[index])
                    .putLong("timerSejak", System.currentTimeMillis())
                    .apply()
                dialog.dismiss()
            }
            .show()
    }

    private fun cleanUp(): List<JSONObject> = synchronized(ChatStore) {
        val timer = prefs().getLong("timer", 0L)
        val since = prefs().getLong("timerSejak", 0L)
        val now = System.currentTimeMillis()
        var changed = false
        val keep = ChatStore.all(this, group).filter { m ->
            val time = m.optLong("time")
            if (timer > 0 && time >= since && !m.has("habis")) {
                m.put("habis", time + timer)
                changed = true
            }
            val alive = !m.has("habis") || m.optLong("habis") > now
            if (!alive) changed = true
            alive
        }
        if (changed) ChatStore.save(this, keep, group)
        keep
    }

    // ---------------------------------------------------------------- chat

    /** Info pesan sementara, mengikuti pilihan di HP ini. */
    private fun updateBanner() {
        val timer = prefs().getLong("timer", 0L)
        if (timer == bannerTimer) return
        bannerTimer = timer
        val name = timerValues.indexOf(timer).takeIf { it > 0 }?.let { timerNames[it] }
        banner.visibility = if (name == null) View.GONE else View.VISIBLE
        if (name == null) return
        val line = SpannableStringBuilder(
            "⏱ Pesan sementara aktif. Pesan baru akan hilang dari HP ini setelah $name. "
        )
        val start = line.length
        line.append("Ubah timer")
        line.setSpan(ForegroundColorSpan(Color.parseColor("#E6C068")), start, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        banner.text = line
    }

    private fun render() {
        updateBanner()
        showOnline()
        showRecording()
        val chat = cleanUp()
        val stamp = "${chat.size}-${chat.lastOrNull()?.optLong("time")}-$downloads"
        if (stamp == shown) return
        shown = stamp
        list.removeAllViews()
        if (chat.isEmpty()) {
            list.addView(label("✦\nBelum ada pesan.\nSapa squad kamu duluan!", 14f, "#8F86A8").apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(120), 0, 0)
            }, LinearLayout.LayoutParams(-1, -2))
        }
        val me = ChatStore.myId(this)
        val clock = SimpleDateFormat("HH.mm", Locale.getDefault())
        for (m in chat) {
            val mine = m.optString("sender") == me
            if (m.has("voice")) {
                addVoice(m, mine, clock.format(Date(m.optLong("time"))))
                continue
            }
            val line = SpannableStringBuilder()
            fun add(value: String, color: String, size: Float) {
                val start = line.length
                line.append(value)
                line.setSpan(ForegroundColorSpan(Color.parseColor(color)), start, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                line.setSpan(RelativeSizeSpan(size), start, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (!mine) add(m.optString("name") + "\n", "#E6C068", 0.8f)
            add(m.optString("text"), "#FFFFFF", 1f)
            add("  " + clock.format(Date(m.optLong("time"))), "#B7AFCB", 0.7f)

            val bubble = TextView(this).apply {
                text = line
                textSize = 15f
                background =
                    if (mine) shape("#5B3696", "#3B1F6B", 18)
                    else shape("#1C1530", "#1C1530", 18, "#44E6C068")
                setPadding(dp(14), dp(9), dp(14), dp(9))
                maxWidth = (resources.displayMetrics.widthPixels * 0.78f).toInt()
            }
            list.addView(bubble, LinearLayout.LayoutParams(-2, -2).apply {
                topMargin = dp(8)
                gravity = if (mine) Gravity.END else Gravity.START
            })
        }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun onSend() {
        val value = input.text.toString().trim()
        if (recorder != null) return stopRecording(true)
        if (value.isEmpty()) return startRecording()
        if (group.isNotEmpty()) {
            val body = request().put("action", "chat").put("id", group).put("text", value)
                .put("sender", ChatStore.myId(this))
            send.isEnabled = false
            post("group", body) { code, reply ->
                send.isEnabled = true
                if (code == 200) input.setText("") else fail(code, reply)
            }
            return
        }
        val body = JSONObject()
            .put("name", myName())
            .put("token", Account.token(this))
            .put("text", value)
            .put("sender", ChatStore.myId(this))
            .toString()
        send.isEnabled = false
        Thread {
            var code = 0
            val ok = try {
                val c = URL("https://suaraku-beta.vercel.app/chat").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 10000
                c.readTimeout = 15000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
                code = c.responseCode
                code == 200
            } catch (_: Exception) {
                false
            }
            main.post {
                send.isEnabled = true
                if (ok) input.setText("")
                else {
                    val pesan = if (code == 401) "Sesi habis, keluar akun lalu masuk lagi" else "Gagal kirim, coba lagi"
                    Toast.makeText(this, pesan, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}

/** Tombol "Anggota" dengan garis neon yang berputar. */
private class NeonButton(context: android.content.Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val rect = android.graphics.RectF()
    private val turn = android.graphics.Matrix()
    private val colors = intArrayOf(
        Color.parseColor("#22E4FF"), Color.parseColor("#A56BFF"),
        Color.parseColor("#FFE9A3"), Color.parseColor("#22E4FF")
    )

    override fun onDraw(canvas: android.graphics.Canvas) {
        val edge = 2 * d
        rect.set(edge, edge, width - edge, height - edge)
        val r = rect.height() / 2

        paint.shader = null
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = Color.parseColor("#1C1530")
        canvas.drawRoundRect(rect, r, r, paint)

        val angle = (android.os.SystemClock.uptimeMillis() % 2000) * 360f / 2000
        turn.setRotate(angle, width / 2f, height / 2f)
        paint.shader = android.graphics.SweepGradient(width / 2f, height / 2f, colors, null)
            .apply { setLocalMatrix(turn) }
        paint.style = android.graphics.Paint.Style.STROKE
        paint.strokeWidth = edge
        canvas.drawRoundRect(rect, r, r, paint)

        paint.shader = null
        paint.style = android.graphics.Paint.Style.FILL
        paint.color = Color.WHITE
        paint.textSize = 13 * d
        paint.textAlign = android.graphics.Paint.Align.CENTER
        paint.isFakeBoldText = true
        canvas.drawText("Anggota", width / 2f, height / 2f - (paint.ascent() + paint.descent()) / 2, paint)

        postInvalidateOnAnimation()
    }
}
