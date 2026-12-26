package com.suaraku.app

import android.app.Activity
import android.app.DownloadManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Environment
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Cek versi baru di repo suaraku-apk, unduh lewat DownloadManager Android, lalu pasang. */
object Updater {
    private const val LATEST =
        "https://api.github.com/repos/rizalhamdan2005-sys/suaraku-apk/releases/latest"

    enum class State { DOWNLOADING, READY, INSTALLING, FAILED }

    @Volatile var state = State.DOWNLOADING
    @Volatile var percent = 0
    @Volatile var error = ""

    @Volatile private var checking = false
    @Volatile var testing = false
    @Volatile var waiting = false
    private var url = ""
    private var version = 0

    private fun manager(context: Context) =
        context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    private fun saved(context: Context) = context.getSharedPreferences("update", Context.MODE_PRIVATE)

    private fun folder(context: Context) = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)

    /** Hapus APK update yang sudah terpasang dan foto/VN chat yang lebih dari 3 hari. */
    private fun cleanCache(context: Context) {
        try {
            @Suppress("DEPRECATION")
            val current = context.packageManager.getPackageInfo(context.packageName, 0).versionCode
            // di build tes, unduhan percobaan jangan dihapus
            if (!context.resources.getBoolean(R.bool.tes_update)) {
                val files = context.cacheDir.listFiles().orEmpty().toList() +
                    folder(context)?.listFiles().orEmpty().toList()
                files.forEach {
                    val v = Regex("update-(\\d+)\\.(apk|part)").matchEntire(it.name)
                        ?.groupValues?.get(1)?.toIntOrNull()
                    if (v != null && v <= current) it.delete()
                }
            }
            val limit = System.currentTimeMillis() - 3 * 24 * 60 * 60 * 1000L
            val old = File(context.cacheDir, "chat").listFiles().orEmpty().toList() +
                File(context.cacheDir, "vn").listFiles().orEmpty().toList()
            old.forEach {
                if (it.lastModified() < limit) it.delete()
            }
        } catch (_: Exception) {
        }
    }

    /** [force] hanya untuk tombol tes: unduh rilis terbaru walau versinya tidak lebih baru. */
    fun check(activity: Activity, force: Boolean = false) {
        cleanCache(activity)
        // jangan memotong obrolan atau video call yang sedang jalan
        if (checking || VideoActivity.running || VoiceService.session?.active == true) return
        checking = true
        Thread {
            try {
                val json = JSONObject(open(LATEST).inputStream.bufferedReader().use { it.readText() })
                val latest = json.getString("tag_name").removePrefix("v").toInt()
                val apk = json.getJSONArray("assets").getJSONObject(0).getString("browser_download_url")
                @Suppress("DEPRECATION")
                val current = activity.packageManager.getPackageInfo(activity.packageName, 0).versionCode
                if (force || latest > current) {
                    url = apk
                    version = latest
                    testing = force
                    activity.runOnUiThread {
                        if (!activity.isFinishing) {
                            activity.startActivity(
                                Intent(activity, UpdateActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                // tidak ada internet atau cek gagal: aplikasi tetap bisa dipakai
            } finally {
                checking = false
            }
        }.start()
    }

    private fun open(address: String) = (URL(address).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000
        readTimeout = 30000
    }

    private fun file(context: Context) = File(folder(context), "update-$version.apk")

    val pending get() = url.isNotEmpty()

    /** Selesai tes: lupakan supaya layar update bisa ditutup. */
    fun endTest() {
        url = ""
        testing = false
        state = State.DOWNLOADING
    }

    /** Mulai unduhan, atau sambung ke unduhan yang sudah berjalan di sistem. */
    fun download(context: Context) {
        if (url.isEmpty() || state == State.INSTALLING) return
        val app = context.applicationContext
        try {
            val prefs = saved(app)
            val id = prefs.getLong("id", -1L)
            if (id >= 0 && prefs.getInt("version", 0) == version && exists(app, id)) {
                poll(app)
                return
            }
            if (id >= 0) manager(app).remove(id)
            file(app).delete()
            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle("Update VOICE GLOBAL")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, "update-$version.apk")
            prefs.edit().putLong("id", manager(app).enqueue(request)).putInt("version", version).apply()
            percent = 0
            waiting = false
            state = State.DOWNLOADING
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
            state = State.FAILED
        }
    }

    private fun exists(context: Context, id: Long) =
        manager(context).query(DownloadManager.Query().setFilterById(id))?.use { it.moveToFirst() } == true

    /** Baca kemajuan unduhan dari sistem. */
    fun poll(context: Context) {
        if (state == State.INSTALLING) return
        val app = context.applicationContext
        val id = saved(app).getLong("id", -1L)
        manager(app).query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (!c.moveToFirst()) return
            fun number(column: String) = c.getLong(c.getColumnIndexOrThrow(column))
            val status = number(DownloadManager.COLUMN_STATUS).toInt()
            waiting = status == DownloadManager.STATUS_PAUSED
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    percent = 100
                    // kalau pemasangan sudah gagal, tetap tampilkan galatnya
                    if (state == State.DOWNLOADING) state = State.READY
                }
                DownloadManager.STATUS_FAILED -> {
                    error = "Unduhan gagal (kode ${number(DownloadManager.COLUMN_REASON)})"
                    state = State.FAILED
                }
                else -> {
                    val total = number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    val got = number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    percent = if (total > 0) (got * 100 / total).toInt() else 0
                    state = State.DOWNLOADING
                }
            }
        }
    }

    fun install(context: Context) {
        val app = context.applicationContext
        val apk = file(app)
        state = State.INSTALLING
        Thread {
            var session: PackageInstaller.Session? = null
            try {
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                // Android 12 ke atas: update aplikasi sendiri boleh tanpa konfirmasi
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                val id = installer.createSession(params)
                val s = installer.openSession(id)
                session = s
                apk.inputStream().use { input ->
                    s.openWrite("suaraku.apk", 0, apk.length()).use { out ->
                        input.copyTo(out)
                        s.fsync(out)
                    }
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val result = PendingIntent.getBroadcast(
                    app, id, Intent(app, InstallReceiver::class.java), flags
                )
                s.commit(result.intentSender)
                s.close()
            } catch (e: Exception) {
                session?.abandon()
                error = e.message ?: e.javaClass.simpleName
                state = State.FAILED
            }
        }.start()
    }

    fun retry(context: Context) {
        val app = context.applicationContext
        // file lama mungkin rusak: hapus, lalu unduh ulang dari awal
        val id = saved(app).getLong("id", -1L)
        if (id >= 0) manager(app).remove(id)
        saved(app).edit().clear().apply()
        file(app).delete()
        state = State.DOWNLOADING
        download(app)
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.state = Updater.State.READY
            else -> {
                Updater.error = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Kode $status"
                Updater.state = Updater.State.FAILED
            }
        }
    }
}
