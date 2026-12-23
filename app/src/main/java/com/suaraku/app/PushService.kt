package com.suaraku.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Berlangganan notifikasi untuk room favorit. */
object Push {
    /** Harus sama persis dengan fungsi topic() di server.js. */
    private fun topic(room: String) =
        "room_" + room.trim().lowercase().take(40).replace(Regex("[^a-z0-9_-]"), "_")

    fun sync(context: Context, rooms: Set<String>) {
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

/** Menerima pesan "teman masuk room" dari server lewat Firebase. */
class PushService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        // sedang di room atau video call: tidak perlu diajak
        if (VoiceService.session?.active == true || VideoActivity.running) return
        val room = message.data["room"] ?: return
        val name = message.data["name"] ?: "Teman"
        val video = message.data["kind"] == "video"

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel("ajakan", "Ajakan mabar", NotificationManager.IMPORTANCE_HIGH)
            )
            Notification.Builder(this, "ajakan")
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setDefaults(Notification.DEFAULT_ALL)
                .setPriority(Notification.PRIORITY_HIGH)
        }
        val open = PendingIntent.getActivity(
            this, room.hashCode(),
            Intent(this, MainActivity::class.java)
                .putExtra("room", room)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        manager.notify(
            "ajakan", room.hashCode(),
            builder
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("🎮 $name lagi di room $room")
                .setContentText(if (video) "Video call sudah mulai, ayo gabung!" else "Ayo mabar!")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }
}
