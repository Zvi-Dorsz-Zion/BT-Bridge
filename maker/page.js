'use strict';
(() => {
  const $ = id => document.getElementById(id);
  const chosen = name => document.querySelector(`input[name=${name}]:checked`).value;
  /** The picture for the icon, or null: a letter. */
  let picture = null;
  /** Who signs: {name, year, der, key}. */
  let signer = null;
  /** The keys in the file that was opened, when there are several. */
  let several = null;
  /** The user wrote these by hand, so they don't change with the address any more. */
  let ownName = false, ownId = false;

  // -------------------------------------------------------------------- small things

  function problem(e) {
    const p = $('problem');
    p.hidden = !e;
    if (!e) return;
    if (!(e instanceof Problem)) console.error(e);
    p.textContent = e instanceof Problem ? e.message : 'משהו השתבש, והפעולה לא הושלמה. כדאי לנסות בדפדפן כרום או אדג\' מעודכן.';
    p.scrollIntoView({ block: 'center' });
  }

  /** Runs what a button does, and says what went wrong. */
  function button(id, work) {
    $(id).addEventListener('click', async () => {
      const b = $(id), text = b.textContent;
      problem(null);
      b.disabled = true;
      b.textContent = 'רגע…';
      try { await work(); } catch (e) { problem(e); }
      b.textContent = text;
      b.disabled = false;
    });
  }

  function save(bytes, name, type, link = document.createElement('a')) {
    if (link.href.startsWith('blob:')) URL.revokeObjectURL(link.href);
    link.href = URL.createObjectURL(new Blob([bytes], { type }));
    link.download = name;
    link.click();
  }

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
    $('newKey').hidden = chosen('key') !== 'new';
    $('myKey').hidden = chosen('key') !== 'mine';
    $('signed').hidden = !signer;
    $('unsigned').hidden = !!signer;
    if (signer) $('signedName').textContent = `✓ חותמים בשם "${signer.name}"` + (signer.year < 2100 ? ` (בתוקף עד ${signer.year})` : '');
  }

  // -------------------------------------------------------------------- remembering who signs: a key that can be used, and can't be read

  function kept(mode, work) {
    return new Promise((ok, no) => {
      const open = indexedDB.open('btbridge-maker', 1);
      open.onupgradeneeded = () => open.result.createObjectStore('keys');
      open.onerror = () => no(open.error);
      open.onsuccess = () => {
        const t = open.result.transaction('keys', mode), r = work(t.objectStore('keys'));
        t.oncomplete = () => { open.result.close(); ok(r.result); };
        t.onabort = t.onerror = () => { open.result.close(); no(t.error); };
      };
    });
  }

  async function sign(as) {
    signer = as;
    several = null;
    $('whichRow').hidden = true;
    for (const id of ['newPassword', 'newPassword2', 'password', 'keyPassword']) $(id).value = '';
    // Some browsers don't keep anything for a page that is a file. Then the file is chosen each time.
    try { await kept('readwrite', s => $('remember').checked ? s.put(as, 'signer') : s.delete('signer')); } catch (e) { console.warn(e); }
    show();
  }

  button('createKey', async () => {
    const owner = $('owner').value.trim(), password = $('newPassword').value;
    if (!owner) throw new Problem('צריך לכתוב את שם בעל החתימה.');
    if (password.length < 6) throw new Problem('הסיסמה צריכה להיות של 6 תווים לפחות.');
    // Older tools read other letters in a password each in its own way.
    if (!/^[\x20-\x7e]+$/.test(password)) throw new Problem('בסיסמה אפשר להשתמש באותיות באנגלית, במספרים ובסימנים.');
    if (password !== $('newPassword2').value) throw new Problem('שתי הסיסמאות לא זהות.');
    const made = await KeyFile.create(owner), file = await KeyFile.write(made, password);
    // Only what can really be opened again.
    const [again] = await KeyFile.read(file, password);
    const as = await KeyFile.ready(again);
    save(file, `חתימה - ${Rules.file(owner)}.p12`, 'application/x-pkcs12');
    await sign(as);
  });

  $('keyFile').addEventListener('change', () => { several = null; $('whichRow').hidden = true; $('keyFileName').textContent = $('keyFile').files[0]?.name || ''; });

  button('openKey', async () => {
    if (!several) {
      const file = $('keyFile').files[0];
      if (!file) throw new Problem('צריך לבחור קובץ חתימה.');
      const all = await KeyFile.read(new Uint8Array(await file.arrayBuffer()), $('password').value, $('keyPassword').value);
      if (all.length > 1) {
        several = all;
        $('which').replaceChildren(...all.map((k, i) => new Option(k.alias || `חתימה ${i + 1}`, i)));
        $('whichRow').hidden = false;
        $('which').focus();
        return;
      }
      await sign(await KeyFile.ready(all[0]));
    } else await sign(await KeyFile.ready(several[$('which').value]));
  });

  $('another').addEventListener('click', () => { signer = null; show(); });

  // -------------------------------------------------------------------- making the app

  button('make', async () => {
    const url = Rules.address($('url').value), name = $('name').value.trim(), id = $('id').value.trim(), there = chosen('way') === 'there';
    if (!url) throw new Problem('כתובת האתר חסרה או לא תקינה.');
    if (!name) throw new Problem('צריך לכתוב שם לאפליקציה.');
    if (!Rules.isId(id)) throw new Problem('מזהה האפליקציה לא תקין. הוא צריך לפחות שני חלקים עם נקודה ביניהם, מאותיות באנגלית, מספרים וקו תחתון, וכל חלק מתחיל באות.');
    if (!signer) throw new Problem('צריך ליצור חתימה או לפתוח חתימה קיימת.');
    if (typeof CompressionStream === 'undefined' || !crypto.subtle) throw new Problem('הדפדפן הזה ישן מדי. צריך כרום, אדג\' או פיירפוקס מעודכן.');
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
  kept('readonly', s => s.get('signer')).then(s => { if (s && !signer) { signer = s; show(); } }).catch(() => { });
})();
