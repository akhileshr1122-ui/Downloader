// Behaviour test for flow.js in a fake page (jsdom). Run: node test.js /path/to/flow.js
const fs = require('fs');
const { JSDOM } = require('jsdom');
const src = fs.readFileSync(process.argv[2], 'utf8').split('__BRIDGE__').join('B').split('__TOKEN__').join('t');

function page(html) {
  const dom = new JSDOM(`<!doctype html><body>${html}</body>`, { runScripts: 'outside-only', url: 'https://example.com/list' });
  const w = dom.window;
  // jsdom has no layout: give every element a size, and add missing APIs.
  w.Element.prototype.getBoundingClientRect = function () {
    const hidden = this.style && this.style.display === 'none';
    return hidden ? { left: 0, top: 0, right: 0, bottom: 0, width: 0, height: 0 } : { left: 10, top: 10, right: 110, bottom: 40, width: 100, height: 30 };
  };
  w.Element.prototype.scrollIntoView = function () {};
  Object.defineProperty(w.HTMLElement.prototype, 'innerText', { get() { return this.textContent; }, set(v) { this.textContent = v; } });
  w.CSS = { escape: (s) => s };
  w.document.elementFromPoint = () => null;
  w.innerWidth = 400; w.innerHeight = 800;
  w.scrollBy = () => {};
  const results = {};
  w.B = { flowResult: (t, id, ok, data) => { results[id] = { ok, data }; }, flowRecord() {}, flowPicked() {} };
  try { w.eval(src); } catch (e) { console.log('LOAD ERROR', e.message); }
  if (!w.__haloFlow) console.log('not defined');
  return { w, results };
}

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
async function run(p, cmd) {
  p.w.__haloFlow.run(Object.assign({ wait: 1500, delay: 5, rules: [], done: [], index: -1, many: '' }, cmd));
  for (let i = 0; i < 40 && !p.results[cmd.id]; i++) await wait(100);
  await wait(120); // let the delayed click happen
  return p.results[cmd.id] || { ok: false, data: 'timeout' };
}
let failures = 0;
function check(name, cond, extra) {
  console.log((cond ? 'PASS ' : 'FAIL ') + name + (extra ? '  ' + extra : ''));
  if (!cond) failures++;
}

(async () => {
  const rows = (n, mode) => Array.from({ length: n }, (_, i) =>
    `<tr><td>File ${i + 1}.pdf</td><td><button class="btn btn-dl" data-n="${i + 1}" data-mode="${mode}">Download</button></td></tr>`).join('');
  const html = (mode) => `
    <label><input type="checkbox" id="all" name="selectall"> Select all</label>
    <input type="text" name="q" placeholder="Paste link">
    <video src="https://cdn.example.com/a.mp4" class="player"></video>
    <table>${rows(6, mode)}</table>`;

  for (const mode of ['stays', 'changes', 'vanishes']) {
    const p = page(html(mode));
    const tapped = [];
    p.w.document.querySelectorAll('button.btn-dl').forEach((b) => b.addEventListener('click', () => {
      tapped.push(+b.dataset.n);
      if (mode === 'changes') b.textContent = 'Downloading…';
      if (mode === 'vanishes') b.remove();
    }));
    const dlSig = { tag: 'button', text: 'download', cls: 'btn btn-dl', id: '', name: '', href: '', type: '' };

    // Tap every one (what the runner does: clickNext until none left)
    const done = [];
    for (let k = 0; k < 10; k++) {
      const r = await run(p, { id: mode + k, op: 'clickNext', sig: dlSig, done });
      if (!r.ok) break;
      done.push(r.data);
    }
    check(`tap every Download (${mode}) hits all 6 in order`, tapped.join(',') === '1,2,3,4,5,6', 'tapped=' + tapped.join(','));
  }

  // Form fields must still be found (this is what broke)
  const p = page(html('stays'));
  let ticked = false;
  p.w.document.getElementById('all').addEventListener('click', () => { ticked = true; });
  const r1 = await run(p, { id: 'c1', op: 'click', sig: { tag: 'input', type: 'checkbox', id: 'all', name: 'selectall', text: '', cls: '' } });
  check('tap "Select all" checkbox', r1.ok && ticked, JSON.stringify(r1));
  const r2 = await run(p, { id: 't1', op: 'type', sig: { tag: 'input', type: 'text', name: 'q', placeholder: 'paste link', text: '', cls: '' }, value: 'https://x.y/1' });
  check('type into the text box', r2.ok && p.w.document.querySelector('[name=q]').value === 'https://x.y/1', JSON.stringify(r2));
  const r3 = await run(p, { id: 'n1', op: 'count', sig: { tag: 'button', text: 'download', cls: 'btn btn-dl' } });
  check('count Download buttons = 6 (video player not counted)', r3.ok && r3.data === '6', JSON.stringify(r3));

  // A "Download" link and "Download" buttons mixed
  const p2 = page(`<a class="dl" href="https://example.com/f/1">Download</a><button class="dl">Download</button><a class="dl" href="https://example.com/f/3">Download</a>`);
  const r4 = await run(p2, { id: 'm1', op: 'count', sig: { tag: 'a', text: 'download', cls: 'dl', href: 'https://example.com/f/#' } });
  check('mixed Download link + button counted together', r4.ok && r4.data === '3', JSON.stringify(r4));

  // Diagnosis explains what matched and what didn't (and why)
  const p3 = page(`<button class="dl">Download</button><button class="dl">Download</button>
    <a class="other" href="https://m.example.com/x">Download from mirror</a>
    <button class="dl" style="display:none">Download</button><span>Download speed: fast and free and unlimited for everyone who visits today</span>`);
  const r5 = await run(p3, { id: 'd1', op: 'diagnose', sig: { tag: 'button', text: 'download', cls: 'dl' } });
  let d = {};
  try { d = JSON.parse(r5.data); } catch (e) {}
  check('diagnose: 2 matches', d.matchCount === 2, 'matchCount=' + d.matchCount);
  const reasons = (d.nearMisses || []).map((n) => n.reason);
  check('diagnose: hidden button explained', reasons.some((r) => /hidden/.test(r)), JSON.stringify(reasons));

  // Tap the same button again (first tap only opened a pop-up)
  const p4 = page(`<table><tr><td>A</td><td><button class="dl">Download</button></td></tr><tr><td>B</td><td><button class="dl">Download</button></td></tr></table>`);
  let taps = 0;
  p4.w.document.querySelectorAll('button')[1].addEventListener('click', () => taps++);
  const sig = { tag: 'button', text: 'download', cls: 'dl' };
  const k1 = await run(p4, { id: 'k1', op: 'clickNext', sig, done: [] });
  const k2 = await run(p4, { id: 'k2', op: 'clickNext', sig, done: [k1.data] });
  const again = await run(p4, { id: 'k3', op: 'clickKey', sig, key: k2.data });
  check('tap the same button again by its key', again.ok && taps === 2, 'taps=' + taps);

  // Real case from a report (spotsaver.net): search form "Download" submit button + track rows whose
  // buttons carry Tailwind's "disabled:cursor-not-allowed" hint and sit in "items-center" containers.
  const track = (i) => `<div class="relative flex flex-col transition-colors duration-150"><div class="flex items-center gap-3 px-3 sm:px-5 py-2.5">
      <div class="min-w-0"><p>Song ${i} title</p><p>Artist ${i}</p></div>
      <div class="shrink-0 flex items-center gap-1.5"><button data-n="${i}" class="flex items-center justify-center gap-1.5 h-8 px-3 rounded-md text-[11px] font-semibold transition-colors duration-150 select-none min-w-16 disabled:cursor-not-allowed active:opacity-80 bg-[#0f853c]"><span>Download</span></button></div>
    </div></div>`;
  const p5 = page(`<form><div class="flex flex-col md:flex-row items-center gap-4"><input placeholder="Search or paste a Spotify playlist link here...">
      <button type="submit" id="search" class="w-full md:w-auto bg-[#0f853c] text-white px-8 py-4 rounded-md font-bold flex items-center justify-center gap-2">Download</button></div></form>
    <div class="divide-y">${[1, 2, 3, 4, 5].map(track).join('')}</div>`);
  const order = [];
  let searchTapped = false;
  p5.w.document.getElementById('search').addEventListener('click', (e) => { e.preventDefault(); searchTapped = true; });
  p5.w.document.querySelectorAll('button[data-n]').forEach((b) => b.addEventListener('click', () => { order.push(+b.dataset.n); b.querySelector('span').textContent = 'Downloading'; }));
  // Exactly the element description recorded in the report (old flow: 6 classes, no parent shape).
  const reported = { tag: 'button', type: '', text: 'download', label: '', placeholder: '', id: '', name: '', cls: 'flex items-center justify-center gap-1.5 h-8 px-3', href: '', role: '', popup: false };
  const keys = [];
  for (let k = 0; k < 8; k++) {
    const r = await run(p5, { id: 'sp' + k, op: 'clickNext', sig: reported, done: keys });
    if (!r.ok) break;
    keys.push(r.data);
  }
  check('spotsaver: taps all 5 track buttons in order', order.join(',') === '1,2,3,4,5', 'order=' + order.join(','));
  check('spotsaver: never taps the search form button', !searchTapped);
  check('spotsaver: each track gets its own key', new Set(keys).size === keys.length && keys.every((k) => /song/.test(k)), JSON.stringify(keys.slice(0, 2)));

  // Long list: only 3 rows shown until "Load more" is pressed (like a 75-song playlist)
  const p6 = page(`<div id="list"></div><button id="more">Load more</button>`);
  const list = p6.w.document.getElementById('list');
  let shown = 0;
  const tappedLong = [];
  const addRows = (n) => {
    for (let i = 0; i < n && shown < 9; i++) {
      shown++;
      const n2 = shown;
      const row = p6.w.document.createElement('div');
      row.className = 'row';
      row.innerHTML = `<p>Song ${n2}</p><div class="act"><button class="dl">Download</button></div>`;
      row.querySelector('button').addEventListener('click', () => tappedLong.push(n2));
      list.appendChild(row);
    }
  };
  addRows(3);
  p6.w.document.getElementById('more').addEventListener('click', () => addRows(3));
  const keys6 = [];
  for (let k = 0; k < 12; k++) {
    const r = await run(p6, { id: 'lm' + k, op: 'clickNext', sig: { tag: 'button', text: 'download', cls: 'dl' }, done: keys6, wait: 4000 });
    if (!r.ok) break;
    keys6.push(r.data);
  }
  check('long list: presses Load more and taps all 9', tappedLong.join(',') === '1,2,3,4,5,6,7,8,9', 'tapped=' + tappedLong.join(','));

  // "Is the site still working?" — queue counters on the page
  const p7 = page(`<div class="bar"><span>1 downloading</span> <span>48 queued</span></div><p>Download up to 100 songs per playlist with our free downloader, fast and easy to use for everyone today</p>`);
  const b1 = await run(p7, { id: 'b1', op: 'busy', sig: {} });
  let bj = {};
  try { bj = JSON.parse(b1.data); } catch (e) {}
  check('busy: sees "1 downloading" / "48 queued"', bj.busy === true && bj.reasons.length >= 2, JSON.stringify(bj));
  p7.w.document.querySelector('.bar').innerHTML = '<span>0 downloading</span> <span>0 queued</span>';
  const b2 = await run(p7, { id: 'b2', op: 'busy', sig: {} });
  let bj2 = {};
  try { bj2 = JSON.parse(b2.data); } catch (e) {}
  check('busy: idle when counters reach 0 (ignores long FAQ text)', bj2.busy === false, JSON.stringify(bj2));

  // Songs become ready one by one while the site converts: hasNext sees new ones, busy reads clean counters
  const p8 = page(`<div class="q"><span>1 downloading</span><span>2 queued</span></div><div id="rows"></div>
    <div class="row"><p>Song Z</p><span>3:31</span><span>queued</span></div>`);
  const rows8 = p8.w.document.getElementById('rows');
  const addReady = (n) => { const r = p8.w.document.createElement('div'); r.className = 'row'; r.innerHTML = `<p>Song ${n}</p><div class="a"><button class="dl">Download</button></div>`; rows8.appendChild(r); };
  addReady(1);
  const sig8 = { tag: 'button', text: 'download', cls: 'dl' };
  const d8 = [];
  const t1 = await run(p8, { id: 'h0', op: 'clickNext', sig: sig8, done: d8 }); d8.push(t1.data);
  const h1 = await run(p8, { id: 'h1', op: 'hasNext', sig: sig8, done: d8 });
  check('hasNext: nothing new yet', h1.data === '0', JSON.stringify(h1));
  addReady(2);
  const h2 = await run(p8, { id: 'h2', op: 'hasNext', sig: sig8, done: d8 });
  check('hasNext: sees the song that just became ready', h2.data === '1', JSON.stringify(h2));
  const b8 = await run(p8, { id: 'h3', op: 'busy', sig: {} });
  let bj8 = {};
  try { bj8 = JSON.parse(b8.data); } catch (e) {}
  check('busy: clean counters, ignores "3:31queued"', JSON.stringify((bj8.reasons || []).slice().sort()) === JSON.stringify(['1 downloading', '2 queued']), JSON.stringify(bj8.reasons));

  console.log(failures ? `\n${failures} FAILED` : '\nALL PASSED');
  process.exit(failures ? 1 : 0);
})();
