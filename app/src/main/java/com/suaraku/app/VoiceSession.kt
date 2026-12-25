package com.suaraku.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import android.os.Build
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.TimeUnit
import java.io.File
import android.util.Base64

private const val CHUNK = 24000
private const val MAX_PARTS = 80
private const val MAX_FILE = 1_400_000L

class ChatMessage(
    val name: String,
    val mine: Boolean,
    val kind: String,          // "text", "photo", atau "voice"
    val text: String,
    val file: File? = null,
    val seconds: Int = 0,
    val time: Long = System.currentTimeMillis()
)

/** Pengamat SDP kosong, supaya kita cukup menimpa fungsi yang dibutuhkan. */
open class SimpleSdpObserver : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription?) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {}
    override fun onSetFailure(error: String?) {}
}

/**
 * Satu sesi voice room: koneksi ke server sinyal + satu koneksi WebRTC ke tiap peserta lain
 * (mesh). Untuk maksimal 5 orang ini cukup. Semua perubahan state terjadi di main thread.
 */
class VoiceSession(
    private val appContext: Context,
    private val onChange: () -> Unit,
    private val onEnded: () -> Unit
) {
    var status: String = "Belum terhubung"
        private set
    var muted: Boolean = false
        private set
    var active: Boolean = false
        private set

    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()

    private var ws: WebSocket? = null
    private var factory: PeerConnectionFactory? = null
    private var adm: JavaAudioDeviceModule? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null

    private var bubble: TextView? = null
    private val talking = HashSet<String>()   // id yang sedang bicara ("me" = kamu)
    private val levelCheck = object : Runnable {
        override fun run() {
            if (!active) return
            for ((id, pc) in connections) {
                pc.getStats { report ->
                    var theirs = 0.0
                    var mine = 0.0
                    for (stat in report.statsMap.values) {
                        if (stat.members["kind"] != "audio") continue
                        val level = (stat.members["audioLevel"] as? Number)?.toDouble() ?: continue
                        if (stat.type == "inbound-rtp") theirs = level
                        if (stat.type == "media-source") mine = level
                    }
                    main.post {
                        if (!active || id !in connections) return@post
                        val changedThem = setTalking(id, theirs > 0.02)
                        val changedMe = setTalking("me", !muted && mine > 0.02)
                        if (changedMe) updateBubble()
                        if (changedThem || changedMe) onChange()
                    }
                }
            }
            main.postDelayed(this, 400)
        }
    }
    private var serverAddress = ""
    private var joinedOnce = false
    private var retries = 0
    private val reconnect = Runnable { if (active) connect() }
    private var waiting = false                                  // berdering, belum ada teman
    private val noAnswer = Runnable {
        if (active && waiting) {
            Toast.makeText(appContext, "Nggak ada yang angkat", Toast.LENGTH_LONG).show()
            fail("Nggak ada yang angkat")
        }
    }
    private var online = false                                   // sudah "joined" di server
    private val links = HashMap<PeerConnection, String>()        // koneksi -> id peserta saat ini
    private val leaving = HashMap<String, Runnable>()            // nama -> batas tunggu
    private val awaitingKept = HashMap<String, Runnable>()       // id -> kirim offer baru
    private val outbox = HashMap<String, MutableList<JSONObject>>()  // nama -> pesan tertunda
    private var myName = ""
    private var roomCode = ""

    private val names = LinkedHashMap<String, String>()          // id peserta -> nama
    private val connections = HashMap<String, PeerConnection>()  // id peserta -> koneksi
    private val linked = HashSet<String>()                       // peserta yang suaranya tersambung
    private val remoteReady = HashSet<String>()                  // remote description sudah terpasang
    private val offered = HashSet<String>()                      // peserta yang offer-nya dari kita
    private val restarts = HashMap<String, Int>()
    private val pendingIce = HashMap<String, MutableList<IceCandidate>>()

    val chat = mutableListOf<ChatMessage>()

    /** Jumlah orang di room termasuk kamu. */
    val people get() = if (active) names.size + 1 else 0
    val room get() = roomCode

    private val incoming = HashMap<String, Array<String?>>()   // potongan foto/VN yang belum lengkap

    /** Kirim foto atau pesan suara, dipotong kecil-kecil. false kalau belum ada teman. */
    fun sendFile(kind: String, file: File, seconds: Int): Boolean {
        if (!active || names.isEmpty() || file.length() > MAX_FILE) return false
        val parts = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP).chunked(CHUNK)
        val id = System.currentTimeMillis().toString()
        for (to in names.keys) {
            parts.forEachIndexed { i, part ->
                deliver(
                    to,
                    JSONObject().put("type", "file").put("id", id).put("kind", kind)
                        .put("i", i).put("n", parts.size).put("sec", seconds).put("data", part)
                )
            }
        }
        chat.add(ChatMessage("Kamu", true, kind, "", file, seconds))
        onChange()
        return true
    }

    private fun receiveFile(from: String, data: JSONObject) {
        val kind = data.optString("kind")
        val n = data.optInt("n")
        val i = data.optInt("i", -1)
        val part = data.optString("data")
        if (kind != "photo" && kind != "voice") return
        if (n < 1 || n > MAX_PARTS || i < 0 || i >= n || part.length > CHUNK) return
        val key = from + "/" + data.optString("id")
        val parts = incoming.getOrPut(key) { arrayOfNulls<String>(n) }
        if (parts.size != n) return
        parts[i] = part
        if (parts.any { it == null }) return
        incoming.remove(key)
        try {
            val folder = File(appContext.cacheDir, "chat").apply { mkdirs() }
            // nama file dibuat sendiri, tidak memakai apa pun dari pengirim
            val file = File.createTempFile("masuk", if (kind == "photo") ".jpg" else ".m4a", folder)
            file.writeBytes(Base64.decode(parts.joinToString(""), Base64.NO_WRAP))
            val name = names[from] ?: "Teman"
            chat.add(ChatMessage(name, false, kind, "", file, data.optInt("sec").coerceIn(0, 60)))
            if (!VoiceService.chatVisible) {
                notifyMessage(
                    "Pesan dari $name",
                    if (kind == "photo") "📷 Foto" else "🎤 Pesan suara",
                    from.hashCode()
                )
            }
            onChange()
        } catch (_: Exception) {
        }
    }

    /** Nama teman yang sedang mengetik, null kalau tidak ada. */
    var typing: String? = null
        private set
    private var lastTypingSent = 0L
    private val clearTyping = Runnable {
        typing = null
        onChange()
    }

    fun sendTyping() {
        val now = System.currentTimeMillis()
        if (!active || now - lastTypingSent < 2000) return
        lastTypingSent = now
        for (id in names.keys) sendSignal(id, JSONObject().put("type", "typing"))
    }

    /** Kirim pesan ke semua orang di room. false kalau belum ada teman. */
    fun sendChat(message: String): Boolean {
        if (!active || names.isEmpty()) return false
        for (id in names.keys) {
            deliver(id, JSONObject().put("type", "chat").put("text", message))
        }
        chat.add(ChatMessage("Kamu", true, "text", message))
        onChange()
        return true
    }

    private fun receiveChat(from: String, message: String) {
        val name = names[from] ?: "Teman"
        main.removeCallbacks(clearTyping)
        typing = null
        chat.add(ChatMessage(name, false, "text", message))
        if (!VoiceService.chatVisible) notifyMessage("Pesan dari $name", message, from.hashCode())
        onChange()
    }

    fun participants(): List<Member> {
        // Status mute teman tidak dikirim lewat jaringan, jadi "Mic mati" hanya untuk kamu.
        val list = mutableListOf(Member("Kamu ($myName)", "me" in talking && !muted, muted, true))
        for ((id, n) in names) list.add(Member(n, id in talking, false, id in linked))
        return list
    }

    // ---------------------------------------------------------------- mulai & berhenti

    fun start(rawUrl: String, room: String, name: String) {
        val url = normalizeUrl(rawUrl)
        if (url == null) {
            status = "Alamat server tidak valid"
            onChange()
            main.post { onEnded() }
            return
        }
        active = true
        myName = name
        roomCode = room
        status = "Menghubungkan ke server…"
        onChange()

        try {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(appContext)
                    .createInitializationOptions()
            )
            adm = JavaAudioDeviceModule.builder(appContext)
                .setUseHardwareAcousticEchoCanceler(false)
                .setUseHardwareNoiseSuppressor(false)
                .createAudioDeviceModule()
            val f = PeerConnectionFactory.builder().setAudioDeviceModule(adm).createPeerConnectionFactory()
            factory = f
            val suara = MediaConstraints()
            listOf("googEchoCancellation", "googNoiseSuppression", "googAutoGainControl", "googHighpassFilter")
                .forEach { suara.mandatory.add(MediaConstraints.KeyValuePair(it, "true")) }
            audioSource = f.createAudioSource(suara)
            audioTrack = f.createAudioTrack("mic0", audioSource).also { it.setEnabled(true) }
        } catch (e: Throwable) {
            fail("Gagal menyiapkan audio: ${e.message}")
            return
        }
        showBubble()
        main.postDelayed(levelCheck, 400)

        serverAddress = url
        connect()
    }

    private fun connect() {
        val request = Request.Builder().url(serverAddress).build()
        ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(
                    JSONObject().put("type", "join").put("room", roomCode).put("name", myName)
                        .put("rejoin", joinedOnce).toString()
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                main.post {
                    if (!active || webSocket !== ws) return@post
                    try {
                        handle(JSONObject(text))
                    } catch (_: Exception) {
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                main.post { if (active && webSocket === ws) lost("Terputus dari server") }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                main.post { if (active && webSocket === ws) lost("Gagal terhubung ke server: ${t.message}") }
            }
        })
    }

    fun stop() {
        if (!active && factory == null) return
        active = false
        teardown()
        status = "Keluar dari room"
        onChange()
    }

    fun toggleMute() {
        muted = !muted
        audioTrack?.setEnabled(!muted)
        updateBubble()
        onChange()
    }

    /** Koneksi putus. Kalau sebelumnya sudah masuk room, coba lagi sampai 10 kali. */
    private fun lost(message: String) {
        if (!joinedOnce || retries >= 10) {
            fail(message)
            return
        }
        retries++
        online = false
        ws?.cancel()
        ws = null
        // yang masih tersambung langsung antar-HP disimpan, sisanya dibuang
        for (id in names.keys.toList()) {
            val pc = connections[id]
            if (pc != null && Resume.alive(pc)) park(id) else removePeer(id)
        }
        // percobaan pertama diam-diam dan cepat
        if (retries > 1 || names.isEmpty()) status = "Menyambung ulang… ($retries/10)"
        onChange()
        main.removeCallbacks(reconnect)
        main.postDelayed(reconnect, if (retries == 1) 300L else 3000L)
    }

    private fun stopWaiting() {
        waiting = false
        main.removeCallbacks(noAnswer)
        Sound.ringStop()
    }

    private fun parkedId(name: String) = "lama:$name"

    /** Pindahkan semua catatan seorang peserta ke id lain. */
    private fun rekey(from: String, to: String) {
        if (from == to) return
        names.remove(from)?.let { names[to] = it }
        connections.remove(from)?.let {
            connections[to] = it
            links[it] = to
        }
        if (linked.remove(from)) linked.add(to)
        if (talking.remove(from)) talking.add(to)
        if (remoteReady.remove(from)) remoteReady.add(to)
        if (offered.remove(from)) offered.add(to)
        restarts.remove(from)?.let { restarts[to] = it }
        pendingIce.remove(from)?.let { pendingIce[to] = it }
    }

    /** Id server sudah tidak berlaku, tapi koneksi antar-HP dibiarkan jalan. */
    private fun park(id: String) {
        awaitingKept.remove(id)?.let { main.removeCallbacks(it) }
        val name = names[id] ?: return
        rekey(id, parkedId(name))
    }

    /** Orang yang sama muncul lagi dengan id baru. false kalau memang orang baru. */
    private fun revive(name: String, id: String): Boolean {
        for (old in names.filter { it.value == name && it.key != id }.keys.toList()) park(old)
        val old = parkedId(name)
        if (old !in names) return false
        leaving.remove(name)?.let { main.removeCallbacks(it) }
        val pc = connections[old]
        if (pc == null || !Resume.alive(pc)) {
            removePeer(old)
            names[id] = name
        } else {
            rekey(old, id)
        }
        return true
    }

    /** Tunggu sebentar; kalau tidak kembali, baru dianggap keluar. */
    private fun expectReturn(name: String) {
        leaving.remove(name)?.let { main.removeCallbacks(it) }
        val task = Runnable {
            leaving.remove(name)
            if (parkedId(name) in names) {
                removePeer(parkedId(name))
                outbox.remove(name)
                Sound.leave()
                onChange()
            }
        }
        leaving[name] = task
        main.postDelayed(task, Resume.GRACE_MS)
    }

    private fun removePeer(id: String) {
        awaitingKept.remove(id)?.let { main.removeCallbacks(it) }
        connections.remove(id)?.let {
            links.remove(it)
            it.close()
            it.dispose()
        }
        names.remove(id)
        linked.remove(id)
        talking.remove(id)
        remoteReady.remove(id)
        offered.remove(id)
        restarts.remove(id)
        pendingIce.remove(id)
    }

    /** Buang koneksi lama dengan orang ini lalu mulai dari awal. */
    private fun freshOffer(id: String) {
        val name = names[id] ?: return
        removePeer(id)
        names[id] = name
        val pc = createPeer(id) ?: return
        sendOffer(id, pc)
        flush(id)
    }

    private fun deliver(id: String, data: JSONObject) {
        val name = names[id] ?: return
        if (online && id != parkedId(name) && id !in awaitingKept) sendSignal(id, data)
        else outbox.getOrPut(name) { mutableListOf() }.add(data)
    }

    private fun flush(id: String) {
        val name = names[id] ?: return
        outbox.remove(name)?.forEach { sendSignal(id, it) }
    }

    private fun dropAllPeers() {
        for (pc in connections.values) {
            try {
                pc.close()
                pc.dispose()
            } catch (_: Throwable) {
            }
        }
        connections.clear()
        links.clear()
        leaving.values.forEach { main.removeCallbacks(it) }
        leaving.clear()
        awaitingKept.values.forEach { main.removeCallbacks(it) }
        awaitingKept.clear()
        names.clear()
        linked.clear()
        talking.clear()
        remoteReady.clear()
        offered.clear()
        restarts.clear()
        pendingIce.clear()
        incoming.clear()
    }

    private fun fail(message: String) {
        active = false
        teardown()
        status = message
        onChange()
        onEnded()
    }

    private fun teardown() {
        if (waiting) ws?.send(JSONObject().put("type", "cancel").toString())
        stopWaiting()
        hideBubble()
        main.removeCallbacks(levelCheck)
        talking.clear()
        main.removeCallbacks(clearTyping)
        typing = null
        main.removeCallbacks(reconnect)
        ws?.close(1000, "bye")
        ws = null
        online = false
        joinedOnce = false
        outbox.clear()
        dropAllPeers()
        try {
            audioTrack?.dispose()
            audioSource?.dispose()
            factory?.dispose()
            adm?.release()
        } catch (_: Throwable) {
        }
        audioTrack = null
        audioSource = null
        factory = null
        adm = null
    }

    // ---------------------------------------------------------------- tombol melayang

    private fun windows() = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private val prefs get() = appContext.getSharedPreferences("suaraku", Context.MODE_PRIVATE)
    private var closeTarget: TextView? = null
    private val dimBubble = Runnable {
        bubble?.animate()?.alpha(0.4f)?.scaleX(0.7f)?.scaleY(0.7f)?.setDuration(250)?.start()
    }

    /** Dipanggil dari saklar di layar: tampilkan atau sembunyikan mic melayang. */
    fun setBubble(on: Boolean) {
        prefs.edit().putBoolean("bubble", on).apply()
        if (on && active) showBubble() else hideBubble()
        onChange()
    }

    private fun overlayParams(size: Int, extraFlags: Int = 0) = WindowManager.LayoutParams(
        size, size,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or extraFlags,
        PixelFormat.TRANSLUCENT
    )

    private fun showBubble() {
        if (bubble != null || !prefs.getBoolean("bubble", true)) return
        if (Build.VERSION.SDK_INT < 26 || !Settings.canDrawOverlays(appContext)) return
        val size = (52 * appContext.resources.displayMetrics.density).toInt()
        val params = overlayParams(size).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = size * 3
        }
        val view = TextView(appContext).apply {
            textSize = 22f
            gravity = Gravity.CENTER
            setOnClickListener { toggleMute() }
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        view.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    main.removeCallbacks(dimBubble)
                    v.animate().cancel()
                    v.alpha = 1f
                    v.scaleX = 1f
                    v.scaleY = 1f
                    downX = e.rawX
                    downY = e.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt()
                    val dy = (e.rawY - downY).toInt()
                    if (!moved && (Math.abs(dx) > 12 || Math.abs(dy) > 12)) {
                        moved = true
                        showCloseTarget()
                    }
                    if (moved) {
                        params.x = startX + dx
                        params.y = startY + dy
                        windows().updateViewLayout(v, params)
                        closeTarget?.let { it.alpha = if (overClose(e)) 1f else 0.7f }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val close = moved && e.action == MotionEvent.ACTION_UP && overClose(e)
                    hideCloseTarget()
                    if (close) {
                        main.post { setBubble(false) }
                    } else {
                        if (moved) {
                            // Nempel ke pinggir terdekat supaya tidak menutupi game.
                            val screen = appContext.resources.displayMetrics.widthPixels
                            params.x = if (params.x + size / 2 < screen / 2) 0 else screen - size
                            windows().updateViewLayout(v, params)
                        } else if (e.action == MotionEvent.ACTION_UP) {
                            v.performClick()
                        }
                        main.postDelayed(dimBubble, 3000L)
                    }
                }
            }
            true
        }
        bubble = view
        updateBubble()
        windows().addView(view, params)
        main.postDelayed(dimBubble, 3000L)
    }

    private fun showCloseTarget() {
        if (closeTarget != null || Build.VERSION.SDK_INT < 26) return
        val d = appContext.resources.displayMetrics.density
        val params = overlayParams((72 * d).toInt(), WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (48 * d).toInt()
        }
        val view = TextView(appContext).apply {
            text = "✕"
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            alpha = 0.7f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#A32D2D"))
            }
        }
        closeTarget = view
        windows().addView(view, params)
    }

    private fun overClose(e: MotionEvent): Boolean {
        val target = closeTarget ?: return false
        if (target.width == 0) return false
        val pos = IntArray(2)
        target.getLocationOnScreen(pos)
        val dx = e.rawX - (pos[0] + target.width / 2f)
        val dy = e.rawY - (pos[1] + target.height / 2f)
        return Math.hypot(dx.toDouble(), dy.toDouble()) < target.width
    }

    private fun hideCloseTarget() {
        closeTarget?.let { windows().removeView(it) }
        closeTarget = null
    }

    private fun updateBubble() {
        val view = bubble ?: return
        val speaking = !muted && "me" in talking
        view.text = if (muted) "🔇" else if (speaking) "⚡" else "🎤"
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#E6171A36"))
            setStroke(
                if (speaking) 8 else 5,
                Color.parseColor(if (muted) "#FF4D7D" else if (speaking) "#22E4FF" else "#8B5CF6")
            )
        }
    }

    private fun hideBubble() {
        main.removeCallbacks(dimBubble)
        hideCloseTarget()
        bubble?.let { windows().removeView(it) }
        bubble = null
    }

    // ---------------------------------------------------------------- pesan dari server

    private fun handle(m: JSONObject) {
        when (m.getString("type")) {
            "joined" -> {
                val arr = m.getJSONArray("peers")
                val rejoin = joinedOnce
                online = true
                // nama -> id terbaru; sisa sesi lama diri sendiri diabaikan
                val present = LinkedHashMap<String, String>()
                for (i in 0 until arr.length()) {
                    val p = arr.getJSONObject(i)
                    if (rejoin && p.getString("name") == myName) continue
                    present[p.getString("name")] = p.getString("id")
                }
                for ((name, id) in present) {
                    if (revive(name, id) && id in connections) {
                        sendSignal(id, JSONObject().put("type", "keep"))
                        val fallback = Runnable {
                            awaitingKept.remove(id)
                            freshOffer(id)
                            onChange()
                        }
                        awaitingKept[id] = fallback
                        main.postDelayed(fallback, Resume.ACK_MS)
                    } else {
                        names[id] = name
                        val pc = createPeer(id) ?: continue
                        sendOffer(id, pc)
                        flush(id)
                    }
                }
                for (id in names.keys.toList()) {
                    val name = names[id] ?: continue
                    if (id == parkedId(name)) expectReturn(name)
                }
                joinedOnce = true
                retries = 0
                status = "Terhubung ke room \"$roomCode\""
                if (!rejoin && present.isEmpty()) {
                    // orang pertama di room: berdering sambil menunggu
                    waiting = true
                    Sound.ringStart()
                    main.postDelayed(noAnswer, Sound.NO_ANSWER_MS)
                } else if (!rejoin) {
                    Sound.join()
                } else if (present.isNotEmpty()) {
                    stopWaiting()
                }
                if (waiting) status = "Memanggil… menunggu teman"
                onChange()
            }

            "peer-joined" -> {
                // Peserta baru yang akan mengirim offer ke kita, jadi cukup catat namanya.
                val id = m.getString("id")
                val name = m.getString("name")
                if (name == myName && joinedOnce) return
                if (waiting) {
                    stopWaiting()
                    status = "Terhubung ke room \"$roomCode\""
                }
                if (revive(name, id)) {
                    flush(id)
                } else {
                    names[id] = name
                    Sound.join()
                    notifyJoin(name)
                }
                onChange()
            }

            "peer-left" -> {
                val id = m.getString("id")
                val name = names[id] ?: return
                val pc = connections[id]
                if (pc != null && Resume.alive(pc)) {
                    park(id)
                    expectReturn(name)
                } else {
                    removePeer(id)
                    Sound.leave()
                }
                onChange()
            }

            "rejected" -> if (waiting) {
                Toast.makeText(appContext, "${m.optString("name", "Teman")} menolak panggilan", Toast.LENGTH_LONG).show()
            }

            "signal" -> handleSignal(m.getString("from"), m.getJSONObject("data"))

            // Saat menyambung ulang, room bisa terlihat penuh sebentar karena sesi lama belum dibuang server.
            "error" -> {
                val message = m.optString("message", "Terjadi kesalahan di server")
                if (joinedOnce) lost(message) else fail(message)
            }
        }
    }

    private fun notifyJoin(name: String) {
        notifyMessage("$name masuk room", "Room $roomCode", name.hashCode(), silent = true)
    }

    private fun notifyMessage(title: String, body: String, notifId: Int, silent: Boolean = false) {
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            val channelId = if (silent) "masuk" else "join"
            val channel = NotificationChannel(
                channelId,
                if (silent) "Teman masuk" else "Teman & pesan",
                NotificationManager.IMPORTANCE_HIGH
            )
            if (silent) channel.setSound(null, null)
            manager.createNotificationChannel(channel)
            Notification.Builder(appContext, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(appContext)
                .setDefaults(Notification.DEFAULT_ALL)
                .setPriority(Notification.PRIORITY_HIGH)
        }
        val open = PendingIntent.getActivity(
            appContext, 0,
            Intent(appContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = builder
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(notifId, notification)
    }

    private fun handleSignal(from: String, data: JSONObject) {
        when (data.getString("type")) {
            "keep" -> {
                val pc = connections[from]
                val ok = pc != null && Resume.alive(pc)
                sendSignal(from, JSONObject().put("type", if (ok) "kept" else "renew"))
                if (ok) flush(from)
            }

            "kept" -> {
                awaitingKept.remove(from)?.let { main.removeCallbacks(it) }
                flush(from)
            }

            "renew" -> {
                awaitingKept.remove(from)?.let {
                    main.removeCallbacks(it)
                    freshOffer(from)
                }
            }

            "typing" -> {
                typing = names[from] ?: "Teman"
                main.removeCallbacks(clearTyping)
                main.postDelayed(clearTyping, 3000)
                onChange()
            }

            "file" -> receiveFile(from, data)

            "chat" -> receiveChat(from, data.optString("text").take(500))

            "offer" -> {
                val offer = SessionDescription(SessionDescription.Type.OFFER, data.getString("sdp"))
                val old = connections[from]
                if (old != null && Resume.isNewConnection(old, offer)) {
                    val name = names[from] ?: "Teman"
                    removePeer(from)
                    names[from] = name
                }
                val pc = connections[from] ?: createPeer(from) ?: return
                pc.setRemoteDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        main.post { markRemoteReady(from) }
                        pc.createAnswer(object : SimpleSdpObserver() {
                            override fun onCreateSuccess(sdp: SessionDescription?) {
                                if (sdp == null) return
                                pc.setLocalDescription(SimpleSdpObserver(), sdp)
                                sendSignal(
                                    from,
                                    JSONObject().put("type", "answer").put("sdp", sdp.description)
                                )
                            }
                        }, MediaConstraints())
                    }
                }, offer)
            }

            "answer" -> {
                val pc = connections[from] ?: return
                val answer = SessionDescription(SessionDescription.Type.ANSWER, data.getString("sdp"))
                pc.setRemoteDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        main.post { markRemoteReady(from) }
                    }
                }, answer)
            }

            "ice" -> {
                val c = IceCandidate(
                    data.optString("sdpMid", ""),
                    data.getInt("sdpMLineIndex"),
                    data.getString("candidate")
                )
                if (from in remoteReady) {
                    connections[from]?.addIceCandidate(c)
                } else {
                    pendingIce.getOrPut(from) { mutableListOf() }.add(c)
                }
            }
        }
    }

    private fun setTalking(id: String, on: Boolean): Boolean =
        if (on) talking.add(id) else talking.remove(id)

    private fun markRemoteReady(id: String) {
        remoteReady.add(id)
        val pc = connections[id] ?: return
        pendingIce.remove(id)?.forEach { pc.addIceCandidate(it) }
    }

    // ---------------------------------------------------------------- WebRTC

    private fun iceServers(): List<PeerConnection.IceServer> {
        val list = mutableListOf(PeerConnection.IceServer.builder(Config.STUN_URLS).createIceServer())
        if (Config.TURN_URLS.isNotEmpty()) {
            list.add(
                PeerConnection.IceServer.builder(Config.TURN_URLS)
                    .setUsername(Config.TURN_USER)
                    .setPassword(Config.TURN_PASS)
                    .createIceServer()
            )
        }
        return list
    }

    private val observers = java.util.WeakHashMap<PeerConnection.Observer, PeerConnection>()

    /** Id peserta milik observer ini sekarang; null kalau koneksinya sudah dibuang. */
    private fun peerOf(observer: PeerConnection.Observer): String? = observers[observer]?.let { links[it] }

    private fun createPeer(id: String): PeerConnection? {
        val f = factory ?: return null
        val config = PeerConnection.RTCConfiguration(iceServers()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        val observer = object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate == null) return
                val self = this
                main.post {
                sendSignal(
                    peerOf(self) ?: id,
                    JSONObject()
                        .put("type", "ice")
                        .put("sdpMid", candidate.sdpMid)
                        .put("sdpMLineIndex", candidate.sdpMLineIndex)
                        .put("candidate", candidate.sdp)
                )
                }
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                val self = this
                main.post {
                    val id = peerOf(self) ?: return@post
                    if (!active || id !in connections) return@post
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> {
                            linked.add(id)
                            restarts.remove(id)
                        }
                        PeerConnection.IceConnectionState.FAILED,
                        PeerConnection.IceConnectionState.DISCONNECTED,
                        PeerConnection.IceConnectionState.CLOSED -> linked.remove(id)
                        else -> {}
                    }
                    if (state == PeerConnection.IceConnectionState.FAILED) restartIce(id)
                    if (state == PeerConnection.IceConnectionState.DISCONNECTED) {
                        val old = connections[id]
                        main.postDelayed({
                            val now = old?.let { links[it] }
                            if (active && old != null && now != null &&
                                old.iceConnectionState() == PeerConnection.IceConnectionState.DISCONNECTED
                            ) restartIce(now)
                        }, 5000)
                    }
                    onChange()
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        }
        val pc = f.createPeerConnection(config, observer) ?: return null
        observers[observer] = pc
        links[pc] = id
        audioTrack?.let { pc.addTrack(it, listOf("suaraku")) }
        connections[id] = pc
        return pc
    }

    private fun restartIce(id: String) {
        val pc = connections[id] ?: return
        val count = restarts[id] ?: 0
        if (id !in offered || count >= 5) return
        restarts[id] = count + 1
        sendOffer(id, pc, restart = true)
    }

    private fun sendOffer(id: String, pc: PeerConnection, restart: Boolean = false) {
        offered.add(id)
        val constraints = MediaConstraints()
        if (restart) constraints.mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
        pc.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (sdp == null) return
                pc.setLocalDescription(SimpleSdpObserver(), sdp)
                sendSignal(id, JSONObject().put("type", "offer").put("sdp", sdp.description))
            }
        }, constraints)
    }

    private fun sendSignal(to: String, data: JSONObject) {
        ws?.send(JSONObject().put("type", "signal").put("to", to).put("data", data).toString())
    }

    private fun normalizeUrl(raw: String): String? {
        var u = raw.trim().trimEnd('/')
        if (u.startsWith("https://")) u = "wss://" + u.removePrefix("https://")
        if (u.startsWith("http://")) u = "ws://" + u.removePrefix("http://")
        if (!u.startsWith("ws://") && !u.startsWith("wss://")) return null
        if (u.contains("GANTI-DENGAN")) return null
        return u
    }
}
