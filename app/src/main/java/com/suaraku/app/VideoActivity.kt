package com.suaraku.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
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

/** Video call berdua. Terpisah dari room suara, memakai server sinyal yang sama. */
class VideoActivity : Activity() {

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
    private var remoteTrack: VideoTrack? = null
    private var peer: PeerConnection? = null
    private var peerId: String? = null
    private var ws: WebSocket? = null

    private lateinit var remoteView: SurfaceViewRenderer
    private lateinit var localView: SurfaceViewRenderer
    private lateinit var statusText: TextView

    private var remoteReady = false
    private val pendingIce = mutableListOf<IceCandidate>()
    private var muted = false
    private var cameraOn = true
    private var ended = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        super.onDestroy()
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

            audioSource = f.createAudioSource(MediaConstraints())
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

        remoteView = SurfaceViewRenderer(this)
        remoteView.init(base.eglBaseContext, null)
        root.addView(remoteView, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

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
                val peers = m.getJSONArray("peers")
                if (peers.length() > 1) return close("Video call sudah penuh (maks 2 orang)")
                if (peers.length() == 0) {
                    statusText.text = "Menunggu teman…"
                    return
                }
                val id = peers.getJSONObject(0).getString("id")
                val pc = createPeer(id) ?: return
                pc.createOffer(object : SimpleSdpObserver() {
                    override fun onCreateSuccess(sdp: SessionDescription?) {
                        main.post {
                            if (ended || pc !== peer || sdp == null) return@post
                            pc.setLocalDescription(SimpleSdpObserver(), sdp)
                            signal(id, JSONObject().put("type", "offer").put("sdp", sdp.description))
                        }
                    }
                }, MediaConstraints())
            }

            "peer-left" -> if (m.getString("id") == peerId) {
                dropPeer()
                statusText.text = "Teman keluar. Menunggu…"
            }

            "signal" -> onSignal(m.getString("from"), m.getJSONObject("data"))

            "error" -> close(m.optString("message", "Kesalahan server"))
        }
    }

    private fun onSignal(from: String, data: JSONObject) {
        when (data.getString("type")) {
            "offer" -> {
                if (peerId != null && peerId != from) return
                val pc = peer ?: createPeer(from) ?: return
                pc.setRemoteDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        main.post {
                            if (ended || pc !== peer) return@post
                            flushIce()
                            pc.createAnswer(object : SimpleSdpObserver() {
                                override fun onCreateSuccess(sdp: SessionDescription?) {
                                    main.post {
                                        if (ended || pc !== peer || sdp == null) return@post
                                        pc.setLocalDescription(SimpleSdpObserver(), sdp)
                                        signal(from, JSONObject().put("type", "answer").put("sdp", sdp.description))
                                    }
                                }
                            }, MediaConstraints())
                        }
                    }
                }, SessionDescription(SessionDescription.Type.OFFER, data.getString("sdp")))
            }

            "answer" -> {
                if (from != peerId) return
                val pc = peer ?: return
                pc.setRemoteDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        main.post { if (!ended && pc === peer) flushIce() }
                    }
                }, SessionDescription(SessionDescription.Type.ANSWER, data.getString("sdp")))
            }

            "ice" -> {
                if (peerId != null && from != peerId) return
                val c = IceCandidate(
                    data.optString("sdpMid", ""),
                    data.getInt("sdpMLineIndex"),
                    data.getString("candidate")
                )
                if (remoteReady) peer?.addIceCandidate(c) else pendingIce.add(c)
            }
        }
    }

    private fun flushIce() {
        remoteReady = true
        pendingIce.forEach { peer?.addIceCandidate(it) }
        pendingIce.clear()
    }

    private fun createPeer(id: String): PeerConnection? {
        val f = factory ?: return null
        val servers = mutableListOf(PeerConnection.IceServer.builder(Config.STUN_URLS).createIceServer())
        if (Config.TURN_URL.isNotBlank()) {
            servers.add(
                PeerConnection.IceServer.builder(Config.TURN_URL)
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
                    if (ended || peerId != id) return@post
                    val track = receiver?.track() as? VideoTrack ?: return@post
                    remoteTrack = track
                    track.addSink(remoteView)
                    statusText.text = "Tersambung"
                }
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        }) ?: return null
        peerId = id
        peer = pc
        audioTrack?.let { pc.addTrack(it, listOf("video")) }
        videoTrack?.let { pc.addTrack(it, listOf("video")) }
        return pc
    }

    private fun signal(to: String, data: JSONObject) {
        ws?.send(JSONObject().put("type", "signal").put("to", to).put("data", data).toString())
    }

    private fun dropPeer() {
        remoteTrack?.removeSink(remoteView)
        remoteTrack = null
        peer?.dispose()
        peer = null
        peerId = null
        remoteReady = false
        pendingIce.clear()
        remoteView.clearImage()
    }

    private fun close(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun hangUp() {
        if (ended) return
        ended = true
        val started = factory != null
        ws?.close(1000, "bye")
        try {
            if (started) dropPeer()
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
                remoteView.release()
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
