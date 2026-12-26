package com.suaraku.app

import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

/** Panggilan masuk: notifikasi yang berdering terus dengan tombol Angkat dan Tolak. */
object IncomingCall {
    private const val CHANNEL = "panggilan"
    private const val ID = 7

    /** Tutup layar panggilan yang sedang terbuka. */
    var closeScreen: (() -> Unit)? = null

    private fun manager(context: Context) =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun show(context: Context, room: String, name: String, video: Boolean, timeLeft: Long) {
        val manager = manager(context)
        prefs(context).edit().putString("ringing", key(room, name, video)).apply()
        val sound = Uri.parse("android.resource://${context.packageName}/raw/dering")
        val audio = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val vibrate = longArrayOf(0, 600, 800)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "Panggilan masuk", NotificationManager.IMPORTANCE_HIGH)
            channel.setSound(sound, audio)
            channel.vibrationPattern = vibrate
            manager.createNotificationChannel(channel)
            Notification.Builder(context, CHANNEL).setTimeoutAfter(timeLeft)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
                .setSound(sound, audio)
                .setVibrate(vibrate)
                .setPriority(Notification.PRIORITY_MAX)
        }

        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        fun screen(request: Int, answer: Boolean) = PendingIntent.getActivity(
            context, request,
            Intent(context, IncomingCallActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("room", room).putExtra("name", name).putExtra("video", video)
                .putExtra("answer", answer).putExtra("until", System.currentTimeMillis() + timeLeft),
            flags
        )
        val reject = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, RejectCall::class.java).putExtra("room", room).putExtra("video", video),
            flags
        )
        val open = screen(1, false)

        @Suppress("DEPRECATION")
        val notification = builder
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("$name memanggil")
            .setContentText(if (video) "Video call · room $room" else "Panggilan suara · room $room")
            .setCategory(Notification.CATEGORY_CALL)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .addAction(android.R.drawable.ic_menu_call, "Angkat", screen(2, true))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Tolak", reject)
            .build()
        // ulangi nada sampai dijawab, ditolak, atau waktunya habis
        notification.flags = notification.flags or Notification.FLAG_INSISTENT
        manager.notify(ID, notification)
        if (Build.VERSION.SDK_INT < 26) {
            Handler(Looper.getMainLooper()).postDelayed({ manager.cancel(ID) }, timeLeft)
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("suaraku", Context.MODE_PRIVATE)

    private fun key(room: String, name: String, video: Boolean) = "$room|${name.lowercase()}|$video"

    /** Penelepon membatalkan: tutup hanya kalau itu panggilan yang sedang berdering. */
    fun cancelFrom(context: Context, room: String, name: String, video: Boolean) {
        if (prefs(context).getString("ringing", "") == key(room, name, video)) cancel(context)
    }

    /** Tolak: matikan dering lalu kabari penelepon. */
    fun reject(context: Context, room: String, video: Boolean, done: () -> Unit = {}) {
        cancel(context)
        val message = JSONObject()
            .put("type", "reject")
            .put("room", if (video) "video-$room" else room)
            .put("name", prefs(context).getString("name", "").orEmpty())
            .toString()
        val main = Handler(Looper.getMainLooper())
        var finished = false
        val finish = Runnable {
            if (!finished) {
                finished = true
                done()
            }
        }
        val client = OkHttpClient()
        val socket = client.newWebSocket(
            Request.Builder().url("wss://suaraku-beta.vercel.app").build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(message)
                    webSocket.close(1000, "bye")
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    main.post(finish)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    main.post(finish)
                }
            }
        )
        main.postDelayed({
            if (!finished) socket.cancel()
            finish.run()
        }, 6000)
    }

    fun cancel(context: Context) {
        prefs(context).edit().remove("ringing").apply()
        manager(context).cancel(ID)
        closeScreen?.invoke()
    }
}

class RejectCall : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        IncomingCall.reject(
            context.applicationContext,
            intent.getStringExtra("room").orEmpty(),
            intent.getBooleanExtra("video", false)
        ) { pending.finish() }
    }
}

/** Layar panggilan masuk, juga muncul di atas layar kunci. */
class IncomingCallActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val expire = Runnable { finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle()
    }

    override fun onDestroy() {
        main.removeCallbacks(expire)
        IncomingCall.closeScreen = null
        super.onDestroy()
    }

    private fun handle() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        main.removeCallbacks(expire)
        val left = intent.getLongExtra("until", 0L) - System.currentTimeMillis()
        if (left <= 0) {
            finish()
            return
        }
        IncomingCall.closeScreen = { finish() }
        main.postDelayed(expire, left)
        if (intent.getBooleanExtra("answer", false)) answer() else draw()
    }

    private fun draw() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun label(value: String, size: Float, color: String) = TextView(this).apply {
            text = value
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(color))
        }
        fun button(value: String, color: String, action: () -> Unit) = label(value, 17f, "#FFFFFF").apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor(color))
                cornerRadius = dp(32).toFloat()
            }
            setOnClickListener { action() }
        }
        val video = intent.getBooleanExtra("video", false)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(48), dp(28), dp(48))
            setBackgroundColor(Color.parseColor("#150C2E"))
        }
        root.addView(label(if (video) "📹" else "🎧", 56f, "#FFFFFF"))
        root.addView(label(intent.getStringExtra("name").orEmpty(), 28f, "#FFE9A3"))
        root.addView(label(if (video) "Video call masuk" else "Panggilan suara masuk", 15f, "#BFB3D9"))
        val row = LinearLayout(this)
        row.addView(button("Tolak", "#C0392B") {
            IncomingCall.reject(
                applicationContext,
                intent.getStringExtra("room").orEmpty(),
                intent.getBooleanExtra("video", false)
            )
        },
            LinearLayout.LayoutParams(0, dp(64), 1f).apply { marginEnd = dp(12) })
        row.addView(button("Angkat", "#1E8E5A") { answer() },
            LinearLayout.LayoutParams(0, dp(64), 1f).apply { marginStart = dp(12) })
        root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(96) })
        setContentView(root)
    }

    private fun answer() {
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("room", intent.getStringExtra("room"))
            .putExtra("video", intent.getBooleanExtra("video", false))
            .putExtra("answer", true)
        fun go() {
            startActivity(open)
            IncomingCall.cancel(this)
            finish()
        }
        val guard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (Build.VERSION.SDK_INT >= 26 && guard.isKeyguardLocked) {
            guard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = go()
            })
        } else {
            go()
        }
    }
}
