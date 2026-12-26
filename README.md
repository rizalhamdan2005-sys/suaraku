# VOICE GLOBAL (repo SuaraKu)

Aplikasi Android untuk ngobrol sambil main game: room suara dan video call (maks 5 orang), chat room
(teks, foto, pesan suara), Royal Squad dan grup buatan sendiri, status online, dan update otomatis.

## Isi folder

- `app/` aplikasi Android (Kotlin + WebRTC).
- `server/` server Node.js di Vercel: akun, chat grup, notifikasi, dan sinyal untuk room.
  Suara dan video room jalan langsung antar-HP (atau lewat TURN), tidak lewat server.
- `.github/workflows/build.yml` membuat APK.

## Server

```
cd server
npm ci
npm start
```

Butuh environment `FIREBASE_SERVICE_ACCOUNT` (isi JSON service account). Tanpa itu akun, chat,
dan notifikasi mati. Jangan pernah menaruh isinya di repo.

Vercel memutus koneksi WebSocket secara berkala. Aplikasi menyambung lagi sendiri tanpa memutus
suara dan video yang sudah tersambung.

## Build APK

| Branch | Hasil |
|---|---|
| `main` | APK dibuat **dan dirilis**, semua pengguna wajib update |
| `tes-fitur-baru` | APK dibuat untuk dites (unduh di tab Actions), tidak dirilis |

Perubahan yang tidak boleh memicu rilis diberi `[skip ci]` di pesan commit.

## Batasan

- Akun dibatasi 5 pendaftaran per alamat internet per jam (per instance server).
- Pesan suara Royal Squad dan grup disimpan 7 hari di server.
- Room suara dan video bisa dimasuki siapa saja yang tahu kodenya.
