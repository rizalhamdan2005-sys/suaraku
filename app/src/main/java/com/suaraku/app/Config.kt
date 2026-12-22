package com.suaraku.app

/** Pengaturan yang jarang diubah. Alamat server diisi langsung di dalam aplikasi. */
object Config {
    const val DEFAULT_SERVER = "wss://GANTI-DENGAN-SERVER-KAMU"

    // Server STUN gratis milik Google. Cukup untuk sebagian besar koneksi Wi-Fi.
    val STUN_URLS = listOf("stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302")

    // TURN: isi kalau ada orang yang tidak bisa saling dengar (biasanya yang pakai data seluler).
    // Contoh: "turn:turn.contoh.com:3478?transport=udp"
    const val TURN_URL = ""
    const val TURN_USER = ""
    const val TURN_PASS = ""
}
