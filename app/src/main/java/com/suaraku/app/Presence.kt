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

    private val main = Handler(Looper.getMainLooper())
    private var screens = 0
    private lateinit var app: Context

    private val beat = object : Runnable {
        override fun run() {
            send()
            main.postDelayed(this, 15000)
        }
    }

    fun start(application: Application) {
        app = application
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (screens++ == 0) main.post(beat)
            }

            override fun onActivityStopped(activity: Activity) {
                if (--screens == 0) {
                    main.removeCallbacks(beat)
                    available = false
                }
            }

            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private fun send() {
        val name = app.getSharedPreferences("suaraku", Context.MODE_PRIVATE).getString("name", "").orEmpty()
        if (name.isEmpty()) return
        val body = JSONObject().put("id", ChatStore.myId(app)).put("name", name).toString()
        Thread {
            try {
                val c = URL("https://suaraku-beta.vercel.app/online").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 10000
                c.readTimeout = 10000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
                val list = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getJSONArray("members")
                members = List(list.length()) {
                    val m = list.getJSONObject(it)
                    Member(m.getString("name"), m.getBoolean("online"), m.getBoolean("me"))
                }
                available = true
            } catch (_: Exception) {
                // server belum mendukung atau tidak ada internet
                available = false
            }
        }.start()
    }
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Presence.start(this)
    }
}
