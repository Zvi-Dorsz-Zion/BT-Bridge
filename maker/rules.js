'use strict';
/** Small rules about addresses, names and package names. */
const Rules = {
  /** What was typed, as an address. Null when it isn't one. */
  address(typed) {
    const t = typed.trim();
    if (!t || /\s/.test(t)) return null;
    let u;
    try { u = new URL(/^[a-z][a-z0-9+.-]*:\/\//i.test(t) ? t : 'https://' + t); } catch { return null; }
    return /^https?:$/.test(u.protocol) && (u.hostname.includes('.') || u.hostname.startsWith('[')) && !u.username && !u.password ? u.href : null;
  },
  site: url => new URL(url).hostname.replace(/^www\./, ''),
  /** A package name for a site: the same each time, so an app that is made again updates the one before it. */
  idFor(url) {
    const u = new URL(url), part = s => s.toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_+|_+$/g, '').replace(/^(?=\d)/, 'x').slice(0, 40);
    return ['btbridge.site', ...Rules.site(url).split('.').reverse().map(part), ...u.pathname.split('/').map(part)].filter(Boolean).join('.').slice(0, 120).replace(/[._]+$/, '');
  },
  isId: id => id.length <= 200 && /^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$/i.test(id) && !/^(android|com\.btbridge)(\.|$)/i.test(id),
  letter: (name, url) => (Array.from(name + (url ? Rules.site(url) : '')).find(c => /[\p{L}\p{N}]/u.test(c)) || '?').toUpperCase(),
  /** Safe as the name of a file. */
  file: name => (name.replace(/[\\/:*?"<>|\x00-\x1f]/g, ' ').replace(/\s+/g, ' ').trim().replace(/^\.+|\.+$/g, '') || 'אתר').slice(0, 60),
  color(url) {
    const all = ['#2563eb', '#0f766e', '#7c3aed', '#b45309', '#be123c', '#15803d', '#475569'];
    return all[Array.from(url ? Rules.site(url) : '').reduce((n, c) => (n * 31 + c.charCodeAt(0)) >>> 0, 0) % all.length];
  },
};
