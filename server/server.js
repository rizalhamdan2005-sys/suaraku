// Server sinyal SuaraKu: meneruskan pesan antar peserta. Suara TIDAK lewat sini.
const http = require("http");
const { WebSocketServer } = require("ws");

const PORT = process.env.PORT || 8080;
const MAX_PER_ROOM = 5;
const lastChat = new Map(); // nama -> waktu chat terakhir

// ---- akun dan status online ----
let account = null; // null kalau Firebase belum siap

function readJson(req, limit, done) {
  let body = "";
  req.on("data", (chunk) => {
    body += chunk;
    if (body.length > limit) req.destroy();
  });
  req.on("end", () => {
    let msg = null;
    try {
      msg = JSON.parse(body);
    } catch {}
    done(msg && typeof msg === "object" ? msg : {});
  });
}

function json(res, code, obj) {
  res.writeHead(code, { "Content-Type": "application/json" });
  res.end(JSON.stringify(obj));
}

// paling banyak 5 akun baru per alamat internet per jam (per instance server)
const signups = new Map(); // ip -> daftar waktu daftar
function tooManySignups(req) {
  const ip = String(req.headers["x-forwarded-for"] || req.socket.remoteAddress || "").split(",")[0].trim();
  const recent = (signups.get(ip) || []).filter((t) => Date.now() - t < 3600000);
  if (recent.length >= 5) return true;
  if (signups.size > 5000) signups.clear();
  signups.set(ip, [...recent, Date.now()]);
  return false;
}

// Pesan suara Royal Squad dan grup: disimpan dulu, teman mengunduh saat mau dengar
function voiceRequest(req, res) {
  readJson(req, 700000, async (msg) => {
    if (!account || !messaging) return json(res, 503, { error: "Server belum siap" });
    try {
      const name = String(msg.name || "").trim().slice(0, 20);
      if (!name) return json(res, 400, { error: "Data kurang" });
      await account.allow(name, msg.token);
      if (msg.action === "get") return json(res, 200, { data: await account.readVoice(String(msg.id || "")) });

      const data = String(msg.data || "");
      if (!data || data.length > 600000 || !/^[A-Za-z0-9+/]+={0,2}$/.test(data)) {
        return json(res, 400, { error: "Pesan suara tidak valid" });
      }
      const seconds = Math.min(60, Math.max(1, Math.floor(Number(msg.seconds)) || 1));
      let group = null;
      if (msg.group) {
        group = (await account.groups({ action: "chat", id: msg.group, name, token: msg.token })).group;
      }
      const who = "vn|" + name.toLowerCase();
      if (Date.now() - (lastChat.get(who) || 0) < 3000) return json(res, 429, { error: "Terlalu cepat" });
      lastChat.set(who, Date.now());
      const id = await account.saveVoice(data, seconds);
      await messaging.send({
        topic: group ? "grup_g2" : "grup_global",
        data: {
          kind: group ? "gchat" : "chat",
          group: group ? group.id : "",
          groupName: group ? group.name : "",
          name,
          text: "🎤 Pesan suara", // ini yang terlihat di aplikasi versi lama
          voice: id,
          sec: String(seconds),
          sender: String(msg.sender || "").slice(0, 40),
          time: String(Date.now()),
        },
        android: { priority: "high", ttl: 2419200000 },
      });
      json(res, 200, { ok: true, id });
    } catch (e) {
      if (e.code >= 400 && e.code < 600) return json(res, e.code, { error: e.message });
      console.error("Pesan suara gagal:", e.message);
      json(res, 500, { error: "Server bermasalah, coba lagi" });
    }
  });
}

function accountRequest(req, res) {
  readJson(req, 20000, async (msg) => {
    if (msg.action === "register" && tooManySignups(req)) {
      return json(res, 429, { error: "Terlalu banyak daftar, coba lagi nanti" });
    }
    if (!account) return json(res, 503, { error: "Server akun belum siap" });
    try {
      const result = await account.handle(msg);
      // beri tahu HP yang dikeluarkan, termasuk yang aplikasinya sedang di belakang
      if (result.kicked && messaging) {
        await messaging
          .send({ topic: "grup_global", data: { kind: "kick", target: result.kicked }, android: { priority: "high" } })
          .catch((e) => console.error("Kabar hapus gagal:", e.message));
      }
      json(res, 200, result);
    } catch (e) {
      // kode error dari Firestore berupa angka kecil, bukan status HTTP
      if (e.code >= 400 && e.code < 600) return json(res, e.code, { error: e.message });
      console.error("Akun gagal:", e.message);
      json(res, 500, { error: "Server bermasalah, coba lagi" });
    }
  });
}

function online(req, res) {
  readJson(req, 500, async (msg) => {
    const name = String(msg.name || "").trim().slice(0, 20);
    if (!name) return json(res, 400, { error: "Data kurang" });
    if (!account) return json(res, 503, { error: "Server akun belum siap" });
    try {
      json(res, 200, await account.beat(name, msg.token, msg.offline === true, msg.rt === true));
    } catch (e) {
      if (e.code === 401) return json(res, 401, { error: e.message });
      console.error("Status online gagal:", e.message);
      json(res, 500, { error: "Server bermasalah, coba lagi" });
    }
  });
}

// Daftar grup dan chat di dalam grup (Royal Squad tetap lewat /chat)
function groupRequest(req, res) {
  readJson(req, 4000, async (msg) => {
    if (!account || !messaging) return json(res, 503, { error: "Server belum siap" });
    try {
      const result = await account.groups(msg);
      if (msg.action === "chat") {
        const name = String(msg.name).trim().slice(0, 20);
        const text = String(msg.text || "").trim().slice(0, 400);
        if (!text) return json(res, 400, { error: "Pesan kosong" });
        const who = name.toLowerCase();
        if (Date.now() - (lastChat.get(who) || 0) < 500) return json(res, 429, { error: "Terlalu cepat" });
        lastChat.set(who, Date.now());
        await messaging.send({
          // topik sendiri, supaya aplikasi versi lama tidak menerima chat grup lain
          topic: "grup_g2",
          data: {
            kind: "gchat", group: result.group.id, groupName: result.group.name, name, text,
            sender: String(msg.sender || "").slice(0, 40), time: String(Date.now()),
          },
          android: { priority: "high", ttl: 2419200000 },
        });
      }
      json(res, 200, { ...result, ok: true });
    } catch (e) {
      if (e.code >= 400 && e.code < 600) return json(res, e.code, { error: e.message });
      console.error("Grup gagal:", e.message);
      json(res, 500, { error: "Server bermasalah, coba lagi" });
    }
  });
}

const server = http.createServer((req, res) => {
  const reply = (code, text) => {
    res.writeHead(code, { "Content-Type": "text/plain" });
    res.end(text + "\n");
  };

  if (req.method === "POST" && req.url === "/online") return online(req, res);
  if (req.method === "POST" && req.url === "/group") return groupRequest(req, res);
  if (req.method === "POST" && req.url === "/voice") return voiceRequest(req, res);
  if (req.method === "POST" && req.url === "/account") return accountRequest(req, res);
  if (req.method !== "POST" || req.url !== "/chat") return reply(200, "SuaraKu server aktif, chat v1");

  let body = "";
  req.on("data", (chunk) => {
    body += chunk;
    if (body.length > 4000) req.destroy();
  });
  req.on("end", async () => {
    try {
      const msg = JSON.parse(body);
      const name = String(msg.name || "Tamu").trim().slice(0, 20) || "Tamu";
      const text = String(msg.text || "").trim().slice(0, 400);
      const sender = String(msg.sender || "").slice(0, 40);
      if (!text) return reply(400, "Pesan kosong");
      if (!messaging || !account) return reply(503, "Firebase belum siap");
      await account.allow(name, msg.token);
      const who = name.toLowerCase();
      if (Date.now() - (lastChat.get(who) || 0) < 500) return reply(429, "Terlalu cepat");
      lastChat.set(who, Date.now());

      await messaging.send({
        topic: "grup_global",
        data: { kind: "chat", name, text, sender, time: String(Date.now()) },
        android: { priority: "high", ttl: 2419200000 },
      });
      reply(200, "ok");
    } catch (e) {
      if (e.code === 401) return reply(401, e.message);
      console.error("Chat gagal:", e.message);
      reply(500, "Gagal kirim");
    }
  });
});

// pesan room kecil (potongan foto/suara 24 KB), jadi yang raksasa ditolak
const wss = new WebSocketServer({ server, maxPayload: 64 * 1024 });
const rooms = new Map(); // kode room -> Map(id -> { ws, name })
let counter = 0;

// ---- notifikasi lewat Firebase ----
let messaging = null;
try {
  const { initializeApp, cert } = require("firebase-admin/app");
  const { getMessaging } = require("firebase-admin/messaging");
  const key = process.env.FIREBASE_SERVICE_ACCOUNT;
  if (key) {
    initializeApp({ credential: cert(JSON.parse(key)) });
    messaging = getMessaging();
    const { getFirestore } = require("firebase-admin/firestore");
    const { getAuth } = require("firebase-admin/auth");
    account = require("./account")(getFirestore(), (uid) => getAuth().createCustomToken(uid));
  } else {
    console.log("FIREBASE_SERVICE_ACCOUNT belum diisi, notifikasi mati");
  }
} catch (e) {
  console.error("Firebase gagal disiapkan:", e.message);
}

const lastNotif = new Map(); // room + nama -> waktu notif terakhir

// Harus sama persis dengan fungsi topic() di PushService.kt
function topic(room) {
  return "room_" + room.trim().toLowerCase().slice(0, 40).replace(/[^a-z0-9_-]/g, "_");
}

// ring = orang pertama di room, jadi HP teman boleh berdering
function notifyRoom(fullRoom, name, ring) {
  if (!messaging) return;
  const video = fullRoom.startsWith("video-");
  const room = video ? fullRoom.slice(6) : fullRoom;
  const key = fullRoom + "|" + name;
  if (Date.now() - (lastNotif.get(key) || 0) < (ring ? 10000 : 60000)) return; // anti spam
  lastNotif.set(key, Date.now());
  messaging
    .send({
      topic: topic(room),
      data: { room, name, kind: video ? "video" : "voice", ring: ring ? "1" : "0", time: String(Date.now()) },
      android: { priority: "high", ttl: 60000 },
    })
    .catch((e) => console.error("Notif gagal:", e.message));
}

// sengaja tanpa field "room", supaya aplikasi versi lama mengabaikannya
function notifyCancel(fullRoom, name) {
  if (!messaging) return;
  const video = fullRoom.startsWith("video-");
  const room = video ? fullRoom.slice(6) : fullRoom;
  messaging
    .send({
      topic: topic(room),
      data: { kind: "cancel", cancelRoom: room, name, video: video ? "1" : "0" },
      android: { priority: "high", ttl: 60000 },
    })
    .catch((e) => console.error("Batal panggilan gagal:", e.message));
}

function send(ws, obj) {
  if (ws.readyState === 1) ws.send(JSON.stringify(obj));
}

function leave(ws) {
  const { room, id } = ws.meta || {};
  if (!room || !rooms.has(room)) return;
  const members = rooms.get(room);
  if (!members.delete(id)) return;
  for (const m of members.values()) send(m.ws, { type: "peer-left", id });
  if (members.size === 0) rooms.delete(room);
  ws.meta = {};
}

wss.on("connection", (ws) => {
  ws.meta = {};
  ws.isAlive = true;
  ws.on("pong", () => (ws.isAlive = true));

  ws.on("message", (raw) => {
    let msg;
    try {
      msg = JSON.parse(raw.toString());
    } catch {
      return;
    }

    if (msg.type === "join") {
      if (ws.meta.room) return;
      const room = String(msg.room || "").trim().toLowerCase().slice(0, 46);
      const name = String(msg.name || "Tamu").trim().slice(0, 20) || "Tamu";
      if (!room) return send(ws, { type: "error", message: "Kode room kosong" });

      const members = rooms.get(room) || new Map();
      if (members.size >= MAX_PER_ROOM) {
        return send(ws, { type: "error", message: "Room penuh (maks " + MAX_PER_ROOM + " orang)" });
      }
      const id = "p" + ++counter;
      const peers = [...members.entries()].map(([pid, m]) => ({ id: pid, name: m.name }));
      members.set(id, { ws, name });
      rooms.set(room, members);
      ws.meta = { room, id };

      send(ws, { type: "joined", id, peers });
      if (msg.rejoin !== true) notifyRoom(room, name, peers.length === 0);
      for (const [pid, m] of members) {
        if (pid !== id) send(m.ws, { type: "peer-joined", id, name });
      }
      return;
    }

    // penelepon berhenti sebelum ada yang angkat: matikan dering di HP teman
    if (msg.type === "cancel") {
      const { room } = ws.meta;
      if (room && !ws.meta.cancelled && rooms.get(room)?.size === 1) {
        ws.meta.cancelled = true;
        notifyCancel(room, rooms.get(room).values().next().value.name);
      }
      return;
    }

    // teman menolak: beri tahu yang ada di room (tanpa ikut masuk)
    if (msg.type === "reject") {
      const room = String(msg.room || "").trim().toLowerCase().slice(0, 46);
      const name = String(msg.name || "Teman").trim().slice(0, 20) || "Teman";
      if (ws.rejected) return; // sekali per koneksi
      ws.rejected = true;
      for (const m of rooms.get(room)?.values() || []) send(m.ws, { type: "rejected", name });
      return;
    }

    if (msg.type === "signal") {
      const { room, id } = ws.meta;
      if (!room) return;
      const target = rooms.get(room)?.get(msg.to);
      if (target) send(target.ws, { type: "signal", from: id, data: msg.data });
    }
  });

  ws.on("close", () => leave(ws));
  ws.on("error", () => leave(ws));
});

// Putus koneksi yang sudah mati (HP kehilangan sinyal, dll)
setInterval(() => {
  for (const ws of wss.clients) {
    if (!ws.isAlive) {
      leave(ws);
      ws.terminate();
      continue;
    }
    ws.isAlive = false;
    ws.ping();
  }
}, 25000);

server.listen(PORT, () => console.log("SuaraKu server jalan di port " + PORT));
