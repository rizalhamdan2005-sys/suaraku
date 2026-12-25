package com.suaraku.app

import android.content.Context
import android.util.Base64
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import org.json.JSONObject

/**
 * Status online/offline real-time lewat Firebase Realtime Database.
 * Online = aplikasi terbuka, sedang di room suara, atau video call.
 * Semua fungsi dipanggil di layar utama.
 */
object Live {
    private const val URL = "https://voice-global-f2826-default-rtdb.asia-southeast1.firebasedatabase.app"

    private lateinit var app: Context
    private var changed: () -> Unit = {}
    private var ids: Set<String> = emptySet()
    private var connected = false
    private var asking = false
    private var askedAt = 0L
    private var listening = false
    private val device by lazy { ChatStore.myId(app) }

    private val db by lazy { FirebaseDatabase.getInstance(URL) }
    private val auth by lazy { FirebaseAuth.getInstance() }

    private fun prefs() = app.getSharedPreferences("suaraku", Context.MODE_PRIVATE)
    private fun name() = prefs().getString("name", "").orEmpty()

    /** Harus sama dengan uidOf() di server/account.js. */
    private fun uid(name: String) = "u" + Base64.encodeToString(
        name.lowercase().toByteArray(Charsets.UTF_8),
        Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
    )

    private fun signedIn() = auth.currentUser?.uid == uid(name())

    /** true kalau status real-time benar-benar jalan; kalau tidak, dipakai cara lama. */
    fun ready(context: Context) = ::app.isInitialized && connected && signedIn()

    fun online(name: String) = uid(name) in ids

    fun start(context: Context, onChange: () -> Unit) {
        app = context.applicationContext
        changed = onChange
        try {
            db.getReference(".info/connected").addValueEventListener(object : ValueEventListener {
                override fun onDataChange(s: DataSnapshot) {
                    connected = s.getValue(Boolean::class.java) == true
                    if (connected) {
                        publish()
                        changed()
                    }
                }
                override fun onCancelled(e: DatabaseError) {}
            })
        } catch (_: Exception) {
        }
    }

    private fun wanted() = Account.token(app).isNotEmpty() &&
        (Presence.visible || VoiceService.session?.active == true || VideoActivity.running)

    /** Sesuaikan status dengan keadaan sekarang. Aman dipanggil berkali-kali. */
    fun refresh() {
        if (!::app.isInitialized) return
        try {
            if (!wanted()) {
                if (signedIn()) mine().removeValue()
                // lepas sambungan supaya jatah sambungan bersamaan tidak habis
                db.goOffline()
                connected = false
                return
            }
            db.goOnline()
            if (signedIn()) {
                listen()
                publish()
            } else {
                signIn()
            }
        } catch (_: Exception) {
        }
    }

    private fun mine() = db.getReference("presence").child(uid(name())).child(device)

    private fun publish() {
        if (!signedIn() || !wanted()) return
        val ref = mine()
        // kalau HP mati atau sinyal hilang, server Firebase yang menghapus tanda online
        ref.onDisconnect().removeValue()
        ref.setValue(true)
    }

    private val listener = object : ValueEventListener {
        override fun onDataChange(s: DataSnapshot) {
            ids = s.children.mapNotNull { it.key }.toSet()
            changed()
        }
        override fun onCancelled(e: DatabaseError) {
            listening = false
        }
    }

    private fun listen() {
        if (listening) return
        listening = true
        db.getReference("presence").addValueEventListener(listener)
    }

    private fun signIn() {
        val now = System.currentTimeMillis()
        // kalau gagal (server atau Authentication belum siap), jangan diulang terus
        if (asking || now - askedAt < 60000) return
        asking = true
        askedAt = now
        val token = Account.token(app)
        val body = JSONObject().put("action", "rtoken").put("name", name()).put("token", token)
        Account.call(body) { code, reply ->
            val ticket = reply.optString("rtToken")
            if (code != 200 || ticket.isEmpty() || Account.token(app) != token) {
                asking = false
            } else {
                auth.signInWithCustomToken(ticket).addOnCompleteListener {
                    asking = false
                    if (it.isSuccessful) refresh()
                }
            }
        }
    }

    /** Keluar akun: hapus tanda online lalu lepas sesi Firebase. */
    fun signOut() {
        if (!::app.isInitialized) return
        try {
            askedAt = 0L
            ids = emptySet()
            if (listening) {
                db.getReference("presence").removeEventListener(listener)
                listening = false
            }
            if (auth.currentUser == null) return
            db.goOnline()
            val who = auth.currentUser?.uid ?: return
            db.getReference("presence").child(who).child(device).removeValue()
            auth.signOut()
        } catch (_: Exception) {
        }
    }
}
