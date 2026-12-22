// The service worker of our own page (LiveWeb.kt). The browser component asks the app for files on a few threads for everything,
// and a file that is still on its way over Bluetooth would hold one of them: with some 20 of those even the style of the page
// can't be asked for. Here a request can wait without a thread. It says through the page what is needed, and only when the app
// has the file it is fetched, under a number of its own.
const waiting = new Map(), run = Math.random().toString(36).slice(2); let n = 0;
oninstall = () => skipWaiting();
onactivate = e => e.waitUntil(clients.claim());
onmessage = e => { const f = waiting.get(e.data.id); if (f) { waiting.delete(e.data.id); f(e.data.ok); } };
onfetch = e => {
  const u = e.request.url, home = location.origin + '/';
  // Our own files, and pictures that the page ordered before: those are answered at once. (c/ and d/ are files of the site: LiveClient.kt)
  if (u.startsWith(home) && !/^[cd]\//.test(u.slice(home.length))) return;
  e.respondWith(bring(e, u));
};
const none = () => new Response(null, { status: 404 });
async function bring(e, url) {
  const kind = e.request.destination; if (!/^(style|image|font)$/.test(kind)) return none();
  // The page around the frame that asks. Another one may still be closing.
  const from = await clients.get(e.clientId), mark = from && new URL(from.url).search;
  const page = (await clients.matchAll({ type: 'window' })).find(c => c.frameType === 'top-level' && new URL(c.url).search === mark);
  if (!page) return none();
  const id = run + '-' + ++n;
  const ok = await new Promise(f => { waiting.set(id, f); page.postMessage({ id, url, kind }); });
  return ok ? fetch(`${location.origin}/x/${mark.slice(1)}/${id}`) : none();
}
