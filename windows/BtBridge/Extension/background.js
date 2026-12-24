'use strict';
// The hands of BtBridge in the user's everyday browser (PROTOCOL.md section 7, "pc"). All the thinking is done by the program on this
// computer (Core\EverydayBrowser.cs): this only passes on what it says to the tabs that it shows to the phone, and what they answer.
// Tabs that were opened for the phone are in a window of their own, which nobody sees, and close with it. A tab of the user's own that is
// shown to the phone is only given back, never closed.

const VERSION = chrome.runtime.getManifest().version;
let link = null, opening = false;
/** The tabs that the phone sees now: number → {own: opened for it, away: at a page that an extension may not touch}. */
const mine = new Map();
/** Tabs that a page opened for the phone has opened, and that may be closed too. */
const kids = new Set();
/** The window of the tabs that were opened for the phone, and the tab that it was made with. */
let box = null, first = null;

const sleep = ms => new Promise(r => setTimeout(r, ms));
const send = o => { if (link && link.ready && link.ws.readyState === 1) link.ws.send(JSON.stringify(o)); };
const text = e => String((e && e.message) || e);

// ---------------------------------------------------------------- the connection to the program

async function sign(key, what) {
  const k = await crypto.subtle.importKey('raw', new TextEncoder().encode(key), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  const m = new Uint8Array(await crypto.subtle.sign('HMAC', k, new TextEncoder().encode(what)));
  return [...m].map(x => x.toString(16).padStart(2, '0')).join('');
}

async function connect() {
  if (link || opening) return;
  opening = true;
  try {
    // Written by the program into this folder: where it listens, and a key that only the two of them know.
    const c = await (await fetch(chrome.runtime.getURL('config.json'), { cache: 'no-store' })).json();
    if (c.version !== VERSION && !mine.size) {
      const { reloaded } = await chrome.storage.local.get('reloaded');
      if (reloaded !== c.version) {
        await chrome.storage.local.set({ reloaded: c.version });
        chrome.runtime.reload();
        return;
      }
    }
    const ws = new WebSocket('ws://127.0.0.1:' + c.port + '/');
    const l = link = { ws, ready: false };
    let step = 0, a = '', b = '';
    ws.onmessage = async e => {
      try {
        const m = JSON.parse(e.data);
        if (l.ready) return handle(m);
        if (step === 0) {
          step = 1;
          a = String(m.a);
          b = crypto.randomUUID();
          ws.send(JSON.stringify({ b, mac: await sign(c.key, 'btb-ext ' + a + ' ' + b), ua: navigator.userAgent, version: VERSION }));
        } else if (step === 1) {
          step = 2;
          // Whoever answers there must be the program, and not another one that took its place.
          if (m.mac !== await sign(c.key, 'btb-app ' + b + ' ' + a)) return ws.close();
          l.ready = true;
          ws.send('{"ready":true}');
        }
      } catch (x) { ws.close(); }
    };
    ws.onclose = () => { if (link === l) { link = null; letGo(); } };
    ws.onerror = () => {};
  } catch (x) {
    link = null;
  } finally { opening = false; }
}

/** The program is gone: what was opened for the phone closes, and the user's own tabs are as before. */
function letGo() {
  for (const [tab, t] of mine) {
    if (t.own) chrome.tabs.remove(tab).catch(() => {});
    else chrome.debugger.detach({ tabId: tab }).catch(() => {});
  }
  if (first !== null) chrome.tabs.remove(first).catch(() => {});
  mine.clear();
  kids.clear();
}

function handle(m) {
  if (m.ping) return;
  if (m.cdp) return cdp(m.tab, m.cdp);
  run(m).then(r => send({ id: m.id, r: r === undefined ? {} : r }), e => send({ id: m.id, e: text(e) }));
}

// ---------------------------------------------------------------- one tab

function cdp(tab, { id, method, params, sessionId }) {
  const back = o => send({ tab, cdp: { id, ...o } });
  if (!mine.has(tab)) return back({ error: { message: 'not shown' } });
  // Nothing waits before this line: the order is the order in which they came.
  try {
    chrome.debugger.sendCommand(sessionId ? { tabId: tab, sessionId } : { tabId: tab }, method, params || {})
      .then(r => back({ result: r || {} }), e => back({ error: { message: text(e) } }));
  } catch (e) { back({ error: { message: text(e) } }); }
}

/**
 * The phone's own window. A new one begins minimized, with a name in its title: by that the program finds it and hides it. (It can't
 * stay minimized: then nothing in it is drawn, and pages wait for that.) The program asks for this before every new tab.
 */
async function makeBox() {
  if (box !== null) {
    try { await chrome.windows.get(box); return {}; } catch (e) { box = first = null; }
  }
  const mark = 'btb-' + crypto.randomUUID();
  const w = await chrome.windows.create({ url: 'about:blank#' + mark, focused: false, state: 'minimized' });
  box = w.id;
  first = w.tabs[0].id;
  // What was asked for above isn't always done: a window that isn't in front may open as an ordinary one.
  await chrome.windows.update(box, { state: 'minimized' });
  return { mark };
}

async function blank() {
  const t = await chrome.tabs.create({ windowId: box, url: 'about:blank', active: true });
  if (first !== null) { chrome.tabs.remove(first).catch(() => {}); first = null; }
  return t;
}

/** Connects to the tab, and tells which page is in it. */
async function hold(tab) {
  for (let i = 0; ; i++) {
    try { await chrome.debugger.attach({ tabId: tab }, '1.3'); break; }
    catch (e) { if (i === 3) throw e; await sleep(300); }
  }
  const ask = (method, params) => chrome.debugger.sendCommand({ tabId: tab }, method, params || {});
  await ask('Page.enable');
  // It is drawn, and takes typing, also while its window is minimized or another tab is in front of it.
  await ask('Emulation.setFocusEmulationEnabled', { enabled: true });
  const { frameTree } = await ask('Page.getFrameTree');
  return { tab, frame: frameTree.frame.id, url: frameTree.frame.url };
}

async function take(tab, own) {
  if (mine.has(tab)) throw new Error('taken');
  const t = await chrome.tabs.get(tab);
  // The browser had put it to sleep, to save memory.
  if (t.discarded) { await chrome.tabs.reload(tab); await sleep(500); }
  mine.set(tab, { own });
  try {
    const r = await hold(tab);
    kids.delete(tab);
    return r;
  } catch (e) {
    mine.delete(tab);
    chrome.debugger.detach({ tabId: tab }).catch(() => {});
    if (own) chrome.tabs.remove(tab).catch(() => {});
    throw e;
  }
}

/**
 * A tab that was at a page that an extension may not touch went on to another one: shown again, if this one may be. Only trying tells:
 * some sites are closed to extensions too.
 */
async function home(tab) {
  const t = mine.get(tab);
  if (!t || !t.away) return;
  // It went on once more while the last try was still on its way.
  if (t.trying) { t.again = true; return; }
  t.trying = true;
  do {
    t.again = false;
    try {
      const r = await hold(tab);
      if (mine.get(tab) === t) {
        t.away = false;
        send({ ev: 'home', ...r });
      } else if (!mine.has(tab)) await chrome.debugger.detach({ tabId: tab }); // the phone left meanwhile
    } catch (e) {
      if (mine.get(tab) === t || !mine.has(tab)) chrome.debugger.detach({ tabId: tab }).catch(() => {});
    }
  } while (t.again && t.away && mine.get(tab) === t);
  t.trying = false;
}

async function run(m) {
  switch (m.do) {
    case 'tabs':
      return (await chrome.tabs.query({}))
        .filter(t => /^https?:/i.test(t.url || '') && !t.incognito && !(mine.get(t.id) || {}).own && t.windowId !== box)
        .map(t => ({ tab: t.id, url: t.url, title: t.title || '', active: t.active, at: Math.round(t.lastAccessed || 0) }));
    case 'box': return makeBox();
    case 'open': return take((await blank()).id, true);
    case 'attach': return take(m.tab, !!m.own);
    case 'detach':
      if (!mine.delete(m.tab)) return;
      return chrome.debugger.detach({ tabId: m.tab });
    case 'close':
      // Only what was opened for the phone. Never a tab of the user's own.
      if ((mine.get(m.tab) || {}).own || kids.has(m.tab)) await chrome.tabs.remove(m.tab);
      return;
    case 'go':
      // Back, or to an address, from a page where nothing else reaches the tab.
      if (!(mine.get(m.tab) || {}).away) return;
      if (m.url) await chrome.tabs.update(m.tab, { url: m.url });
      else await chrome.tabs.goBack(m.tab);
      return;
    default: throw new Error('unknown');
  }
}

// ---------------------------------------------------------------- news from the browser

chrome.debugger.onEvent.addListener((from, method, params) => {
  if (!mine.has(from.tabId)) return;
  const o = { method, params: params || {} };
  if (from.sessionId) o.sessionId = from.sessionId;
  send({ tab: from.tabId, cdp: o });
});

chrome.debugger.onDetach.addListener(async (from, why) => {
  const t = mine.get(from.tabId);
  if (!t) return;
  if (why === 'target_closed') {
    // The tab was closed (onRemoved tells that), or it went to a page that an extension may not touch: the browser's settings, its store…
    if (t.away) return;
    t.away = true;
    const there = await chrome.tabs.get(from.tabId).catch(() => null);
    if (!there || !t.away || mine.get(from.tabId) !== t) return;
    send({ ev: 'away', tab: from.tabId });
    // It may have gone on already.
    home(from.tabId);
    return;
  }
  // The user pressed "cancel" in the line that the browser shows above its pages, or the browser took that line away by itself.
  mine.delete(from.tabId);
  if (t.own) chrome.tabs.remove(from.tabId).catch(() => {});
  send({ ev: 'detached', tab: from.tabId, why });
});

chrome.tabs.onCreated.addListener(t => {
  const from = mine.get(t.openerTabId);
  if (!from) return;
  if (from.own) {
    kids.add(t.id);
    // A page's own small window would come up on the screen.
    if (t.windowId !== box) chrome.windows.update(t.windowId, { state: 'minimized' }).catch(() => {});
  }
  send({ ev: 'created', tab: t.id, opener: t.openerTabId, url: t.pendingUrl || t.url || '', title: t.title || '' });
});

chrome.tabs.onUpdated.addListener((id, change, t) => {
  if (mine.has(id) && (change.url || change.title)) send({ ev: 'updated', tab: id, url: t.url || '', title: t.title || '' });
  if (change.url || change.status) home(id);
});

chrome.tabs.onRemoved.addListener(id => {
  kids.delete(id);
  if (mine.delete(id)) send({ ev: 'removed', tab: id });
});

chrome.windows.onRemoved.addListener(id => { if (id === box) box = first = null; });

// ---------------------------------------------------------------- staying connected

chrome.runtime.onStartup.addListener(connect);
chrome.runtime.onInstalled.addListener(connect);
chrome.alarms.onAlarm.addListener(connect);
chrome.alarms.create('connect', { periodInMinutes: 0.5 });
connect();
