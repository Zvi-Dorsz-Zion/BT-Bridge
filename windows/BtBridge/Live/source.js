// Runs inside the page on the computer, after record.js (RR), in a world of its own: the page doesn't see it.
// Starts and stops the recording, takes out of it what must not leave the computer, and adds what a recording from another
// world can't see. PROTOCOL.md section 7, "העתק חי". The other half is LivePage.cs.
globalThis.btbLiveOn = 1;
// A closed shadow: scripts can't reach it, but the control interface can, and hands it to us (closed). The recording asks for
// this property, and only in our world does it answer.
const closedRoots = new WeakMap(), asked = new WeakSet();
{
  const d = Object.getOwnPropertyDescriptor(Element.prototype, 'shadowRoot');
  Object.defineProperty(Element.prototype, 'shadowRoot', { ...d, get() { return d.get.call(this) || closedRoots.get(this) || null; } });
}
const record = RR.record, mirror = record.mirror;
const T = { FULL: 2, INC: 3, META: 4, CUSTOM: 5 }, S = { MUT: 0, SCROLL: 3, SIZE: 4, INPUT: 5, RULE: 8, ADOPT: 15 };
// Very large messages are hard on the control interface: they go in parts.
const PART = 300000; let bigNo = 0;
const send = o => {
  try {
    const s = JSON.stringify(o); if (s.length <= PART) return btbSend(s);
    const id = ++bigNo, n = Math.ceil(s.length / PART); for (let i = 0; i < n; i++) btbSend(JSON.stringify({ part: [id, i, n], s: s.slice(i * PART, (i + 1) * PART) }));
  } catch (e) { if (o.type === T.FULL) failed(e); }
};
/** The page can't be copied (elements nested thousands deep, for one): the phone gets pictures of it, and not nothing. */
const failed = e => btbSend(JSON.stringify({ type: T.CUSTOM, data: { tag: 'failed', payload: { id: 0, why: String(e).slice(0, 200) } } }));

// ---------------------------------------------------------------- cleaning, before anything is sent

const passwords = new WeakSet(); // also after the page shows the password as text
const isPassword = n => {
  if (n && n.tagName === 'INPUT' && n.type === 'password') passwords.add(n);
  return !!n && passwords.has(n);
};
const secret = n => isPassword(n) || (n && n.tagName === 'INPUT' && n.type === 'hidden');
const shown = new WeakMap(); // picture -> the address that was sent
const values = new WeakMap(); // field -> the last value that was sent
const valueKey = n => n.value + '\0' + n.checked;

function fixImage(n, a) {
  const cur = n.currentSrc || '';
  delete a.srcset; delete a.sizes; delete a.loading;
  // Not loaded here yet: no address, and when it is loaded it will be sent. Its place is already kept, by width and height.
  if (!cur || (!n.naturalWidth && !n.complete)) {
    const s = k => parseInt(n.getAttribute(k)) || 0;
    a.src = `data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg' width='${s('width') || 1}' height='${s('height') || 1}'/>`; shown.delete(n); return;
  }
  if (cur.startsWith('blob:')) { a.src = ''; blob(n, cur); }
  else { a.src = cur.startsWith('data:') && cur.length > 3000 ? inside(cur) : cur; if (n.naturalWidth) a['data-btb-size'] = n.naturalWidth + 'x' + n.naturalHeight; }
  shown.set(n, cur);
}
/** A large picture written in the page itself stays here, and is sent only if the phone gets to it. */
const mine = Math.random().toString(36).slice(2, 10), embedded = [], embeddedAt = new Map();
function inside(url) { let i = embeddedAt.get(url); if (i === undefined) { i = embedded.push(url) - 1; embeddedAt.set(url, i); } return 'https://btb.local/d/' + mine + '/' + i; }
async function blob(n, url) {
  try {
    const b = await (await fetch(url)).blob();
    if (b.size > 3e6) return;
    const r = new FileReader();
    r.onload = () => attr(n, { src: r.result.length > 3000 ? inside(r.result) : r.result });
    r.readAsDataURL(b);
  } catch (e) { }
}
const outside = u => /^https?:/.test(u || '') && u.split('#')[0] !== location.href.split('#')[0];

/**
 * The phone has free fonts under the names of the Windows ones, but a general name (sans-serif) can't be given a font there.
 * So the font that Windows takes for it is written before it. LivePage.cs does the same to style files.
 */
const FONT = { 'sans-serif': 'Arial', 'serif': '"Times New Roman"', 'system-ui': '"Segoe UI"' };
const named = css => css && css.replace(/((?:font(?:-family)?|--[\w-]+)\s*:)([^;{}]*)/g, (m, p, v) => /serif|system-ui/.test(v) ? p + family(v) : m);
const family = v => v.replace(/"[^"]*"|'[^']*'|(?<![\w-])(?:sans-serif|serif|system-ui)(?![\w-])/g, x => FONT[x] ? FONT[x] + ',' + x : x);

function cleanAttrs(n, a, tag) {
  for (const k in a) if (/^on/i.test(k) || k === 'nonce' || k === 'integrity' || k === 'crossorigin') delete a[k];
  if (typeof a.style === 'string') a.style = named(a.style);
  if (!n || !n.tagName) return;
  if (tag === 'img' && n instanceof HTMLImageElement) fixImage(n, a);
  if (tag === 'source' && n.parentNode && n.parentNode.nodeName === 'PICTURE') { delete a.srcset; delete a.media; delete a.src; }
  if (secret(n)) { delete a.value; a['data-btb-secret'] = '1'; }
  if (tag === 'a' && a.href) a.href = '#'; // the link opens on the computer: its address has no business in the phone
  if (tag === 'link' && !/stylesheet/i.test(a.rel || n.rel)) delete a.href; // icons and loading ahead: not part of the picture
  if (tag === 'form') delete a.action;
  if (tag === 'video' || tag === 'audio') { for (const k in a) if (k.startsWith('rr_media')) delete a[k]; delete a.src; delete a.autoplay; a.preload = 'none'; }
  if (tag === 'video') delete a.controls; // there is nothing to play on the phone: only the picture that the site shows before it
  if (tag === 'use') for (const k of ['href', 'xlink:href']) if (outside(a[k])) a[k] = 'https://btb.local/r/' + encodeURIComponent(a[k]);
}

/** The style as it was written, unless the page's code changed it. What the browser gives back (cssText) loses details, such as a border written with var(). */
function original(n) {
  const text = n.textContent; if (!text.trim() || !n.sheet) return null;
  try {
    const s = new CSSStyleSheet(); s.replaceSync(text.replace(/@import[^;]+;/g, ''));
    if (s.cssRules.length !== [...n.sheet.cssRules].filter(r => !(r instanceof CSSImportRule)).length) return null;
  } catch (e) { return null; }
  return absolute(text);
}
/** Named by its content: the same style in several frames or pages is one file. */
function hash(s) { let a = 0x811c9dc5, b = 5381; for (let i = 0; i < s.length; i++) { const c = s.charCodeAt(i); a = Math.imul(a ^ c, 16777619); b = Math.imul(b, 33) + c | 0; } return (a >>> 0).toString(36) + (b >>> 0).toString(36) + s.length.toString(36); }
const hashes = [], sheetTexts = [], sheetAt = new Map();
const absolute = text => text.replace(/url\(\s*(['"]?)(?!data:|https?:|blob:|#)([^'")]+)\1\s*\)/g, (m, q, u) => { try { return `url("${new URL(u, document.baseURI).href}")`; } catch (e) { return m; } });

function clean(sn) {
  const n = mirror.getNode(sn.id);
  if (sn.type === 3 && n && n.parentNode && n.parentNode.nodeName === 'STYLE') sn.textContent = named(sn.textContent);
  if (sn.type === 2) {
    const tag = sn.tagName;
    cleanAttrs(n, sn.attributes, tag);
    if (n && tag.includes('-')) { try { if (n.matches(':defined')) { sn.isCustom = true; defined.add(n); } } catch (e) { } }
    if (tag === 'style' && n && n.childNodes.length === 1 && n.textContent.length > 20000) {
      // A large style is a file of its own, that the phone can keep, and not a part of the structure. Gmail has one of 4.3 MB.
      const raw = n.textContent; let i = sheetAt.get(raw);
      if (i === undefined) { i = sheetTexts.push(named(absolute(raw))) - 1; sheetAt.set(raw, i); hashes[i] = hash(sheetTexts[i]); }
      sn.tagName = 'link'; sn.childNodes = []; delete sn.attributes._cssText;
      Object.assign(sn.attributes, { rel: 'stylesheet', href: 'https://btb.local/c/' + hashes[i] });
    } else if (sn.attributes._cssText) sn.attributes._cssText = named(tag === 'style' && n && original(n) || sn.attributes._cssText);
    if (tag === 'canvas' && n && n.getBoundingClientRect) {
      // Without scripts a canvas isn't drawn at all: on the phone it is a picture of the same size.
      const r = n.getBoundingClientRect(); let url = '';
      try { if (n.width * n.height > 0 && n.width * n.height < 4e6) url = n.toDataURL('image/webp', .8); } catch (e) { }
      sn.tagName = 'img';
      sn.attributes = { ...sn.attributes, src: url.length > 3000 ? inside(url) : url, 'data-btb-size': n.width + 'x' + n.height, 'data-btb-canvas': '1', style: (sn.attributes.style || '') + `;width:${r.width}px;height:${r.height}px` };
      delete sn.attributes.rr_dataURL; sn.childNodes = [];
    }
    if (n && 'value' in n && /^(input|textarea|select)$/.test(tag)) values.set(n, valueKey(n));
  }
  for (const c of sn.childNodes || []) clean(c);
}

// ---------------------------------------------------------------- the recording

/**
 * An anchor: which element is now at 40% of the screen's height, and which part of it. The phone's fonts are not the same, so
 * the same scroll number is another place in the page there. The phone has the same two functions (phone.js).
 */
function anchorOf(doc, idOf) {
  const w = doc.defaultView, e = doc.scrollingElement || doc.documentElement, vy = Math.round(w.innerHeight * .4);
  if (e.scrollTop < 2) return { edge: 'top' }; if (e.scrollTop + w.innerHeight > e.scrollHeight - 2) return { edge: 'end' };
  for (const x of [.5, .25, .75]) for (const n of doc.elementsFromPoint(w.innerWidth * x, vy)) {
    if (n === e || n === doc.body) break; let fixed = false; for (let p = n; p && p !== e; p = p.parentElement) if (/fixed|sticky/.test(w.getComputedStyle(p).position)) { fixed = true; break; }
    const id = idOf(n); if (fixed || !(id > 0)) continue; const r = n.getBoundingClientRect(); if (r.height > 0) return { at: id, f: (vy - r.top) / r.height, v: .4 };
  }
  return undefined;
}
/** Where to scroll to here, for the same part of the same element to be at the same height of the screen. */
function anchorTop(doc, a, n, y) {
  const w = doc.defaultView, e = doc.scrollingElement || doc.documentElement; if (a.edge === 'top') return 0; if (a.edge === 'end') return e.scrollHeight - w.innerHeight;
  if (!n || !n.isConnected || !n.getBoundingClientRect) return y; const r = n.getBoundingClientRect(); return r.height ? e.scrollTop + r.top + r.height * a.f - w.innerHeight * a.v : y;
}

const lastPhoneScroll = new Map(); let sized = '';
/** The size the page is arranged by. innerWidth is another one when the page is wider than the screen. */
function size() { const e = document.compatMode === 'BackCompat' && document.body || document.documentElement; return { width: e.clientWidth || innerWidth, height: e.clientHeight || innerHeight }; }
function emit(e) {
  const d = e.data;
  if (e.type === T.META || (e.type === T.INC && d.source === S.SIZE)) { Object.assign(d, size()); sized = d.width + 'x' + d.height; if (e.type === T.META) d.href = ''; }
  if (e.type === T.FULL) { sheets = new WeakMap(); adopted = new WeakMap(); open.clear(); marked = ''; clean(d.node); later(); }
  else if (e.type === T.INC) {
    if (d.source === S.MUT) {
      for (const a of d.adds) clean(a.node);
      for (const t of d.texts) { const n = mirror.getNode(t.id); if (n && n.parentNode && n.parentNode.nodeName === 'STYLE') t.value = named(t.value); }
      for (const a of d.attributes) {
        const n = mirror.getNode(a.id), st = a.attributes.style;
        if (st && typeof st === 'object' && typeof st['font-family'] === 'string') st['font-family'] = family(st['font-family']);
        if (st !== undefined && Object.keys(a.attributes).length === 1) { if (typeof st === 'string') a.attributes.style = named(st); continue; }
        const tag = n && n.tagName ? n.tagName.toLowerCase() : '';
        if (tag === 'img' && !('src' in a.attributes) && !('srcset' in a.attributes)) { for (const k in a.attributes) if (/^on/i.test(k)) delete a.attributes[k]; delete a.attributes.loading; }
        else cleanAttrs(n, a.attributes, tag);
        if (secret(n)) delete a.attributes['data-btb-secret'];
      }
      if (d.adds.length) later();
    } else if (d.source === S.INPUT) {
      const n = mirror.getNode(d.id);
      if (secret(n)) d.text = '';
      if (n) values.set(n, valueKey(n));
    } else if (d.source === S.SCROLL) {
      const p = lastPhoneScroll.get(d.id);
      if (p && Math.abs(p.x - d.x) < 2 && Math.abs(p.y - d.y) < 2) return; // the phone asked for it, and is already there
      if (window === top && mirror.getNode(d.id) === document) d.a = anchorOf(document, x => mirror.getId(x));
    } else if (d.source === S.ADOPT) return; // the regular check below sends these
  }
  send(e);
}
const inc = data => send({ type: T.INC, timestamp: Date.now(), data });
const attr = (n, attributes) => { const id = mirror.getId(n); if (id > 0) inc({ source: S.MUT, adds: [], removes: [], texts: [], attributes: [{ id, attributes }] }); };
const custom = (tag, payload) => send({ type: T.CUSTOM, timestamp: Date.now(), data: { tag, payload } });

// ---------------------------------------------------------------- what the recording can't see from another world: a check twice a second

let sheets = new WeakMap(), adopted = new WeakMap(), styleNo = 0;
const styleIds = new WeakMap(), sheetRules = new WeakMap();
const defined = new WeakSet(), open = new Set(), waiting = new Set();
const text = r => { try { return named(r.cssText); } catch (e) { return ''; } };

function roots() {
  const out = [document];
  const walk = root => {
    const w = document.createTreeWalker(root, NodeFilter.SHOW_ELEMENT);
    for (let n; n = w.nextNode();) {
      if (n.shadowRoot) { out.push(n.shadowRoot); walk(n.shadowRoot); }
      else if (n.tagName === 'IFRAME') { try { const d = n.contentDocument; if (d && d.documentElement && mirror.getId(d) > 0) { out.push(d); walk(d); } } catch (e) { } }
    }
  };
  walk(document);
  return out;
}

function diffRules(old, now) {
  let a = 0, z = 0;
  while (a < old.length && a < now.length && old[a] === now[a]) a++;
  while (z < old.length - a && z < now.length - a && old[old.length - 1 - z] === now[now.length - 1 - z]) z++;
  const removes = [], adds = [];
  for (let i = old.length - z - 1; i >= a; i--) removes.push({ index: i });
  for (let i = a; i < now.length - z; i++) adds.push({ rule: text(now[i]), index: i });
  return { removes, adds };
}

function pollSheet(sheet) {
  const owner = sheet.ownerNode; if (!owner || !(mirror.getId(owner) > 0)) return;
  let now; try { now = [...sheet.cssRules]; } catch (e) { return; }
  const was = sheets.get(owner), content = owner.textContent.length;
  sheets.set(owner, { sheet, rules: now, content });
  if (!was || was.sheet !== sheet || was.content !== content) return; // new, or its text changed, and that is recorded as usual
  if (was.rules.length === now.length && was.rules.every((r, i) => r === now[i])) return;
  const { removes, adds } = diffRules(was.rules, now), id = mirror.getId(owner);
  if (removes.length) inc({ source: S.RULE, id, removes });
  if (adds.length) inc({ source: S.RULE, id, adds });
}

function pollAdopted(root) {
  const list = [...(root.adoptedStyleSheets || [])], was = adopted.get(root);
  const id = mirror.getId(root.host || root); if (!(id > 0)) return;
  const styles = [], all = rules => rules.map((r, index) => ({ rule: text(r), index }));
  let same = was && was.length === list.length;
  const ids = list.map((s, i) => {
    let n = styleIds.get(s);
    const rules = [...s.cssRules], old = sheetRules.get(s);
    if (!n) { n = 900000 + ++styleNo; styleIds.set(s, n); styles.push({ styleId: n, rules: all(rules) }); }
    else if (!was || !was.includes(n)) styles.push({ styleId: n, rules: all(rules) });
    else if (old && (old.length !== rules.length || old.some((r, k) => r !== rules[k]))) {
      const d = diffRules(old, rules);
      if (d.removes.length) inc({ source: S.RULE, styleId: n, removes: d.removes });
      if (d.adds.length) inc({ source: S.RULE, styleId: n, adds: d.adds });
    }
    sheetRules.set(s, rules);
    if (same && was[i] !== n) same = false;
    return n;
  });
  if (same || (!was && !ids.length)) return;
  adopted.set(root, ids);
  inc({ source: S.ADOPT, id, styleIds: ids, styles });
}

/** The places that "search in the page" (PageWatch.cs) marked. The marks are not part of the page, so they go by themselves. */
let marked = '';
function pollMarks() {
  if (window !== top || !CSS.highlights) return;
  const at = r => { const a = mirror.getId(r.startContainer), z = mirror.getId(r.endContainer); return a > 0 && z > 0 ? [a, r.startOffset, z, r.endOffset] : null; };
  const all = [...(CSS.highlights.get('btb-find') || [])], now = [...(CSS.highlights.get('btb-now') || [])][0];
  const o = { all: all.map(at).filter(x => x), i: -1 }, key = now && JSON.stringify(at(now));
  if (key) o.i = o.all.findIndex(x => JSON.stringify(x) === key);
  const s = JSON.stringify(o); if (s === marked || (!marked && !o.all.length)) return;
  marked = s; custom('find', { id: 0, ...o });
}

function poll() {
  if (!stopRecording || document.visibilityState !== 'visible') return;
  const now = size();
  if (window === top && sized && sized !== now.width + 'x' + now.height) { sized = now.width + 'x' + now.height; inc({ source: S.SIZE, ...now }); }
  for (const root of roots()) {
    for (const s of root.styleSheets) pollSheet(s);
    pollAdopted(root);
    for (const n of root.querySelectorAll('input,textarea,select')) {
      const id = mirror.getId(n); if (!(id > 0)) continue;
      const k = valueKey(n);
      if (values.get(n) === k) continue;
      values.set(n, k);
      inc({ source: S.INPUT, id, text: secret(n) ? '' : n.value, isChecked: !!n.checked });
    }
    for (const n of root.images || root.querySelectorAll('img')) {
      if (!n.currentSrc || !n.complete || shown.get(n) === n.currentSrc || !(mirror.getId(n) > 0)) continue;
      const a = {}; fixImage(n, a); if (a.src) attr(n, a);
    }
    for (const n of root.querySelectorAll('video,canvas')) if (!areas.has(n)) { areas.set(n, 0); eye.observe(n); }
    for (const n of root.querySelectorAll('[popover]')) {
      const id = mirror.getId(n); if (!(id > 0)) continue;
      const on = n.matches(':popover-open');
      if (on === open.has(n)) continue;
      on ? open.add(n) : open.delete(n); custom('popover', { id, open: on });
    }
    for (const n of root.querySelectorAll(':not(:defined)')) waiting.add(n);
    // An empty element that takes up room: maybe there is a closed shadow in it. Asked once for each element.
    for (const n of root.querySelectorAll('div:empty,span:empty,section:empty,article:empty,aside:empty,p:empty')) if (!asked.has(n) && live.suspects.length < 40 && !n.shadowRoot && n.offsetHeight > 8 && n.offsetWidth > 8) { asked.add(n); live.suspects.push(n); }
  }
  for (const n of waiting) {
    if (!n.isConnected) { waiting.delete(n); continue; }
    if (n.matches(':defined')) { waiting.delete(n); const id = mirror.getId(n); if (id > 0) custom('define', { id, name: n.localName }); }
  }
  if (live.suspects.length && !live.checking) { live.checking = 1; custom('suspects', { id: 0 }); }
  pollMarks(); measure();
}

/**
 * Films, and drawings that the page's code makes, are not in the copy. How much of the screen they take, in pixels of the page,
 * is told when it changes. Measured from here also in a frame of another site: the browser knows what of it can really be seen.
 */
const areas = new Map(); let told = '0,0';
const eye = new IntersectionObserver(l => { for (const x of l) areas.set(x.target, x.intersectionRect.width * x.intersectionRect.height); }, { threshold: [0, .1, .25, .5, .75, 1] });
/** A film without sound that goes round and round, or a drawing that can't be touched, is only a decoration. */
const plain = n => n.tagName === 'VIDEO' ? n.autoplay && n.loop && n.muted && !n.controls : getComputedStyle(n).pointerEvents === 'none';
function measure() {
  let video = 0, canvas = 0;
  for (const [n, area] of areas) {
    if (!n.isConnected) { eye.unobserve(n); areas.delete(n); continue; }
    if (area < 1 || plain(n) || !n.checkVisibility({ opacityProperty: true, visibilityProperty: true })) continue;
    if (n.tagName === 'VIDEO') video += area; else canvas += area;
  }
  const s = Math.round(video) + ',' + Math.round(canvas); if (s === told) return;
  told = s; custom('uncopied', { id: 0, video, canvas, screen: innerWidth * innerHeight });
}
let soon = 0;
function later() { clearTimeout(soon); soon = setTimeout(poll, 60); }

// ---------------------------------------------------------------- what the phone asks for

/** The point (x,y) inside the frame f, in the page that holds it. If it is outside the screen, that page scrolls to it. */
function inView(f, x, y) {
  const at = () => { const r = f.getBoundingClientRect(); return { x: r.left + f.clientLeft + x, y: r.top + f.clientTop + y }; };
  const w = f.ownerDocument.defaultView; let p = at();
  if (p.y < 0 || p.y >= w.innerHeight || p.x < 0 || p.x >= w.innerWidth) { w.scrollBy({ left: p.x < 0 || p.x >= w.innerWidth ? p.x - w.innerWidth / 2 : 0, top: p.y - w.innerHeight / 2, behavior: 'instant' }); p = at(); }
  return p;
}

const live = {
  suspects: [], checking: 0,
  /** The frame can be seen, or is near the screen. */
  shown(id) { const f = mirror.getNode(id); if (!f || !f.isConnected) return false; const r = f.getBoundingClientRect(); return r.width > 4 && r.height > 4 && f.checkVisibility({ opacityProperty: true, visibilityProperty: true }) && r.right > 0 && r.left < innerWidth && r.bottom > -innerHeight && r.top < innerHeight * 2; },
  sheet(h, from) { const i = hashes.indexOf(h); return i >= 0 ? sheetTexts[i].slice(from, from + PART) : null; },
  embedded: (who, i, from) => who === mine && embedded[i] ? embedded[i].slice(from, from + PART) : null,
  closed(root) { closedRoots.set(root.host, root); },
  checked(found) { live.suspects = []; live.checking = 0; if (found) live.full(); },
  id: n => mirror.getId(n),
  /** Where the element is now. fx, fy: the place inside its rectangle number box. */
  where(id, box, fx, fy) {
    const n = mirror.getNode(id); if (!n || !n.isConnected) return null;
    const el = n.nodeType === 1 ? n : n.parentElement; if (!el) return null;
    const point = () => { const l = el.getClientRects(), r = l[Math.min(box, l.length - 1)]; return r && { x: r.left + r.width * fx, y: r.top + r.height * fy }; };
    let p = point(); if (!p) return null;
    const win = el.ownerDocument.defaultView, v = win.visualViewport, root = el.getRootNode();
    const off = () => p.x < v.offsetLeft || p.y < v.offsetTop || p.x >= v.offsetLeft + v.width || p.y >= v.offsetTop + v.height;
    // Something else is over it here, though not on the phone (its lines break elsewhere): the tap would go to that.
    const covered = () => { const h = root.elementFromPoint ? root.elementFromPoint(p.x, p.y) : null; return !(h && (h === el || el.contains(h) || h.contains(el))); };
    if (off() || covered()) { el.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'instant' }); p = point(); if (!p) return null; }
    let x = p.x, y = p.y;
    for (let w = win; w !== window; w = w.parent) { const b = inView(w.frameElement, x, y); x = b.x; y = b.y; }
    if (window === top) { x -= visualViewport.offsetLeft; y -= visualViewport.offsetTop; }
    return { x, y, covered: covered() };
  },
  /** A point inside a frame, in the page that holds it. */
  box(id, x, y) { const f = mirror.getNode(id); if (!f) return null; const p = inView(f, x, y); if (window === top) { p.x -= visualViewport.offsetLeft; p.y -= visualViewport.offsetTop; } return p; },
  scroll(id, x, y, a) {
    const n = mirror.getNode(id); if (!n) return;
    const e = n.nodeType === 9 ? n.scrollingElement || n.documentElement : n;
    e.scrollTo({ left: x, top: a ? anchorTop(document, a, mirror.getNode(a.at), y) : y, behavior: 'instant' });
    lastPhoneScroll.set(id, { x: e.scrollLeft, y: e.scrollTop });
  },
  poll,
  full() { try { if (stopRecording) record.takeFullSnapshot(); } catch (e) { failed(e); } },
  start() { if (stopRecording) live.full(); else { wanted = true; begin(); } },
  stop() { wanted = false; if (!stopRecording) return; stopRecording(); stopRecording = null; clearInterval(timer); told = '0,0'; },
};
globalThis.btbLive = live;

let stopRecording = null, timer = 0, wanted = true, drawn = document.readyState !== 'loading';
function begin() {
  if (stopRecording || !wanted || !drawn) return;
  // Before the call: it sends the first picture of the page from inside it, and that counts as recording.
  stopRecording = () => { };
  try { stopRecording = record({
    emit, recordAfter: 'DOMContentLoaded', inlineStylesheet: false,
    slimDOMOptions: Object.fromEntries(['script', 'comment', 'headFavicon', 'headMetaDescKeywords', 'headMetaSocial', 'headMetaRobots', 'headMetaHttpEquiv', 'headMetaAuthorship', 'headMetaVerification'].map(k => [k, true])),
    maskInputOptions: { password: true }, maskInputFn: () => '',
    sampling: { mousemove: false, mouseInteraction: false, scroll: 100, input: 'all' },
  }) || (() => { }); } catch (e) { failed(e); }
  timer = setInterval(poll, 500);
}
// Not after the whole page loaded: as soon as it draws something, and the rest comes as changes.
if (!drawn) {
  const go = () => { if (drawn) return; drawn = true; begin(); };
  addEventListener('DOMContentLoaded', go);
  new PerformanceObserver(l => { if (document.body && l.getEntriesByName('first-contentful-paint').length) go(); }).observe({ type: 'paint', buffered: true });
}
begin();
addEventListener('load', e => { if (e.target instanceof HTMLImageElement) later(); }, true);
addEventListener('toggle', later, true);
