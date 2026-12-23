package com.suaraku.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Service latar depan: inilah yang membuat suara tetap jalan saat kamu pindah ke game,
 * membuka aplikasi lain, atau mematikan layar. Selama notifikasi "SuaraKu" ada, suara hidup.
 */
class VoiceService : Service() {

    companion object {
        const val ACTION_START = "com.suaraku.app.START"
        const val ACTION_STOP = "com.suaraku.app.STOP"
        const val ACTION_MUTE = "com.suaraku.app.MUTE"
        const val ACTION_BUBBLE = "com.suaraku.app.BUBBLE"
        const val EXTRA_SERVER = "server"
        const val EXTRA_ROOM = "room"
        const val EXTRA_NAME = "name"

        private const val CHANNEL_ID = "suaraku_voice"
        private const val NOTIF_ID = 42

        @Volatile
        var chatVisible = false

        @Volatile
        var session: VoiceSession? = null

        @Volatile
        var listener: (() -> Unit)? = null

        /** Status terakhir setelah sesi berakhir (mis. pesan galat), supaya tetap terlihat di layar. */
        @Volatile
        var lastStatus: String? = null
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                goForeground(getString(R.string.app_name), "Menghubungkan…")
                if (session?.active == true) return START_NOT_STICKY
                beginSession(intent)
            }

            ACTION_MUTE -> {
                session?.toggleMute()
            }

            ACTION_BUBBLE -> session?.toggleBubble()

            ACTION_STOP -> shutdown()

            else -> {
                // Dipanggil tanpa perintah yang jelas: jangan biarkan service menggantung.
                goForeground(getString(R.string.app_name), "Menutup…")
                shutdown()
            }
        }
        return START_NOT_STICKY
    }

    private fun beginSession(intent: Intent) {
        val server = intent.getStringExtra(EXTRA_SERVER).orEmpty()
        val room = intent.getStringExtra(EXTRA_ROOM).orEmpty()
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty()

        lastStatus = null
        acquireLocks()
        configureAudio()

        val s = VoiceSession(
            appContext = applicationContext,
            onChange = {
                updateNotification()
                listener?.invoke()
            },
            onEnded = { shutdown() }
        )
        session = s
        s.start(server, room, name)
    }

    private fun shutdown() {
        session?.stop()
        session?.let { lastStatus = it.status }
        session = null
        releaseLocks()
        resetAudio()
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        stopSelf()
        listener?.invoke()
    }

    override fun onDestroy() {
        session?.stop()
        session = null
        releaseLocks()
        resetAudio()
        listener?.invoke()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- audio & kunci daya

    private fun configureAudio() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        // Pakai speaker HP kecuali ada headset/earphone yang tersambung.
        am.isSpeakerphoneOn = !hasHeadset(am)
    }

    private fun resetAudio() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.isSpeakerphoneOn = false
        am.mode = AudioManager.MODE_NORMAL
    }

    private fun hasHeadset(am: AudioManager): Boolean {
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            when (it.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
                else -> false
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SuaraKu:voice").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L) // batas aman 6 jam
            }
        }
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SuaraKu:wifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
    }

    // ---------------------------------------------------------------- notifikasi

    private fun goForeground(title: String, text: String) {
        val notification = buildNotification(title, text)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun updateNotification() {
        val s = session ?: return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(getString(R.string.app_name), s.status))
    }

    @Suppress("DEPRECATION")
    private fun buildNotification(title: String, text: String): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder: Notification.Builder
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Suara aktif", NotificationManager.IMPORTANCE_LOW)
            )
            builder = Notification.Builder(this, CHANNEL_ID)
        } else {
            builder = Notification.Builder(this)
        }

        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val muteIntent = PendingIntent.getService(
            this, 1, Intent(this, VoiceService::class.java).setAction(ACTION_MUTE), flags
        )
        val stopIntent = PendingIntent.getService(
            this, 2, Intent(this, VoiceService::class.java).setAction(ACTION_STOP), flags
        )
        val muteLabel = if (session?.muted == true) "Nyalakan mic" else "Mute"

        val bubbleIntent = PendingIntent.getService(
            this, 3, Intent(this, VoiceService::class.java).setAction(ACTION_BUBBLE), flags
        )
        val bubbleLabel = if (session?.bubbleVisible == true) "Sembunyikan tombol" else "Tampilkan tombol"

        return builder
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_lock_silent_mode, muteLabel, muteIntent)
            .addAction(android.R.drawable.ic_menu_view, bubbleLabel, bubbleIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Keluar", stopIntent)
            .build()
    }
}
