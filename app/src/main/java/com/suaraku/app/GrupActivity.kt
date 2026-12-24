package com.suaraku.app

import android.app.Activity
import android.app.AlertDialog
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
import org.json.JSONArray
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
        names.addView(label("✦ ROYAL SQUAD ✦", 19f, "#E6C068").apply {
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
        }, LinearLayout.LayoutParams(dp(92), dp(40)).apply { marginEnd = dp(8) })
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
        bar.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        send = label("➤", 19f, "#1A1029").apply {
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
        main.post(tick)
    }

    override fun onPause() {
        ChatStore.visible = false
        main.removeCallbacks(tick)
        super.onPause()
    }

    private fun myName() =
        getSharedPreferences("suaraku", MODE_PRIVATE).getString("name", "").orEmpty().ifEmpty { "Tamu" }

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
                        Presence.members = Presence.members.filter { it.name != name }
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
        val keep = ChatStore.all(this).filter { m ->
            val time = m.optLong("time")
            if (timer > 0 && time >= since && !m.has("habis")) {
                m.put("habis", time + timer)
                changed = true
            }
            val alive = !m.has("habis") || m.optLong("habis") > now
            if (!alive) changed = true
            alive
        }
        if (changed) prefs().edit().putString("log", JSONArray(keep).toString()).apply()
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
        val chat = cleanUp()
        val stamp = "${chat.size}-${chat.lastOrNull()?.optLong("time")}"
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
        if (value.isEmpty()) return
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
