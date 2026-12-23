// ניסוי 5.1: עורך אפליקציות אמיתיות כך שהרשת שלהן תעבור דרך הגשר, ובודק את התוצאה בכלים של אנדרואיד. הקבצים המקוריים לא משתנים.
//   node maker/edit-test.js <inject-release.apk> <תיקיית פלט> <קובץ apk> [עוד...]
// בתיקיית הפלט: <מזהה>.apk ערוך לכל אפליקציה, ו-key.p12 שנשאר קבוע, כדי שעריכה חוזרת תתקבל כעדכון.
const fs = require('fs'), path = require('path'), vm = require('vm'), { spawnSync } = require('child_process');
const src = ['keys.js', 'apk.js', 'edit.js'].map(f => fs.readFileSync(path.join(__dirname, f), 'utf8')).join('\n');
const { KeyFile, Apk, Edit, Bytes, Problem } = vm.runInThisContext(src + '\n;({ KeyFile, Apk, Edit, Bytes, Problem })');
const JAVA = 'C:/Program Files/Android/Android Studio/jbr/bin/java.exe', TOOLS = process.env.LOCALAPPDATA + '/Android/Sdk/build-tools/36.1.0/';
const [part, out, ...apps] = process.argv.slice(2), at = f => path.join(out, f), read = f => new Uint8Array(fs.readFileSync(f));
const run = (exe, ...a) => { const r = spawnSync(exe, a, { encoding: 'utf8', maxBuffer: 1e8 }); return { ok: r.status === 0, out: r.stdout || '', text: (r.stdout || '') + (r.stderr || '') + (r.error || '') }; };
let bad = 0;
const check = (name, ok, more = '') => { if (!ok) { bad++; console.log(`  נכשל: ${name} ${String(more).slice(0, 600)}`); } return ok; };
const tree = f => run(TOOLS + 'aapt2.exe', 'dump', 'xmltree', '--file', 'AndroidManifest.xml', f);
/** בלי מספרי השורות. */
const clean = t => t.replace(/ \(line=\d+\)/g, '').trim();

(async () => {
  fs.mkdirSync(out, { recursive: true });
  if (!fs.existsSync(at('key.p12'))) fs.writeFileSync(at('key.p12'), await KeyFile.write(await KeyFile.create('ניסוי עריכה'), 'abc123'));
  const signer = await KeyFile.ready((await KeyFile.read(read(at('key.p12')), 'abc123'))[0]), inject = read(part);
  for (const file of apps) {
    console.log(path.basename(file));
    try {
      const from = read(file), files = Apk.readZip(from), t = Date.now();
      // קריאה וכתיבה בלי שינוי: המניפסט חייב לצאת אותו דבר, לפי הכלי של אנדרואיד.
      const manifest = files.find(f => f.name === 'AndroidManifest.xml'), same = at('same.apk');
      const again = Edit.write(Edit.read(await Apk.content(manifest)));
      fs.writeFileSync(same, await Apk.finish(await Promise.all(files.filter(f => ['AndroidManifest.xml', 'resources.arsc'].includes(f.name)).map(f => f === manifest ? Apk.file(f.name, again) : f)), signer, false));
      const a = tree(file), b = tree(same);
      // רק הפלט עצמו: על קובץ הביניים הכלי מזהיר שחסרים בו קבצים.
      const p = clean(a.out).split('\n'), q = clean(b.out).split('\n'), d = p.findIndex((l, i) => l !== q[i]);
      check('המניפסט לא נשמר במדויק', a.ok && b.ok && d < 0 && p.length === q.length, `שורה ${d}: ${p[d]} / ${q[d]} ${b.ok ? '' : b.text}`);
      fs.rmSync(same);

      const { apk, about } = await Edit.edit(from, inject, signer, true), f = at(about.id + '.apk');
      fs.writeFileSync(f, apk);
      const v = run(JAVA, '-jar', TOOLS + 'lib/apksigner.jar', 'verify', '-v', f), x = tree(f), badging = run(TOOLS + 'aapt2.exe', 'dump', 'badging', f);
      check('חתימה', v.ok && /v2 scheme[^\n]*true/.test(v.text), v.text);
      check('יישור', run(TOOLS + 'zipalign.exe', '-c', '-P', '16', '4', f).ok);
      check('מניפסט', x.ok && badging.ok && ['com.btbridge.inject.Start', 'com.btbridge.inject.Ask', 'com.btbridge.link.USES', about.id + '.btbridge.start'].every(s => x.text.includes(s)), x.text.slice(-600));
      const inside = new Set(Apk.readZip(apk).map(y => y.name));
      check('קבצים חסרים', files.every(y => inside.has(y.name) || y.name.endsWith('/') || y.name.startsWith('META-INF/') || y.name === 'stamp-cert-sha256'));
      console.log(`  ${about.id} ${about.version} | מאנדרואיד ${about.min}, מכוונת ל-${about.target} | קובצי קוד ${about.dex} | דפדפן פנימי: ${about.web ? 'כן' : 'לא'} | בודקת אם יש רשת: ${about.asks ? 'כן' : 'לא'} | ${Date.now() - t} אלפיות`);
      for (const d of about.doubts) console.log('  ספק: ' + d);
      const twice = await Edit.edit(apk, inject, signer).then(() => null, e => e);
      check('עריכה שנייה נדחית', twice instanceof Problem && twice.code === 'stop', twice);
    } catch (e) { if (e instanceof Problem) console.log('  לא נערכה: ' + e.message); else check('שגיאה', false, e.stack); }
  }
  console.log(bad ? `נכשלו ${bad}` : 'הכול עבר');
  process.exit(bad ? 1 : 0);
})();
