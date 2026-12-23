package com.suaraku.app

import android.Manifest
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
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
        private const val MAX_BITRATE = 500_000 // per teman, supaya HP dan kuota tidak jebol
    }

    private class Peer(val pc: PeerConnection, val view: SurfaceViewRenderer, val tile: FrameLayout) {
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

    private lateinit var grid: LinearLayout
    private lateinit var controls: LinearLayout
    private lateinit var localView: SurfaceViewRenderer
    private lateinit var statusText: TextView

    private var muted = false
    private var cameraOn = true
    private var ended = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        running = true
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
        super.onDestroy()
    }

    // ---------------------------------------------------------------- jendela melayang

    private var callStart = 0L
    private val clock = object : Runnable {
        override fun run() {
            if (ended) return
            updateStatus()
            main.postDelayed(this, 1000)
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
        statusText.visibility = visibility
        // Di jendela kecil tampilkan teman saja; kalau belum ada teman, tetap kamera sendiri.
        localView.visibility = if (inPip && peers.isNotEmpty()) View.GONE else View.VISIBLE
    }

    private fun startCall() {
        val room = intent.getStringExtra("room").orEmpty()
        val name = intent.getStringExtra("name").orEmpty()
        val server = intent.getStringExtra("server").orEmpty()
            .replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
        try {
            val base = EglBase.create()
            egl = base
            buildScreen(base)

            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(applicationContext)
                    .createInitializationOptions()
            )
            val device = JavaAudioDeviceModule.builder(applicationContext).createAudioDeviceModule()
            adm = device
            val f = PeerConnectionFactory.builder()
                .setAudioDeviceModule(device)
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(base.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(base.eglBaseContext))
                .createPeerConnectionFactory()
            factory = f

            val filters = MediaConstraints()
            for (key in listOf("googEchoCancellation", "googNoiseSuppression", "googHighpassFilter", "googAutoGainControl")) {
                filters.mandatory.add(MediaConstraints.KeyValuePair(key, "true"))
            }
            audioSource = f.createAudioSource(filters)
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
            cam.startCapture(640, 480, 24)
            videoTrack = f.createVideoTrack("cam0", source).also { it.addSink(localView) }

            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            am.isSpeakerphoneOn = true

            connect(server, "video-$room", name)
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
            gravity = Gravity.CENTER
            setShadowLayer(8f, 0f, 2f, Color.BLACK)
        }
        root.addView(statusText, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(48)
        })

        fun circle(color: String) = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(color))
        }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(14), dp(8), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC111B21"))
                cornerRadius = dp(32).toFloat()
            }
        }
        controls = bar
        fun add(icon: String, hint: String, color: String, action: (TextView) -> Unit) {
            val b = TextView(this).apply {
                text = icon
                textSize = 22f
                gravity = Gravity.CENTER
                contentDescription = hint
                background = circle(color)
                setOnClickListener { action(this) }
            }
            bar.addView(b, LinearLayout.LayoutParams(dp(54), dp(54)).apply { setMargins(dp(6), 0, dp(6), 0) })
        }
        val idle = "#2A3942"
        val off = "#E9EDEF"
        add("🔊", "Speaker", idle) { b ->
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.isSpeakerphoneOn = !am.isSpeakerphoneOn
            b.text = if (am.isSpeakerphoneOn) "🔊" else "🔈"
        }
        add("📹", "Kamera", idle) { b ->
            cameraOn = !cameraOn
            videoTrack?.setEnabled(cameraOn)
            b.background = circle(if (cameraOn) idle else off)
        }
        add("🔄", "Balik kamera", idle) { _ ->
            capturer?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
                override fun onCameraSwitchDone(isFront: Boolean) {
                    main.post { if (!ended) localView.setMirror(isFront) }
                }
                override fun onCameraSwitchError(error: String?) {}
            })
        }
        add("🎤", "Mute", idle) { b ->
            muted = !muted
            audioTrack?.setEnabled(!muted)
            b.text = if (muted) "🔇" else "🎤"
            b.background = circle(if (muted) off else idle)
        }
        add("📞", "Tutup", "#EA0038") { _ -> finish() }
        root.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(24)
        })

        // ketuk layar: tombol sembunyi / muncul
        grid.setOnClickListener {
            val v = if (controls.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            controls.visibility = v
            statusText.visibility = v
        }

        // kamera sendiri bisa digeser
        var lastX = 0f
        var lastY = 0f
        localView.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_MOVE) {
                v.translationX = (v.translationX + e.rawX - lastX).coerceIn(-v.left.toFloat(), (root.width - v.right).toFloat())
                v.translationY = (v.translationY + e.rawY - lastY).coerceIn(-v.top.toFloat(), (root.height - v.bottom).toFloat())
            }
            lastX = e.rawX
            lastY = e.rawY
            true
        }
        setContentView(root)
        main.post(clock)
    }

    private fun connect(url: String, room: String, name: String) {
        ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("type", "join").put("room", room).put("name", name).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                main.post {
                    if (!ended) {
                        try {
                            handle(JSONObject(text))
                        } catch (_: Exception) {
                        }
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                main.post { if (!ended) close("Terputus dari server") }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                main.post { if (!ended) close("Gagal terhubung: ${t.message}") }
            }
        })
    }

    private fun handle(m: JSONObject) {
        when (m.getString("type")) {
            "joined" -> {
                // Yang baru masuk mengirim offer ke semua yang sudah ada di room.
                val list = m.getJSONArray("peers")
                for (i in 0 until list.length()) {
                    val id = list.getJSONObject(i).getString("id")
                    names[id] = list.getJSONObject(i).optString("name", "Teman")
                    val p = createPeer(id) ?: continue
                    sendOffer(id, p)
                }
                updateStatus()
            }

            "peer-joined" -> {
                names[m.getString("id")] = m.optString("name", "Teman")
                Sound.join()
            }

            "peer-left" -> {
                Sound.leave()
                dropPeer(m.getString("id"))
                updateStatus()
            }

            "signal" -> onSignal(m.getString("from"), m.getJSONObject("data"))

            "error" -> close(m.optString("message", "Kesalahan server"))
        }
    }

    private fun updateStatus() {
        val room = intent.getStringExtra("room").orEmpty()
        if (peers.isEmpty()) {
            callStart = 0L
            statusText.text = "Room $room\nMenunggu teman…"
            return
        }
        if (callStart == 0L) callStart = System.currentTimeMillis()
        val t = (System.currentTimeMillis() - callStart) / 1000
        val who = peers.keys.joinToString(", ") { names[it] ?: "Teman" }
        statusText.text = "$who\n%02d:%02d".format(t / 60, t % 60)
    }

    private fun onIceState(id: String, state: PeerConnection.IceConnectionState?) {
        val p = peers[id] ?: return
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
                if (!ended && peers[id] === p &&
                    p.pc.iceConnectionState() == PeerConnection.IceConnectionState.DISCONNECTED
                ) restartIce(id, p)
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
                    if (ended || peers[id] !== p || sdp == null) return@post
                    p.pc.setLocalDescription(SimpleSdpObserver(), sdp)
                    signal(id, JSONObject().put("type", "offer").put("sdp", sdp.description))
                }
            }
        }, constraints)
    }

    private fun onSignal(from: String, data: JSONObject) {
        when (data.getString("type")) {
            "offer" -> {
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
                }, SessionDescription(SessionDescription.Type.OFFER, data.getString("sdp")))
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
        val pc = f.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate == null) return
                main.post {
                    if (!ended) signal(
                        id,
                        JSONObject().put("type", "ice")
                            .put("sdpMid", candidate.sdpMid)
                            .put("sdpMLineIndex", candidate.sdpMLineIndex)
                            .put("candidate", candidate.sdp)
                    )
                }
            }

            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                main.post {
                    val p = peers[id] ?: return@post
                    if (ended) return@post
                    val track = receiver?.track() as? VideoTrack ?: return@post
                    p.track = track
                    track.addSink(p.view)
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                main.post { if (!ended) onIceState(id, state) }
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
        view.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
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
        val p = Peer(pc, view, tile)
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
        main.removeCallbacks(clock)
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
