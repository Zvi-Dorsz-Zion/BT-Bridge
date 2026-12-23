'use strict';
/*
 * Changes an app that is already made, so that its internet goes through the bridge. The app's own code isn't touched: another file of
 * code is added (android/inject), with a few lines in the manifest that make Android begin with it, and all of it is signed again.
 */
const Edit = (() => {
  const NONE = 0xffffffff, TEXT = 3, NUMBER = 0x10, OLDEST = 21;
  const START = 'com.btbridge.inject.Start', CODE = 'com.btbridge.';
  const u16 = n => new Uint8Array([n & 255, n >> 8 & 255]);
  const u32 = n => new Uint8Array([n & 255, n >> 8 & 255, n >> 16 & 255, n >>> 24]);

  // -------------------------------------------------------------------- the manifest, in Android's packed form

  /**
   * The parts of it, in order: {kind, line, note, ...}. A tag: {ns, name, attrs: [{ns, name, id, raw, type, data}], more: three numbers
   * that are copied}. Texts are in it as they are, so parts can be moved from one manifest to another.
   */
  function read(b) {
    const v = new DataView(b.buffer, b.byteOffset, b.byteLength), out = [];
    if (v.getUint16(0, true) !== 3) throw new Problem('הקובץ בנוי בצורה שלא מוכרת כאן', 'manifest');
    let strings = [], ids = [];
    const text = i => i === NONE ? null : strings[i];
    const end = Math.min(b.length, v.getUint32(4, true));
    for (let p = v.getUint16(2, true), size; p + 8 <= end; p += size) {
      const kind = v.getUint16(p, true), head = v.getUint16(p + 2, true);
      size = v.getUint32(p + 4, true);
      if (size < 8 || p + size > b.length) throw new Problem('הקובץ בנוי בצורה שלא מוכרת כאן', 'manifest');
      if (kind === 1) { strings = pool(b.subarray(p, p + size)); continue; }
      if (kind === 0x0180) { for (let i = p + head; i < p + size; i += 4) ids.push(v.getUint32(i, true)); continue; }
      if (kind < 0x0100 || kind > 0x0104) continue;
      const at = p + head, node = { kind, line: v.getUint32(p + 8, true), note: text(v.getUint32(p + 12, true)) };
      const first = v.getUint32(at, true);
      if (kind === 0x0104) Object.assign(node, { data: text(first), type: v.getUint8(at + 7), value: v.getUint32(at + 8, true) });
      else Object.assign(node, { ns: text(first), name: text(v.getUint32(at + 4, true)) });
      if (kind === 0x0102) {
        node.more = [14, 16, 18].map(i => v.getUint16(at + i, true));
        node.attrs = [];
        for (let i = 0, a = at + v.getUint16(at + 8, true); i < v.getUint16(at + 12, true); i++, a += v.getUint16(at + 10, true)) {
          const name = v.getUint32(a + 4, true), type = v.getUint8(a + 15), data = v.getUint32(a + 16, true);
          node.attrs.push({ ns: text(v.getUint32(a, true)), name: text(name), id: ids[name] || 0, raw: text(v.getUint32(a + 8, true)), type, data: type === TEXT ? text(data) : data });
        }
      }
      out.push(node);
    }
    return out;
  }

  function pool(b) {
    const v = new DataView(b.buffer, b.byteOffset, b.byteLength), narrow = !!(v.getUint32(16, true) & 256), texts = v.getUint32(20, true), out = [];
    for (let i = 0; i < v.getUint32(8, true); i++) {
      let at = texts + v.getUint32(v.getUint16(2, true) + 4 * i, true);
      if (narrow) {
        at += b[at] & 128 ? 2 : 1;
        let n = b[at++];
        if (n & 128) n = (n & 127) << 8 | b[at++];
        out.push(Bytes.text(b.subarray(at, at + n)));
      } else {
        let n = v.getUint16(at, true);
        at += 2;
        if (n & 0x8000) { n = (n & 0x7fff) << 16 | v.getUint16(at, true); at += 2; }
        out.push(new TextDecoder('utf-16le').decode(b.subarray(at, at + 2 * n)));
      }
    }
    return out;
  }

  function write(nodes) {
    // Names that Android knows by a number come first, and their numbers are written in a list of the same order.
    const names = new Map(), texts = new Map(), all = [];
    for (const n of nodes) for (const a of n.attrs || []) if (a.id && !names.has(a.id)) { names.set(a.id, all.length); all.push(a.name); }
    const text = s => {
      if (s === null || s === undefined) return u32(NONE);
      if (!texts.has(s)) { texts.set(s, all.length); all.push(s); }
      return u32(texts.get(s));
    };
    const body = nodes.map(n => {
      const about = [u32(n.line), text(n.note)];
      let rest;
      if (n.kind === 0x0104) rest = [text(n.data), u16(8), 0, n.type, u32(n.value)];
      else {
        rest = [text(n.ns), text(n.name)];
        if (n.kind === 0x0102) {
          rest.push(u16(20), u16(20), u16(n.attrs.length), ...n.more.map(u16));
          for (const a of n.attrs) rest.push(text(a.ns), a.id ? u32(names.get(a.id)) : text(a.name), text(a.raw), u16(8), 0, a.type, a.type === TEXT ? text(a.data) : u32(a.data));
        }
      }
      const b = Bytes.join(...about, ...rest);
      return Bytes.join(u16(n.kind), u16(16), u32(b.length + 8), b);
    });

    const places = [], parts = [];
    let at = 0;
    for (const s of all) {
      const wide = Bytes.wide(s);
      for (let i = 0; i < wide.length; i += 2) [wide[i], wide[i + 1]] = [wide[i + 1], wide[i]];
      const one = Bytes.join(s.length < 0x8000 ? u16(s.length) : Bytes.join(u16(s.length >> 16 | 0x8000), u16(s.length)), wide, u16(0));
      places.push(u32(at));
      parts.push(one);
      at += one.length;
    }
    const written = Bytes.join(...parts, new Uint8Array((4 - at % 4) % 4)), start = 28 + 4 * all.length;
    const strings = Bytes.join(u16(1), u16(28), u32(start + written.length), u32(all.length), u32(0), u32(0), u32(start), u32(0), ...places, written);
    const ids = Bytes.join(u16(0x0180), u16(8), u32(8 + 4 * names.size), ...[...names.keys()].map(u32));
    const inside = Bytes.join(strings, ids, ...body);
    return Bytes.join(u16(3), u16(8), u32(8 + inside.length), inside);
  }

  // -------------------------------------------------------------------- looking around in it

  const isTag = (n, name) => n.kind === 0x0102 && n.name === name;
  const attr = (n, name) => (n.attrs || []).find(a => a.name === name);
  const value = (n, name) => { const a = n && attr(n, name); return a ? a.data : undefined; };

  /** Where the tag that begins at [from] ends. */
  function endOf(nodes, from) {
    let deep = 0;
    for (let i = from; i < nodes.length; i++) {
      if (nodes[i].kind === 0x0102) deep++;
      if (nodes[i].kind === 0x0103 && --deep === 0) return i;
    }
    throw new Problem('הקובץ בנוי בצורה שלא מוכרת כאן', 'manifest');
  }

  /** The tags right inside the one that begins at [from], each with all that is in it. */
  function inside(nodes, from) {
    const out = [], end = endOf(nodes, from);
    for (let i = from + 1; i < end; i++) if (nodes[i].kind === 0x0102) { const e = endOf(nodes, i); out.push(nodes.slice(i, e + 1)); i = e; }
    return out;
  }

  /**
   * Whether the code opens plain connections by itself: java.net.Socket, made with an address or empty. Libraries that ask for the phone's
   * proxy make it in other ways. Read from the lists at the beginning of a file of code (dex).
   */
  function plain(b) {
    const v = new DataView(b.buffer, b.byteOffset, b.byteLength), n = at => v.getUint32(at, true), h = at => v.getUint16(at, true);
    const string = i => { let at = n(n(60) + 4 * i); while (b[at++] & 128); let end = at; while (b[end]) end++; return Bytes.text(b.subarray(at, end)); };
    const type = i => string(n(n(68) + 4 * i));
    let socket = -1;
    for (let i = 0; i < n(64) && socket < 0; i++) if (type(i) === 'Ljava/net/Socket;') socket = i;
    if (socket < 0) return false;
    for (let i = 0, at = n(92); i < n(88); i++, at += 8) {
      if (h(at) !== socket || string(n(at + 4)) !== '<init>') continue;
      const list = n(n(76) + 12 * h(at + 2) + 8), first = list ? type(h(list + 4)) : '';
      if (first !== 'Ljava/net/Proxy;' && first !== 'Ljava/net/SocketImpl;') return true;
    }
    return false;
  }

  const LIBRARIES = { 'libflutter.so': 'פלאטר', 'libunity.so': 'יוניטי', 'libmonodroid.so': 'קסמרין' };

  /** What is known about an app before it is changed. [stop]: why it can't be, or ''. [doubts]: why it may not work. */
  async function look(files) {
    const manifest = files.find(f => f.name === 'AndroidManifest.xml');
    if (!manifest && files.some(f => /\.apk$/i.test(f.name))) throw new Problem('האפליקציה הזו מחולקת לכמה קבצים, ואי אפשר לערוך אותה כאן', 'parts');
    if (!manifest) throw new Problem('זה לא קובץ של אפליקציה (APK)', 'apk');
    const nodes = read(await Apk.content(manifest)), tags = nodes.filter(n => n.kind === 0x0102), root = tags[0];
    const sdk = tags.find(n => n.name === 'uses-sdk'), number = (n, name, usual) => { const x = value(n, name); return typeof x === 'number' ? x : usual; };
    const about = { nodes, id: value(root, 'package'), version: value(root, 'versionName'), min: number(sdk, 'minSdkVersion', 1), target: number(sdk, 'targetSdkVersion', number(sdk, 'minSdkVersion', 1)), stop: '', doubts: [] };
    const code = [];
    for (const f of files) if (/^classes\d*\.dex$/.test(f.name)) { const b = await Apk.content(f); code.push(new TextDecoder('latin1').decode(b)); if (!about.plain) about.plain = plain(b); }
    const uses = name => code.some(c => c.includes(name));
    about.dex = code.length;
    about.web = uses('Landroid/webkit/WebView;');
    about.asks = uses('getActiveNetworkInfo') || uses('getActiveNetwork') || uses('registerDefaultNetworkCallback');

    const internet = tags.some(n => n.name === 'uses-permission' && value(n, 'name') === 'android.permission.INTERNET');
    const parts = value(root, 'split') || attr(root, 'requiredSplitTypes') || value(root, 'isSplitRequired') === NONE
      || tags.some(n => n.name === 'meta-data' && value(n, 'name') === 'com.android.vending.splits.required');
    if (tags.some(n => n.name === 'provider' && value(n, 'name') === START)) about.stop = 'האפליקציה הזו כבר עוברת דרך הגשר';
    else if (String(about.id).startsWith(CODE)) about.stop = 'האפליקציה הזו כבר עובדת דרך הגשר';
    else if (!internet) about.stop = 'האפליקציה הזו לא משתמשת באינטרנט';
    else if (parts) about.stop = 'זה רק חלק אחד מאפליקציה שמחולקת לכמה קבצים';
    else if (!code.length) about.stop = 'אין בקובץ הזה קוד של אפליקציה';

    for (const [file, name] of Object.entries(LIBRARIES)) if (files.some(f => f.name.endsWith('/' + file))) about.doubts.push(`נבנתה ב${name}, שיש לה רשת משלה`);
    if (about.plain) about.doubts.push('יש בה גם קוד שפותח חיבורים לבדו. ייתכן שחלק מהרשת שלה לא יעבור דרך הגשר, ויצא מהאינטרנט של הטלפון כשיש כזה');
    if (tags.some(n => n.name === 'application' && /(^|\.)Protected[A-Z]\w*$/.test(value(n, 'name')))) about.doubts.push('היא מוגנת מפני שינויים, וכנראה לא תיפתח');
    if (uses('Lorg/chromium/net/CronetEngine;')) about.doubts.push('יש בה רכיב רשת של גוגל (Cronet), וייתכן שחלק מהרשת שלה לא יעבור דרך הגשר');
    if (tags.some(n => attr(n, 'sharedUserId'))) about.doubts.push('היא קשורה לאפליקציות אחרות של אותו מפתח');
    if (about.target < 24) about.doubts.push(`היא מיועדת לאנדרואיד ישן, ואנדרואיד ${about.target < 23 ? 14 : 15} ומעלה לא מתקין אפליקציות כאלה`);
    return about;
  }

  function unzip(apk) { try { return Apk.readZip(apk); } catch { throw new Problem('זה לא קובץ של אפליקציה (APK)', 'apk'); } }

  /** What is known about an app, before it is changed: see look. */
  const open = async apk => look(unzip(apk));

  // -------------------------------------------------------------------- the change itself

  function change(nodes, about, part) {
    const copy = n => ({ ...n, line: 0, note: null, ...(n.attrs ? { attrs: n.attrs.map(a => ({ ...a })) } : {}) });
    const ours = part.map(copy), at = name => ours.findIndex(n => isTag(n, name));
    const app = inside(ours, at('application')), queries = at('queries'), sdk = at('uses-sdk');
    if (at('application') < 0 || queries < 0 || sdk < 0 || !app.flat().some(n => value(n, 'name') === START)) throw new Error('inject');
    for (const n of app.flat()) if (n.name === 'provider' && n.attrs) {
      // The name of a provider is one for the whole phone.
      const a = attr(n, 'authorities');
      a.data = `${about.id}.btbridge.start`;
      if (a.raw !== null) a.raw = a.data;
    }

    const out = nodes.map(n => n.attrs ? { ...n, attrs: n.attrs.map(a => ({ ...a })) } : n);
    const own = out.findIndex(n => isTag(n, 'uses-sdk'));
    // Older ones don't load a second file of code.
    if (about.min < OLDEST) {
      const from = attr(ours[sdk], 'minSdkVersion'), a = own < 0 ? null : attr(out[own], 'minSdkVersion');
      if (a) Object.assign(a, { raw: null, type: NUMBER, data: OLDEST });
      else if (own >= 0) { out[own].attrs.push({ ...from, raw: null, type: NUMBER, data: OLDEST }); out[own].attrs.sort((x, y) => (x.id || NONE) - (y.id || NONE)); }
    }
    const start = out.findIndex(n => isTag(n, 'application'));
    if (start < 0) throw new Problem('הקובץ בנוי בצורה שלא מוכרת כאן', 'manifest');
    out.splice(endOf(out, start), 0, ...app.flat());
    const before = ours.slice(queries, endOf(ours, queries) + 1);
    if (about.min < OLDEST && own < 0) {
      const tag = { ...ours[sdk], attrs: [{ ...attr(ours[sdk], 'minSdkVersion'), raw: null, type: NUMBER, data: OLDEST }] };
      before.unshift(tag, ours[endOf(ours, sdk)]);
    }
    out.splice(start, 0, ...before);
    return out;
  }

  /**
   * [apk]: the app. [part]: the built android/inject. [signer]: from KeyFile.ready. [log]: writes in the phone's log which sites are asked for.
   * Returns {apk, about}. Throws a Problem when it can't be done.
   */
  async function edit(apk, part, signer, log = false) {
    const files = unzip(apk), about = await look(files);
    if (about.stop) throw new Problem(about.stop, 'stop');
    const ours = Apk.readZip(part), get = name => { const f = ours.find(x => x.name === name); if (!f) throw new Error('inject ' + name); return Apk.content(f); };
    if (ours.some(f => f.name === 'classes2.dex')) throw new Error('inject: more than one file of code');

    // The signature of whoever made it doesn't fit any more. The rest of that folder is the app's own.
    const kept = files.filter(f => !f.name.endsWith('/') && !/^META-INF\/([^/]+\.(SF|RSA|DSA|EC)|MANIFEST\.MF)$/i.test(f.name) && f.name !== 'stamp-cert-sha256');
    const out = [];
    for (const f of kept) out.push(f.name === 'AndroidManifest.xml' ? await Apk.file(f.name, write(change(about.nodes, about, read(await get('AndroidManifest.xml'))))) : f);
    let n = 2;
    while (files.some(f => f.name === `classes${n}.dex`)) n++;
    // Packed or not, as the app's own code is: some apps tell Android to read it right out of the file.
    out.push(await Apk.file(`classes${n}.dex`, await get('classes.dex'), files.find(f => f.name === 'classes.dex').method !== 0));
    out.push(await Apk.file('assets/btbridge/netfree_ca.pem', await get('assets/netfree_ca.pem')));
    out.push(await Apk.file('assets/btbridge/inject.json', Bytes.utf8(JSON.stringify({ web: about.web, net: about.asks, log }))));
    return { apk: await Apk.finish(out, signer, about.min < 24), about };
  }

  return { edit, open, read, write };
})();
