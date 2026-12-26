package com.suaraku.app

import android.Manifest
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.TimeUnit

/** Video call grup (maks 5 orang, mesh). Terpisah dari room suara, memakai server sinyal yang sama. */
class VideoActivity : Activity() {

    companion object {
        /** true selama video call masih jalan, termasuk saat jadi jendela kecil. */
        @Volatile
        var running = false
        /** Menutup video call dari luar (keluar akun). */
        var close: (() -> Unit)? = null
        private const val MAX_BITRATE = 300_000 // per teman, supaya HP dan kuota tidak jebol
    }

    private class Peer(var id: String, val pc: PeerConnection, val view: SurfaceViewRenderer, val tile: FrameLayout) {
        var track: VideoTrack? = null
        var remoteReady = false
        var offerer = false   // hanya pihak ini yang mengulang offer
        var retries = 0
        val pendingIce = mutableListOf<IceCandidate>()
    }

    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()

    private var egl: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var adm: JavaAudioDeviceModule? = null
    private var capturer: CameraVideoCapturer? = null
    private var helper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private val peers = LinkedHashMap<String, Peer>()
    private val names = HashMap<String, String>()
    private var ws: WebSocket? = null
    private var server = ""
    private var room = ""
    private var myName = ""
    private var joinedOnce = false
    private var waiting = false // berdering, belum ada teman
    private val noAnswer = Runnable { if (!ended && waiting) close("Nggak ada yang angkat") }
    private var retries = 0
    private val reconnect = Runnable { if (!ended) connect() }
    private val leaving = HashMap<String, Runnable>()       // nama -> batas tunggu
    private val awaitingKept = HashMap<String, Runnable>()  // id -> kirim offer baru

    private lateinit var grid: LinearLayout
    private lateinit var controls: LinearLayout
    private lateinit var floating: FrameLayout
    private lateinit var localView: SurfaceViewRenderer
    private lateinit var statusText: TextView

    private var muted = false
    private var cameraOn = true
    private var ended = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        running = true
        close = { finish() }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) startCall()
        else requestPermissions(needed, 2)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) startCall()
        else close("Izin kamera dan mikrofon dibutuhkan")
    }

    override fun onStop() {
        super.onStop()
        // Keluar dari layar ini berarti panggilan selesai.
        if (factory != null) finish()
    }

    override fun onDestroy() {
        hangUp()
        running = false
        close = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- jendela melayang

    private val spawnFloating = object : Runnable {
        override fun run() {
            if (ended) return
            val width = floating.width
            val height = floating.height
            if (floating.visibility == View.VISIBLE && width > 0) {
                val item = TextView(this@VideoActivity)
                item.text = listOf("🎈", "✨", "🎮", "🔥", "🪁", "💜").random()
                item.textSize = 26f
                item.x = (Math.random() * width * 0.85).toFloat()
                item.y = height.toFloat()
                floating.addView(item, FrameLayout.LayoutParams(-2, -2))
                item.animate()
                    .y(height * 0.15f)
                    .alpha(0f)
                    .rotation((Math.random() * 60 - 30).toFloat())
                    .setDuration(4500)
                    .withEndAction { floating.removeView(item) }
                    .start()
            }
            main.postDelayed(this, 900)
        }
    }

    private fun enterPip(): Boolean {
        if (Build.VERSION.SDK_INT < 26 || factory == null || ended) return false
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        return try {
            enterPictureInPictureMode(
                PictureInPictureParams.Builder().setAspectRatio(Rational(3, 4)).build()
            )
        } catch (_: Exception) {
            false
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterPip()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!enterPip()) finish()
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        val visibility = if (inPip) View.GONE else View.VISIBLE
        controls.visibility = visibility
        floating.visibility = visibility
        statusText.visibility = visibility
        // Di jendela kecil tampilkan teman saja; kalau belum ada teman, tetap kamera sendiri.
        localView.visibility = if (inPip && peers.isNotEmpty()) View.GONE else View.VISIBLE
    }

    private fun startCall() {
        val code = intent.getStringExtra("room").orEmpty()
        val name = intent.getStringExtra("name").orEmpty()
        server = intent.getStringExtra("server").orEmpty()
            .replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
        try {
            val base = EglBase.create()
            egl = base
            buildScreen(base)

            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(applicationContext)
                    .createInitializationOptions()
            )
            val device = JavaAudioDeviceModule.builder(applicationContext)
                .setUseHardwareAcousticEchoCanceler(false)
                .setUseHardwareNoiseSuppressor(false)
                .createAudioDeviceModule()
            adm = device
            val f = PeerConnectionFactory.builder()
                .setAudioDeviceModule(device)
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(base.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(base.eglBaseContext))
                .createPeerConnectionFactory()
            factory = f

            val suara = MediaConstraints()
            listOf("googEchoCancellation", "googNoiseSuppression", "googAutoGainControl", "googHighpassFilter")
                .forEach { suara.mandatory.add(MediaConstraints.KeyValuePair(it, "true")) }
            audioSource = f.createAudioSource(suara)
            audioTrack = f.createAudioTrack("mic0", audioSource)

            val cameras = Camera2Enumerator(this)
            val cameraName = cameras.deviceNames.firstOrNull { cameras.isFrontFacing(it) }
                ?: cameras.deviceNames.first()
            val cam = cameras.createCapturer(cameraName, null)
            capturer = cam
            val source = f.createVideoSource(false)
            videoSource = source
            helper = SurfaceTextureHelper.create("camera", base.eglBaseContext)
            cam.initialize(helper, applicationContext, source.capturerObserver)
            cam.startCapture(480, 360, 20)
            videoTrack = f.createVideoTrack("cam0", source).also { it.addSink(localView) }

            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            // pakai speaker HP kecuali ada headset/earphone, sama seperti room suara
            am.isSpeakerphoneOn = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none {
                it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET ||
                    it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }

            room = "video-$code"
            myName = name
            connect()
        } catch (e: Throwable) {
            close("Gagal memulai video: ${e.message}")
        }
    }

    private fun buildScreen(base: EglBase) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(grid, FrameLayout.LayoutParams(-1, -1))

        // Lapisan gambar melayang, di atas video dan di bawah tombol.
        floating = FrameLayout(this)
        root.addView(floating, FrameLayout.LayoutParams(-1, -1))
        floating.post(spawnFloating)

        localView = SurfaceViewRenderer(this)
        localView.init(base.eglBaseContext, null)
        localView.setZOrderMediaOverlay(true)
        localView.setMirror(true)
        root.addView(localView, FrameLayout.LayoutParams(dp(110), dp(150), Gravity.TOP or Gravity.END).apply {
            setMargins(0, dp(48), dp(16), 0)
        })

        statusText = TextView(this).apply {
            text = "Menghubungkan…"
            setTextColor(Color.WHITE)
            textSize = 15f
        }
        root.addView(statusText, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            setMargins(dp(16), dp(48), 0, 0)
        })

        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER }
        controls = bar
        fun add(label: String, action: (Button) -> Unit) {
            val b = Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { action(this) }
            }
            bar.addView(b, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        add("Mute") { b ->
            muted = !muted
            audioTrack?.setEnabled(!muted)
            b.text = if (muted) "Bunyikan" else "Mute"
        }
        add("Kamera off") { b ->
            cameraOn = !cameraOn
            videoTrack?.setEnabled(cameraOn)
            b.text = if (cameraOn) "Kamera off" else "Kamera on"
        }
        add("Balik") { _ ->
            capturer?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
                override fun onCameraSwitchDone(isFront: Boolean) {
                    main.post { if (!ended) localView.setMirror(isFront) }
                }
                override fun onCameraSwitchError(error: String?) {}
            })
        }
        add("Tutup") { _ -> finish() }
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(24) })
        setContentView(root)
    }

    private fun connect() {
        ws = client.newWebSocket(Request.Builder().url(server).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("type", "join").put("room", room).put("name", myName)
                    .put("rejoin", joinedOnce).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                main.post {
                    if (!ended && webSocket === ws) {
                        try {
                            handle(JSONObject(text))
                        } catch (_: Exception) {
                        }
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                main.post { if (!ended && webSocket === ws) lost("Terputus dari server") }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                main.post { if (!ended && webSocket === ws) lost("Gagal terhubung: ${t.message}") }
            }
        })
    }

    private fun handle(m: JSONObject) {
        when (m.getString("type")) {
            "joined" -> {
                // Yang baru masuk mengirim offer ke semua yang sudah ada di room.
                val list = m.getJSONArray("peers")
                val rejoin = joinedOnce
                val present = LinkedHashMap<String, String>() // nama -> id terbaru
                for (i in 0 until list.length()) {
                    val item = list.getJSONObject(i)
                    val name = item.optString("name", "Teman")
                    if (rejoin && name == myName) continue
                    present[name] = item.getString("id")
                }
                for ((name, id) in present) {
                    if (revive(name, id) && id in peers) {
                        signal(id, JSONObject().put("type", "keep"))
                        val fallback = Runnable {
                            awaitingKept.remove(id)
                            freshOffer(id)
                        }
                        awaitingKept[id] = fallback
                        main.postDelayed(fallback, Resume.ACK_MS)
                    } else {
                        names[id] = name
                        val p = createPeer(id) ?: continue
                        sendOffer(id, p)
                    }
                }
                for (id in peers.keys.toList()) {
                    val name = names[id] ?: continue
                    if (id == parkedId(name)) expectReturn(name)
                }
                if (!joinedOnce && present.isEmpty()) {
                    // orang pertama di room: berdering sambil menunggu
                    waiting = true
                    Sound.ringStart()
                    main.postDelayed(noAnswer, Sound.NO_ANSWER_MS)
                } else if (present.isNotEmpty()) {
                    stopWaiting()
                }
                joinedOnce = true
                retries = 0
                updateStatus()
            }

            "peer-joined" -> {
                val id = m.getString("id")
                val name = m.optString("name", "Teman")
                if (name == myName && joinedOnce) return
                if (waiting) {
                    stopWaiting()
                    updateStatus()
                }
                if (!revive(name, id)) {
                    names[id] = name
                    Sound.join()
                }
            }

            "peer-left" -> {
                val id = m.getString("id")
                val name = names[id] ?: return
                val p = peers[id]
                if (p != null && Resume.alive(p.pc)) {
                    park(id)
                    expectReturn(name)
                } else {
                    Sound.leave()
                    dropPeer(id)
                    names.remove(id)
                }
                updateStatus()
            }

            "rejected" -> if (waiting) {
                Toast.makeText(this, "${m.optString("name", "Teman")} menolak panggilan", Toast.LENGTH_LONG).show()
            }

            "signal" -> onSignal(m.getString("from"), m.getJSONObject("data"))

            "error" -> m.optString("message", "Kesalahan server").let {
                if (joinedOnce) lost(it) else close(it)
            }
        }
    }

    /** Server putus: video antar-HP dibiarkan jalan, sinyal disambung lagi. */
    private fun lost(message: String) {
        if (!joinedOnce || retries >= 10) {
            close(message)
            return
        }
        retries++
        ws?.cancel()
        ws = null
        awaitingKept.values.forEach { main.removeCallbacks(it) }
        awaitingKept.clear()
        for (id in peers.keys.toList()) {
            val p = peers[id] ?: continue
            if (Resume.alive(p.pc)) park(id) else {
                dropPeer(id)
                names.remove(id)
            }
        }
        if (retries > 1) statusText.text = "Menyambung ulang… ($retries/10)"
        main.removeCallbacks(reconnect)
        main.postDelayed(reconnect, if (retries == 1) 300L else 3000L)
    }

    private fun stopWaiting() {
        waiting = false
        main.removeCallbacks(noAnswer)
        Sound.ringStop()
    }

    private fun parkedId(name: String) = "lama:$name"

    private fun rekey(from: String, to: String) {
        if (from == to) return
        names.remove(from)?.let { names[to] = it }
        peers.remove(from)?.let {
            it.id = to
            peers[to] = it
        }
    }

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
        val p = peers[old]
        if (p == null || !Resume.alive(p.pc)) {
            dropPeer(old)
            names.remove(old)
            names[id] = name
        } else {
            rekey(old, id)
        }
        return true
    }

    private fun expectReturn(name: String) {
        leaving.remove(name)?.let { main.removeCallbacks(it) }
        val task = Runnable {
            leaving.remove(name)
            if (!ended && parkedId(name) in names) {
                dropPeer(parkedId(name))
                names.remove(parkedId(name))
                Sound.leave()
                updateStatus()
            }
        }
        leaving[name] = task
        main.postDelayed(task, Resume.GRACE_MS)
    }

    private fun freshOffer(id: String) {
        if (ended) return
        dropPeer(id)
        val p = createPeer(id) ?: return
        sendOffer(id, p)
    }

    private fun updateStatus() {
        statusText.text = if (waiting) "Memanggil…" else if (peers.isEmpty()) "Menunggu teman…" else "${peers.size + 1} orang di video call"
    }

    private fun onIceState(p: Peer, state: PeerConnection.IceConnectionState?) {
        val id = p.id
        if (peers[id] !== p) return
        val info = when (state) {
            PeerConnection.IceConnectionState.CHECKING -> "menyambung…"
            PeerConnection.IceConnectionState.CONNECTED,
            PeerConnection.IceConnectionState.COMPLETED -> {
                p.retries = 0
                "tersambung"
            }
            PeerConnection.IceConnectionState.DISCONNECTED -> "terputus"
            PeerConnection.IceConnectionState.FAILED -> "gagal tersambung"
            else -> return
        }
        (p.tile.getChildAt(1) as TextView).text = "${names[id] ?: "Teman"} • $info"
        if (state == PeerConnection.IceConnectionState.FAILED) restartIce(id, p)
        if (state == PeerConnection.IceConnectionState.DISCONNECTED) {
            main.postDelayed({
                if (!ended && peers[p.id] === p &&
                    p.pc.iceConnectionState() == PeerConnection.IceConnectionState.DISCONNECTED
                ) restartIce(p.id, p)
            }, 5000)
        }
    }

    private fun restartIce(id: String, p: Peer) {
        if (!p.offerer || p.retries >= 5) return
        p.retries++
        sendOffer(id, p, restart = true)
    }

    private fun sendOffer(id: String, p: Peer, restart: Boolean = false) {
        p.offerer = true
        val constraints = MediaConstraints()
        if (restart) constraints.mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
        p.pc.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                main.post {
                    if (ended || peers[p.id] !== p || sdp == null) return@post
                    p.pc.setLocalDescription(SimpleSdpObserver(), sdp)
                    signal(p.id, JSONObject().put("type", "offer").put("sdp", sdp.description))
                }
            }
        }, constraints)
    }

    private fun onSignal(from: String, data: JSONObject) {
        when (data.getString("type")) {
            "keep" -> {
                val p = peers[from]
                val ok = p != null && Resume.alive(p.pc)
                signal(from, JSONObject().put("type", if (ok) "kept" else "renew"))
            }

            "kept" -> awaitingKept.remove(from)?.let { main.removeCallbacks(it) }

            "renew" -> awaitingKept.remove(from)?.let {
                main.removeCallbacks(it)
                freshOffer(from)
            }

            "offer" -> {
                val offer = SessionDescription(SessionDescription.Type.OFFER, data.getString("sdp"))
                val old = peers[from]
                if (old != null && Resume.isNewConnection(old.pc, offer)) dropPeer(from)
                val p = peers[from] ?: createPeer(from) ?: return
                p.pc.setRemoteDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        main.post {
                            if (ended || peers[from] !== p) return@post
                            flushIce(p)
                            p.pc.createAnswer(object : SimpleSdpObserver() {
                                override fun onCreateSuccess(sdp: SessionDescription?) {
                                    main.post {
                                        if (ended || peers[from] !== p || sdp == null) return@post
                                        p.pc.setLocalDescription(SimpleSdpObserver(), sdp)
                                        signal(from, JSONObject().put("type", "answer").put("sdp", sdp.description))
                                    }
                                }
                            }, MediaConstraints())
                            updateStatus()
                        }
                    }
                }, offer)
            }

            "answer" -> {
                val p = peers[from] ?: return
                p.pc.setRemoteDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        main.post { if (!ended && peers[from] === p) flushIce(p) }
                    }
                }, SessionDescription(SessionDescription.Type.ANSWER, data.getString("sdp")))
            }

            "ice" -> {
                val p = peers[from] ?: return
                val c = IceCandidate(
                    data.optString("sdpMid", ""),
                    data.getInt("sdpMLineIndex"),
                    data.getString("candidate")
                )
                if (p.remoteReady) p.pc.addIceCandidate(c) else p.pendingIce.add(c)
            }
        }
    }

    private fun flushIce(p: Peer) {
        p.remoteReady = true
        p.pendingIce.forEach { p.pc.addIceCandidate(it) }
        p.pendingIce.clear()
    }

    /** 1 teman: layar penuh. 2 teman: atas-bawah. 3-4 teman: kotak 2x2. */
    private fun layoutGrid() {
        for (i in 0 until grid.childCount) (grid.getChildAt(i) as LinearLayout).removeAllViews()
        grid.removeAllViews()
        val views = peers.values.map { it.tile }
        val columns = if (views.size <= 2) 1 else 2
        for (line in views.chunked(columns)) {
            val row = LinearLayout(this)
            line.forEach { row.addView(it, LinearLayout.LayoutParams(0, -1, 1f)) }
            grid.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun createPeer(id: String): Peer? {
        val f = factory ?: return null
        val base = egl ?: return null
        val servers = mutableListOf(PeerConnection.IceServer.builder(Config.STUN_URLS).createIceServer())
        if (Config.TURN_URLS.isNotEmpty()) {
            servers.add(
                PeerConnection.IceServer.builder(Config.TURN_URLS)
                    .setUsername(Config.TURN_USER)
                    .setPassword(Config.TURN_PASS)
                    .createIceServer()
            )
        }
        val config = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        var owner: Peer? = null
        val pc = f.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate == null) return
                main.post {
                    val p = owner ?: return@post
                    if (!ended && peers[p.id] === p) signal(
                        p.id,
                        JSONObject().put("type", "ice")
                            .put("sdpMid", candidate.sdpMid)
                            .put("sdpMLineIndex", candidate.sdpMLineIndex)
                            .put("candidate", candidate.sdp)
                    )
                }
            }

            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                main.post {
                    val p = owner ?: return@post
                    if (ended || peers[p.id] !== p) return@post
                    val track = receiver?.track() as? VideoTrack ?: return@post
                    p.track = track
                    track.addSink(p.view)
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                main.post {
                    val p = owner ?: return@post
                    if (!ended) onIceState(p, state)
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        }) ?: return null
        val view = SurfaceViewRenderer(this)
        view.init(base.eglBaseContext, null)
        val tile = FrameLayout(this)
        tile.addView(view, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        val label = TextView(this).apply {
            text = names[id] ?: "Teman"
            setTextColor(Color.WHITE)
            textSize = 13f
            setBackgroundColor(Color.parseColor("#99000000"))
            setPadding(16, 6, 16, 6)
        }
        // Di tengah atas tiap kotak, supaya tidak tertutup tombol.
        tile.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = (12 * resources.displayMetrics.density).toInt()
        })
        val p = Peer(id, pc, view, tile)
        owner = p
        peers[id] = p
        audioTrack?.let { pc.addTrack(it, listOf("video")) }
        videoTrack?.let { track ->
            val sender = pc.addTrack(track, listOf("video"))
            val params = sender.parameters
            params.encodings.forEach { it.maxBitrateBps = MAX_BITRATE }
            sender.setParameters(params)
        }
        layoutGrid()
        return p
    }

    private fun signal(to: String, data: JSONObject) {
        ws?.send(JSONObject().put("type", "signal").put("to", to).put("data", data).toString())
    }

    private fun dropPeer(id: String) {
        val p = peers.remove(id) ?: return
        p.track?.removeSink(p.view)
        p.pc.dispose()
        layoutGrid()
        p.view.release()
    }

    private fun close(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun hangUp() {
        if (ended) return
        ended = true
        if (waiting) ws?.send(JSONObject().put("type", "cancel").toString())
        stopWaiting()
        main.removeCallbacks(spawnFloating)
        main.removeCallbacks(reconnect)
        leaving.values.forEach { main.removeCallbacks(it) }
        awaitingKept.values.forEach { main.removeCallbacks(it) }
        val started = factory != null
        ws?.close(1000, "bye")
        try {
            if (started) peers.keys.toList().forEach { dropPeer(it) }
            capturer?.stopCapture()
            capturer?.dispose()
            videoTrack?.dispose()
            videoSource?.dispose()
            helper?.dispose()
            audioTrack?.dispose()
            audioSource?.dispose()
            factory?.dispose()
            adm?.release()
            if (egl != null) {
                localView.release()
                egl?.release()
            }
        } catch (_: Throwable) {
        }
        if (started) {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.isSpeakerphoneOn = false
            am.mode = AudioManager.MODE_NORMAL
        }
    }
}
