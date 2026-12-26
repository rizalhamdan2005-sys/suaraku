package com.suaraku.app

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.util.Log

/** Catat penyebab crash, ditampilkan saat aplikasi dibuka lagi. Hanya di build tes. */
object CrashLog {
    private fun prefs(context: Context) = context.getSharedPreferences("crash", Context.MODE_PRIVATE)

    fun install(context: Context) {
        if (!context.resources.getBoolean(R.bool.tes_update)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // commit, bukan apply: proses segera mati
            prefs(context).edit().putString("trace", Log.getStackTraceString(error).take(4000)).commit()
            previous?.uncaughtException(thread, error)
        }
    }

    fun show(activity: Activity) {
        if (!activity.resources.getBoolean(R.bool.tes_update)) return
        val p = prefs(activity)
        var text = p.getString("trace", null)
        // crash di kode native tidak tertangkap di atas: tanya Android (11 ke atas)
        if (Build.VERSION.SDK_INT >= 30) {
            val manager = activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val last = manager.getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()
            if (last != null && last.timestamp > p.getLong("seen", 0L)) {
                p.edit().putLong("seen", last.timestamp).apply()
                if (text == null && (last.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                        last.reason == ApplicationExitInfo.REASON_ANR)
                ) {
                    text = "Alasan ${last.reason}: ${last.description}"
                }
            }
        }
        val report = text ?: return
        p.edit().remove("trace").apply()
        AlertDialog.Builder(activity, R.style.RedDialog)
            .setTitle("Penyebab crash terakhir")
            .setMessage(report)
            .setPositiveButton("Salin") { _, _ ->
                val board = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                board.setPrimaryClip(ClipData.newPlainText("crash", report))
            }
            .setNegativeButton("Tutup", null)
            .show()
    }
}
