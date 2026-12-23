'use strict';
(() => {
  const { $, chosen, problem, button, save } = Page;
  /** The picture for the icon, or null: a letter. */
  let picture = null;
  /** The user wrote these by hand, so they don't change with the address any more. */
  let ownName = false, ownId = false;

  // -------------------------------------------------------------------- the icon

  /** The same as in the phone (HomeSites.kt). [full]: all of it is painted, and the phone cuts its own shape out of the middle. */
  function paint(canvas, side, full) {
    canvas.width = canvas.height = side;
    const c = canvas.getContext('2d', { willReadFrequently: true }), url = Rules.address($('url').value);
    c.clearRect(0, 0, side, side);
    c.imageSmoothingQuality = 'high';
    const seen = full ? side * 66 / 108 : side;
    const back = color => { c.fillStyle = color; c.beginPath(); if (full) c.rect(0, 0, side, side); else c.roundRect(0, 0, side, side, side * .2); c.fill(); };
    if (!picture) {
      back(Rules.color(url));
      c.fillStyle = '#fff';
      c.font = `bold ${seen * .6}px "Segoe UI", Arimo, Arial, sans-serif`;
      c.textAlign = 'center';
      const letter = Rules.letter($('name').value, url), m = c.measureText(letter);
      c.fillText(letter, side / 2, side / 2 + (m.actualBoundingBoxAscent - m.actualBoundingBoxDescent) / 2);
      return;
    }
    const w = picture.width, h = picture.height, small = Math.max(w, h) < 48, edge = edgeOf();
    if (full || small) back(edge || '#fff');
    const k = seen * (small ? .5 : edge || !full ? 1 : .72) / Math.max(w, h);
    c.drawImage(picture, side / 2 - w * k / 2, side / 2 - h * k / 2, w * k, h * k);
  }

  /** The color around the picture, when it is the same in all its corners and nothing is seen through it. */
  function edgeOf() {
    const c = picture.getContext('2d'), at = (x, y) => c.getImageData(x, y, 1, 1).data;
    const all = [at(0, 0), at(picture.width - 1, 0), at(0, picture.height - 1), at(picture.width - 1, picture.height - 1)];
    const alike = all.every(p => p[3] === 255 && [0, 1, 2].every(i => Math.abs(p[i] - all[0][i]) <= 12));
    return alike ? `rgb(${all[0][0]},${all[0][1]},${all[0][2]})` : null;
  }

  async function usePicture(address) {
    const img = new Image();
    img.src = address;
    try { await img.decode(); } catch { throw new Problem('את התמונה הזו אי אפשר לפתוח. אפשר לבחור תמונה אחרת, למשל PNG או JPG.'); }
    // A drawing may have no size of its own.
    const w = img.naturalWidth || 512, h = img.naturalHeight || 512, k = Math.min(1, 512 / Math.max(w, h));
    const c = document.createElement('canvas');
    c.width = Math.max(1, Math.round(w * k));
    c.height = Math.max(1, Math.round(h * k));
    c.getContext('2d', { willReadFrequently: true }).drawImage(img, 0, 0, c.width, c.height);
    picture = c;
    show();
  }

  async function png(side, full) {
    const c = document.createElement('canvas');
    paint(c, side, full);
    return new Uint8Array(await (await new Promise(ok => c.toBlob(ok, 'image/png'))).arrayBuffer());
  }

  // -------------------------------------------------------------------- what is seen

  function show() {
    const url = Rules.address($('url').value);
    if (!ownName) $('name').value = url ? Rules.site(url) : '';
    if (!ownId) $('id').value = url ? Rules.idFor(url) : '';
    // Only the part that is always seen, as on the phone.
    const all = document.createElement('canvas'), c = $('icon');
    paint(all, 432, true);
    c.width = c.height = 288;
    c.getContext('2d').drawImage(all, 72, 72, 288, 288, 0, 0, 288, 288);
    $('noPicture').hidden = !picture;
    $('hereOnly').hidden = chosen('way') === 'there';
  }

  // -------------------------------------------------------------------- making the app

  button('make', async () => {
    const url = Rules.address($('url').value), name = $('name').value.trim(), id = $('id').value.trim(), there = chosen('way') === 'there';
    if (!url) throw new Problem('כתובת האתר חסרה או לא תקינה.');
    if (!name) throw new Problem('צריך לכתוב שם לאפליקציה.');
    if (!Rules.isId(id)) throw new Problem('מזהה האפליקציה לא תקין. הוא צריך לפחות שני חלקים עם נקודה ביניהם, מאותיות באנגלית, מספרים וקו תחתון, וכל חלק מתחיל באות.');
    const signer = Page.signer();
    const template = $('template').textContent.trim();
    if (!template) throw new Problem('בדף הזה חסרה התבנית של האפליקציה.');
    $('done').hidden = true;
    // Minutes: it grows with every app that is made, as Android wants of an update.
    const now = new Date(), day = [now.getFullYear(), now.getMonth() + 1, now.getDate()].join('.');
    const apk = await Apk.make(Bytes.of64(template), {
      url, name, id, there, phone: !there && $('phone').checked, only: !there && $('only').checked,
      version: Math.floor(now / 60000), versionName: day, icons: { full: await png(Apk.FULL_ICON, true), old: await png(Apk.OLD_ICON, false) },
    }, signer);
    const file = Rules.file(name) + '.apk';
    $('saveName').textContent = file;
    $('doneHere').hidden = there;
    $('done').hidden = false;
    save(apk, file, 'application/vnd.android.package-archive', $('save'));
    $('done').scrollIntoView({ block: 'nearest' });
  });

  // -------------------------------------------------------------------- the start

  $('name').addEventListener('input', () => { ownName = $('name').value !== ''; });
  $('id').addEventListener('input', () => { ownId = $('id').value !== ''; });
  $('picture').addEventListener('change', async () => {
    const f = $('picture').files[0];
    if (!f) return;
    problem(null);
    const address = URL.createObjectURL(f);
    try { await usePicture(address); } catch (e) { problem(e); }
    URL.revokeObjectURL(address);
    $('picture').value = '';
  });
  $('noPicture').addEventListener('click', () => { picture = null; show(); });
  document.addEventListener('input', show);
  document.addEventListener('change', show);

  // The program on the computer already knows the site's name and picture, and writes them here.
  const start = JSON.parse($('start').textContent);
  if (start.url) $('url').value = start.url;
  if (start.name) { $('name').value = start.name; ownName = true; }
  show();
  if (start.icon) usePicture(start.icon).catch(() => { });
})();
