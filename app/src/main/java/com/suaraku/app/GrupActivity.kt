package com.suaraku.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.Button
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
    private lateinit var send: Button
    private var shown = ""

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Push.joinGroup()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0F0A1F"))
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#2A1450"))
            setPadding(dp(16), dp(8), dp(8), dp(8))
        }
        header.addView(TextView(this).apply {
            text = "👥 SuaraKu Grup"
            textSize = 18f
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Button(this).apply {
            text = "⏱"
            setOnClickListener { chooseTimer() }
        })
        root.addView(header)

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val bar = LinearLayout(this).apply { setPadding(dp(8), 0, dp(8), dp(8)) }
        input = EditText(this).apply {
            hint = "Tulis pesan"
            maxLines = 4
            filters = arrayOf(InputFilter.LengthFilter(400))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#9A8FBA"))
        }
        bar.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        send = Button(this).apply {
            text = "➤"
            setOnClickListener { onSend() }
        }
        bar.addView(send)
        root.addView(bar)
        setContentView(root)

        if (prefs().getString("nama", null) == null) askName()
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

    private fun askName() {
        val field = EditText(this).apply { filters = arrayOf(InputFilter.LengthFilter(20)) }
        AlertDialog.Builder(this)
            .setTitle("Nama kamu di grup")
            .setView(field)
            .setCancelable(false)
            .setPositiveButton("Simpan") { _, _ ->
                val name = field.text.toString().trim().ifEmpty { "Tamu" }
                prefs().edit().putString("nama", name).apply()
            }
            .show()
    }

    // ---------------------------------------------------------------- pesan sementara

    private fun chooseTimer() {
        val current = timerValues.indexOf(prefs().getLong("timer", 0L)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Pesan sementara (di HP ini)")
            .setSingleChoiceItems(timerNames, current) { dialog, index ->
                cleanUp() // pesan lama tetap ikut aturan sebelumnya
                prefs().edit()
                    .putLong("timer", timerValues[index])
                    .putLong("timerSejak", System.currentTimeMillis())
                    .apply()
                dialog.dismiss()
            }
            .show()
    }

    /** Beri batas waktu ke pesan baru, lalu hapus yang sudah lewat. */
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

    private fun render() {
        val chat = cleanUp()
        val stamp = "${chat.size}-${chat.lastOrNull()?.optLong("time")}"
        if (stamp == shown) return
        shown = stamp
        list.removeAllViews()
        val me = ChatStore.myId(this)
        val clock = SimpleDateFormat("HH.mm", Locale.getDefault())
        for (m in chat) {
            val mine = m.optString("sender") == me
            val bubble = TextView(this).apply {
                val who = if (mine) "" else m.optString("name") + "\n"
                text = "$who${m.optString("text")}\n${clock.format(Date(m.optLong("time")))}"
                textSize = 15f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor(if (mine) "#6D3FC0" else "#2A1F47"))
                setPadding(dp(12), dp(8), dp(12), dp(8))
                maxWidth = (resources.displayMetrics.widthPixels * 0.75f).toInt()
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
            .put("name", prefs().getString("nama", "Tamu"))
            .put("text", value)
            .put("sender", ChatStore.myId(this))
            .toString()
        send.isEnabled = false
        Thread {
            val ok = try {
                val c = URL("https://suaraku-beta.vercel.app/chat").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 10000
                c.readTimeout = 15000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
                c.responseCode == 200
            } catch (_: Exception) {
                false
            }
            main.post {
                send.isEnabled = true
                if (ok) input.setText("")
                else Toast.makeText(this, "Gagal kirim, coba lagi", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }
}
