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
            FirebaseMessaging.getInstance().subscribeToTopic("grup_g2")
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
            messaging.unsubscribeFromTopic("grup_g2")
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
    /** Grup yang sedang dibuka; kosong = Royal Squad. */
    @Volatile var openGroup = ""

    private fun prefs(context: Context) =
        context.getSharedPreferences("chatgrup", Context.MODE_PRIVATE)

    @Synchronized
    fun myId(context: Context): String {
        val p = prefs(context)
        return p.getString("id", null) ?: UUID.randomUUID().toString()
            .also { p.edit().putString("id", it).apply() }
    }

    @Synchronized
    fun all(context: Context, group: String = ""): List<JSONObject> {
        val array = JSONArray(read(context, group))
        return List(array.length()) { array.getJSONObject(it) }
    }

    /** Tiap akun punya riwayat sendiri di HP ini. */
    private fun keyOf(name: String) = "log_" + name.lowercase()

    private fun key(context: Context) = keyOf(
        context.getSharedPreferences("suaraku", Context.MODE_PRIVATE).getString("name", "").orEmpty()
    )

    @Synchronized
    private fun read(context: Context, group: String): String {
        val p = prefs(context)
        if (group.isNotEmpty()) return p.getString(key(context) + "#" + group, null) ?: "[]"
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
    fun save(context: Context, messages: List<JSONObject>, group: String = "") {
        val key = if (group.isEmpty()) key(context) else key(context) + "#" + group
        prefs(context).edit().putString(key, JSONArray(messages).toString()).apply()
    }

    /** Ganti username: riwayat ikut pindah. */
    @Synchronized
    fun rename(context: Context, from: String, to: String) {
        val p = prefs(context)
        if (keyOf(from) == keyOf(to)) return
        val edit = p.edit()
        for ((key, value) in p.all) {
            if (key != keyOf(from) && !key.startsWith(keyOf(from) + "#")) continue
            edit.putString(keyOf(to) + key.removePrefix(keyOf(from)), value as? String).remove(key)
        }
        edit.apply()
    }

    @Synchronized
    fun add(context: Context, message: JSONObject, group: String = "") {
        save(context, (all(context, group) + message).takeLast(200), group)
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
        if (message.data["kind"] == "cancel") {
            val room = message.data["cancelRoom"] ?: return
            val name = message.data["name"] ?: return
            val video = message.data["video"] == "1"
            Handler(Looper.getMainLooper()).post { IncomingCall.cancelFrom(this, room, name, video) }
            return
        }
        if (message.data["kind"] == "chat" || message.data["kind"] == "gchat") {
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
        val group = if (data["kind"] == "gchat") data["group"].orEmpty() else ""
        val groupName = data["groupName"].orEmpty()
        val message = JSONObject()
            .put("name", name)
            .put("text", text)
            .put("sender", sender)
            .put("time", data["time"]?.toLongOrNull() ?: System.currentTimeMillis())
        data["voice"]?.let { message.put("voice", it).put("sec", data["sec"]?.toIntOrNull() ?: 1) }
        ChatStore.add(this, message, group)
        if (sender == ChatStore.myId(this) || (ChatStore.visible && ChatStore.openGroup == group)) return
        val open = Intent(this, GrupActivity::class.java).putExtra("group", group).putExtra("groupName", groupName)
        show(
            "chat", "Chat grup", if (group.isEmpty()) 1 else group.hashCode(), open,
            "✦ " + if (group.isEmpty()) "Royal Squad" else groupName, "$name: $text"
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
