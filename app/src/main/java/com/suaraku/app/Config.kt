package com.suaraku.app

/** Pengaturan yang jarang diubah. Alamat server diisi langsung di dalam aplikasi. */
object Config {
    const val DEFAULT_SERVER = "wss://GANTI-DENGAN-SERVER-KAMU"

    val STUN_URLS = listOf("stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302")

    val TURN_URLS = listOf(
        "turn:global.relay.metered.ca:80",
        "turn:global.relay.metered.ca:80?transport=tcp",
        "turn:global.relay.metered.ca:443",
        "turns:global.relay.metered.ca:443?transport=tcp"
    )
    const val TURN_USER = "d7c692f2817005918adee5a1"
    const val TURN_PASS = "mUgRHsJ0DOxpRpKg"
}
