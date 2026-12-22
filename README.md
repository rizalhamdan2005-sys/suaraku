# SuaraKu

Aplikasi voice room sederhana (suara saja) untuk Android, maksimal 5 orang per room.
Siapa pun bisa masuk dengan kode room, tanpa akun. Suara tetap jalan saat kamu main game
atau membuka aplikasi lain, selama notifikasi "SuaraKu" masih ada.

Isi folder:
- `server/`  server sinyal (Node.js). Hanya mempertemukan peserta, suara tidak lewat sini.
- `app/`     aplikasi Android (Kotlin + WebRTC).
- `.github/workflows/build-apk.yml`  membuat file APK otomatis di GitHub.

## Langkah 1: jalankan server

Server harus online supaya teman bisa masuk dari jaringan berbeda.

```
cd server
npm install
npm start          # jalan di port 8080 (atau PORT dari environment)
```

Untuk online, pakai layanan hosting Node.js apa pun (Render, Railway, Fly.io, VPS murah).
Perintah start: `npm start`. Hosting biasanya memberi alamat `https://nama-kamu.contoh.com`.
Itu yang diisi di aplikasi (otomatis diubah jadi `wss://`).

Untuk uji coba cepat dari laptop, buka terowongan, misalnya `cloudflared tunnel --url http://localhost:8080`,
lalu pakai alamat https yang muncul.

## Langkah 2: buat APK

Pilih salah satu.

A. GitHub (tanpa install apa pun di laptop)
1. Buat repositori baru di GitHub, unggah seluruh isi folder ini.
2. Buka tab Actions, jalankan "Build APK" (Run workflow).
3. Setelah selesai, unduh artifact `SuaraKu-apk` (isinya `app-debug.apk`).

B. Android Studio
1. File > Open, pilih folder ini, tunggu sync Gradle selesai.
2. Build > Build APK(s). File ada di `app/build/outputs/apk/debug/`.

Pasang APK di HP (izinkan "instal dari sumber tidak dikenal").

## Langkah 3: pakai

1. Buka aplikasi, isi alamat server, kode room (bebas, mis. `gengku`), dan namamu.
2. Bagikan kode room ke teman. Mereka isi server dan kode yang sama.
3. Izinkan mikrofon dan notifikasi. Setelah masuk, kamu bisa pindah ke game; suara tetap jalan.
4. Matikan lewat tombol "Keluar" di aplikasi atau di notifikasi.

## Kalau ada yang tidak saling dengar

Biasanya salah satu pakai data seluler. Solusinya TURN server (coturn di VPS, atau layanan TURN gratis
dengan kuota). Isi `TURN_URL`, `TURN_USER`, `TURN_PASS` di
`app/src/main/java/com/suaraku/app/Config.kt`, lalu build ulang.

## Catatan

- Versi pertama, belum diuji di perangkat sungguhan. Kalau build gagal atau ada bug, kirim pesan galatnya.
- Belum ada: indikator siapa yang sedang bicara, sambung ulang otomatis, kata sandi room, versi iPhone.
- Sistem mesh (tiap orang terhubung ke semua orang) cukup untuk 5 orang, tidak untuk puluhan.
- Server sinyal memakai koneksi tanpa enkripsi kalau alamatnya `ws://`. Pakai `wss://` (https) untuk pemakaian umum.
