'use strict';
/*
 * The key that signs the apps: made here, or read from a file that the user has (PKCS#12: .p12, .pfx and most .jks and .keystore files; and
 * the old JKS). Nothing leaves the page. WebCrypto does the work; only the two old ciphers that it doesn't have are written here,
 * for reading files of older tools.
 */
const Bytes = {
  join(...parts) {
    const all = parts.map(p => typeof p === 'number' ? new Uint8Array([p]) : p);
    const out = new Uint8Array(all.reduce((n, p) => n + p.length, 0));
    let at = 0;
    for (const p of all) { out.set(p, at); at += p.length; }
    return out;
  },
  utf8: s => new TextEncoder().encode(s),
  text: b => new TextDecoder().decode(b),
  same: (a, b) => a.length === b.length && a.every((x, i) => x === b[i]),
  random: n => crypto.getRandomValues(new Uint8Array(n)),
  /** Two bytes for each letter, the high one first. */
  wide(s) { const o = new Uint8Array(s.length * 2); for (let i = 0; i < s.length; i++) { o[2 * i] = s.charCodeAt(i) >> 8; o[2 * i + 1] = s.charCodeAt(i) & 255; } return o; },
  base64(b) { let s = ''; for (let i = 0; i < b.length; i += 8192) s += String.fromCharCode(...b.subarray(i, i + 8192)); return btoa(s); },
  of64: s => Uint8Array.from(atob(s.replace(/\s+/g, '')), c => c.charCodeAt(0)),
};

/** Something the user can do something about. The words are for the user. */
class Problem extends Error { constructor(text, code = '') { super(text); this.code = code; } }

const sha = async (kind, b) => new Uint8Array(await crypto.subtle.digest(kind, b));

// ---------------------------------------------------------------------- DER

const Der = {
  tlv(tag, ...parts) {
    const body = Bytes.join(...parts), n = body.length;
    const len = n < 128 ? [n] : n < 256 ? [0x81, n] : n < 65536 ? [0x82, n >> 8, n & 255] : [0x83, n >> 16, n >> 8 & 255, n & 255];
    return Bytes.join(new Uint8Array([tag, ...len]), body);
  },
  seq: (...p) => Der.tlv(0x30, ...p),
  set: (...p) => Der.tlv(0x31, ...p),
  octets: b => Der.tlv(4, b),
  nothing: () => new Uint8Array([5, 0]),
  /** A number that isn't negative, given as bytes or as a number. */
  int(v) {
    let b = v;
    if (typeof v === 'number') { const a = []; do { a.unshift(v % 256); v = Math.floor(v / 256); } while (v > 0); b = new Uint8Array(a); }
    let i = 0;
    while (i < b.length - 1 && b[i] === 0) i++;
    b = b.subarray(i);
    return Der.tlv(2, b[0] & 128 ? Bytes.join(0, b) : b);
  },
  oid(text) {
    const n = text.split('.').map(Number), out = [n[0] * 40 + n[1]];
    for (const v of n.slice(2)) {
      const part = [v % 128];
      for (let r = Math.floor(v / 128); r > 0; r = Math.floor(r / 128)) part.unshift(r % 128 + 128);
      out.push(...part);
    }
    return Der.tlv(6, new Uint8Array(out));
  },

  /** One value: its tag, all of it, what is in it, and (for a list) its parts. Also with lengths that aren't told, as some tools write. */
  read(b, at = 0, end = b.length) {
    const start = at, tag = b[at++];
    if (at >= end || (tag & 31) === 31) throw new Error('der');
    let len = b[at++];
    if (len === 128) {
      const parts = [];
      const from = at;
      while (!(b[at] === 0 && b[at + 1] === 0)) { if (at >= end) throw new Error('der'); const p = Der.read(b, at, end); parts.push(p); at = p.end; }
      return Der.node(b, tag, start, from, at, at + 2, parts);
    }
    if (len > 128) { let n = len - 128; if (n > 4) throw new Error('der'); len = 0; while (n--) len = len * 256 + b[at++]; }
    if (at + len > end || !(len >= 0)) throw new Error('der');
    return Der.node(b, tag, start, at, at + len, at + len, null);
  },
  node(b, tag, start, from, to, end, parts) {
    return {
      tag, end, raw: b.subarray(start, end), body: b.subarray(from, to),
      get list() { if (!parts) { parts = []; for (let at = from; at < to;) { const p = Der.read(b, at, to); parts.push(p); at = p.end; } } return parts; },
      /** What is written in it, also when it was written in pieces. */
      get octets() { return tag & 32 ? Bytes.join(...this.list.map(p => p.octets)) : this.body; },
      get number() { return this.body.reduce((n, x) => n * 256 + x, 0); },
      get oid() {
        if (tag !== 6) throw new Error('der');
        const x = this.body, out = [Math.min(2, Math.floor(x[0] / 40))];
        out.push(x[0] - out[0] * 40);
        let v = 0;
        for (let i = 1; i < x.length; i++) { v = v * 128 + (x[i] & 127); if (!(x[i] & 128)) { out.push(v); v = 0; } }
        return out.join('.');
      },
    };
  },
};

// ---------------------------------------------------------------------- old ciphers, only for opening old files

const OldCiphers = (() => {
  const bitsOf = b => Array.from(b).flatMap(x => [7, 6, 5, 4, 3, 2, 1, 0].map(i => x >> i & 1));
  const pick = (bits, table) => table.map(i => bits[i - 1]);
  const grid = (rows, step) => rows.flatMap(r => Array.from({ length: 8 }, (_, i) => r + step * i));
  const IP = grid([58, 60, 62, 64, 57, 59, 61, 63], -8);
  const FP = []; IP.forEach((v, i) => { FP[v - 1] = i + 1; });
  const E = Array.from({ length: 48 }, (_, i) => (Math.floor(i / 6) * 4 + i % 6 + 31) % 32 + 1);
  const P = [16, 7, 20, 21, 29, 12, 28, 17, 1, 15, 23, 26, 5, 18, 31, 10, 2, 8, 24, 14, 32, 27, 3, 9, 19, 13, 30, 6, 22, 11, 4, 25];
  const PC1 = [57, 49, 41, 33, 25, 17, 9, 1, 58, 50, 42, 34, 26, 18, 10, 2, 59, 51, 43, 35, 27, 19, 11, 3, 60, 52, 44, 36,
    63, 55, 47, 39, 31, 23, 15, 7, 62, 54, 46, 38, 30, 22, 14, 6, 61, 53, 45, 37, 29, 21, 13, 5, 28, 20, 12, 4];
  const PC2 = [14, 17, 11, 24, 1, 5, 3, 28, 15, 6, 21, 10, 23, 19, 12, 4, 26, 8, 16, 7, 27, 20, 13, 2,
    41, 52, 31, 37, 47, 55, 30, 40, 51, 45, 33, 48, 44, 49, 39, 56, 34, 53, 46, 42, 50, 36, 29, 32];
  const S = [
    'e4d12fb83a6c5907' + '0f74e2d1a6cb9538' + '41e8d62bfc973a50' + 'fc8249175b3ea06d',
    'f18e6b34972dc05a' + '3d47f28ec01a69b5' + '0e7ba4d158c6932f' + 'd8a13f42b67c05e9',
    'a09e63f51dc7b428' + 'd709346a285ecbf1' + 'd6498f30b12c5ae7' + '1ad069874fe3b52c',
    '7de3069a1285bc4f' + 'd8b56f03472c1ae9' + 'a690cb7df13e5284' + '3f06a1d8945bc72e',
    '2c417ab6853fd0e9' + 'eb2c47d150fa3986' + '421bad78f9c5630e' + 'b8c71e2d6f09a453',
    'c1af92680d34e75b' + 'af427c9561de0b38' + '9ef528c3704a1db6' + '432c95fabe17608d',
    '4b2ef08d3c975a61' + 'd0b7491ae35c2f86' + '14bdc37eaf680592' + '6bd814a7950fe23c',
    'd2846fb1a93e50c7' + '1fd8a374c56b0e92' + '7b419ce206adf358' + '21e74a8dfc90356b',
  ].map(s => Array.from(s, c => parseInt(c, 16)));

  function desKeys(key) {
    const k = pick(bitsOf(key), PC1);
    let c = k.slice(0, 28), d = k.slice(28);
    return [1, 1, 2, 2, 2, 2, 2, 2, 1, 2, 2, 2, 2, 2, 2, 1].map(n => {
      c = c.slice(n).concat(c.slice(0, n));
      d = d.slice(n).concat(d.slice(0, n));
      return pick(c.concat(d), PC2);
    });
  }
  function des(bits, keys) {
    const x = pick(bits, IP);
    let l = x.slice(0, 32), r = x.slice(32);
    for (const k of keys) {
      const e = pick(r, E).map((b, i) => b ^ k[i]), f = [];
      for (let i = 0; i < 8; i++) {
        const [a, b, c, d, g, h] = e.slice(i * 6, i * 6 + 6);
        const v = S[i][(a * 2 + h) * 16 + b * 8 + c * 4 + d * 2 + g];
        f.push(v >> 3 & 1, v >> 2 & 1, v >> 1 & 1, v & 1);
      }
      const t = pick(f, P).map((b, i) => b ^ l[i]);
      l = r;
      r = t;
    }
    return pick(r.concat(l), FP);
  }
  /** Opens one block of 8 bytes. */
  function tripleDes(key) {
    const k = [0, 8, 16].map(i => desKeys(key.subarray(i, i + 8)));
    const steps = [k[2].slice().reverse(), k[1], k[0].slice().reverse()];
    return block => {
      let b = bitsOf(block);
      for (const s of steps) b = des(b, s);
      return Uint8Array.from({ length: 8 }, (_, i) => parseInt(b.slice(i * 8, i * 8 + 8).join(''), 2));
    };
  }

  const PI = Uint8Array.from(('d978f9c419ddb5ed28e9fd794aa0d89dc67e37832b76538e624c6488448bfba2179a59f587b34f1361456d8d09817d32bd8f40eb86b77b0bf09521225c6b4e82' +
    '54d66593ce60b21c7356c014a78cf1dc1275ca1f3bbee4d1423dd430a33cb6266fbf0eda4669075727f21d9bbc944303f811c7f690ef3ee706c3d52fc8661ed7' +
    '08e8eade8052eef784aa72ac354d6a2a961ad2715a1549744b9fd05e0418a4ecc2e0416e0f51cbcc2491af50a1f47039997c3a8523b8b47afc02365b25559731' +
    '2d5dfa98e38a92ae05df2910676cbac9d300e6cfe19ea82c6316013f58e289a90d38341bab33ffb0bb480c5fb9b1cd2ec5f3db47e5a59c770aa62068fe7fc1ad').match(/../g), h => parseInt(h, 16));
  function rc2(key) {
    const n = key.length, l = new Uint8Array(128);
    l.set(key);
    for (let i = n; i < 128; i++) l[i] = PI[l[i - 1] + l[i - n] & 255];
    l[128 - n] = PI[l[128 - n]];
    for (let i = 127 - n; i >= 0; i--) l[i] = PI[l[i + 1] ^ l[i + n]];
    const k = Array.from({ length: 64 }, (_, i) => l[2 * i] | l[2 * i + 1] << 8);
    const turn = [1, 2, 3, 5];
    return block => {
      const r = [0, 1, 2, 3].map(i => block[2 * i] | block[2 * i + 1] << 8);
      let j = 63;
      const mix = () => { for (let i = 3; i >= 0; i--) {
        r[i] = (r[i] >> turn[i] | r[i] << 16 - turn[i]) & 65535;
        r[i] = r[i] - k[j--] - (r[i + 3 & 3] & r[i + 2 & 3]) - (~r[i + 3 & 3] & r[i + 1 & 3]) & 65535;
      } };
      const mash = () => { for (let i = 3; i >= 0; i--) r[i] = r[i] - k[r[i + 3 & 3] & 63] & 65535; };
      for (let i = 0; i < 5; i++) mix();
      mash();
      for (let i = 0; i < 6; i++) mix();
      mash();
      for (let i = 0; i < 5; i++) mix();
      return Uint8Array.from(r.flatMap(x => [x & 255, x >> 8]));
    };
  }

  /** Each block is mixed with the one before it, and the end is filled up to a whole block. */
  function cbc(open, iv, data) {
    if (!data.length || data.length % 8) throw new Error('length');
    const out = new Uint8Array(data.length);
    let before = iv;
    for (let i = 0; i < data.length; i += 8) {
      const b = data.subarray(i, i + 8), p = open(b);
      for (let j = 0; j < 8; j++) out[i + j] = p[j] ^ before[j];
      before = b;
    }
    const pad = out[out.length - 1];
    if (pad < 1 || pad > 8 || !out.subarray(out.length - pad).every(x => x === pad)) throw new Error('padding');
    return out.subarray(0, out.length - pad);
  }
  return { tripleDes, rc2, cbc };
})();

// ---------------------------------------------------------------------- key files

const KeyFile = (() => {
  const WRONG = () => new Problem('הסיסמה של קובץ החתימה לא נכונה.', 'password');
  const D7 = '1.2.840.113549.1.7.1', E7 = '1.2.840.113549.1.7.6', BAG = '1.2.840.113549.1.12.10.1.', PBE = '1.2.840.113549.1.12.1.';
  const HMAC = { '1.2.840.113549.2.7': 'SHA-1', '1.2.840.113549.2.9': 'SHA-256', '1.2.840.113549.2.10': 'SHA-384', '1.2.840.113549.2.11': 'SHA-512' };
  const AES = { '2.16.840.1.101.3.4.1.2': 128, '2.16.840.1.101.3.4.1.22': 192, '2.16.840.1.101.3.4.1.42': 256 };

  /** The key made from a password in this format (RFC 7292, appendix B). [id]: 1 a key, 2 a beginning, 3 a check. */
  async function derive(kind, id, password, salt, rounds, length) {
    const block = 64, fill = b => { const o = new Uint8Array(b.length ? block * Math.ceil(b.length / block) : 0); for (let i = 0; i < o.length; i++) o[i] = b[i % b.length]; return o; };
    const input = Bytes.join(fill(salt), fill(Bytes.join(Bytes.wide(password), new Uint8Array(2)))), out = [];
    for (let have = 0; have < length;) {
      let a = await sha(kind, Bytes.join(new Uint8Array(block).fill(id), input));
      for (let i = 1; i < rounds; i++) a = await sha(kind, a);
      out.push(a);
      have += a.length;
      for (let at = 0; at < input.length; at += block) {
        let carry = 1;
        for (let i = block - 1; i >= 0; i--) { carry += input[at + i] + a[i % a.length]; input[at + i] = carry & 255; carry >>= 8; }
      }
    }
    return Bytes.join(...out).slice(0, length);
  }

  async function open(algorithm, data, password) {
    const [id, how] = algorithm.list;
    if (id.oid === '1.2.840.113549.1.5.13') {
      const [kdf, cipher] = how.list, k = kdf.list[1].list;
      if (kdf.list[0].oid !== '1.2.840.113549.1.5.12') throw new Problem('קובץ החתימה מוצפן בדרך שהדף הזה לא מכיר.');
      const prf = k.slice(2).find(x => x.tag === 0x30), hash = prf ? HMAC[prf.list[0].oid] : 'SHA-1', iv = cipher.list[1].octets;
      const from = await crypto.subtle.importKey('raw', Bytes.utf8(password), 'PBKDF2', false, ['deriveBits']);
      const bits = n => crypto.subtle.deriveBits({ name: 'PBKDF2', hash, salt: k[0].octets, iterations: k[1].number }, from, n).then(b => new Uint8Array(b));
      const size = AES[cipher.list[0].oid];
      if (hash && size) {
        const key = await crypto.subtle.importKey('raw', await bits(size), 'AES-CBC', false, ['decrypt']);
        return new Uint8Array(await crypto.subtle.decrypt({ name: 'AES-CBC', iv }, key, data));
      }
      if (hash && cipher.list[0].oid === '1.2.840.113549.3.7') return OldCiphers.cbc(OldCiphers.tripleDes(await bits(192)), iv, data);
      throw new Problem('קובץ החתימה מוצפן בדרך שהדף הזה לא מכיר.');
    }
    const old = { 3: [24, OldCiphers.tripleDes], 4: [16, k => OldCiphers.tripleDes(Bytes.join(k, k.subarray(0, 8)))], 5: [16, OldCiphers.rc2], 6: [5, OldCiphers.rc2] };
    const o = id.oid.startsWith(PBE) && old[id.oid.slice(PBE.length)];
    if (!o) throw new Problem('קובץ החתימה מוצפן בדרך שהדף הזה לא מכיר.');
    const salt = how.list[0].octets, rounds = how.list[1].number;
    return OldCiphers.cbc(o[1](await derive('SHA-1', 1, password, salt, rounds, o[0])), await derive('SHA-1', 2, password, salt, rounds, 8), data);
  }

  async function unlock(info, password) {
    const [algorithm, data] = info.list;
    let plain;
    try { plain = await open(algorithm, data.octets, password); Der.read(plain).list[2].octets; }
    catch (e) { throw e instanceof Problem ? e : WRONG(); }
    return plain;
  }

  async function pkcs12(file, password, keyPassword) {
    const keys = [], certs = [];
    async function bags(b) {
      for (const bag of Der.read(b).list) {
        const [id, box, attributes] = bag.list, kind = id.oid, value = box.list[0], about = {};
        for (const a of attributes ? attributes.list : []) {
          const v = a.list[1].list[0];
          if (a.list[0].oid === '1.2.840.113549.1.9.20') about.alias = String.fromCharCode(...Array.from({ length: v.body.length / 2 }, (_, i) => v.body[2 * i] << 8 | v.body[2 * i + 1]));
          if (a.list[0].oid === '1.2.840.113549.1.9.21') about.id = Bytes.base64(v.octets);
        }
        if (kind === BAG + '1') keys.push({ ...about, pkcs8: value.raw });
        else if (kind === BAG + '2') keys.push({ ...about, pkcs8: await unlock(value, password).catch(e => { if (keyPassword && e.code === 'password') return unlock(value, keyPassword); throw e; }) });
        else if (kind === BAG + '3' && value.list[0].oid === '1.2.840.113549.1.9.22.1') certs.push({ ...about, der: value.list[1].list[0].octets });
        else if (kind === BAG + '6') await bags(value.raw);
      }
    }
    for (const part of Der.read(Der.read(file).list[1].list[1].list[0].octets).list) {
      const [id, box] = part.list;
      if (id.oid === D7) await bags(box.list[0].octets);
      else if (id.oid === E7) {
        const [, algorithm, data] = box.list[0].list[1].list;
        let plain;
        try { plain = await open(algorithm, data.octets, password); Der.read(plain).list; } catch (e) { throw e instanceof Problem ? e : WRONG(); }
        await bags(plain);
      }
    }
    return keys.map(k => ({ alias: k.alias || '', pkcs8: k.pkcs8, certs: [...certs.filter(c => c.id && c.id === k.id), ...certs].map(c => c.der) }));
  }

  /** Java's own old format. The key is hidden by a stream of SHA-1. */
  async function jks(file, password, keyPassword) {
    const v = new DataView(file.buffer, file.byteOffset, file.byteLength);
    let at = 12;
    const text = () => { const n = v.getUint16(at); at += 2 + n; return Bytes.text(file.subarray(at - n, at)); };
    const data = () => { const n = v.getUint32(at); at += 4 + n; if (at > file.length) throw new Error('jks'); return file.subarray(at - n, at); };
    const cert = () => { text(); return data(); };
    const out = [];
    for (let left = v.getUint32(8); left > 0; left--) {
      const kind = v.getUint32(at);
      at += 4;
      const alias = text();
      at += 8;
      if (kind !== 1) { cert(); continue; }
      const hidden = Der.read(data()).list[1].octets, certs = [];
      const n = v.getUint32(at);
      at += 4;
      for (let i = 0; i < n; i++) certs.push(cert());
      out.push({ alias, hidden, certs });
    }
    for (const e of out) {
      const body = e.hidden.subarray(20, -20), check = e.hidden.subarray(-20);
      for (const word of keyPassword ? [keyPassword, password] : [password]) {
        const w = Bytes.wide(word), plain = new Uint8Array(body.length);
        let k = e.hidden.subarray(0, 20);
        for (let i = 0; i < body.length; i++) { if (i % 20 === 0) k = await sha('SHA-1', Bytes.join(w, k)); plain[i] = body[i] ^ k[i % 20]; }
        if (Bytes.same(await sha('SHA-1', Bytes.join(w, plain)), check)) { e.pkcs8 = plain; break; }
      }
    }
    if (out.length && out.every(e => !e.pkcs8)) throw WRONG();
    return out.filter(e => e.pkcs8);
  }

  /** What a certificate says: who, until when, and the parts that a signature needs. */
  function certificate(der) {
    const parts = Der.read(der).list[0].list, from = parts[0].tag === 0xa0 ? 1 : 0;
    const names = parts[from + 4].list.flatMap(s => s.list).map(a => [a.list[0].oid, a.list[1].tag === 30 ? new TextDecoder('utf-16be').decode(a.list[1].body) : Bytes.text(a.list[1].body)]);
    const until = parts[from + 3].list[1], t = Bytes.text(until.body), year = until.tag === 23 ? (+t.slice(0, 2) < 50 ? 2000 : 1900) + +t.slice(0, 2) : +t.slice(0, 4);
    return { der, serial: parts[from].raw, issuer: parts[from + 2].raw, spki: parts[from + 5].raw, year,
      name: (names.find(n => n[0] === '2.5.4.3') || names[0] || ['', ''])[1] };
  }

  const CURVES = { '1.2.840.10045.3.1.7': 'P-256', '1.3.132.0.34': 'P-384', '1.3.132.0.35': 'P-521' };
  /** How keys like this one are used here. */
  function kindOf(spki) {
    const [id, more] = Der.read(spki).list[0].list;
    if (id.oid === '1.2.840.113549.1.1.1') return { rsa: true, use: { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' } };
    if (id.oid === '1.2.840.10045.2.1' && CURVES[more.oid]) return { rsa: false, use: { name: 'ECDSA', namedCurve: CURVES[more.oid], hash: 'SHA-256' } };
    throw new Problem('סוג החתימה הזה לא נתמך כאן. אפשר להשתמש בחתימה מסוג RSA או EC.');
  }

  /** Finds which of the certificates belongs to the key, by trying it. The key itself can't be taken out of the browser any more. */
  async function ready(entry) {
    let problem = null;
    for (const der of entry.certs) {
      let c, kind, key;
      try {
        c = certificate(der);
        kind = kindOf(c.spki);
        key = await crypto.subtle.importKey('pkcs8', entry.pkcs8, kind.use, false, ['sign']);
        const test = Bytes.random(16), open = await crypto.subtle.importKey('spki', c.spki, kind.use, false, ['verify']);
        if (!await crypto.subtle.verify(kind.use, open, await crypto.subtle.sign(kind.use, key, test), test)) continue;
      } catch (e) { if (e instanceof Problem) problem = e; continue; }
      return { name: c.name || entry.alias, year: c.year, key, der };
    }
    throw problem || new Problem('בקובץ אין תעודה שמתאימה למפתח.');
  }

  /** The keys in a file: [{alias, pkcs8, certs}]. */
  async function read(file, password, keyPassword = '') {
    let all;
    try {
      const head = new DataView(file.buffer, file.byteOffset, file.byteLength).getUint32(0);
      if (head === 0xfeedfeed) all = await jks(file, password, keyPassword);
      else if (head === 0xcececece || head >>> 24 !== 0x30) throw new Error('kind');
      else all = await pkcs12(file, password, keyPassword);
    } catch (e) { throw e instanceof Problem ? e : new Problem('הקובץ הזה הוא לא קובץ חתימה שהדף מכיר. מתאימים: ‎.p12, ‎.pfx, ‎.jks, ‎.keystore.'); }
    if (!all.length) throw new Problem('בקובץ הזה אין מפתח שאפשר לחתום בו.');
    return all;
  }

  /** The signature of a certificate, or of an app, as others expect it: that of an EC key is two numbers. */
  async function sign(signer, data) {
    const kind = kindOf(certificate(signer.der).spki), s = new Uint8Array(await crypto.subtle.sign(kind.use, signer.key, data));
    return kind.rsa ? s : Der.seq(Der.int(s.subarray(0, s.length / 2)), Der.int(s.subarray(s.length / 2)));
  }

  /** A new key, for 30 years: Android wants an app's updates to be signed by the same one. */
  async function create(name) {
    const pair = await crypto.subtle.generateKey({ name: 'RSASSA-PKCS1-v1_5', modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: 'SHA-256' }, true, ['sign', 'verify']);
    const spki = new Uint8Array(await crypto.subtle.exportKey('spki', pair.publicKey)), pkcs8 = new Uint8Array(await crypto.subtle.exportKey('pkcs8', pair.privateKey));
    const time = d => { const s = d.toISOString().replace(/[-:T]|\.\d+/g, ''); return d.getUTCFullYear() < 2050 ? Der.tlv(23, Bytes.utf8(s.slice(2))) : Der.tlv(24, Bytes.utf8(s)); };
    const now = Date.now(), who = Der.seq(Der.set(Der.seq(Der.oid('2.5.4.3'), Der.tlv(12, Bytes.utf8(name)))));
    const how = Der.seq(Der.oid('1.2.840.113549.1.1.11'), Der.nothing());
    const serial = Bytes.random(8);
    serial[0] = serial[0] & 127 | 1;
    const facts = Der.seq(Der.int(serial), how, who, Der.seq(time(new Date(now - 864e5)), time(new Date(now + 30 * 365.25 * 864e5))), who, spki);
    const seal = new Uint8Array(await crypto.subtle.sign('RSASSA-PKCS1-v1_5', pair.privateKey, facts));
    return { alias: 'key', pkcs8, certs: [Der.seq(facts, how, Der.tlv(3, 0, seal))] };
  }

  /** The key as a file that other tools know too (keytool, Android Studio), closed with a password. */
  async function write(entry, password) {
    async function close(plain) {
      const salt = Bytes.random(16), iv = Bytes.random(16), rounds = 100000;
      const from = await crypto.subtle.importKey('raw', Bytes.utf8(password), 'PBKDF2', false, ['deriveKey']);
      const key = await crypto.subtle.deriveKey({ name: 'PBKDF2', hash: 'SHA-256', salt, iterations: rounds }, from, { name: 'AES-CBC', length: 256 }, false, ['encrypt']);
      const how = Der.seq(Der.oid('1.2.840.113549.1.5.13'), Der.seq(
        Der.seq(Der.oid('1.2.840.113549.1.5.12'), Der.seq(Der.octets(salt), Der.int(rounds), Der.int(32), Der.seq(Der.oid('1.2.840.113549.2.9'), Der.nothing()))),
        Der.seq(Der.oid('2.16.840.1.101.3.4.1.42'), Der.octets(iv))));
      return [how, new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-CBC', iv }, key, plain))];
    }
    const id = await sha('SHA-1', entry.certs[0]);
    const about = Der.set(Der.seq(Der.oid('1.2.840.113549.1.9.20'), Der.set(Der.tlv(30, Bytes.wide(entry.alias)))), Der.seq(Der.oid('1.2.840.113549.1.9.21'), Der.set(Der.octets(id))));
    const [how, hidden] = await close(entry.pkcs8);
    const keyBags = Der.seq(Der.seq(Der.oid(BAG + '2'), Der.tlv(0xa0, Der.seq(how, Der.octets(hidden))), about));
    const [certHow, certHidden] = await close(Der.seq(Der.seq(Der.oid(BAG + '3'), Der.tlv(0xa0, Der.seq(Der.oid('1.2.840.113549.1.9.22.1'), Der.tlv(0xa0, Der.octets(entry.certs[0])))), about)));
    const safe = Der.seq(Der.seq(Der.oid(D7), Der.tlv(0xa0, Der.octets(keyBags))),
      Der.seq(Der.oid(E7), Der.tlv(0xa0, Der.seq(Der.int(0), Der.seq(Der.oid(D7), certHow, Der.tlv(0x80, certHidden))))));
    const salt = Bytes.random(20), rounds = 10000;
    const mac = await crypto.subtle.importKey('raw', await derive('SHA-256', 3, password, salt, rounds, 32), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
    const check = new Uint8Array(await crypto.subtle.sign('HMAC', mac, safe));
    return Der.seq(Der.int(3), Der.seq(Der.oid(D7), Der.tlv(0xa0, Der.octets(safe))),
      Der.seq(Der.seq(Der.seq(Der.oid('2.16.840.1.101.3.4.2.1'), Der.nothing()), Der.octets(check)), Der.octets(salt), Der.int(rounds)));
  }

  return { read, ready, create, write, sign, certificate, kindOf };
})();
