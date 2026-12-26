package com.suaraku.app

import android.text.InputFilter
import android.text.InputType
import org.json.JSONObject
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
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
    private lateinit var squadList: LinearLayout
    private lateinit var bubbleButton: Button

    private lateinit var roomCard: LinearLayout
    private lateinit var gameCard: LinearLayout
    private var pages = listOf<View>()
    private var navButtons = listOf<Button>()
    private var currentTab = 0
    private lateinit var gameList: LinearLayout

    private val prefs by lazy { getSharedPreferences("suaraku", MODE_PRIVATE) }
    private val username get() = prefs.getString("name", "") ?: ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#3B1670")
        window.navigationBarColor = Color.parseColor("#07060D")
        if (Account.token(this).isEmpty()) showLogin() else showHome()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
        }
        openInvite()
        CrashLog.show(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openInvite()
        CrashLog.show(this)
    }

    /** Dibuka dari notifikasi ajakan: isi kode room otomatis. */
    private fun openInvite() {
        val code = intent.getStringExtra("room") ?: return
        if (!::roomInput.isInitialized || VoiceService.session?.active == true) return
        val video = intent.getBooleanExtra("video", false)
        val answer = intent.getBooleanExtra("answer", false)
        intent.removeExtra("answer")
        intent.removeExtra("room")
        intent.removeExtra("video")
        roomInput.setText(code)
        openTab(0)
        if (video) openVideo() else if (answer) onJoinClicked()
    }

    override fun onStart() {
        super.onStart()
        VoiceService.listener = { runOnUiThread { render() } }
        VoiceService.chatVisible = false
        if (bubbleOn()) VoiceService.session?.let { if (it.active) it.setBubble(true) }
        // keluar atau dikeluarkan saat aplikasi di belakang
        if (homeShown && Account.token(this).isEmpty()) showLogin()
        render()
        renderGames() // ikon diperbarui setelah game dipasang dari Play Store
        Updater.check(this)
        if (Account.token(this).isNotEmpty()) Push.sync(this, favorites())
    }

    override fun onStop() {
        Account.sync(this)
        VoiceService.listener = null
        VoiceService.chatVisible = false
        super.onStop()
    }

    // ---------------------------------------------------------------- tampilan

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Masuk atau daftar. Wajib sebelum bisa memakai aplikasi. */
    private fun showLogin() {
        homeShown = false
        if (prefs.getBoolean("kicked", false)) {
            prefs.edit().remove("kicked").apply()
            toast("Kamu dikeluarkan developer. Silakan masuk lagi")
        }
        if (prefs.getBoolean("expired", false)) {
            prefs.edit().remove("expired").apply()
            toast("Sesi habis. Silakan masuk lagi")
        }
        val old = username
        val root = page()
        val card = card()
        card.addView(text("👋 Selamat datang", 20f, "#FFFFFF"))
        val input = field("Username kamu", old)
        card.addView(input, params(16))
        val password = field("Sandi (minimal 6 karakter)", "").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        // tombol mata: lihat atau sembunyikan sandi
        val box = FrameLayout(this)
        password.setPadding(dp(48), password.paddingTop, dp(48), password.paddingBottom)
        box.addView(password, FrameLayout.LayoutParams(-1, -2))
        val eye = text("👁", 20f, "#FFFFFF").apply {
            gravity = Gravity.CENTER
            alpha = 0.45f
            contentDescription = "Lihat sandi"
        }
        eye.setOnClickListener {
            val show = eye.alpha < 1f
            password.inputType = InputType.TYPE_CLASS_TEXT or
                if (show) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            password.setSelection(password.text.length)
            eye.alpha = if (show) 1f else 0.45f
            eye.contentDescription = if (show) "Sembunyikan sandi" else "Lihat sandi"
        }
        box.addView(eye, FrameLayout.LayoutParams(dp(48), -1, Gravity.END))
        card.addView(box, params(12))
        val login = goldButton("Masuk  ➜")
        val register = purpleButton("Daftar akun baru")

        fun submit(action: String) {
            val name = input.text.toString().trim()
            val secret = password.text.toString()
            if (name.isEmpty() || secret.length < 6) {
                toast("Isi username dan sandi minimal 6 karakter")
                return
            }
            login.isEnabled = false
            register.isEnabled = false
            val body = JSONObject().put("action", action).put("name", name).put("password", secret)
            if (action == "register") body.put("data", Account.data(this))
            Account.call(body) { code, reply ->
                login.isEnabled = true
                register.isEnabled = true
                if (code == 200) {
                    keepCode(reply)
                    Account.signedIn(this, reply)
                    Presence.send() // langsung ambil daftar anggota setelah masuk
                    showHome()
                    render()
                    Push.sync(this, favorites())
                } else {
                    toast(reply.optString("error").ifEmpty { "Server belum bisa dihubungi" })
                }
            }
        }
        login.setOnClickListener { submit("login") }
        register.setOnClickListener { submit("register") }
        card.addView(login, params(18))
        card.addView(register, params(10))
        val forgot = purpleButton("Lupa sandi?")
        forgot.setOnClickListener { forgotPassword(input.text.toString().trim()) }
        card.addView(forgot, params(10))
        card.addView(text("Sandi dan kode verifikasi jangan sampai lupa ya.", 12f, "#BFB3D9"), params(10, -2))
        root.addView(card, params(0, -2))
        show(root)
    }

    private var homeShown = false

    private fun showHome() {
        homeShown = true
        val root = page()

        val profile = card()
        profile.addView(text("🎮 PLAYER: $username", 20f, "#00E5FF"))
        statusText = text("", 14f, "#BFB3D9")
        profile.addView(statusText, params(6, -2))
        root.addView(profile, params(0, -2))

        val room = card()
        room.addView(text("🎧 LOBBY MABAR", 16f, "#FFFFFF"))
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
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
                }
                showHome()
                render()
            }
        }
        room.addView(save, params(10))
        val invite = purpleButton("📨 Undang teman")
        invite.setOnClickListener { share() }
        room.addView(invite, params(10))
        muteButton = purpleButton("Mute mic")
        muteButton.setOnClickListener {
            startService(Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_MUTE))
        }
        root.addView(room, params(0, -2))
        roomCard = room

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
                    openTab(0)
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
        root.addView(favorite, params(0, -2))

        val members = card()
        members.addView(text("⚔️ SQUAD", 20f, "#FFE9A3"))
        squadList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        members.addView(squadList, params(10, -2))
        members.addView(muteButton, params(14))
        root.addView(members, params(0, -2))
        gameCard = members

        joinButton = goldButton("▶ MULAI MABAR")
        joinButton.setOnClickListener { onJoinClicked() }
        root.addView(joinButton, params(18))


        logoutButton = purpleButton("Ganti username")
        logoutButton.setOnClickListener {
            renameUser()
        }
        root.addView(logoutButton, params(20))

        bubbleButton = purpleButton("")
        bubbleButton.setOnClickListener { toggleBubble() }

        val creditButton = goldButton("✨ Credit")
        creditButton.setOnClickListener {
            startActivity(Intent(this, CreditActivity::class.java))
            @Suppress("DEPRECATION")
            overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.fade_out)
        }
        root.addView(creditButton, params(12))

        val home = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val homeIndex = root.indexOfChild(profile)
        for (view in listOf<View>(profile, room, members, joinButton)) {
            val lp = view.layoutParams
            root.removeView(view)
            home.addView(view, lp)
        }
        root.addView(home, homeIndex, params(0, -2))
        val account = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (view in listOf<View>(logoutButton, creditButton)) {
            val lp = view.layoutParams
            root.removeView(view)
            account.addView(view, lp)
        }
        account.addView(text("👑 $username", 22f, "#FFE9A3"), 0)
        account.addView(bubbleButton, 1, params(14))
        val secret = purpleButton("🔑 Ganti sandi")
        secret.setOnClickListener { changePassword() }
        account.addView(secret, params(14))
        val another = purpleButton("🛡️ Buat kode verifikasi baru")
        another.setOnClickListener { newVerificationCode() }
        account.addView(another, params(14))
        val signOut = purpleButton("🚪 Keluar akun")
        signOut.setOnClickListener {
            AlertDialog.Builder(this, R.style.RedDialog)
                .setTitle("Keluar akun?")
                .setMessage("Untuk masuk lagi kamu butuh username dan sandi.")
                .setPositiveButton("Keluar") { _, _ -> Account.logout(this) }
                .setNegativeButton("Batal", null)
                .show()
        }
        account.addView(signOut, params(14))
        if (resources.getBoolean(R.bool.tes_update)) {
            val test = purpleButton("🧪 Tes download update")
            test.setOnClickListener { Updater.check(this, force = true) }
            account.addView(test, params(14))
        }
        root.addView(account, params(0, -2))
        val games = card()
        games.addView(text("🕹️ GAME", 20f, "#FFE9A3"))
        gameList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        games.addView(gameList, params(4, -2))
        val add = goldButton("+ Tambah game")
        add.setOnClickListener { pickGame() }
        games.addView(add, params(14))
        games.addView(text("Tahan lama untuk menghapus dari daftar", 12f, "#7D7396"), params(8, -2))
        root.addView(games, params(0, -2))
        renderGames()
        pages = listOf(home, View(this), favorite, account, View(this), games)
        showWithNav(root)
        showCode()
        ensureCode()
    }

    /** Akun lama yang belum punya kode verifikasi dibuatkan sekali. */
    private fun ensureCode() {
        val name = username
        val done = "hascode@" + name.lowercase()
        if (prefs.getBoolean(done, false) || Account.token(this).isEmpty()) return
        val body = JSONObject().put("action", "ensurecode").put("name", name).put("token", Account.token(this))
        Account.call(body) { status, reply ->
            if (status != 200) return@call
            prefs.edit().putBoolean(done, true).apply()
            val code = reply.optString("code")
            if (code.isNotEmpty()) {
                prefs.edit().putString("code@" + name.lowercase(), code).apply()
                if (!isFinishing && username == name) showCode()
            }
        }
    }

    private fun showWithNav(root: View) {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#07060D"))
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        navButtons = listOf("🎮\nVoice Game", "💬\nChat", "⭐\nFavorit", "👤\nProfil", "📹\nVideo", "🕹️\nGame").mapIndexed { index, label ->
            val item = purpleButton(label)
            item.textSize = 11f
            item.minWidth = 0
            item.minimumWidth = 0
            item.setPadding(0, 0, 0, 0)
            item.setOnClickListener { when (index) {
                1 -> startActivity(Intent(this, if (VoiceService.session?.active == true) ChatActivity::class.java else GrupActivity::class.java))
                4 -> openVideo()
                else -> openTab(index)
            }
                // Chat dan Video membuka layar baru
                @Suppress("DEPRECATION")
                if (index == 1 || index == 4) overridePendingTransition(android.R.anim.slide_in_left, android.R.anim.fade_out)
            }
            nav.addView(item, LinearLayout.LayoutParams(0, dp(56), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
            item
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#3B1670"), Color.parseColor("#150C2E"), Color.parseColor("#07060D"))
            )
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(nav, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        openTab(currentTab)
    }

    private fun openTab(index: Int) {
        currentTab = index
        VoiceService.chatVisible = false
        pages.forEachIndexed { i, page -> page.visibility = if (i == index) View.VISIBLE else View.GONE }
        navButtons.forEachIndexed { i, b -> b.alpha = if (i == index) 1f else 0.55f }
        val page = pages[index]
        page.animate().cancel()
        page.alpha = 0f
        page.translationY = dp(30).toFloat()
        page.animate().alpha(1f).translationY(0f).setDuration(300).start()
        navButtons[index].apply {
            scaleX = 0.85f
            scaleY = 0.85f
            animate().scaleX(1f).scaleY(1f).setDuration(200).start()
        }
    }

    private fun openVideo() {
        val code = roomInput.text.toString().trim()
        when {
            VideoActivity.running -> toast("Video call masih jalan di jendela kecil")
            VoiceService.session?.active == true -> toast("Keluar dari room suara dulu")
            code.isEmpty() -> toast("Isi kode room dulu")
            else -> startActivity(
                Intent(this, VideoActivity::class.java)
                    .putExtra("server", serverUrl)
                    .putExtra("room", code)
                    .putExtra("name", displayName())
            )
        }
    }

    // ---------------------------------------------------------------- game

    private val defaultGames = listOf(
        "Mobile Legends" to listOf("com.mobile.legends"),
        "Free Fire" to listOf("com.dts.freefireth", "com.dts.freefiremax"),
        "PUBG Mobile" to listOf("com.tencent.ig")
    )

    private fun addedGames(): Set<String> = prefs.getStringSet("games", emptySet()) ?: emptySet()

    private fun saveGames(packages: Set<String>) {
        prefs.edit().putStringSet("games", HashSet(packages)).apply()
        renderGames()
    }

    private fun renderGames() {
        if (!::gameList.isInitialized) return
        gameList.removeAllViews()
        for ((label, packages) in defaultGames) {
            val id = packages.first()
            if (id in hiddenGames()) continue
            val installed = packages.firstOrNull { packageManager.getLaunchIntentForPackage(it) != null }
            val item = gameButton(label, installed ?: id)
            item.setOnLongClickListener {
                confirmRemove(label) { saveHidden(hiddenGames() + id) }
                true
            }
            gameList.addView(item, params(10, 64))
        }
        val defaults = defaultGames.flatMap { it.second }.toSet()
        for (pkg in (addedGames() - defaults).sorted()) {
            val label = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            } catch (_: PackageManager.NameNotFoundException) {
                continue // sudah dihapus dari HP
            }
            val item = gameButton(label, pkg)
            item.setOnLongClickListener {
                confirmRemove(label) { saveGames(addedGames() - pkg) }
                true
            }
            gameList.addView(item, params(10, 64))
        }
    }

    private fun hiddenGames(): Set<String> = prefs.getStringSet("hiddenGames", emptySet()) ?: emptySet()

    private fun saveHidden(ids: Set<String>) {
        prefs.edit().putStringSet("hiddenGames", HashSet(ids)).apply()
        renderGames()
    }

    private fun confirmRemove(label: String, remove: () -> Unit) {
        AlertDialog.Builder(this, R.style.RedDialog)
            .setTitle("Hapus $label dari daftar?")
            .setMessage("Gamenya tetap terpasang di HP.")
            .setPositiveButton("Hapus") { _, _ -> remove() }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun gameButton(label: String, pkg: String): Button {
        val item = purpleButton(label)
        val icon = try {
            packageManager.getApplicationIcon(pkg)
        } catch (_: PackageManager.NameNotFoundException) {
            getDrawable(android.R.drawable.ic_media_play)!!
        }
        icon.setBounds(0, 0, dp(40), dp(40))
        item.setCompoundDrawables(icon, null, null, null)
        item.setPadding(dp(16), 0, dp(16), 0)
        item.setOnClickListener { openGame(pkg) }
        return item
    }

    private fun openGame(pkg: String) {
        try {
            val launch = packageManager.getLaunchIntentForPackage(pkg)
                ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))
            startActivity(launch)
        } catch (_: Exception) {
            toast("Game tidak bisa dibuka")
        }
    }

    /** Pilih aplikasi apa saja yang terpasang untuk ditambahkan ke daftar. */
    private fun pickGame() {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val installed = packageManager.queryIntentActivities(query, 0)
            .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
            .filter { it.second != packageName }
        val defaults = defaultGames.flatMap { it.second }.toSet()
        val removed = defaultGames.filter { it.second.first() in hiddenGames() }
            .map { it.first to it.second.first() }
        val apps = (removed + installed.filter { it.second !in defaults })
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
        showGamePicker(this, apps) { pkg ->
            if (pkg in hiddenGames()) saveHidden(hiddenGames() - pkg) else saveGames(addedGames() + pkg)
        }
    }

    private fun favorites(): Set<String> = prefs.getStringSet("favorites", emptySet()) ?: emptySet()

    private fun saveFavorites(codes: Set<String>) {
        prefs.edit()
            .putStringSet("favorites", HashSet(codes))
            .putString("room", roomInput.text.toString().trim())
            .apply()
        Push.sync(this, codes)
    }

    private fun page() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(28), dp(20), dp(24))

        val logo = text("🎙️", 42f, "#FFFFFF")
        logo.background = gradient("#7B45B8", "#2A1450", 50).apply { setStroke(dp(3), Color.parseColor("#E6C068")) }
        logo.elevation = dp(12).toFloat()
        addView(logo, LinearLayout.LayoutParams(dp(96), dp(96)).apply { gravity = Gravity.CENTER_HORIZONTAL })

        val title = text("VOICE GAME 🔥", 34f, "#FFFFFF")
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
        background = gradient("#2EFFFFFF", "#12FFFFFF", 22).apply { setStroke(dp(2), Color.parseColor("#9900E5FF")) }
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
            .putExtra(Intent.EXTRA_TEXT, "Ayo ngobrol di VOICE GLOBAL! Kode room: $code")
        startActivity(Intent.createChooser(send, "Undang teman"))
    }

    // ---------------------------------------------------------------- logika

    private fun render() {
        if (!::joinButton.isInitialized) return
        val s = VoiceService.session
        val active = s?.active == true
        joinButton.text = if (active) "⏹ Keluar dari room" else "▶ MULAI MABAR"
        gameCard.visibility = if (active) View.VISIBLE else View.GONE
        roomCard.visibility = if (active) View.GONE else View.VISIBLE
        muteButton.text = if (s?.muted == true) "🔇 Nyalakan mic" else "🎤 Mute mic"
        statusText.text = s?.status ?: VoiceService.lastStatus ?: "Belum terhubung"
        squadList.removeAllViews()
        if (active) {
            for (m in s!!.participants()) squadList.addView(memberRow(this, m), params(8, -2))
        }
        bubbleButton.text = if (bubbleOn()) "Mic melayang: ON" else "Mic melayang: OFF"
        roomInput.isEnabled = !active
        randomButton.visibility = if (active) View.GONE else View.VISIBLE
        logoutButton.visibility = if (active) View.GONE else View.VISIBLE
    }

    private fun bubbleOn() = prefs.getBoolean("bubble", true)

    private fun toggleBubble() {
        val on = !bubbleOn()
        val s = VoiceService.session
        if (s != null) s.setBubble(on) else prefs.edit().putBoolean("bubble", on).apply()
        if (on && Build.VERSION.SDK_INT >= 26 && !Settings.canDrawOverlays(this)) {
            toast("Izinkan tampil di atas aplikasi lain")
            try {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            } catch (_: Exception) {
            }
        }
        render()
    }

    /** Nama yang dilihat teman. */
    private fun displayName() = username

    /** Ganti username lewat jendela kecil; Batal tetap di halaman yang sama. */
    private fun renameUser() {
        val input = EditText(this).apply {
            filters = arrayOf(InputFilter.LengthFilter(20))
            setText(username)
            setSelection(text.length)
        }
        AlertDialog.Builder(this, R.style.RedDialog)
            .setTitle("Ganti username")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    toast("Username tidak boleh kosong")
                } else {
                    changeName(name)
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Simpan sementara sampai pengguna menekan "Sudah disimpan", supaya tidak hilang. */
    private fun keepCode(reply: JSONObject) {
        val code = reply.optString("code")
        if (code.isNotEmpty()) {
            prefs.edit().putString("code@" + reply.optString("name").lowercase(), code).apply()
        }
    }

    private var codeDialog: AlertDialog? = null

    private fun showCode() {
        val key = "code@" + username.lowercase()
        val code = prefs.getString(key, null) ?: return
        if (codeDialog?.isShowing == true) return
        val dialog = AlertDialog.Builder(this, R.style.RedDialog)
            .setTitle("Simpan kode verifikasimu")
            .setMessage(
                "Kode: $code\n\nSandi dan kode verifikasi jangan sampai lupa ya, soalnya kode ini " +
                    "dipakai untuk mengganti sandi kalau kamu lupa. Screenshot atau catat, " +
                    "dan jangan kasih ke siapa pun."
            )
            .setPositiveButton("Sudah disimpan") { _, _ -> prefs.edit().remove(key).apply() }
            .setNeutralButton("Salin", null)
            .setCancelable(false)
            .show()
        // "Salin" tidak menutup jendela
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val board = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            board.setPrimaryClip(android.content.ClipData.newPlainText("Kode verifikasi", code))
            toast("Kode disalin")
        }
        codeDialog = dialog
    }

    private fun secretField(hintText: String) = EditText(this).apply {
        hint = hintText
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        filters = arrayOf(InputFilter.LengthFilter(100))
    }

    /** Jendela isian yang tetap terbuka kalau gagal. */
    private fun ask(title: String, fields: List<EditText>, send: (Button, () -> Unit) -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            fields.forEach { addView(it) }
        }
        val dialog = AlertDialog.Builder(this, R.style.RedDialog)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("Kirim", null)
            .setNegativeButton("Batal", null)
            .show()
        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        button.setOnClickListener { send(button) { dialog.dismiss() } }
    }

    private fun request(body: JSONObject, button: Button, ok: (JSONObject) -> Unit) {
        button.isEnabled = false
        Account.call(body) { code, reply ->
            button.isEnabled = true
            if (code == 200) ok(reply)
            else toast(reply.optString("error").ifEmpty { "Server belum bisa dihubungi" })
        }
    }

    private fun forgotPassword(typed: String) {
        val name = EditText(this).apply {
            hint = "Username"
            setSingleLine()
            setText(typed)
        }
        val code = EditText(this).apply {
            hint = "Kode verifikasi"
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        val fresh = secretField("Sandi baru (minimal 6)")
        ask("Lupa sandi", listOf(name, code, fresh)) { button, close ->
            if (name.text.isBlank() || code.text.isBlank() || fresh.text.length < 6) {
                toast("Isi semua, sandi baru minimal 6 karakter")
            } else {
                val body = JSONObject().put("action", "recover").put("name", name.text.toString().trim())
                    .put("code", code.text.toString()).put("newPassword", fresh.text.toString())
                request(body, button) { reply ->
                    close()
                    keepCode(reply)
                    Account.signedIn(this, reply)
                    Presence.send()
                    showHome()
                    render()
                    Push.sync(this, favorites())
                    toast("Sandi berhasil diganti")
                }
            }
        }
    }

    private fun changePassword() {
        val old = secretField("Sandi lama")
        val fresh = secretField("Sandi baru (minimal 6)")
        ask("Ganti sandi", listOf(old, fresh)) { button, close ->
            if (fresh.text.length < 6) {
                toast("Sandi baru minimal 6 karakter")
            } else {
                val body = JSONObject().put("action", "password").put("name", username)
                    .put("token", Account.token(this))
                    .put("password", old.text.toString()).put("newPassword", fresh.text.toString())
                request(body, button) {
                    close()
                    toast("Sandi sudah diganti")
                }
            }
        }
    }

    private fun newVerificationCode() {
        val secret = secretField("Sandi kamu")
        ask("Kode verifikasi baru", listOf(secret)) { button, close ->
            val body = JSONObject().put("action", "newcode").put("name", username)
                .put("token", Account.token(this)).put("password", secret.text.toString())
            request(body, button) { reply ->
                close()
                prefs.edit().putString("code@" + username.lowercase(), reply.optString("code")).apply()
                showCode()
            }
        }
    }

    private fun changeName(name: String) {
        fun apply() {
            ChatStore.rename(this, username, name)
            Live.signOut()
            prefs.edit().putString("name", name).apply()
            Live.refresh()
            showHome()
            render()
        }
        val token = Account.token(this)
        if (token.isEmpty()) return apply()
        val body = JSONObject().put("action", "rename").put("name", username)
            .put("token", token).put("newName", name)
        Account.renaming = true
        Account.call(body) { code, reply ->
            Account.renaming = false
            if (code == 200) apply()
            else toast(reply.optString("error").ifEmpty { "Server belum bisa dihubungi" })
        }
    }

    private fun onJoinClicked() {
        if (VoiceService.session?.active == true) {
            startService(Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_STOP))
            return
        }
        if (VideoActivity.running) {
            toast("Tutup video call dulu")
            return
        }
        val room = roomInput.text.toString().trim()
        if (room.isEmpty()) {
            toast("Isi kode room dulu")
            return
        }
        prefs.edit().putString("room", room).apply()

        // Tombol mic melayang butuh izin "tampil di atas aplikasi lain". Ditanyakan sekali saja.
        if (Build.VERSION.SDK_INT >= 26 && !Settings.canDrawOverlays(this) &&
            !prefs.getBoolean("askedOverlay", false)
        ) {
            prefs.edit().putBoolean("askedOverlay", true).apply()
            toast("Izinkan tombol mic melayang, lalu kembali dan tekan Mulai Mabar lagi")
            try {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
                return
            } catch (_: Exception) {
            }
        }

        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) startVoice() else requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != 1) return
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
            .putExtra(VoiceService.EXTRA_NAME, displayName())
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }
}
