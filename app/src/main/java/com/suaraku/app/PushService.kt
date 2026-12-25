package com.suaraku.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Berlangganan notifikasi untuk room favorit dan grup chat. */
object Push {
    /** Harus sama persis dengan fungsi topic() di server.js. */
    private fun topic(room: String) =
        "room_" + room.trim().lowercase().take(40).replace(Regex("[^a-z0-9_-]"), "_")

    fun joinGroup() {
        try {
            FirebaseMessaging.getInstance().subscribeToTopic("grup_global")
        } catch (_: Exception) {
        }
    }

    /** Berhenti menerima chat dan ajakan setelah keluar akun. */
    fun leave(context: Context) {
        try {
            val prefs = context.getSharedPreferences("suaraku", Context.MODE_PRIVATE)
            val messaging = FirebaseMessaging.getInstance()
            for (t in prefs.getStringSet("topics", emptySet()).orEmpty()) messaging.unsubscribeFromTopic(t)
            messaging.unsubscribeFromTopic("grup_global")
            prefs.edit().remove("topics").apply()
        } catch (_: Exception) {
        }
    }

    fun sync(context: Context, rooms: Set<String>) {
        joinGroup()
        try {
            val prefs = context.getSharedPreferences("suaraku", Context.MODE_PRIVATE)
            val old = prefs.getStringSet("topics", emptySet()) ?: emptySet()
            val wanted = rooms.map { topic(it) }.toSet()
            val messaging = FirebaseMessaging.getInstance()
            for (t in old - wanted) messaging.unsubscribeFromTopic(t)
            // diulang tiap kali, supaya yang sempat gagal (tidak ada internet) ikut terdaftar
            for (t in wanted) messaging.subscribeToTopic(t)
            prefs.edit().putStringSet("topics", HashSet(wanted)).apply()
        } catch (_: Exception) {
            // notifikasi gagal tidak boleh mengganggu aplikasi
        }
    }
}

/** Penyimpanan chat grup di HP (200 pesan terakhir). */
object ChatStore {
    @Volatile var visible = false

    private fun prefs(context: Context) =
        context.getSharedPreferences("chatgrup", Context.MODE_PRIVATE)

    @Synchronized
    fun myId(context: Context): String {
        val p = prefs(context)
        return p.getString("id", null) ?: UUID.randomUUID().toString()
            .also { p.edit().putString("id", it).apply() }
    }

    @Synchronized
    fun all(context: Context): List<JSONObject> {
        val array = JSONArray(read(context))
        return List(array.length()) { array.getJSONObject(it) }
    }

    /** Tiap akun punya riwayat sendiri di HP ini. */
    private fun keyOf(name: String) = "log_" + name.lowercase()

    private fun key(context: Context) = keyOf(
        context.getSharedPreferences("suaraku", Context.MODE_PRIVATE).getString("name", "").orEmpty()
    )

    @Synchronized
    private fun read(context: Context): String {
        val p = prefs(context)
        val key = key(context)
        // riwayat dari versi lama dipindahkan ke akun yang sedang masuk
        val old = p.getString("log", null)
        if (old != null) {
            val edit = p.edit().remove("log")
            if (!p.contains(key)) edit.putString(key, old)
            edit.apply()
        }
        return p.getString(key, null) ?: "[]"
    }

    @Synchronized
    fun save(context: Context, messages: List<JSONObject>) {
        prefs(context).edit().putString(key(context), JSONArray(messages).toString()).apply()
    }

    /** Ganti username: riwayat ikut pindah. */
    @Synchronized
    fun rename(context: Context, from: String, to: String) {
        val p = prefs(context)
        if (keyOf(from) == keyOf(to)) return
        val log = p.getString(keyOf(from), null) ?: return
        p.edit().putString(keyOf(to), log).remove(keyOf(from)).apply()
    }

    @Synchronized
    fun add(context: Context, message: JSONObject) {
        save(context, (all(context) + message).takeLast(200))
    }
}

/** Menerima chat grup dan ajakan mabar lewat Firebase. */
class PushService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        if (Account.token(this).isEmpty()) return
        if (message.data["kind"] == "kick") {
            val name = getSharedPreferences("suaraku", MODE_PRIVATE).getString("name", "").orEmpty()
            if (name.equals(message.data["target"], ignoreCase = true)) {
                Handler(Looper.getMainLooper()).post { Account.kickedOut(this) }
            }
            return
        }
        if (message.data["kind"] == "chat") {
            onChat(message.data)
            return
        }
        // sedang di room atau video call: tidak perlu diajak
        if (VoiceService.session?.active == true || VideoActivity.running) return
        val room = message.data["room"] ?: return
        val name = message.data["name"] ?: "Teman"
        val video = message.data["kind"] == "video"
        if (message.data["ring"] == "1") {
            val mine = getSharedPreferences("suaraku", MODE_PRIVATE).getString("name", "").orEmpty()
            val sent = message.data["time"]?.toLongOrNull() ?: System.currentTimeMillis()
            val left = (Sound.NO_ANSWER_MS - (System.currentTimeMillis() - sent)).coerceAtMost(Sound.NO_ANSWER_MS)
            if (!name.equals(mine, ignoreCase = true) && left > 3000) {
                IncomingCall.show(this, room, name, video, left)
            }
            return
        }
        val intent = Intent(this, MainActivity::class.java).putExtra("room", room).putExtra("video", video)
        show(
            "ajakan", "Ajakan mabar", room.hashCode(), intent,
            "🎮 $name lagi di room $room",
            if (video) "Video call sudah mulai, ayo gabung!" else "Ayo mabar!"
        )
    }

    private fun onChat(data: Map<String, String>) {
        val name = data["name"] ?: "Teman"
        val text = data["text"] ?: return
        val sender = data["sender"] ?: ""
        ChatStore.add(
            this,
            JSONObject()
                .put("name", name)
                .put("text", text)
                .put("sender", sender)
                .put("time", data["time"]?.toLongOrNull() ?: System.currentTimeMillis())
        )
        if (sender == ChatStore.myId(this) || ChatStore.visible) return
        show(
            "chat", "Chat grup", 1, Intent(this, GrupActivity::class.java),
            "✦ Royal Squad", "$name: $text"
        )
    }

    private fun show(
        channel: String, channelName: String, id: Int, intent: Intent,
        title: String, text: String
    ) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_HIGH)
            )
            Notification.Builder(this, channel)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setDefaults(Notification.DEFAULT_ALL)
                .setPriority(Notification.PRIORITY_HIGH)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(
            this, id, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        manager.cancel(channel, id)
        manager.notify(
            channel, id,
            builder
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }
}
