package com.suaraku.app

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Akun di server: masuk, daftar, dan simpan room favorit + daftar game. Sandi tidak disimpan di HP. */
object Account {
    private val KEYS = listOf("favorites", "games", "hiddenGames")
    private val main = Handler(Looper.getMainLooper())

    private fun prefs(context: Context) = context.getSharedPreferences("suaraku", Context.MODE_PRIVATE)

    fun token(context: Context) = prefs(context).getString("token", "").orEmpty()

    fun data(context: Context) = JSONObject().apply {
        for (key in KEYS) {
            put(key, JSONArray(prefs(context).getStringSet(key, emptySet()).orEmpty().sorted()))
        }
    }

    /** Kirim permintaan; [done] dipanggil di layar utama dengan kode HTTP (0 = tidak tersambung). */
    fun call(body: JSONObject, done: (Int, JSONObject) -> Unit) {
        Thread {
            var code = 0
            var reply = JSONObject()
            try {
                val c = URL("https://suaraku-beta.vercel.app/account").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 10000
                c.readTimeout = 20000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                code = c.responseCode
                val stream = if (code < 400) c.inputStream else c.errorStream
                reply = JSONObject(stream.bufferedReader().use { it.readText() })
            } catch (_: Exception) {
                // server lama atau tidak ada internet
                if (code == 200) code = 0
            }
            main.post { done(code, reply) }
        }.start()
    }

    /** Keluar akun atas kemauan sendiri. */
    fun logout(context: Context) {
        val app = context.applicationContext
        val token = token(app)
        if (token.isEmpty()) return
        val name = prefs(app).getString("name", "").orEmpty()
        Presence.send(offline = true)
        call(JSONObject().put("action", "logout").put("name", name).put("token", token)) { _, _ -> }
        endSession(app)
        openLogin(app)
    }

    /** Dikeluarkan developer: tutup room dan video call, lalu wajib masuk lagi. */
    fun kickedOut(context: Context) {
        val app = context.applicationContext
        if (token(app).isEmpty()) return
        prefs(app).edit().putBoolean("kicked", true).apply()
        endSession(app)
        // dari belakang, Android tidak mengizinkan membuka layar; layar masuk muncul saat aplikasi dibuka
        if (Presence.visible) openLogin(app)
    }

    /** true selama ganti username, supaya 401 sesaat tidak dianggap sesi habis. */
    @Volatile var renaming = false

    /** Token ditolak server: keluar dan minta masuk lagi. */
    fun expired(context: Context) {
        val app = context.applicationContext
        if (renaming || token(app).isEmpty()) return
        prefs(app).edit().putBoolean("expired", true).apply()
        endSession(app)
        if (Presence.visible) openLogin(app)
    }

    private fun endSession(app: Context) {
        prefs(app).edit().remove("token").remove("synced").apply()
        Presence.members = emptyList()
        Presence.available = false
        Presence.dev = false
        if (VoiceService.session?.active == true) {
            try {
                app.startService(Intent(app, VoiceService::class.java).setAction(VoiceService.ACTION_STOP))
            } catch (_: Exception) {
            }
        }
        VideoActivity.close?.invoke()
        Push.leave(app)
    }

    fun openLogin(context: Context) {
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
    }

    /** Simpan akun ke HP dan gabungkan data dari server dengan data di HP. */
    fun signedIn(context: Context, reply: JSONObject) {
        val p = prefs(context)
        // akun berbeda di HP yang sama: jangan perlihatkan chat akun sebelumnya
        val previous = p.getString("name", "").orEmpty()
        if (previous.isNotEmpty() && !previous.equals(reply.getString("name"), ignoreCase = true)) {
            ChatStore.clear(context)
        }
        val edit = p.edit()
            .putString("name", reply.getString("name"))
            .putString("token", reply.getString("token"))
            .remove("synced")
        val data = reply.getJSONObject("data")
        for (key in KEYS) {
            val saved = data.getJSONArray(key)
            val merged = HashSet(p.getStringSet(key, emptySet()).orEmpty())
            for (i in 0 until saved.length()) merged.add(saved.getString(i))
            edit.putStringSet(key, merged)
        }
        edit.apply()
        sync(context)
    }

    /** Unggah data kalau ada yang berubah sejak terakhir berhasil disimpan. */
    fun sync(context: Context) {
        val app = context.applicationContext
        val token = token(app)
        if (token.isEmpty()) return
        val data = data(app)
        if (data.toString() == prefs(app).getString("synced", null)) return
        val body = JSONObject()
            .put("action", "save")
            .put("name", prefs(app).getString("name", ""))
            .put("token", token)
            .put("data", data)
        call(body) { code, _ ->
            if (code == 200) prefs(app).edit().putString("synced", data.toString()).apply()
            if (code == 401 && token(app) == token) expired(app)
        }
    }
}
