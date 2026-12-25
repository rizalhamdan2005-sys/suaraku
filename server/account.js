// Akun: username + sandi, data disimpan di Firestore. Sandi hanya disimpan sebagai hash.
const crypto = require("crypto");

const sha = (v) => crypto.createHash("sha256").update(v).digest("hex");
const scrypt = (password, salt) => crypto.scryptSync(password, salt, 32).toString("hex");
const keyOf = (name) => "u_" + encodeURIComponent(name.toLowerCase());
// Hanya akun ini yang boleh menghapus anggota.
const DEV = "developer ryychi";
const ONLINE_MS = 25000;

// kode verifikasi: 8 karakter, tanpa huruf/angka yang mirip (O/0, I/1)
const LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
const cleanCode = (v) => String(v || "").toUpperCase().replace(/[^A-Z0-9]/g, "");
function newCode() {
  const raw = Array.from({ length: 8 }, () => LETTERS[crypto.randomInt(LETTERS.length)]).join("");
  const codeSalt = crypto.randomBytes(16).toString("hex");
  return { code: raw.slice(0, 4) + "-" + raw.slice(4), fields: { codeSalt, codeHash: scrypt(raw, codeSalt) } };
}
const newPasswordFields = (password) => {
  if (password.length < 6) throw new Fail(400, "Sandi baru minimal 6 karakter");
  const salt = crypto.randomBytes(16).toString("hex");
  return { salt, hash: scrypt(password, salt) };
};

const cleanName = (v) => String(v || "").trim().slice(0, 20);

const list = (v, max, length) =>
  Array.isArray(v) ? [...new Set(v.filter((s) => typeof s === "string" && s && s.length <= length))].slice(0, max) : [];
const cleanData = (d) => ({
  favorites: list(d && d.favorites, 50, 46),
  games: list(d && d.games, 100, 150),
  hiddenGames: list(d && d.hiddenGames, 100, 150),
});

class Fail extends Error {
  constructor(code, message) {
    super(message);
    this.code = code;
  }
}

// id Firebase untuk status real-time; harus sama dengan Live.uid() di aplikasi
const uidOf = (name) => "u" + Buffer.from(name.toLowerCase(), "utf8").toString("base64url");

module.exports = function accounts(db, createToken) {
  const col = () => db.collection("accounts");
  // satu dokumen untuk status online dan daftar yang dihapus, sama untuk semua instance server
  const state = () => db.collection("state").doc("presence");
  const mark = (change) => state().set(change, { merge: true });
  let names = new Map(); // key -> nama, cache daftar anggota
  let loadedAt = 0;
  let version = 0; // versi daftar anggota yang ada di cache

  // changed = versi di dokumen state; berubah kalau ada akun baru atau ganti nama
  async function members(changed = 0) {
    if (changed !== version || Date.now() - loadedAt > 5 * 60000) {
      const snap = await col().select("name").limit(200).get();
      names = new Map(snap.docs.map((d) => [d.id, d.get("name")]));
      loadedAt = Date.now();
      version = changed;
    }
    return names;
  }

  // token yang sudah dicek diingat 1 menit, supaya kuota baca Firestore hemat
  const checked = new Map(); // key + hash token -> berlaku sampai

  async function verify(name, token) {
    const hash = sha(String(token || ""));
    const id = keyOf(name) + "|" + hash;
    if ((checked.get(id) || 0) > Date.now()) return;
    const doc = await col().doc(keyOf(name)).get();
    if (!doc.exists || !(doc.data().tokens || []).includes(hash)) throw new Fail(401, "Silakan masuk lagi");
    checked.set(id, Date.now() + 60000);
  }

  // anggota yang dihapus tidak boleh kirim chat, walau tokennya masih diingat
  async function allow(name, token) {
    const { hidden = {} } = (await state().get()).data() || {};
    if (hidden[keyOf(name)]) throw new Fail(401, "Silakan masuk lagi");
    await verify(name, token);
  }

  // live = HP sudah melapor lewat Realtime Database, jadi Firestore tidak perlu ditulisi
  async function beat(name, token, offline, live) {
    const me = keyOf(name);
    const doc = await state().get();
    const { seen = {}, hidden = {}, changed = 0 } = doc.data() || {};
    const kicked = !!hidden[me];
    if (!kicked) {
      await verify(name, token);
      if (live) {
        delete seen[me];
        const known = await members(changed);
        if (!known.has(me)) known.set(me, name);
      } else {
        seen[me] = { name, time: offline ? 0 : Date.now() };
        await mark({ seen: { [me]: seen[me] } });
      }
    }
    const online = (key) => !!seen[key] && Date.now() - seen[key].time < ONLINE_MS;
    const all = new Map(await members(changed));
    // akun yang baru daftar bisa belum ada di cache
    for (const key of Object.keys(seen)) if (!all.has(key) && online(key)) all.set(key, seen[key].name);
    const dev = me === keyOf(DEV);
    return {
      kicked,
      dev,
      members: [...all]
        .filter(([key]) => !hidden[key])
        .map(([key, n]) => ({ name: n, online: online(key), me: key === me })),
    };
  }

  // ---- grup: semua boleh membuat, yang menghapus hanya pembuat atau developer ----
  const groupDoc = () => db.collection("state").doc("groups");
  const readGroups = async () => ((await groupDoc().get()).data() || {}).list || {};

  async function groups(msg) {
    const name = cleanName(msg.name);
    if (!name) throw new Fail(400, "Data kurang");
    await allow(name, msg.token);
    const me = keyOf(name);
    const dev = me === keyOf(DEV);
    const view = (all) =>
      Object.entries(all)
        .sort((a, b) => a[1].time - b[1].time)
        .map(([id, g]) => ({ id, name: g.name, owner: g.owner, canDelete: dev || keyOf(g.owner) === me }));

    if (msg.action === "list") return { groups: view(await readGroups()) };

    if (msg.action === "chat") {
      const id = String(msg.id || "");
      const all = await readGroups();
      if (!Object.hasOwn(all, id)) throw new Fail(404, "Grup sudah dihapus");
      return { group: { id, name: all[id].name } };
    }

    if (msg.action !== "add" && msg.action !== "del") throw new Fail(400, "Data kurang");
    return db.runTransaction(async (tx) => {
      const all = ((await tx.get(groupDoc())).data() || {}).list || {};
      if (msg.action === "add") {
        const title = String(msg.title || "").replace(/\s+/g, " ").trim().slice(0, 30);
        if (!title) throw new Fail(400, "Nama grup kosong");
        if (Object.keys(all).length >= 50) throw new Fail(409, "Grup sudah penuh (maks 50)");
        if (Object.values(all).some((g) => g.name.toLowerCase() === title.toLowerCase())) {
          throw new Fail(409, "Nama grup sudah dipakai");
        }
        all["g" + crypto.randomBytes(8).toString("hex")] = { name: title, owner: name, time: Date.now() };
      } else {
        const id = String(msg.id || "");
        if (!Object.hasOwn(all, id)) return { groups: view(all) };
        if (!dev && keyOf(all[id].owner) !== me) throw new Fail(403, "Hanya pembuat grup yang bisa hapus");
        delete all[id];
      }
      tx.set(groupDoc(), { list: all });
      return { groups: view(all) };
    });
  }

  const addToken = (account, token) => [...(account.tokens || []), sha(token)].slice(-3);

  async function owned(tx, name, token) {
    const ref = col().doc(keyOf(name));
    const doc = await tx.get(ref);
    if (!doc.exists || !(doc.data().tokens || []).includes(sha(String(token || "")))) {
      throw new Fail(401, "Silakan masuk lagi");
    }
    return { ref, account: doc.data() };
  }

  const actions = {
    async register({ name, password, data }) {
      if (password.length < 6) throw new Fail(400, "Sandi minimal 6 karakter");
      const salt = crypto.randomBytes(16).toString("hex");
      const token = crypto.randomBytes(32).toString("hex");
      const recovery = newCode();
      const account = { name, salt, hash: scrypt(password, salt), tokens: [sha(token)], data: cleanData(data), ...recovery.fields };
      await db.runTransaction(async (tx) => {
        const ref = col().doc(keyOf(name));
        if ((await tx.get(ref)).exists) throw new Fail(409, "Username sudah dipakai");
        tx.set(ref, account);
      });
      names.set(keyOf(name), name);
      await mark({ hidden: { [keyOf(name)]: false }, changed: Date.now() });
      return { name, token, data: account.data, code: recovery.code };
    },

    async login({ name, password }) {
      const token = crypto.randomBytes(32).toString("hex");
      const result = await db.runTransaction(async (tx) => {
        const ref = col().doc(keyOf(name));
        const doc = await tx.get(ref);
        if (!doc.exists) return new Fail(404, "Akun belum ada, ketuk Daftar");
        const a = doc.data();
        if ((a.lockedUntil || 0) > Date.now()) return new Fail(429, "Terlalu sering salah, coba 5 menit lagi");
        const same = crypto.timingSafeEqual(Buffer.from(a.hash, "hex"), Buffer.from(scrypt(password, a.salt), "hex"));
        if (!same) {
          const fails = (a.fails || 0) + 1;
          tx.update(ref, fails >= 5 ? { fails: 0, lockedUntil: Date.now() + 5 * 60000 } : { fails });
          return new Fail(403, "Sandi salah");
        }
        // akun lama tanpa kode dibuatkan lewat "ensurecode", supaya kodenya pasti ditampilkan
        tx.update(ref, { fails: 0, lockedUntil: 0, tokens: addToken(a, token) });
        return { name: a.name, token, data: cleanData(a.data) };
      });
      // dikembalikan (bukan dilempar) supaya hitungan salah sandi tetap tersimpan
      if (result instanceof Fail) throw result;
      await mark({ hidden: { [keyOf(name)]: false } });
      return result;
    },

    // tiket masuk Realtime Database, hanya untuk pemilik sesi yang sah
    async rtoken({ name, token }) {
      await allow(name, token);
      return { rtToken: await createToken(uidOf(name)) };
    },

    // lupa sandi: cukup username, kode verifikasi, dan sandi baru
    async recover({ name, code, newPassword }) {
      const fields = newPasswordFields(newPassword);
      const token = crypto.randomBytes(32).toString("hex");
      const recovery = newCode(); // kode lama hangus setelah dipakai
      const result = await db.runTransaction(async (tx) => {
        const ref = col().doc(keyOf(name));
        const doc = await tx.get(ref);
        if (!doc.exists) return new Fail(404, "Akun tidak ditemukan");
        const a = doc.data();
        if ((a.codeLockedUntil || 0) > Date.now()) return new Fail(429, "Terlalu sering salah, coba 15 menit lagi");
        if (!a.codeHash || scrypt(cleanCode(code), a.codeSalt) !== a.codeHash) {
          const codeFails = (a.codeFails || 0) + 1;
          tx.update(ref, codeFails >= 5 ? { codeFails: 0, codeLockedUntil: Date.now() + 15 * 60000 } : { codeFails });
          return new Fail(403, "Verifikasi gagal. Masukkan kode verifikasi dengan benar");
        }
        tx.update(ref, { ...fields, ...recovery.fields, tokens: [sha(token)], fails: 0, lockedUntil: 0, codeFails: 0, codeLockedUntil: 0 });
        return { name: a.name, token, data: cleanData(a.data), code: recovery.code };
      });
      if (result instanceof Fail) throw result;
      await mark({ hidden: { [keyOf(name)]: false } });
      return result;
    },

    // ganti sandi dari Profil, tanpa kode verifikasi
    async password({ name, token, password, newPassword }) {
      const fields = newPasswordFields(newPassword);
      await db.runTransaction(async (tx) => {
        const { ref, account } = await owned(tx, name, token);
        if (scrypt(password, account.salt) !== account.hash) throw new Fail(403, "Sandi lama salah");
        tx.update(ref, { ...fields, tokens: [sha(String(token))] });
      });
      return { ok: true };
    },

    // kode hilang: buat kode baru selagi masih masuk
    async newcode({ name, token, password }) {
      const recovery = newCode();
      await db.runTransaction(async (tx) => {
        const { ref, account } = await owned(tx, name, token);
        if (scrypt(password, account.salt) !== account.hash) throw new Fail(403, "Sandi salah");
        tx.update(ref, { ...recovery.fields, codeFails: 0, codeLockedUntil: 0 });
      });
      return { code: recovery.code };
    },

    // akun lama yang masih masuk: buatkan kode kalau belum punya
    async ensurecode({ name, token }) {
      const recovery = newCode();
      return db.runTransaction(async (tx) => {
        const { ref, account } = await owned(tx, name, token);
        if (account.codeHash) return {};
        tx.update(ref, recovery.fields);
        return { code: recovery.code };
      });
    },

    async save({ name, token, data }) {
      await db.runTransaction(async (tx) => {
        const { ref } = await owned(tx, name, token);
        tx.update(ref, { data: cleanData(data) });
      });
      return { ok: true };
    },

    async logout({ name, token }) {
      await db.runTransaction(async (tx) => {
        const { ref, account } = await owned(tx, name, token);
        tx.update(ref, { tokens: account.tokens.filter((t) => t !== sha(String(token))) });
      });
      await mark({ seen: { [keyOf(name)]: { name, time: 0 } } });
      return { ok: true };
    },

    // developer mengeluarkan anggota: semua sesinya dicabut dan namanya disembunyikan sampai masuk lagi
    async kick({ name, token, target }) {
      if (keyOf(name) !== keyOf(DEV)) throw new Fail(403, "Khusus developer");
      if (!target || keyOf(target) === keyOf(DEV)) throw new Fail(400, "Anggota tidak bisa dihapus");
      await db.runTransaction(async (tx) => {
        await owned(tx, name, token);
        const ref = col().doc(keyOf(target));
        if (!(await tx.get(ref)).exists) throw new Fail(404, "Anggota tidak ditemukan");
        tx.update(ref, { tokens: [] });
      });
      await mark({
        hidden: { [keyOf(target)]: true },
        seen: { [keyOf(target)]: { name: target, time: 0 } },
      });
      return { ok: true, kicked: target };
    },

    async rename({ name, token, newName }) {
      if (!newName) throw new Fail(400, "Username tidak boleh kosong");
      // hak developer menempel pada username ini
      if (keyOf(name) === keyOf(DEV) && keyOf(newName) !== keyOf(DEV)) {
        throw new Fail(403, "Username developer tidak bisa diganti");
      }
      await db.runTransaction(async (tx) => {
        const { ref, account } = await owned(tx, name, token);
        const next = col().doc(keyOf(newName));
        const moved = keyOf(newName) !== keyOf(name);
        if (moved && (await tx.get(next)).exists) throw new Fail(409, "Username sudah dipakai");
        // grup buatannya ikut pindah ke nama baru
        const all = ((await tx.get(groupDoc())).data() || {}).list || {};
        const mine = Object.values(all).filter((g) => keyOf(g.owner) === keyOf(name));
        for (const g of mine) g.owner = newName;
        if (moved) tx.delete(ref);
        if (mine.length) tx.set(groupDoc(), { list: all });
        tx.set(next, { ...account, name: newName });
      });
      names.delete(keyOf(name));
      names.set(keyOf(newName), newName);
      if (keyOf(newName) !== keyOf(name)) await mark({ seen: { [keyOf(name)]: { name, time: 0 } } });
      await mark({ changed: Date.now() });
      return { name: newName };
    },
  };

  async function handle(msg) {
    const action = Object.hasOwn(actions, msg.action) ? actions[msg.action] : null;
    const name = cleanName(msg.name);
    checked.clear(); // keluar, ganti nama, atau hapus anggota bisa mencabut token
    if (!action || !name) throw new Fail(400, "Data kurang");
    return action({ ...msg, name, newName: cleanName(msg.newName), target: cleanName(msg.target), password: String(msg.password || "").slice(0, 100), newPassword: String(msg.newPassword || "").slice(0, 100) });
  }

  // ---- pesan suara Royal Squad dan grup, disimpan 7 hari ----
  const voices = () => db.collection("voices");
  const KEEP_MS = 7 * 24 * 60 * 60 * 1000;

  async function saveVoice(data, seconds) {
    const id = crypto.randomBytes(16).toString("hex");
    await voices().doc(id).set({ data, seconds, time: Date.now() });
    // bersihkan sedikit-sedikit setiap ada kiriman baru
    try {
      const old = await voices().where("time", "<", Date.now() - KEEP_MS).limit(5).get();
      await Promise.all(old.docs.map((d) => d.ref.delete()));
    } catch (e) {
      console.error("Bersih-bersih pesan suara gagal:", e.message);
    }
    return id;
  }

  async function readVoice(id) {
    if (!/^[a-f0-9]{32}$/.test(id)) throw new Fail(400, "Data kurang");
    const doc = await voices().doc(id).get();
    if (!doc.exists) throw new Fail(404, "Pesan suara sudah kedaluwarsa");
    return doc.data().data;
  }

  return { handle, beat, allow, groups, saveVoice, readVoice };
};
