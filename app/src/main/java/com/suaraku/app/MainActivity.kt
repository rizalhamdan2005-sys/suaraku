package com.suaraku.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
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
        window.statusBarColor = Color.parseColor("#2A1450")
        window.navigationBarColor = Color.parseColor("#07060D")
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
            setPadding(dp(20), dp(40), dp(20), dp(24))
        }

        root.addView(TextView(this).apply {
            text = "✦ RyyVerse ✦"
            textSize = 36f
            gravity = Gravity.CENTER
            setTypeface(Typeface.SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
            paint.shader = LinearGradient(
                0f, 0f, dp(320).toFloat(), 0f,
                intArrayOf(Color.parseColor("#B8862B"), Color.parseColor("#FFF1B8"), Color.parseColor("#B8862B")),
                null, Shader.TileMode.CLAMP
            )
        })
        root.addView(TextView(this).apply {
            text = "Ngobrol suara bareng teman, tetap jalan saat main game."
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#BFB3D9"))
            setPadding(0, dp(6), 0, dp(24))
        })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(18))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#22FFFFFF"))
                setStroke(dp(1), Color.parseColor("#66E6C068"))
            }
        }

        serverInput = field("Alamat server", prefs.getString("server", Config.DEFAULT_SERVER)!!)
        serverInput.inputType = InputType.TYPE_TEXT_VARIATION_URI
        roomInput = field("Kode room (bagikan ke teman)", prefs.getString("room", "")!!)
        nameInput = field("Namamu", prefs.getString("name", "")!!)
        card.addView(label("SERVER"))
        card.addView(serverInput)
        card.addView(label("ROOM"))
        card.addView(roomInput)
        card.addView(label("NAMA"))
        card.addView(nameInput)
        root.addView(card)

        joinButton = Button(this).apply {
            setOnClickListener { onJoinClicked() }
            styleButton(this, "#C9962E", "#FFE9A3")
            setTextColor(Color.parseColor("#1A1029"))
            setTypeface(typeface, Typeface.BOLD)
        }
        root.addView(joinButton, buttonParams(top = 22))

        muteButton = Button(this).apply {
            setOnClickListener {
                startService(Intent(this@MainActivity, VoiceService::class.java).setAction(VoiceService.ACTION_MUTE))
            }
            styleButton(this, "#4B2A85", "#7B45B8")
        }
        root.addView(muteButton, buttonParams(top = 10))

        statusText = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#E6C068"))
            setPadding(0, dp(20), 0, dp(8))
        }
        root.addView(statusText)

        peopleText = TextView(this).apply {
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setLineSpacing(0f, 1.3f)
        }
        root.addView(peopleText)

        return ScrollView(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#2A1450"), Color.parseColor("#120B26"), Color.parseColor("#07060D"))
            )
            isFillViewport = true
            addView(root)
        }
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        textSize = 11f
        letterSpacing = 0.2f
        setTextColor(Color.parseColor("#E6C068"))
        setPadding(dp(2), dp(12), 0, dp(6))
    }

    private fun field(hint: String, value: String) = EditText(this).apply {
        this.hint = hint
        setText(value)
        setSingleLine()
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#7D7396"))
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(Color.parseColor("#99000000"))
            setStroke(dp(1), Color.parseColor("#44B794F6"))
        }
    }

    private fun styleButton(b: Button, start: String, end: String) {
        b.setTextColor(Color.WHITE)
        b.isAllCaps = false
        b.textSize = 16f
        b.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.parseColor(start), Color.parseColor(end))
        ).apply { cornerRadius = dp(26).toFloat() }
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
