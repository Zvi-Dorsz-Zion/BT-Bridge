'use strict';
(() => {
  const { $, problem, button, save } = Page;
  /** The app that was chosen: {name, bytes, stop}. */
  let app = null;

  /** What is known about the app is told as soon as it is chosen, before there is anything to wait for. */
  $('file').addEventListener('change', async () => {
    const f = $('file').files[0];
    if (!f) return;
    problem(null);
    app = null;
    $('about').hidden = $('done').hidden = true;
    try {
      const bytes = new Uint8Array(await f.arrayBuffer()), about = await Edit.open(bytes);
      app = { name: f.name.replace(/\.apk$/i, ''), bytes, stop: about.stop };
      $('fileName').textContent = f.name;
      $('whichApp').textContent = [about.id, about.version].filter(x => typeof x === 'string').join('  ·  ');
      $('doubts').replaceChildren(...about.doubts.map(d => { const li = document.createElement('li'); li.textContent = d + '.'; return li; }));
      $('about').hidden = false;
      if (about.stop) throw new Problem(about.stop + '. אי אפשר לערוך אותה.');
    } catch (e) { problem(e); }
    $('file').value = '';
  });

  button('make', async () => {
    if (!app) throw new Problem('צריך לבחור קובץ APK.');
    if (app.stop) throw new Problem(app.stop + '. אי אפשר לערוך אותה.');
    const signer = Page.signer(), part = $('template').textContent.trim();
    if (!part) throw new Problem('בדף הזה חסר הרכיב שמוסיפים לאפליקציה.');
    $('done').hidden = true;
    const { apk } = await Edit.edit(app.bytes, Bytes.of64(part), signer), file = Rules.file(app.name) + ' - דרך המחשב.apk';
    $('saveName').textContent = file;
    $('done').hidden = false;
    save(apk, file, 'application/vnd.android.package-archive', $('save'));
    $('done').scrollIntoView({ block: 'nearest' });
  });
})();
