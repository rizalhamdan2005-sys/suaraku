package com.suaraku.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Selama aplikasi terbuka, lapor "online" ke server dan ambil daftar anggota. */
object Presence {
    data class Member(val name: String, val online: Boolean, val me: Boolean)

    @Volatile var members: List<Member> = emptyList()
    @Volatile var available = false
    /** true kalau akun ini developer (boleh menghapus anggota). */
    @Volatile var dev = false

    private val main = Handler(Looper.getMainLooper())
    private var screens = 0
    val visible get() = screens > 0
    // satu antrean, supaya kabar "offline" tidak disalip laporan "online" yang lebih lama
    private val queue = java.util.concurrent.Executors.newSingleThreadExecutor()
    private lateinit var app: Context

    private val beat = object : Runnable {
        override fun run() {
            send()
            main.postDelayed(this, 10000)
        }
    }

    fun start(application: Application) {
        app = application
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (screens++ == 0) main.post(beat)
                // sudah keluar atau dikeluarkan: halaman lain tidak boleh dibuka
                if (Account.token(activity).isEmpty() && activity !is MainActivity && activity !is UpdateActivity) {
                    Account.openLogin(activity)
                }
            }

            override fun onActivityStopped(activity: Activity) {
                if (--screens == 0) {
                    main.removeCallbacks(beat)
                    available = false
                    if (!activity.isChangingConfigurations) send(offline = true)
                }
            }

            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    fun send(offline: Boolean = false) {
        val name = app.getSharedPreferences("suaraku", Context.MODE_PRIVATE).getString("name", "").orEmpty()
        val token = Account.token(app)
        if (name.isEmpty() || token.isEmpty()) return
        val body = JSONObject().put("id", ChatStore.myId(app)).put("name", name).put("token", token).put("offline", offline).toString()
        queue.execute {
            try {
                val c = URL("https://suaraku-beta.vercel.app/online").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 10000
                c.readTimeout = 10000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
                if (c.responseCode == 401) {
                    main.post {
                        val now = app.getSharedPreferences("suaraku", Context.MODE_PRIVATE).getString("name", "")
                        if (Account.token(app) == token && now == name) Account.expired(app)
                    }
                    return@execute
                }
                val reply = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                // abaikan jawaban untuk sesi lama (sudah keluar lalu masuk lagi)
                if (Account.token(app) != token) return@execute
                if (reply.optBoolean("kicked")) {
                    main.post { if (Account.token(app) == token) Account.kickedOut(app) }
                    return@execute
                }
                val list = reply.getJSONArray("members")
                members = List(list.length()) {
                    val m = list.getJSONObject(it)
                    Member(m.getString("name"), m.getBoolean("online"), m.getBoolean("me"))
                }
                dev = reply.optBoolean("dev")
                available = !offline
            } catch (_: Exception) {
                // server belum mendukung atau tidak ada internet
                available = false
            }
        }
    }
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Presence.start(this)
    }
}
