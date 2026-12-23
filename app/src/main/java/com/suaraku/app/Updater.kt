package com.suaraku.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Cek versi baru di repo suaraku-apk, lalu unduh dan pasang dari dalam aplikasi. */
object Updater {
    private const val LATEST =
        "https://api.github.com/repos/rizalhamdan2005-sys/suaraku-apk/releases/latest"

    private var dialog: AlertDialog? = null
    @Volatile private var busy = false

    fun check(activity: Activity) {
        if (busy || dialog?.isShowing == true) return
        busy = true
        Thread {
            try {
                val json = JSONObject(open(LATEST).inputStream.bufferedReader().use { it.readText() })
                val latest = json.getString("tag_name").removePrefix("v").toInt()
                val apk = json.getJSONArray("assets").getJSONObject(0).getString("browser_download_url")
                @Suppress("DEPRECATION")
                val current = activity.packageManager.getPackageInfo(activity.packageName, 0).versionCode
                if (latest > current) activity.runOnUiThread { ask(activity, apk) }
            } catch (e: Exception) {
                // tidak ada internet atau belum ada rilis: diam saja
            } finally {
                busy = false
            }
        }.start()
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000
        readTimeout = 30000
    }

    private fun ask(activity: Activity, apk: String) {
        if (activity.isFinishing || activity.isDestroyed || dialog?.isShowing == true) return
        dialog = AlertDialog.Builder(activity)
            .setTitle("Ada versi baru")
            .setMessage("Ketuk Update untuk memasang.")
            .setPositiveButton("Update") { _, _ -> install(activity, apk) }
            .setNegativeButton("Nanti", null)
            .show()
    }

    private fun install(activity: Activity, apk: String) {
        // Sekali saja: Android minta izin "pasang aplikasi tidak dikenal"
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            toast(activity, "Aktifkan izinnya, lalu kembali ke aplikasi")
            activity.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.packageName)
                )
            )
            return
        }
        val app = activity.applicationContext
        toast(app, "Mengunduh update…")
        busy = true
        Thread {
            var session: PackageInstaller.Session? = null
            try {
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val id = installer.createSession(params)
                val s = installer.openSession(id)
                session = s
                open(apk).inputStream.use { input ->
                    s.openWrite("suaraku.apk", 0, -1).use { out ->
                        input.copyTo(out)
                        s.fsync(out)
                    }
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val result = PendingIntent.getBroadcast(
                    app, id, Intent(app, InstallReceiver::class.java), flags
                )
                s.commit(result.intentSender)
                s.close()
            } catch (e: Exception) {
                session?.abandon()
                activity.runOnUiThread { toast(app, "Gagal update, coba lagi") }
            } finally {
                busy = false
            }
        }.start()
    }

    fun toast(context: Context, message: String) =
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> Updater.toast(context, "Gagal memasang update")
        }
    }
}
