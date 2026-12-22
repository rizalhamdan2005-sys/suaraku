package com.suaraku.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var serverInput: EditText
    private lateinit var roomInput: EditText
    private lateinit var nameInput: EditText
    private lateinit var joinButton: Button
    private lateinit var muteButton: Button
    private lateinit var statusText: TextView
    private lateinit var peopleText: TextView

    private val prefs by lazy { getSharedPreferences("suaraku", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
    }

    override fun onStart() {
        super.onStart()
        VoiceService.listener = { runOnUiThread { render() } }
        render()
    }

    override fun onStop() {
        VoiceService.listener = null
        super.onStop()
    }

    // ---------------------------------------------------------------- tampilan

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(32), dp(20), dp(24))
        }

        root.addView(TextView(this).apply {
            text = "SuaraKu"
            textSize = 30f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        root.addView(TextView(this).apply {
            text = "Ngobrol suara bareng teman, tetap jalan saat main game."
            textSize = 14f
            setTextColor(Color.parseColor("#9AA5B1"))
            setPadding(0, dp(4), 0, dp(20))
        })

        serverInput = field("Alamat server", prefs.getString("server", Config.DEFAULT_SERVER)!!)
        serverInput.inputType = InputType.TYPE_TEXT_VARIATION_URI
        roomInput = field("Kode room (bagikan ke teman)", prefs.getString("room", "")!!)
        nameInput = field("Namamu", prefs.getString("name", "")!!)
        root.addView(label("Server"))
        root.addView(serverInput)
        root.addView(label("Room"))
        root.addView(roomInput)
        root.addView(label("Nama"))
        root.addView(nameInput)

        joinButton = Button(this).apply {
            setOnClickListener { onJoinClicked() }
            styleButton(this, "#2F81F7")
        }
        root.addView(joinButton, buttonParams(top = 20))

        muteButton = Button(this).apply {
            setOnClickListener {
                startService(Intent(this@MainActivity, VoiceService::class.java).setAction(VoiceService.ACTION_MUTE))
            }
            styleButton(this, "#3A4350")
        }
        root.addView(muteButton, buttonParams(top = 10))

        statusText = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#C9D1D9"))
            setPadding(0, dp(20), 0, dp(8))
        }
        root.addView(statusText)

        peopleText = TextView(this).apply {
            textSize = 17f
            setTextColor(Color.WHITE)
            setLineSpacing(0f, 1.3f)
        }
        root.addView(peopleText)

        return ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#101418"))
            isFillViewport = true
            addView(root)
        }
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(Color.parseColor("#9AA5B1"))
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun field(hint: String, value: String) = EditText(this).apply {
        this.hint = hint
        setText(value)
        setSingleLine()
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#6B7683"))
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.parseColor("#1C232B"))
        }
    }

    private fun styleButton(b: Button, color: String) {
        b.setTextColor(Color.WHITE)
        b.isAllCaps = false
        b.textSize = 16f
        b.background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor(color))
        }
    }

    private fun buttonParams(top: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, dp(52)
    ).apply { topMargin = dp(top); gravity = Gravity.CENTER }

    // ---------------------------------------------------------------- logika

    private fun render() {
        val s = VoiceService.session
        val active = s?.active == true
        joinButton.text = if (active) "Keluar dari room" else "Masuk room"
        muteButton.visibility = if (active) View.VISIBLE else View.GONE
        muteButton.text = if (s?.muted == true) "Nyalakan mic" else "Mute mic"
        statusText.text = s?.status ?: VoiceService.lastStatus ?: "Belum terhubung"
        peopleText.text = if (active) s!!.participants().joinToString("\n") else ""
        for (e in listOf(serverInput, roomInput, nameInput)) e.isEnabled = !active
    }

    private fun onJoinClicked() {
        if (VoiceService.session?.active == true) {
            startService(Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_STOP))
            return
        }
        val server = serverInput.text.toString().trim()
        val room = roomInput.text.toString().trim()
        val name = nameInput.text.toString().trim()
        if (server.isEmpty() || room.isEmpty() || name.isEmpty()) {
            Toast.makeText(this, "Isi server, kode room, dan namamu dulu", Toast.LENGTH_SHORT).show()
            return
        }
        prefs.edit().putString("server", server).putString("room", room).putString("name", name).apply()

        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) startVoice() else requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startVoice()
        } else {
            Toast.makeText(this, "Izin mikrofon dibutuhkan untuk bicara", Toast.LENGTH_LONG).show()
        }
    }

    private fun startVoice() {
        val intent = Intent(this, VoiceService::class.java)
            .setAction(VoiceService.ACTION_START)
            .putExtra(VoiceService.EXTRA_SERVER, serverInput.text.toString().trim())
            .putExtra(VoiceService.EXTRA_ROOM, roomInput.text.toString().trim())
            .putExtra(VoiceService.EXTRA_NAME, nameInput.text.toString().trim())
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }
}
