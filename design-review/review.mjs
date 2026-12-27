// PlateCam design review engine.
//   node review.mjs <folder with .dc.html or .html screens> <folder for the report> [round name]
// Opens every screen in headless Edge or Chrome, measures it, takes screenshots, and writes report.md + report.json.
// It finds measurable faults. It can't tell whether a design is good: look at the screenshots for that.
import fs from 'node:fs'; import os from 'node:os'; import path from 'node:path'; import { spawn } from 'node:child_process'; import { pathToFileURL } from 'node:url';

const [src, dst, round = 'review'] = process.argv.slice(2);
if (!src || !dst) { console.error('usage: node review.mjs <screens> <report folder> [round]'); process.exit(2); }
fs.mkdirSync(dst, { recursive: true });
const LARGE = 1.3; // Android's "large text" setting
const exe = ['C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', 'C:/Program Files/Google/Chrome/Application/chrome.exe', '/usr/bin/google-chrome', '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'].find(fs.existsSync);
if (!exe) { console.error('Needs Edge or Chrome.'); process.exit(2); }

// ---------------------------------------------------------------- browser
const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'design-review-'));
const proc = spawn(exe, ['--headless=new', '--remote-debugging-port=0', `--user-data-dir=${profile}`, '--no-first-run', '--hide-scrollbars', '--allow-file-access-from-files', 'about:blank'], { stdio: 'ignore' });
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
let port; for (let i = 0; i < 100 && !port; i++) { await wait(100); try { port = fs.readFileSync(path.join(profile, 'DevToolsActivePort'), 'utf8').split('\n')[0]; } catch {} }
const tab = (await (await fetch(`http://127.0.0.1:${port}/json`)).json()).find((t) => t.type === 'page');
const ws = new WebSocket(tab.webSocketDebuggerUrl); await new Promise((r) => (ws.onopen = r));
let id = 0; const pending = new Map();
ws.onmessage = (m) => { const d = JSON.parse(m.data); if (pending.has(d.id)) { pending.get(d.id)(d); pending.delete(d.id); } };
const cdp = (method, params = {}) => new Promise((r) => { pending.set(++id, r); ws.send(JSON.stringify({ id, method, params })); });
const run = async (fn, ...args) => { const r = (await cdp('Runtime.evaluate', { expression: `(${fn})(${args.map((a) => JSON.stringify(a)).join(',')})`, awaitPromise: true, returnByValue: true })).result; if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description ?? 'page error'); return r.result.value; };

// ---------------------------------------------------------------- checks that run inside the page
async function measure(scale) {
  document.querySelectorAll('x-dc').forEach((e) => (e.style.display = 'block'));
  await document.fonts.ready;
  const root = document.querySelector('x-dc > div') ?? document.body.firstElementChild;
  const long = scale !== 1 && root.dataset.scrolls; // a page that scrolls may grow with large text
  const R0 = root.getBoundingClientRect(), R = long ? { left: R0.left, right: R0.right, top: R0.top, width: R0.width, height: R0.height, bottom: 1e6 } : R0, out = [], all = [...root.querySelectorAll('*')].filter((e) => !e.closest('svg') || e.tagName === 'svg');
  if (scale !== 1) { const px = all.map((e) => parseFloat(getComputedStyle(e).fontSize)); all.forEach((e, i) => { if (e.tagName !== 'svg') e.style.fontSize = px[i] * scale + 'px'; }); }
  const name = (e) => (e.getAttribute('aria-label') || e.textContent || e.value || e.tagName).trim().replace(/\s+/g, ' ').slice(0, 40);
  const rgb = (s) => { const m = s.match(/[\d.]+/g)?.map(Number) ?? [0, 0, 0, 0]; return m.length < 4 ? [...m, 1] : m; };
  const lum = ([r, g, b]) => { const f = (v) => ((v /= 255) <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4); return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b); };
  const ratio = (a, b) => { const [x, y] = [lum(a), lum(b)].sort((p, q) => q - p); return (x + 0.05) / (y + 0.05); };
  const behind = (e) => { for (; e; e = e.parentElement) { const c = rgb(getComputedStyle(e).backgroundColor); if (c[3] > 0.95) return c; } return [255, 255, 255, 1]; };
  const add = (rule, level, what, detail) => out.push({ rule, level, what, detail });
  const texts = all.flatMap((e) => [...e.childNodes].filter((n) => n.nodeType === 3 && n.data.trim()).map((n) => { const r = document.createRange(); r.selectNodeContents(n); return { e, n, box: r.getBoundingClientRect(), lines: r.getClientRects().length }; }));
  for (const { e, box, lines } of texts) {
    const s = getComputedStyle(e), size = parseFloat(s.fontSize), big = size >= 24 || (size >= 18.7 && +s.fontWeight >= 700), c = ratio(rgb(s.color), behind(e));
    if (scale === 1) {
      if (c < (big ? 3 : 4.5)) add('contrast', 'fail', name(e), `${c.toFixed(1)}:1, needs ${big ? 3 : 4.5}:1`);
      if (size < 13) add('text size', 'warn', name(e), `${size}px, 13 is the least`);
    }
    if (box.left < R.left - 1 || box.right > R.right + 1 || box.bottom > R.bottom + 1) add('cut off', 'fail', name(e), 'runs past the edge of the screen');
    const box2 = e.closest('button,a'); if (lines > 1 && box2 && !box2.closest('p')) add('wrapped label', 'warn', name(e), `${lines} lines on a control`);
    for (let p = e; p && p !== root; p = p.parentElement) { const q = p.getBoundingClientRect(); if (getComputedStyle(p).display !== 'inline' && (box.right > q.right + 1.5 || box.left < q.left - 1.5 || box.bottom > q.bottom + 2.5)) { add('spills out', 'fail', name(e), `text is ${Math.round(Math.max(box.right - q.right, q.left - box.left, box.bottom - q.bottom))}px outside its box`); break; } }
  }
  for (let i = 0; i < texts.length; i++) for (let j = i + 1; j < texts.length; j++) { const a = texts[i].box, b = texts[j].box; const w = Math.min(a.right, b.right) - Math.max(a.left, b.left), h = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top); if (w > 2 && h > 4) add('overlap', 'fail', `${name(texts[i].e)} / ${name(texts[j].e)}`, `${Math.round(w)}×${Math.round(h)}px`); }
  const controls = [...root.querySelectorAll('a,button,input,select')];
  for (const e of controls) {
    const b = e.getBoundingClientRect(), s = getComputedStyle(e);
    if (b.bottom > R.bottom + 1 || b.right > R.right + 1) add('cut off', 'fail', name(e), 'control is off the screen');
    if (scale !== 1) continue;
    if (b.width < 47.5 || b.height < 47.5) add('touch size', 'fail', name(e), `${Math.round(b.width)}×${Math.round(b.height)}, needs 48×48`);
    if (!(e.getAttribute('aria-label') || e.textContent.trim() || (e.id && root.querySelector(`label[for="${e.id}"]`)))) add('no name', 'fail', e.tagName, 'a screen reader has nothing to say');
    const bc = rgb(s.borderTopColor); if (parseFloat(s.borderTopWidth) > 0 && bc[3] > 0) { const k = ratio(bc, behind(e.parentElement)); if (k < 3 && ratio(rgb(s.backgroundColor)[3] ? rgb(s.backgroundColor) : behind(e.parentElement), behind(e.parentElement)) < 3) add('faint control', 'warn', name(e), `edge is ${k.toFixed(1)}:1, 3:1 is easy to see`); }
  }
  const acc = controls.filter((e) => { const [r, g, b, a] = rgb(getComputedStyle(e).backgroundColor); return a > 0.9 && Math.max(r, g, b) - Math.min(r, g, b) > 120; });
  if (scale === 1 && acc.length > 1) add('main action', 'warn', acc.map(name).join(' / '), `${acc.length} coloured buttons compete`);
  const content = root.lastElementChild?.getBoundingClientRect(); const flow = [...root.children].reduce((m, e) => Math.max(m, e.getBoundingClientRect().bottom), 0);
  const nav = root.querySelector('nav'); let gap = 0; if (nav?.previousElementSibling) gap = nav.getBoundingClientRect().top - nav.previousElementSibling.getBoundingClientRect().bottom;
  if (gap < -1) add('overlap', 'fail', 'content / bottom bar', `${Math.round(-gap)}px`);
  if (scale === 1 && gap > R.height * 0.22) add('empty space', 'warn', 'above the bottom bar', `${Math.round(gap)}px unused`);
  return { w: Math.round(R.width), h: Math.round(R.height), over: Math.round(flow - R.bottom), findings: out,
    sizes: [...new Set(texts.map((t) => parseFloat(getComputedStyle(t.e).fontSize)))], lefts: texts.map((t) => Math.round(t.box.left - R.left)),
    font: document.fonts.check('16px B612'), links: [...root.querySelectorAll('a[href]')].map((a) => a.getAttribute('href')), text: root.innerText + ' ' + [...root.querySelectorAll('[aria-label]')].map((e) => e.getAttribute('aria-label')).join(' ') };
}

// ---------------------------------------------------------------- run
const screens = fs.readdirSync(src).filter((f) => f.endsWith('.html')).sort(); const res = {};
await cdp('Page.enable'); await cdp('Emulation.setDeviceMetricsOverride', { width: 1300, height: 1400, deviceScaleFactor: 1, mobile: false });
for (const f of screens) {
  const r = (res[f] = { findings: [] });
  for (const scale of [1, LARGE]) {
    await cdp('Page.navigate', { url: pathToFileURL(path.resolve(src, f)).href }); await wait(900);
    const m = await run(measure, scale);
    r.findings.push(...m.findings.map((x) => (scale === 1 ? x : { ...x, rule: x.rule + ' (large text)' , level: 'warn' })));
    if (m.over > 1) r.findings.push({ rule: scale === 1 ? 'too tall' : 'too tall (large text)', level: scale === 1 ? 'fail' : 'warn', what: 'whole screen', detail: `${m.over}px taller than the phone` });
    if (scale === 1) Object.assign(r, m, { findings: r.findings });
    const shot = await cdp('Page.captureScreenshot', { format: 'png', clip: { x: 0, y: 0, width: m.w, height: m.h, scale: 1.5 } });
    fs.writeFileSync(path.join(dst, f.replace(/\.dc\.html|\.html/, '') + (scale === 1 ? '' : '-large') + '.png'), Buffer.from(shot.result.data, 'base64'));
  }
}
// One picture of all screens side by side, for the part a script can't judge.
for (const [suffix, file] of [['', 'overview.png'], ['-large', 'overview-large.png']]) {
  const pics = Object.entries(res).sort((a, b) => a[1].h - b[1].h || a[1].w - b[1].w).map(([f, r]) => `<img src="${pathToFileURL(path.resolve(dst, f.replace(/\.dc\.html|\.html/, '') + suffix + '.png'))}" style="width:${r.w}px">`).join('');
  const html = path.join(dst, 'overview.html'); fs.writeFileSync(html, `<body style="margin:0;padding:24px;background:#97999e;display:flex;flex-wrap:wrap;gap:24px;align-items:flex-start;width:1900px">${pics}`);
  await cdp('Emulation.setDeviceMetricsOverride', { width: 1960, height: 1400, deviceScaleFactor: 1, mobile: false }); await cdp('Page.navigate', { url: pathToFileURL(html).href }); await wait(700);
  const shot = await cdp('Page.captureScreenshot', { format: 'png', captureBeyondViewport: true, clip: { x: 0, y: 0, width: 1948, height: await run(() => document.documentElement.scrollHeight), scale: 1 } });
  fs.writeFileSync(path.join(dst, file), Buffer.from(shot.result.data, 'base64')); fs.rmSync(html);
}
// Whole-design checks: lost features, dead links, screens nobody can reach, too many type sizes.
const whole = []; const text = Object.values(res).map((r) => r.text).join('\n');
const feats = Object.entries(JSON.parse(fs.readFileSync(path.join(import.meta.dirname, 'features.json'), 'utf8'))).filter(([k]) => k !== '_about');
const lost = feats.filter(([, words]) => !words.some((w) => text.includes(w))).map(([k]) => k);
lost.forEach((k) => whole.push({ rule: 'lost feature', level: 'fail', what: k, detail: 'not on any screen' }));
const linked = new Set(Object.values(res).flatMap((r) => r.links)); linked.forEach((l) => { if (!/^(https?:|#)/.test(l) && !res[l]) whole.push({ rule: 'dead link', level: 'fail', what: l, detail: 'no such screen' }); });
const sizes = [...new Set(Object.values(res).flatMap((r) => r.sizes))].sort((a, b) => a - b); if (sizes.length > 8) whole.push({ rule: 'type sizes', level: 'warn', what: sizes.join(', '), detail: `${sizes.length} sizes, 8 is plenty` });
if (Object.values(res).some((r) => !r.font)) whole.push({ rule: 'font', level: 'warn', what: 'B612', detail: 'did not load, so widths were measured with another font' });

const uniq = (xs) => [...new Map(xs.map((x) => [x.rule + x.what + x.detail, x])).values()];
const rows = [...whole.map((x) => ({ screen: 'Whole design', ...x })), ...Object.entries(res).flatMap(([f, r]) => uniq(r.findings).map((x) => ({ screen: f.replace('.dc.html', ''), ...x })))];
const fails = rows.filter((r) => r.level === 'fail').length, warns = rows.length - fails;
fs.writeFileSync(path.join(dst, 'report.json'), JSON.stringify({ round, screens: screens.length, fails, warns, features: feats.length - lost.length + '/' + feats.length, rows }, null, 1));
fs.writeFileSync(path.join(dst, 'report.md'), `# ${round}\n\n${screens.length} screens, ${fails} faults, ${warns} warnings. ${feats.length - lost.length} of ${feats.length} features found.\n\n| Screen | Level | Check | What | Detail |\n|---|---|---|---|---|\n${rows.map((r) => `| ${r.screen} | ${r.level} | ${r.rule} | ${r.what.replace(/\|/g, '/')} | ${r.detail} |`).join('\n')}\n`);
console.log(fs.readFileSync(path.join(dst, 'report.md'), 'utf8'));
await cdp('Browser.close').catch(() => {}); proc.kill(); await wait(500); fs.rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
process.exit(fails ? 1 : 0);
