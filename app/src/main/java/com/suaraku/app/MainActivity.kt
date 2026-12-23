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
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val serverUrl = "https://suaraku-beta.vercel.app"

    private lateinit var roomInput: EditText
    private lateinit var joinButton: Button
    private lateinit var muteButton: Button
    private lateinit var randomButton: Button
    private lateinit var logoutButton: Button
    private lateinit var statusText: TextView
    private lateinit var peopleText: TextView

    private val prefs by lazy { getSharedPreferences("suaraku", MODE_PRIVATE) }
    private val username get() = prefs.getString("name", "") ?: ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#3B1670")
        window.navigationBarColor = Color.parseColor("#07060D")
        if (username.isEmpty()) showLogin() else showHome()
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

    private fun showLogin() {
        val root = page()
        val card = card()
        card.addView(text("👋 Selamat datang", 20f, "#FFFFFF"))
        val input = field("Username kamu", "")
        card.addView(input, params(16))
        val button = goldButton("Masuk  ➜")
        button.setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isEmpty()) {
                toast("Isi username dulu")
            } else {
                prefs.edit().putString("name", name).apply()
                showHome()
                render()
            }
        }
        card.addView(button, params(18))
        root.addView(card, params(0, -2))
        show(root)
    }

    private fun showHome() {
        val root = page()

        val video = purpleButton("📹 Video Call")
        video.setOnClickListener { openVideo() }
        root.addView(video, 0, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)).apply {
            gravity = Gravity.END
        })

        val profile = card()
        profile.addView(text("👑 $username", 20f, "#FFE9A3"))
        statusText = text("", 14f, "#BFB3D9")
        profile.addView(statusText, params(6, -2))
        root.addView(profile, params(0, -2))

        val room = card()
        room.addView(text("🎧 Room suara", 16f, "#FFFFFF"))
        roomInput = field("Kode room", prefs.getString("room", "") ?: "")
        room.addView(roomInput, params(12))
        randomButton = purpleButton("🎲 Acak kode")
        randomButton.setOnClickListener { roomInput.setText((100000..999999).random().toString()) }
        room.addView(randomButton, params(10))
        val save = purpleButton("⭐ Simpan room")
        save.setOnClickListener {
            val code = roomInput.text.toString().trim()
            if (code.isEmpty()) {
                toast("Isi kode room dulu")
            } else {
                saveFavorites(favorites() + code)
                showHome()
                render()
            }
        }
        room.addView(save, params(10))
        val invite = purpleButton("📨 Undang teman")
        invite.setOnClickListener { share() }
        room.addView(invite, params(10))
        joinButton = goldButton("Masuk room")
        joinButton.setOnClickListener { onJoinClicked() }
        room.addView(joinButton, params(18))
        muteButton = purpleButton("Mute mic")
        muteButton.setOnClickListener {
            startService(Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_MUTE))
        }
        room.addView(muteButton, params(10))
        root.addView(room, params(16, -2))

        val favorite = card()
        favorite.addView(text("⭐ Room favorit", 16f, "#FFFFFF"))
        if (favorites().isEmpty()) {
            favorite.addView(text("Belum ada. Ketuk Simpan room.", 13f, "#BFB3D9"), params(8, -2))
        }
        for (code in favorites().sorted()) {
            val item = purpleButton(code)
            item.setOnClickListener {
                if (VoiceService.session?.active == true) {
                    toast("Keluar dari room dulu")
                } else {
                    roomInput.setText(code)
                }
            }
            item.setOnLongClickListener {
                saveFavorites(favorites() - code)
                showHome()
                render()
                true
            }
            favorite.addView(item, params(10))
        }
        if (favorites().isNotEmpty()) {
            favorite.addView(text("Tahan lama untuk menghapus", 12f, "#7D7396"), params(8, -2))
        }
        root.addView(favorite, params(16, -2))

        val members = card()
        members.addView(text("👥 Di dalam room", 16f, "#FFFFFF"))
        peopleText = text("", 17f, "#FFE9A3")
        members.addView(peopleText, params(10, -2))
        root.addView(members, params(16, -2))

        logoutButton = purpleButton("Ganti username")
        logoutButton.setOnClickListener {
            prefs.edit().remove("name").apply()
            showLogin()
        }
        root.addView(logoutButton, params(20))
        show(root)
    }

    private fun openVideo() {
        val code = roomInput.text.toString().trim()
        when {
            VoiceService.session?.active == true -> toast("Keluar dari room suara dulu")
            code.isEmpty() -> toast("Isi kode room dulu")
            else -> startActivity(
                Intent(this, VideoActivity::class.java)
                    .putExtra("server", serverUrl)
                    .putExtra("room", code)
                    .putExtra("name", username)
            )
        }
    }

    private fun favorites(): Set<String> = prefs.getStringSet("favorites", emptySet()) ?: emptySet()

    private fun saveFavorites(codes: Set<String>) {
        prefs.edit()
            .putStringSet("favorites", HashSet(codes))
            .putString("room", roomInput.text.toString().trim())
            .apply()
    }

    private fun page() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(28), dp(20), dp(24))

        val logo = text("🎙️", 42f, "#FFFFFF")
        logo.background = gradient("#7B45B8", "#2A1450", 50).apply { setStroke(dp(3), Color.parseColor("#E6C068")) }
        logo.elevation = dp(12).toFloat()
        addView(logo, LinearLayout.LayoutParams(dp(96), dp(96)).apply { gravity = Gravity.CENTER_HORIZONTAL })

        val title = text("✦ RyyVerse ✦", 36f, "#FFFFFF")
        title.setTypeface(Typeface.SERIF, Typeface.BOLD)
        title.paint.shader = LinearGradient(
            0f, 0f, dp(320).toFloat(), 0f,
            intArrayOf(Color.parseColor("#B8862B"), Color.parseColor("#FFF1B8"), Color.parseColor("#B8862B")),
            null, Shader.TileMode.CLAMP
        )
        addView(title, params(14, -2))
        addView(text("Ngobrol bareng, tetap jalan saat main game", 13f, "#BFB3D9"), params(4, -2))
        addView(View(context), params(0, 22))
    }

    private fun show(root: View) {
        setContentView(ScrollView(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#3B1670"), Color.parseColor("#150C2E"), Color.parseColor("#07060D"))
            )
            isFillViewport = true
            addView(root)
        })
        root.alpha = 0f
        root.translationY = dp(30).toFloat()
        root.animate().alpha(1f).translationY(0f).setDuration(500).start()
    }

    private fun gradient(start: String, end: String, radius: Int) = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(Color.parseColor(start), Color.parseColor(end))
    ).apply { cornerRadius = dp(radius).toFloat() }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = gradient("#2EFFFFFF", "#12FFFFFF", 22).apply { setStroke(dp(1), Color.parseColor("#66E6C068")) }
    }

    private fun text(value: String, size: Float, color: String) = TextView(this).apply {
        text = value
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor(color))
    }

    private fun field(hint: String, value: String) = EditText(this).apply {
        this.hint = hint
        setText(value)
        setSingleLine()
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#7D7396"))
        background = gradient("#99000000", "#99000000", 14).apply { setStroke(dp(1), Color.parseColor("#66B794F6")) }
    }

    private fun button(value: String, start: String, end: String) = Button(this).apply {
        text = value
        isAllCaps = false
        textSize = 16f
        setTextColor(Color.WHITE)
        background = gradient(start, end, 26)
    }

    private fun goldButton(value: String) = button(value, "#C9962E", "#FFE9A3").apply {
        setTextColor(Color.parseColor("#1A1029"))
        setTypeface(typeface, Typeface.BOLD)
    }

    private fun purpleButton(value: String) = button(value, "#4B2A85", "#7B45B8")

    private fun params(top: Int, height: Int = 52) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        if (height < 0) height else dp(height)
    ).apply { topMargin = dp(top) }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun share() {
        val code = roomInput.text.toString().trim()
        if (code.isEmpty()) {
            toast("Isi atau acak kode room dulu")
            return
        }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "Ayo ngobrol di RyyVerse! Kode room: $code")
        startActivity(Intent.createChooser(send, "Undang teman"))
    }

    // ---------------------------------------------------------------- logika

    private fun render() {
        if (!::joinButton.isInitialized) return
        val s = VoiceService.session
        val active = s?.active == true
        joinButton.text = if (active) "Keluar dari room" else "Masuk room"
        muteButton.visibility = if (active) View.VISIBLE else View.GONE
        muteButton.text = if (s?.muted == true) "🔇 Nyalakan mic" else "🎤 Mute mic"
        statusText.text = s?.status ?: VoiceService.lastStatus ?: "Belum terhubung"
        peopleText.text = if (active) s!!.participants().joinToString("\n") else "Belum ada siapa-siapa"
        roomInput.isEnabled = !active
        randomButton.visibility = if (active) View.GONE else View.VISIBLE
        logoutButton.visibility = if (active) View.GONE else View.VISIBLE
    }

    private fun onJoinClicked() {
        if (VoiceService.session?.active == true) {
            startService(Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_STOP))
            return
        }
        val room = roomInput.text.toString().trim()
        if (room.isEmpty()) {
            toast("Isi kode room dulu")
            return
        }
        prefs.edit().putString("room", room).apply()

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
            toast("Izin mikrofon dibutuhkan untuk bicara")
        }
    }

    private fun startVoice() {
        val intent = Intent(this, VoiceService::class.java)
            .setAction(VoiceService.ACTION_START)
            .putExtra(VoiceService.EXTRA_SERVER, serverUrl)
            .putExtra(VoiceService.EXTRA_ROOM, roomInput.text.toString().trim())
            .putExtra(VoiceService.EXTRA_NAME, username)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }
}
