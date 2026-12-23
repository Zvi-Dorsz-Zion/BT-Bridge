// Runs in our own fixed page in the phone's browser component (LiveWeb.kt), after the drawing library (replay.js, rrweb).
// Draws the live copy (PROTOCOL.md section 7, "live"), and says what was tapped and scrolled by the number of the element.
// Everything goes out through toPc(json). "t" is node-tap or node-scroll as in the protocol, or for the app itself: image
// (order this picture, and call phone.ready), want (a file that worker.js waits for: call phone.got), pull (this finger may pull the page to refresh it), zoom (whether two fingers enlarged it), shown (a whole page can be seen), live (it can't be drawn).
const say = o => toPc(JSON.stringify(o));
const quiet = new WeakMap(); // a scroll that the computer asked for -> its place, so that it isn't sent back
const warnings = [];
const note = s => { if (warnings.length < 300) warnings.push(s); };
/** The library, and the number of the picture of the page that is drawn ("d"). */
let R = null, shot = 0, width = 0;

async function start(first) {
  const root = document.getElementById('root'); root.textContent = '';
  const text = x => { if (typeof x === 'string') return x; if (x && x.message) return x.message; try { return JSON.stringify(x).slice(0, 160); } catch (e) { return String(x); } };
  const keep = (...a) => note(a.map(text).join(' '));
  R = new rrwebReplay.Replayer([], {
    root, liveMode: true, useVirtualDom: false, mouseTail: false, triggerFocus: false, pauseAnimation: false, showWarning: true,
    logger: { log: keep, warn: keep },
    insertStyleRules: [...(window.EXTRA_RULES || []), ':where(input[type=checkbox],input[type=radio]){width:13px;height:13px}',
      '::highlight(btb-find){background-color:#ffeb3b;color:#000}', '::highlight(btb-now){background-color:#ff9800;color:#000}', // as in PageWatch.cs
      'video::-webkit-media-controls{display:none!important}', // where code can't run the browser always shows them, and here there is nothing to play
      'html::-webkit-scrollbar,body::-webkit-scrollbar{display:none!important}'], // a bar that the site designed: browsers on phones don't show it for the page itself
    plugins: [{ onBuild: () => { }, handler: () => { } }],
  });
  R.on('resize', d => { width = d.width; fit(); });
  R.on('custom-event', custom);
  R.enableInteract();
  // The library writes into the frame. With an address of ours the frame belongs to worker.js too, and an empty one doesn't.
  await new Promise(ok => { R.iframe.addEventListener('load', ok, { once: true }); R.iframe.src = '/frame?' + location.search.slice(1); });
  // The beginning is in the past, so every event is applied now, and not at its time.
  R.startLive(first.timestamp + 1e9);
}

/**
 * A page that isn't made for phones is wider than the screen: made smaller, as browsers do. One pixel is only rounding.
 * Only its drawing is smaller, so the frame still takes its whole size here. That is cut off in page.html ("clip"): otherwise
 * our own page could be scrolled too, and taps would land beside what is seen.
 */
function fit() {
  if (!R || !width) return;
  const k = width - innerWidth <= 1 ? 1 : innerWidth / width;
  R.iframe.style.transformOrigin = '0 0'; R.iframe.style.transform = k < 1 ? `scale(${k})` : '';
}
addEventListener('resize', fit);
/** Two fingers enlarge what is drawn, and the page doesn't know of it: a tap is told by its element, and that stays the same. */
const enlarged = () => visualViewport.scale > 1.01;
let large = false;
visualViewport.addEventListener('resize', () => { if (enlarged() !== large) { large = !large; say({ t: 'zoom', on: large }); } });

function custom(e) {
  const { tag, payload } = e.data; if (tag === 'find') return marks(payload);
  const n = R.getMirror().getNode(payload.id); if (!n) return;
  if (tag === 'popover') try { n.setAttribute('popover', 'manual'); payload.open ? n.showPopover() : n.hidePopover(); } catch (x) { note('popover ' + x.message); }
  if (tag === 'define') { const w = n.ownerDocument.defaultView; try { if (!w.customElements.get(payload.name)) w.customElements.define(payload.name, class extends w.HTMLElement { }); } catch (x) { note('define ' + x.message); } }
}

/** The places that "find in page" found, and the one it is at. */
function marks({ all, i }) {
  const w = R.iframe.contentWindow, d = R.iframe.contentDocument, m = R.getMirror(), set = w.CSS.highlights;
  set.delete('btb-find'); set.delete('btb-now');
  const length = n => n.nodeType === 3 ? n.data.length : n.childNodes.length;
  const ranges = all.map(([a, from, z, to]) => {
    const x = m.getNode(a), y = m.getNode(z); if (!x || !y || x.ownerDocument !== d || y.ownerDocument !== d) return null;
    const r = d.createRange(); r.setStart(x, Math.min(from, length(x))); r.setEnd(y, Math.min(to, length(y))); return r;
  });
  const there = ranges.filter(r => r); if (!there.length) return;
  set.set('btb-find', new w.Highlight(...there));
  if (ranges[i]) { const h = new w.Highlight(ranges[i]); h.priority = 1; set.set('btb-now', h); }
}

/**
 * An anchor: which element is now at 40% of the screen's height, and which part of it. The phone's fonts are not the same, so
 * the same scroll number is another place in the page there. The computer has the same two functions (source.js).
 */
function anchorOf(doc, idOf) {
  const w = doc.defaultView, e = doc.scrollingElement || doc.documentElement, vy = Math.round(w.innerHeight * .4);
  if (e.scrollTop < 2) return { edge: 'top' }; if (e.scrollTop + w.innerHeight > e.scrollHeight - 2) return { edge: 'end' };
  for (const x of [.5, .25, .75]) for (const n of doc.elementsFromPoint(w.innerWidth * x, vy)) {
    if (n === e || n === doc.body) break; let fixed = false; for (let p = n; p && p !== e; p = p.parentElement) if (/fixed|sticky/.test(w.getComputedStyle(p).position)) { fixed = true; break; }
    const id = idOf(n); if (fixed || !(id > 0)) continue; const r = n.getBoundingClientRect(); if (r.height > 0) return { at: id, f: (vy - r.top) / r.height, v: .4 };
  }
}
/** Where to scroll to here, for the same part of the same element to be at the same height of the screen. */
function anchorTop(doc, a, n, y) {
  const w = doc.defaultView, e = doc.scrollingElement || doc.documentElement; if (a.edge === 'top') return 0; if (a.edge === 'end') return e.scrollHeight - w.innerHeight;
  if (!n || !n.isConnected || !n.getBoundingClientRect) return y; const r = n.getBoundingClientRect(); return r.height ? e.scrollTop + r.top + r.height * a.f - w.innerHeight * a.v : y;
}

// ---------------------------------------------------------------- the finger

const stop = e => e.preventDefault();
// A field doesn't get the focus here, or the phone's keyboard would open and write in the copy. The app opens its own when the computer says "edit".
const down = e => { const n = e.composedPath()[0]; if (n.closest && n.closest('select,input,textarea') || n.isContentEditable) e.preventDefault(); };
function hook(doc) {
  if (!doc) return;
  for (const [t, f] of [['click', click], ['mousedown', down], ['submit', stop], ['scroll', scrolled], ['keydown', stop], ['dragstart', stop], ['touchstart', touched]]) {
    const o = { capture: true, passive: t === 'touchstart' || t === 'scroll' }; doc.removeEventListener(t, f, o); doc.addEventListener(t, f, o);
  }
}
function idOf(n) { const m = R.getMirror(); for (; n; n = n.parentNode || n.host) { const id = m.getId(n); if (id > 0) return [n, id]; } return [null, 0]; }
function click(e) {
  e.preventDefault(); e.stopPropagation();
  const [el, id] = idOf(e.composedPath()[0]);
  if (!el || !el.getClientRects) return;
  const l = [...el.getClientRects()], box = Math.max(0, l.findIndex(r => e.clientX >= r.left && e.clientX <= r.right && e.clientY >= r.top && e.clientY <= r.bottom)), r = l[box];
  if (!r) return;
  const part = (at, from, size) => size ? Math.min(1, Math.max(0, (at - from) / size)) : .5;
  const o = { t: 'node-tap', d: shot, n: id, box, fx: part(e.clientX, r.left, r.width), fy: part(e.clientY, r.top, r.height) };
  const s = takeScrolls(); if (s.length) o.s = s; // first the place, and then the tap in it
  say(o);
}

const pending = new Map(); let timer = 0;
function scrolled(e) {
  const n = e.target, el = n.nodeType === 9 ? n.scrollingElement || n.documentElement : n, q = quiet.get(n);
  if (q && Math.abs(q.x - el.scrollLeft) < 2 && Math.abs(q.y - el.scrollTop) < 2) return;
  quiet.delete(n);
  const id = R.getMirror().getId(n); if (!(id > 0)) return;
  pending.set(id, n); // the place and the anchor are only looked for when it is sent, so that scrolling stays smooth
  if (!timer) timer = setTimeout(() => { for (const s of takeScrolls()) say({ t: 'node-scroll', d: shot, ...s }); }, 150);
}
function takeScrolls() {
  clearTimeout(timer); timer = 0;
  const l = [...pending].map(([n, node]) => {
    const page = node.nodeType === 9, el = page ? node.scrollingElement || node.documentElement : node;
    return { n, x: el.scrollLeft, y: el.scrollTop, a: node === R.iframe.contentDocument ? anchorOf(node, x => R.getMirror().getId(x)) : undefined };
  });
  pending.clear(); return l;
}

/** Nothing under the finger can scroll up any more: pulling down from here refreshes the page. */
function touched(e) {
  if (e.touches.length > 1 || enlarged()) return;
  for (let p = e.composedPath()[0]; p; p = p.parentNode || p.host || (p.defaultView && p !== R.iframe.contentDocument ? p.defaultView.frameElement : null)) if (p.nodeType === 1 && p.scrollTop > 0) return;
  say({ t: 'pull' });
}

/** A dialog that was closed: on some browser components (seen on 134) taking the attribute off leaves the whole page dead to taps. */
function closeDialogs(e) { if (e.type === 3 && e.data.source === 0) for (const a of e.data.attributes) if (a.attributes.open === null) { const n = R.getMirror().getNode(a.id); if (n && n.nodeName === 'DIALOG' && n.open) n.close(); } }

/**
 * A page isn't shown without its style, but not more than three seconds. Only the showing waits: the computer sends the style
 * after the messages before it were dealt with, so if they waited for the style too, each side would wait for the other.
 */
async function show(seq) {
  await styled(); if (seq !== shot) return; // another page came meanwhile, and shows itself
  R.iframe.style.visibility = '';
  await new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r))); if (seq === shot) say({ t: 'shown', d: seq });
}
async function styled() {
  const f = R.iframe, links = [...f.contentDocument.querySelectorAll('link[rel~=stylesheet]')].filter(l => !l.disabled && (!l.media || matchMedia(l.media).matches));
  if (!links.length) return;
  f.style.visibility = 'hidden';
  const wait = links.map(l => l.sheet || new Promise(ok => { l.addEventListener('load', ok); l.addEventListener('error', ok); }));
  await Promise.race([Promise.all(wait), new Promise(ok => setTimeout(ok, 3000))]);
}

// ---------------------------------------------------------------- pictures: only when they come near the screen, and in the size they are shown

let watcher = null; const held = new WeakMap();
/** Ordered from the app and not here yet: address -> [picture, its address on the site]. */
const ordered = new Map();
const blank = s => `data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg' width='${s.split('x')[0]}' height='${s.split('x')[1]}'/>`;
function holdAttrs(a, id, ids) {
  if (!/^https?:/.test(a.src || '') || !a['data-btb-size']) return;
  a['data-btb-src'] = a.src; a.src = blank(a['data-btb-size']); ids.push(id);
}
function hold(e) {
  const ids = [], walk = n => { if (n.tagName === 'img' && n.attributes) holdAttrs(n.attributes, n.id, ids); for (const c of n.childNodes || []) walk(c); };
  if (e.type === 2) walk(e.data.node);
  else if (e.type === 3 && e.data.source === 0) { for (const a of e.data.adds) walk(a.node); for (const a of e.data.attributes) holdAttrs(a.attributes, a.id, ids); }
  return ids;
}
/** The browser asks for files on a few threads for all of the page. So a picture gets its address only once the app has the file. */
function release(n) {
  const url = n.getAttribute('data-btb-src'); if (!url || held.get(n) === url) return;
  held.set(n, url);
  const w = Math.ceil(n.getBoundingClientRect().width) || innerWidth, at = `https://btb.local/i/${w}/${n.getAttribute('data-btb-size')}/${encodeURIComponent(url)}`;
  const l = ordered.get(at); if (l) { l.push([n, url]); return; }
  ordered.set(at, [[n, url]]); say({ t: 'image', at, url, w });
}
/** On the screen, but maybe transparent or hidden (a window that waits to be opened): only when it can really be seen. */
const unseen = new Set();
function visible(n) {
  if (!n.checkVisibility({ opacityProperty: true, visibilityProperty: true })) return false;
  const w = n.ownerDocument.defaultView, f = w && w.frameElement; if (!f || f === R.iframe) return true;
  // In a frame: that must be seen too, and near the screen, and the picture inside its area.
  const r = n.getBoundingClientRect(), b = f.getBoundingClientRect(), up = f.ownerDocument.defaultView;
  return r.width > 0 && r.bottom > -w.innerHeight && r.top < w.innerHeight * 2 && r.right > 0 && r.left < w.innerWidth && b.width > 1 && b.height > 1 && b.bottom > -up.innerHeight && b.top < up.innerHeight * 2 && visible(f);
}
function seen(n) { if (visible(n)) release(n); else unseen.add(n); }
setInterval(() => { for (const n of unseen) if (!n.isConnected) unseen.delete(n); else if (visible(n)) { unseen.delete(n); n.ownerDocument === R.iframe.contentDocument ? watcher.observe(n) : release(n); } }, 400);
function watch(ids) {
  for (const id of ids) {
    const n = R.getMirror().getNode(id); if (!n || !n.getAttribute) continue;
    if (n.ownerDocument !== R.iframe.contentDocument) { seen(n); continue; }
    watcher.unobserve(n); watcher.observe(n);
  }
}

// ---------------------------------------------------------------- all other files, through worker.js

const workers = new Map(); // the number of a request -> the worker that waits
async function work() {
  const sw = navigator.serviceWorker;
  sw.addEventListener('message', e => { const { id, url, kind } = e.data; workers.set(id, e.source); say({ t: 'want', id, url, kind }); });
  await sw.register('/worker.js', { updateViaCache: 'none' });
  if (!sw.controller) await new Promise(ok => { sw.addEventListener('controllerchange', ok, { once: true }); if (sw.controller) ok(); });
}

// ---------------------------------------------------------------- the events

function begin(seq) {
  shot = seq; clearTimeout(timer); timer = 0; pending.clear(); ordered.clear(); unseen.clear(); // numbers and pictures of the page before
}
async function draw(seq, whole, list) {
  if (whole) begin(seq);
  for (const e of list) {
    if (!R) await start(e);
    if (e.type === 3 && e.data.source === 3) { const m = R.getMirror(), d = e.data, n = m.getNode(d.id); if (n && d.a) d.y = Math.max(0, anchorTop(n, d.a, m.getNode(d.a.at), d.y)); if (n) quiet.set(n, d); }
    const ids = hold(e); closeDialogs(e);
    try { R.addEvent(e); } catch (x) { note('add ' + x.message); if (e.type === 2) say({ t: 'live', on: false }); }
    if (e.type === 2 || (e.type === 3 && e.data.isAttachIframe)) { hook(R.iframe.contentDocument); if (e.data.isAttachIframe) for (const a of e.data.adds) { const f = R.getMirror().getNode(a.parentId); try { hook(f && f.contentDocument); } catch (x) { } } }
    if (e.type === 2) { if (watcher) watcher.disconnect(); watcher = new IntersectionObserver(l => { for (const x of l) if (x.isIntersecting) { watcher.unobserve(x.target); seen(x.target); } }, { root: R.iframe.contentDocument, rootMargin: '100% 50%' }); }
    if (ids.length) watch(ids);
    if (e.type === 2) show(seq);
  }
  // The library keeps every event for ever. For what happens now there is no need for that, and a phone has little memory.
  const ev = R.service.state.context.events; if (ev.length > 50) ev.splice(1, ev.length - 1);
  await new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)));
}

let last = Promise.resolve();
window.phone = {
  warnings, work,
  /** The app has the file that was asked for with "want", or it can't be had. */
  got(id, ok) { const w = workers.get(id); workers.delete(id); if (w) w.postMessage({ id, ok }); },
  /** The events of message number seq, after those before it. With whole = true the page begins anew. Ends when they were dealt with, also if it failed. */
  add(seq, whole, list) { return last = last.then(() => draw(seq, whole, list)).catch(x => note('draw ' + x.message)); },
  /** The app has the picture that was ordered, or it can't be had. */
  ready(at, ok) {
    const l = ordered.get(at) || []; ordered.delete(at);
    for (const [n, url] of l) if (held.get(n) === url) { if (ok) n.src = at; else held.delete(n); }
  },
};
