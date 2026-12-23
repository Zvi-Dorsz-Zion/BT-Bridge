// בדיקת הדף שיוצר אפליקציה מאתר, בלי דפדפן: יוצר אפליקציות בחתימות שונות, ובודק אותן בכלים של אנדרואיד ושל ג'אווה.
//   node maker/test.js <site-release.apk> [תיקיית פלט]
// צריך: כלי הבנייה של אנדרואיד ו-Android Studio (keytool). קובצי openssl נבדקים רק אם openssl מותקן.
const fs = require('fs'), path = require('path'), vm = require('vm'), os = require('os'), zlib = require('zlib');
const { spawnSync } = require('child_process');
const src = ['keys.js', 'apk.js', 'rules.js'].map(f => fs.readFileSync(path.join(__dirname, f), 'utf8')).join('\n');
const { KeyFile, Apk, Rules, Bytes, Problem } = vm.runInThisContext(src + '\n;({ KeyFile, Apk, Rules, Bytes, Problem })');
const JBR = 'C:/Program Files/Android/Android Studio/jbr/bin/', TOOLS = process.env.LOCALAPPDATA + '/Android/Sdk/build-tools/36.1.0/';
const out = path.resolve(process.argv[3] || fs.mkdtempSync(path.join(os.tmpdir(), 'maker-'))), at = f => path.join(out, f);
fs.mkdirSync(out, { recursive: true });
let bad = 0;
const check = (name, ok, more = '') => { console.log(`${ok ? 'ok    ' : 'FAILED'} ${name}${ok ? '' : ' ' + more}`); if (!ok) bad++; };
const run = (exe, ...a) => { const r = spawnSync(exe, a, { encoding: 'utf8' }); return { ok: r.status === 0, text: (r.stdout || '') + (r.stderr || '') + (r.error || '') }; };
const read = f => new Uint8Array(fs.readFileSync(f));

/** One color, as PNG. */
function png(n) {
  const crc = b => { let c = -1; for (const x of b) { c ^= x; for (let i = 0; i < 8; i++) c = c & 1 ? c >>> 1 ^ 0xedb88320 : c >>> 1; } return (c ^ -1) >>> 0; };
  const part = (t, d) => { const b = Buffer.concat([Buffer.from(t), d]), h = Buffer.alloc(4), e = Buffer.alloc(4); h.writeUInt32BE(d.length); e.writeUInt32BE(crc(b)); return Buffer.concat([h, b, e]); };
  const h = Buffer.alloc(13);
  h.writeUInt32BE(n); h.writeUInt32BE(n, 4); h[8] = 8; h[9] = 2;
  const rows = Buffer.concat(Array.from({ length: n }, () => Buffer.concat([Buffer.from([0]), Buffer.alloc(n * 3, 0x80)])));
  return new Uint8Array(Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), part('IHDR', h), part('IDAT', zlib.deflateSync(rows)), part('IEND', Buffer.alloc(0))]));
}

(async () => {
  // ---- keys
  const pass = 'abc123', signers = [];
  const mine = await KeyFile.create('צבי בדיקה');
  fs.writeFileSync(at('mine.p12'), await KeyFile.write(mine, pass));
  const list = run(JBR + 'keytool.exe', '-list', '-keystore', at('mine.p12'), '-storepass', pass);
  check('keytool פותח חתימה שנוצרה כאן', list.ok && /PrivateKeyEntry/.test(list.text), list.text);
  const files = [['mine.p12', '']];
  for (const [file, ...more] of [['rsa.keystore', '-keyalg', 'RSA', '-keysize', '3072'], ['ec.keystore', '-keyalg', 'EC', '-groupname', 'secp256r1'],
    ['ec384.keystore', '-keyalg', 'EC', '-groupname', 'secp384r1'], ['old.jks', '-keyalg', 'RSA', '-keysize', '2048', '-storetype', 'JKS']]) {
    fs.rmSync(at(file), { force: true });
    const own = file === 'old.jks' ? 'other123' : pass;
    const r = run(JBR + 'keytool.exe', '-genkeypair', '-alias', 'upload', '-validity', '9000', '-dname', 'CN=' + file, '-keystore', at(file), '-storepass', pass, '-keypass', own, ...more);
    if (!r.ok) check('keytool ' + file, false, r.text); else files.push([file, own === pass ? '' : own]);
  }
  if (run('openssl', 'version').ok) {
    const o = (...a) => run('openssl', ...a);
    o('req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-keyout', at('o.key'), '-out', at('o.crt'), '-days', '9000', '-subj', '/CN=openssl');
    for (const [file, ...more] of [['modern.p12'], ['rc2-40.p12', '-legacy'], ['3des.p12', '-legacy', '-keypbe', 'PBE-SHA1-3DES', '-certpbe', 'PBE-SHA1-3DES'], ['rc2-128.p12', '-legacy', '-keypbe', 'PBE-SHA1-RC2-128', '-certpbe', 'PBE-SHA1-RC2-128']])
      if (o('pkcs12', '-export', '-inkey', at('o.key'), '-in', at('o.crt'), '-passout', 'pass:' + pass, '-out', at(file), ...more).ok) files.push([file, '']);
  }
  for (const [file, own] of files) {
    try { signers.push([file, await KeyFile.ready((await KeyFile.read(read(at(file)), pass, own))[0])]); check('פתיחת ' + file, true); } catch (e) { check('פתיחת ' + file, false, e.stack); }
    const why = await KeyFile.read(read(at(file)), 'wrong').then(() => null, e => e);
    check('סיסמה לא נכונה, ' + file, why && why.code === 'password', String(why));
  }
  check('קובץ שאינו חתימה', await KeyFile.read(Bytes.utf8('not a key at all'), pass).then(() => false, e => e instanceof Problem));

  // ---- addresses
  check('כתובות', Rules.address('mitmachim.top') === 'https://mitmachim.top/' && Rules.address('http://a.co.il/x') === 'http://a.co.il/x'
    && ['javascript:alert(1)', 'file:///c:/x', 'a b.com', 'localhost', '', 'https://u:p@a.com'].every(x => Rules.address(x) === null));
  check('מזהים', Rules.idFor('https://www.mitmachim.top/') === 'btbridge.site.top.mitmachim' && Rules.idFor('https://1-a.co.il/New/3') === 'btbridge.site.il.co.x1_a.new.x3'
    && Rules.isId('a.b') && ['a', 'a.1b', 'a..b', 'com.btbridge.app', 'android.x', 'א.ב'].every(x => !Rules.isId(x)));

  // ---- apps
  const template = read(process.argv[2]);
  const app = { url: 'https://example.com/א?a=1&b="2"', name: 'אתר לבדיקה 😀 & <b>', id: 'btbridge.site.com.example', phone: true, version: 29900000, versionName: '2026.12.23', icons: { full: png(432), old: png(192) } };
  for (const [file, signer] of signers) {
    const apk = await Apk.make(template, app, signer), f = at(file + '.apk');
    fs.writeFileSync(f, apk);
    // Each Android looks at another of the signatures.
    const v = run(JBR + 'java.exe', '-jar', TOOLS + 'lib/apksigner.jar', 'verify', '-v', '--min-sdk-version', '21', f);
    check('חתימה, ' + file, v.ok && /v1 scheme[^\n]*true/.test(v.text) && /v2 scheme[^\n]*true/.test(v.text) && !/WARNING/.test(v.text), v.text);
    if (file !== 'mine.p12') continue;
    const about = run(TOOLS + 'aapt2.exe', 'dump', 'badging', f), tree = run(TOOLS + 'aapt2.exe', 'dump', 'xmltree', '--file', 'AndroidManifest.xml', f);
    check('מזהה, גרסה ושם', about.ok && about.text.includes(`name='${app.id}' versionCode='29900000' versionName='2026.12.23'`) && about.text.includes(app.name), about.text);
    check('לא נשאר כלום מהתבנית', tree.ok && !/site\.template|@@/.test(tree.text) && /com\.btbridge\.web\.SiteActivity/.test(tree.text), tree.text);
    const align = run(TOOLS + 'zipalign.exe', '-c', '4', f);
    check('יישור', align.ok, align.text);
    const inside = Apk.readZip(apk), site = JSON.parse(Bytes.text(await Apk.content(inside.find(x => x.name === 'assets/site.json'))));
    check('האתר', site.url === app.url && site.phone === true && site.there === false);
    check('התבנית עצמה', Apk.readZip(template).filter(x => !x.name.startsWith('META-INF/')).every(x => inside.some(y => y.name === x.name)));
    // One changed byte, and it isn't accepted.
    const broken = apk.slice();
    broken[inside.find(x => x.name === 'classes.dex').data.byteOffset + 500] ^= 1;
    fs.writeFileSync(at('broken.apk'), broken);
    check('קובץ ששונה נדחה', !run(JBR + 'java.exe', '-jar', TOOLS + 'lib/apksigner.jar', 'verify', at('broken.apk')).ok);
    console.log(`       גודל: התבנית ${template.length}, האפליקציה ${apk.length}`);
  }
  console.log(bad ? `נכשלו ${bad}` : 'הכול עבר. ' + out);
  process.exit(bad ? 1 : 0);
})();
