'use strict';
/*
 * Makes an app from the template (android/site): puts in the address, the name, the icon and the package name, and signs it.
 * An APK is a zip. What isn't changed is copied as it is, still packed. The two signatures: the old one (v1, the files in META-INF) for
 * Android 5 and 6, and v2 (a block before the zip's list) from Android 7.
 */
const Apk = (() => {
  // What the template has in the places that are filled in (android/site: build.gradle.kts, AndroidManifest.xml).
  const PACKAGE = 'com.btbridge.site.template', NAME = '@@name@@', VERSION = '@@version@@';
  const FULL_ICON = 432, OLD_ICON = 192;

  const view = b => new DataView(b.buffer, b.byteOffset, b.byteLength);
  const u16 = n => new Uint8Array([n & 255, n >> 8 & 255]);
  const u32 = n => new Uint8Array([n & 255, n >> 8 & 255, n >> 16 & 255, n >>> 24]);
  const pipe = async (b, stream) => new Uint8Array(await new Response(new Blob([b]).stream().pipeThrough(stream)).arrayBuffer());
  const pack = b => pipe(b, new CompressionStream('deflate-raw'));
  const unpack = b => pipe(b, new DecompressionStream('deflate-raw'));

  const CRC = Uint32Array.from({ length: 256 }, (_, n) => { for (let i = 0; i < 8; i++) n = n & 1 ? n >>> 1 ^ 0xedb88320 : n >>> 1; return n; });
  function crc(b) { let c = -1; for (const x of b) c = c >>> 8 ^ CRC[(c ^ x) & 255]; return (c ^ -1) >>> 0; }

  // -------------------------------------------------------------------- zip

  /** The files: {name, method (0: as it is, 8: packed), crc, size, data: as it is in the zip}. */
  function readZip(b) {
    const v = view(b);
    let end = b.length - 22;
    while (end >= 0 && v.getUint32(end, true) !== 0x06054b50) end--;
    if (end < 0) throw new Error('zip');
    const out = [];
    for (let at = v.getUint32(end + 16, true), n = v.getUint16(end + 10, true); n > 0; n--) {
      if (v.getUint32(at, true) !== 0x02014b50) throw new Error('zip');
      const packed = v.getUint32(at + 20, true), names = v.getUint16(at + 28, true), local = v.getUint32(at + 42, true);
      const from = local + 30 + v.getUint16(local + 26, true) + v.getUint16(local + 28, true);
      out.push({ name: Bytes.text(b.subarray(at + 46, at + 46 + names)), method: v.getUint16(at + 10, true), crc: v.getUint32(at + 16, true),
        size: v.getUint32(at + 24, true), data: b.subarray(from, from + packed) });
      at += 46 + names + v.getUint16(at + 30, true) + v.getUint16(at + 32, true);
    }
    return out;
  }

  const content = f => f.method === 0 ? f.data : unpack(f.data);

  async function file(name, data, packed = true) {
    return { name, method: packed ? 8 : 0, crc: crc(data), size: data.length, data: packed ? await pack(data) : data };
  }

  /** The three parts of the zip: the files, their list, and the end. The signature goes between the first two. */
  function writeZip(files) {
    const body = [], list = [];
    let at = 0;
    const DATE = u32(0x5c210000); // 1 January 2026: the same app comes out the same
    for (const f of files) {
      const name = Bytes.utf8(f.name), about = Bytes.join(u16(f.method), DATE, u32(f.crc), u32(f.data.length), u32(f.size), u16(name.length));
      // Android reads what isn't packed right out of the file, and wants it to begin at a multiple of 4; machine code, of a page.
      const step = f.name.endsWith('.so') ? 16384 : 4, pad = f.method === 0 ? (step - (at + 30 + name.length) % step) % step : 0;
      const head = Bytes.join(u32(0x04034b50), u16(20), u16(0x800), about, u16(pad), name, new Uint8Array(pad));
      list.push(u32(0x02014b50), u16(20), u16(20), u16(0x800), about, u16(0), u16(0), u16(0), u16(0), u32(0), u32(at), name);
      body.push(head, f.data);
      at += head.length + f.data.length;
    }
    const all = Bytes.join(...list);
    return { body: Bytes.join(...body), list: all, end: start => Bytes.join(u32(0x06054b50), u32(0), u16(files.length), u16(files.length), u32(all.length), u32(start), u16(0)) };
  }

  // -------------------------------------------------------------------- the manifest, in Android's packed form

  const VERSION_CODE = 0x0101021b;

  /** Replaces whole texts by [change], and the number of the version. */
  function editManifest(b, change, number) {
    const v = view(b), pool = 8;
    if (v.getUint16(0, true) !== 3 || v.getUint16(pool, true) !== 1) throw new Error('manifest');
    const count = v.getUint32(pool + 8, true), narrow = !!(v.getUint32(pool + 16, true) & 256), size = v.getUint32(pool + 4, true);
    if (v.getUint32(pool + 12, true)) throw new Error('manifest');
    const texts = pool + v.getUint32(pool + 20, true), strings = [];
    for (let i = 0; i < count; i++) {
      let at = texts + v.getUint32(pool + 28 + 4 * i, true);
      if (narrow) {
        at += b[at] & 128 ? 2 : 1;
        let n = b[at++];
        if (n & 128) n = (n & 127) << 8 | b[at++];
        strings.push(Bytes.text(b.subarray(at, at + n)));
      } else {
        let n = v.getUint16(at, true);
        at += 2;
        if (n & 0x8000) { n = (n & 0x7fff) << 16 | v.getUint16(at, true); at += 2; }
        strings.push(new TextDecoder('utf-16le').decode(b.subarray(at, at + 2 * n)));
      }
    }

    // Written again in the wide form, which every Android reads.
    const places = [], parts = [];
    let at = 0;
    for (const old of strings) {
      const s = change(old), wide = Bytes.wide(s);
      for (let i = 0; i < wide.length; i += 2) [wide[i], wide[i + 1]] = [wide[i + 1], wide[i]];
      const one = Bytes.join(s.length < 0x8000 ? u16(s.length) : Bytes.join(u16(s.length >> 16 | 0x8000), u16(s.length)), wide, u16(0));
      places.push(u32(at));
      parts.push(one);
      at += one.length;
    }
    const written = Bytes.join(...parts, new Uint8Array((4 - at % 4) % 4)), start = 28 + 4 * count;
    const rest = b.slice(pool + size), r = view(rest);

    let ids = [], set = false;
    for (let p = 0; p < rest.length; p += r.getUint32(p + 4, true)) {
      const kind = r.getUint16(p, true);
      if (kind === 0x0180) for (let i = p + 8; i < p + r.getUint32(p + 4, true); i += 4) ids.push(r.getUint32(i, true));
      if (kind !== 0x0102 || set) continue;
      // The first tag is the manifest itself.
      for (let i = 0, a = p + 16 + r.getUint16(p + 24, true); i < r.getUint16(p + 28, true); i++, a += r.getUint16(p + 26, true))
        if (ids[r.getUint32(a + 4, true)] === VERSION_CODE) { r.setUint32(a + 16, number, true); set = true; }
    }
    if (!set) throw new Error('manifest');
    const chunk = Bytes.join(u16(1), u16(28), u32(start + written.length), u32(count), u32(0), u32(0), u32(start), u32(0), ...places, written);
    return Bytes.join(u16(3), u16(8), u32(8 + chunk.length + rest.length), chunk, rest);
  }

  /** The width of a PNG, or 0. */
  const widthOf = b => b.length > 24 && view(b).getUint32(0) === 0x89504e47 ? view(b).getUint32(16) : 0;

  // -------------------------------------------------------------------- signatures

  /** Lines of a manifest are at most 70 letters, and go on after a space. */
  function line(text) {
    const b = Bytes.utf8(text), out = [];
    for (let at = 0; at < b.length;) { const n = at ? 69 : 70; if (at) out.push(new Uint8Array([32])); out.push(b.subarray(at, at + n), new Uint8Array([13, 10])); at += n; }
    return Bytes.join(...out);
  }

  async function signOld(files, signer) {
    const section = [], by = 'Created-By: 1.0 (BtBridge)', gap = new Uint8Array([13, 10]);
    for (const f of files) section.push([f.name, Bytes.join(line('Name: ' + f.name), line('SHA-256-Digest: ' + Bytes.base64(await sha('SHA-256', await content(f)))), gap)]);
    const all = Bytes.join(line('Manifest-Version: 1.0'), line(by), gap, ...section.map(s => s[1]));
    // The third line: whoever knows v2 has to look for it too, so nobody can take it off.
    const sums = [line('Signature-Version: 1.0'), line(by), line('SHA-256-Digest-Manifest: ' + Bytes.base64(await sha('SHA-256', all))), line('X-Android-APK-Signed: 2'), gap];
    for (const [name, s] of section) sums.push(line('Name: ' + name), line('SHA-256-Digest: ' + Bytes.base64(await sha('SHA-256', s))), gap);
    const sf = Bytes.join(...sums), c = KeyFile.certificate(signer.der), rsa = KeyFile.kindOf(c.spki).rsa;
    const sha256 = Der.seq(Der.oid('2.16.840.1.101.3.4.2.1'), Der.nothing());
    const how = rsa ? Der.seq(Der.oid('1.2.840.113549.1.1.1'), Der.nothing()) : Der.seq(Der.oid('1.2.840.10045.4.3.2'));
    const block = Der.seq(Der.oid('1.2.840.113549.1.7.2'), Der.tlv(0xa0, Der.seq(Der.int(1), Der.set(sha256), Der.seq(Der.oid('1.2.840.113549.1.7.1')), Der.tlv(0xa0, signer.der),
      Der.set(Der.seq(Der.int(1), Der.seq(c.issuer, c.serial), sha256, how, Der.octets(await KeyFile.sign(signer, sf)))))));
    return [await file('META-INF/MANIFEST.MF', all), await file('META-INF/CERT.SF', sf), await file('META-INF/CERT.' + (rsa ? 'RSA' : 'EC'), block)];
  }

  const long = (...p) => { const b = Bytes.join(...p); return Bytes.join(u32(b.length), b); };

  async function signBlock(zip, signer) {
    const MEGA = 1 << 20, sums = [];
    // For the sum, the end is as if the list began where the signature does. That is what it says before there is one.
    for (const part of [zip.body, zip.list, zip.end(zip.body.length)])
      for (let at = 0; at < part.length; at += MEGA) { const c = part.subarray(at, at + MEGA); sums.push(await sha('SHA-256', Bytes.join(0xa5, u32(c.length), c))); }
    const digest = await sha('SHA-256', Bytes.join(0x5a, u32(sums.length), ...sums));
    const c = KeyFile.certificate(signer.der), way = u32(KeyFile.kindOf(c.spki).rsa ? 0x0103 : 0x0201);
    const facts = Bytes.join(long(long(way, long(digest))), long(long(signer.der)), long());
    const value = long(long(long(facts), long(long(way, long(await KeyFile.sign(signer, facts)))), long(c.spki)));
    const pair = Bytes.join(u32(value.length + 4), u32(0), u32(0x7109871a), value), size = Bytes.join(u32(pair.length + 24), u32(0));
    return Bytes.join(size, pair, size, Bytes.utf8('APK Sig Block 42'));
  }

  // -------------------------------------------------------------------- all of it

  /** An APK of these files, signed. [old]: also in the way of Android 5 and 6, which has to open every file. */
  async function finish(files, signer, old = true) {
    const zip = writeZip(old ? [...await signOld(files, signer), ...files] : files), block = await signBlock(zip, signer);
    return Bytes.join(zip.body, block, zip.list, zip.end(zip.body.length + block.length));
  }

  /**
   * [app]: {url, name, id: the package name, there, phone, only, version: a number that grows, versionName, icons: {full, old} as PNG}.
   * [signer]: from KeyFile.ready. Returns the APK.
   */
  async function make(template, app, signer) {
    const files = [], found = { manifest: 0, site: 0, full: 0, old: 0, name: 0, id: 0 };
    for (const f of readZip(template)) {
      // The template's own signature, and what the building tools left there.
      if (f.name.startsWith('META-INF/')) continue;
      if (f.name === 'AndroidManifest.xml') {
        const change = s => {
          if (s === NAME) { found.name++; return app.name; }
          if (s === VERSION) return app.versionName;
          if (s === PACKAGE || s.startsWith(PACKAGE + '.')) { found.id++; return app.id + s.slice(PACKAGE.length); }
          return s;
        };
        files.push(await file(f.name, editManifest(await content(f), change, app.version)));
        found.manifest++;
      } else if (f.name === 'assets/site.json') {
        files.push(await file(f.name, Bytes.utf8(JSON.stringify({ url: app.url, there: !!app.there, phone: !!app.phone, only: !!app.only }))));
        found.site++;
      } else {
        // The building tools give the pictures other names, so they are known by their size.
        const wide = f.name.startsWith('res/') ? widthOf(await content(f)) : 0, kind = wide === FULL_ICON ? 'full' : wide === OLD_ICON ? 'old' : '';
        files.push(kind ? await file(f.name, app.icons[kind], false) : f);
        if (kind) found[kind]++;
      }
    }
    if (Object.values(found).some(n => !n)) throw new Error('template ' + JSON.stringify(found));
    return finish(files, signer);
  }

  return { make, readZip, content, file, finish, FULL_ICON, OLD_ICON };
})();
