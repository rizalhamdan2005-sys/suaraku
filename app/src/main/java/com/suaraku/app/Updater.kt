package com.suaraku.app

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** Cek versi baru di repo suaraku-apk, unduh (bisa lanjut kalau putus), lalu pasang. */
object Updater {
    private const val LATEST =
        "https://api.github.com/repos/rizalhamdan2005-sys/suaraku-apk/releases/latest"

    enum class State { DOWNLOADING, READY, INSTALLING, FAILED }

    @Volatile var state = State.DOWNLOADING
    @Volatile var percent = 0
    @Volatile var error = ""

    @Volatile private var checking = false
    @Volatile private var downloading = false
    private var url = ""
    private var version = 0

    /** Hapus APK update yang sudah terpasang dan foto/VN chat yang lebih dari 3 hari. */
    private fun cleanCache(context: Context) {
        try {
            @Suppress("DEPRECATION")
            val current = context.packageManager.getPackageInfo(context.packageName, 0).versionCode
            context.cacheDir.listFiles()?.forEach {
                val v = Regex("update-(\\d+)\\.(apk|part)").matchEntire(it.name)
                    ?.groupValues?.get(1)?.toIntOrNull()
                if (v != null && v <= current) it.delete()
            }
            val limit = System.currentTimeMillis() - 3 * 24 * 60 * 60 * 1000L
            File(context.cacheDir, "chat").listFiles()?.forEach {
                if (it.lastModified() < limit) it.delete()
            }
        } catch (_: Exception) {
        }
    }

    fun check(activity: Activity) {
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
                if (latest > current) {
                    url = apk
                    version = latest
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

    private fun file(context: Context) = File(context.cacheDir, "update-$version.apk")

    val pending get() = url.isNotEmpty()

    fun download(context: Context) {
        if (downloading || url.isEmpty()) return
        val app = context.applicationContext
        val done = file(app)
        if (done.exists()) {
            percent = 100
            if (state != State.INSTALLING && state != State.FAILED) state = State.READY
            return
        }
        downloading = true
        state = State.DOWNLOADING
        Thread {
            val part = File(app.cacheDir, "update-$version.part")
            var tries = 0
            while (true) {
                try {
                    fetch(part)
                    if (!part.renameTo(done)) throw Exception("Gagal menyimpan file")
                    percent = 100
                    state = State.READY
                    break
                } catch (e: Exception) {
                    if (++tries >= 5) {
                        error = e.message ?: e.javaClass.simpleName
                        state = State.FAILED
                        break
                    }
                    Thread.sleep(2000L * tries)
                }
            }
            downloading = false
        }.start()
    }

    private fun fetch(part: File) {
        val have = if (part.exists()) part.length() else 0L
        val c = open(url)
        if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
        val code = c.responseCode
        if (code != 200 && code != 206) {
            if (code == 416) part.delete()
            throw Exception("Server menjawab $code")
        }
        val resumed = code == 206
        var got = if (resumed) have else 0L
        val total = got + c.contentLength.toLong()
        c.inputStream.use { input ->
            FileOutputStream(part, resumed).use { out ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    got += n
                    if (total > 0) percent = (got * 100 / total).toInt()
                }
            }
        }
        if (total > 0 && got < total) throw Exception("Unduhan terputus")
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
        state = State.DOWNLOADING
        // file lama mungkin rusak: hapus, lalu unduh ulang dari awal
        file(context.applicationContext).delete()
        download(context)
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
