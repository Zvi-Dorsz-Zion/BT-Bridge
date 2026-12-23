'use strict';
/** What the pages here share: small things, and the part about who signs. The same signature is remembered for all of them. */
const Page = (() => {
  const $ = id => document.getElementById(id);
  const chosen = name => document.querySelector(`input[name=${name}]:checked`).value;
  /** Who signs: {name, year, der, key}. */
  let signer = null;
  /** The keys in the file that was opened, when there are several. */
  let several = null;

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

  function show() {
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

  document.addEventListener('change', show);
  show();
  kept('readonly', s => s.get('signer')).then(s => { if (s && !signer) { signer = s; show(); } }).catch(() => { });

  return {
    $, chosen, problem, button, save,
    /** Who signs, or a Problem when nobody was chosen yet. */
    signer() {
      if (!signer) throw new Problem('צריך ליצור חתימה או לפתוח חתימה קיימת.');
      if (typeof CompressionStream === 'undefined' || !crypto.subtle) throw new Problem('הדפדפן הזה ישן מדי. צריך כרום, אדג\' או פיירפוקס מעודכן.');
      return signer;
    },
  };
})();
