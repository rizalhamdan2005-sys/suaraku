package com.suaraku.app

import org.webrtc.PeerConnection
import org.webrtc.SessionDescription

/**
 * Sambung ulang ke server sinyal tanpa memutus suara/video.
 * Server memutus koneksi tiap beberapa menit, padahal jalur antar-HP tetap hidup.
 */
object Resume {
    /** Teman yang hilang dari server ditunggu selama ini sebelum dianggap keluar. */
    const val GRACE_MS = 12_000L
    /** Lama menunggu jawaban "kept"; aplikasi versi lama tidak menjawab. */
    const val ACK_MS = 2_500L

    fun alive(pc: PeerConnection) = pc.iceConnectionState().let {
        it == PeerConnection.IceConnectionState.CONNECTED ||
            it == PeerConnection.IceConnectionState.COMPLETED
    }

    private fun fingerprint(sdp: String) =
        sdp.lineSequence().firstOrNull { it.startsWith("a=fingerprint:") }?.trim()

    /** true kalau offer ini datang dari koneksi baru, bukan sekadar restart ICE. */
    fun isNewConnection(pc: PeerConnection, offer: SessionDescription): Boolean {
        val old = pc.remoteDescription ?: return false
        return fingerprint(old.description) != fingerprint(offer.description)
    }
}
