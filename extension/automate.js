// Halo Automate for Chrome: record a task in a tab, edit the steps, and run it for every row.
const $ = (s) => document.querySelector(s);
const params = new URLSearchParams(location.search);
let targetTab = params.get('tab') ? +params.get('tab') : null;
let flows = [];
let cur = null;          // flow being edited
let running = null;      // { stop: bool }

function esc(s) { return String(s || '').replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c])); }
function uid() { return Math.random().toString(36).slice(2, 10); }

// Timers from a worker keep running at full speed even when this window is in the background.
const ticker = new Worker(URL.createObjectURL(new Blob(['onmessage=e=>setTimeout(()=>postMessage(e.data[0]),e.data[1])'], { type: 'text/javascript' })));
const sleepers = {};
ticker.onmessage = (e) => { const f = sleepers[e.data]; delete sleepers[e.data]; f && f(); };
function sleep(ms) { return new Promise((r) => { const id = uid(); sleepers[id] = r; ticker.postMessage([id, ms]); }); }

// ---------- Storage ----------
async function loadFlows() { flows = (await chrome.storage.local.get({ flows: [] })).flows; }
async function saveFlows() { await chrome.storage.local.set({ flows }); }
function saveCur() {
  if (!cur) return;
  cur.name = $('#fname').value.trim() || 'Untitled flow';
  cur.tableText = $('#table').value;
  cur.keepGoing = $('#keepGoing').checked;
  const i = flows.findIndex((f) => f.id === cur.id);
  if (i >= 0) flows[i] = cur; else flows.unshift(cur);
  saveFlows();
}

// ---------- Target tab ----------
async function pickTarget() {
  if (targetTab) { try { const t = await chrome.tabs.get(targetTab); if (/^https?:/.test(t.url)) return t; } catch (e) {} }
  const tabs = await chrome.tabs.query({ url: ['http://*/*', 'https://*/*'] });
  tabs.sort((a, b) => (b.lastAccessed || 0) - (a.lastAccessed || 0));
  if (tabs[0]) { targetTab = tabs[0].id; return tabs[0]; }
  const t = await chrome.tabs.create({ url: 'https://www.google.com', active: true });
  targetTab = t.id;
  return t;
}
async function showTarget() {
  try { const t = await chrome.tabs.get(targetTab); $('#target').textContent = 'Works in: ' + (t.title || t.url); } catch (e) { $('#target').textContent = ''; }
}
async function focusTab(id) {
  const t = await chrome.tabs.update(id, { active: true });
  await chrome.windows.update(t.windowId, { focused: true });
}

// ---------- Describing steps ----------
function what(sig) {
  if (!sig) return '';
  return sig.text || sig.label || sig.placeholder || sig.name || (sig.href ? sig.href.split('/').slice(-2).join('/') : '') || sig.tag;
}
function describe(s) {
  switch (s.type) {
    case 'open': return ['Open', s.value];
    case 'click': return ['Tap', '“' + what(s.sig) + '”'];
    case 'clickAll': return ['Tap', '“' + what(s.sig) + '”'];
    case 'type': return ['Type into', '“' + what(s.sig) + '” → ' + (s.secret ? '••••••' : s.value)];
    case 'select': return ['Choose', s.value + ' in “' + what(s.sig) + '”'];
    case 'wait': return ['Wait', (s.value || 1) + ' second' + (+s.value === 1 ? '' : 's')];
    case 'waitFor': return ['Wait for', '“' + what(s.sig) + '”'];
    case 'downloadAll': return ['Download', s.value && s.value !== 'all' ? 'every ' + s.value + ' file on the page' : 'every file on the page'];
    case 'loopStart': return ['Start loop', +s.value ? s.value + ' times' : 'until none are left'];
    case 'loopEnd': return ['Repeat loop', 'go back to Start loop'];
    case 'back': return ['Go back', 'to the previous page'];
    case 'scrollAll': return ['Scroll to the end', 'keep scrolling until nothing new loads'];
  }
  return [s.type, ''];
}

function renderSteps(list, el, live) {
  let depth = 0, n = 0;
  el.innerHTML = list.map((s, i) => {
    if (s.type === 'loopEnd') depth = Math.max(0, depth - 1);
    const [verb, obj] = describe(s);
    const loop = s.type === 'loopStart' || s.type === 'loopEnd';
    const cls = 'step' + (loop ? ' loop' : '') + (depth && !loop ? ' inloop' : '');
    if (s.type === 'loopStart') depth++;
    n++;
    const acts = live ? '' : `<span class="acts">
        ${s.type === 'click' || s.type === 'clickAll' ? `<button data-a="every" class="${s.type === 'clickAll' ? 'on' : ''}" title="Tap every one like this">⁂</button>` : ''}
        ${s.sig ? `<button data-a="show" title="Show it on the page">👁</button>` : ''}
        ${['open', 'type', 'select', 'wait', 'loopStart', 'downloadAll'].includes(s.type) ? '<button data-a="edit" title="Edit">✎</button>' : ''}
        <button data-a="opt" class="${s.optional ? 'on' : ''}" title="Optional: skip it if it isn't there">?</button>
        <button data-a="up" title="Move up">↑</button><button data-a="down" title="Move down">↓</button>
        <button data-a="del" title="Delete">✕</button></span>`;
    return `<li class="${cls}" data-i="${i}"><span class="n">${loop ? '↻' : n}</span>
      <span class="t"><b>${esc(verb)}</b>${s.type === 'clickAll' ? '<span class="tag every">every one</span>' : ''}${s.optional ? '<span class="tag">optional</span>' : ''}<small>${esc(obj)}</small></span>${acts}</li>`;
  }).join('');
}

// ---------- Home ----------
async function showHome() {
  cur = null;
  $('#home').hidden = false; $('#editor').hidden = true; $('#recording').hidden = true;
  await loadFlows();
  $('#flows').innerHTML = flows.map((f) => {
    const rows = parseTable(f.tableText || '').rows.length;
    return `<div class="flow" data-id="${f.id}"><span class="badge">🤖</span>
      <span class="t"><b>${esc(f.name)}</b><small class="muted">${f.steps.length} steps${rows ? ' · ' + rows + ' rows in the list' : ''}</small></span>
      <button class="play" data-run="${f.id}" title="Run">▶</button></div>`;
  }).join('');
}
$('#flows').onclick = (e) => {
  const run = e.target.closest('[data-run]');
  const card = e.target.closest('.flow');
  if (!card) return;
  openFlow(flows.find((f) => f.id === card.dataset.id));
  if (run) startRun();
};

function openFlow(f) {
  cur = f;
  $('#home').hidden = true; $('#recording').hidden = true; $('#editor').hidden = false;
  $('#fname').value = f.name;
  $('#table').value = f.tableText || '';
  $('#keepGoing').checked = f.keepGoing !== false;
  $('#runbox').hidden = true;
  refresh();
}
function refresh() {
  renderSteps(cur.steps, $('#steps'));
  const t = parseTable($('#table').value);
  $('#tableInfo').textContent = t.rows.length ? `· ${t.rows.length} row${t.rows.length === 1 ? '' : 's'} · columns: ${t.cols.join(', ')}` : '';
}

$('#blankNew').onclick = () => openFlow({ id: uid(), name: 'New flow', steps: [], tableText: '', keepGoing: true });
$('#back').onclick = () => { saveCur(); showHome(); };
$('#fname').onchange = saveCur;
$('#table').oninput = () => { refresh(); saveCur(); };
$('#keepGoing').onchange = saveCur;
$('#delFlow').onclick = async () => {
  if (!confirm('Delete “' + cur.name + '”?')) return;
  flows = flows.filter((f) => f.id !== cur.id);
  await saveFlows();
  showHome();
};
$('#csv').onchange = async (e) => {
  const f = e.target.files[0];
  if (!f) return;
  $('#table').value = await f.text();
  refresh(); saveCur();
};

// ---------- Recording ----------
$('#recNew').onclick = async () => {
  const t = await pickTarget();
  await chrome.storage.session.set({ recTab: t.id, recSteps: [{ kind: 'open', url: t.url }] });
  try { await chrome.tabs.sendMessage(t.id, { type: 'record', on: true }); } catch (e) {
    await chrome.scripting.executeScript({ target: { tabId: t.id }, files: ['lib/finder.js', 'lib/quality.js', 'lib/deep.js', 'content.js', 'lib/flow.js'] });
    await chrome.tabs.sendMessage(t.id, { type: 'record', on: true });
  }
  $('#home').hidden = true; $('#recording').hidden = false;
  renderRec([{ kind: 'open', url: t.url }]);
  showTarget();
  focusTab(t.id);
};
function recToSteps(raw) {
  const out = [];
  raw.forEach((r) => {
    if (r.kind === 'open') out.push({ id: uid(), type: 'open', value: r.url });
    else if (r.kind === 'click') out.push({ id: uid(), type: 'click', sig: r.sig });
    else if (r.kind === 'select') out.push({ id: uid(), type: 'select', sig: r.sig, value: r.value });
    else if (r.kind === 'type') {
      const last = out[out.length - 1];
      // Typing into the same box twice keeps the final text.
      if (last && last.type === 'type' && JSON.stringify(last.sig) === JSON.stringify(r.sig)) last.value = r.value;
      else out.push({ id: uid(), type: 'type', sig: r.sig, value: r.value, secret: r.secret });
    }
  });
  return out;
}
function renderRec(raw) { renderSteps(recToSteps(raw), $('#recSteps'), true); }
chrome.storage.onChanged.addListener((c, area) => {
  if (area === 'session' && c.recSteps && !$('#recording').hidden) renderRec(c.recSteps.newValue || []);
});
$('#recDone').onclick = async () => {
  const { recTab, recSteps = [] } = await chrome.storage.session.get(['recTab', 'recSteps']);
  await chrome.storage.session.set({ recTab: null, recSteps: [] });
  try { await chrome.tabs.sendMessage(recTab, { type: 'record', on: false }); } catch (e) {}
  let host = '';
  try { host = new URL(recSteps[0].url).hostname.replace(/^www\./, ''); } catch (e) {}
  openFlow({ id: uid(), name: host ? 'Flow on ' + host : 'New flow', steps: recToSteps(recSteps), tableText: '', keepGoing: true });
  saveCur();
  window.focus();
};

// ---------- Editing ----------
function ask(title, text, value) {
  return new Promise((resolve) => {
    $('#mTitle').textContent = title; $('#mText').textContent = text || '';
    $('#mInput').value = value == null ? '' : value;
    $('#modal').hidden = false; $('#mInput').focus();
    const done = (v) => { $('#modal').hidden = true; $('#mOk').onclick = $('#mCancel').onclick = $('#mInput').onkeydown = null; resolve(v); };
    $('#mOk').onclick = () => done($('#mInput').value);
    $('#mCancel').onclick = () => done(null);
    $('#mInput').onkeydown = (e) => { if (e.key === 'Enter') done($('#mInput').value); if (e.key === 'Escape') done(null); };
  });
}

async function pickOnPage(kind) {
  const t = await pickTarget();
  await chrome.storage.session.set({ lastPick: null });
  try { await chrome.tabs.sendMessage(t.id, { type: 'pick', kind }); } catch (e) {
    await chrome.scripting.executeScript({ target: { tabId: t.id }, files: ['lib/finder.js', 'lib/quality.js', 'lib/deep.js', 'content.js', 'lib/flow.js'] });
    await chrome.tabs.sendMessage(t.id, { type: 'pick', kind });
  }
  await focusTab(t.id);
  return new Promise((resolve) => {
    const on = (c, area) => {
      if (area === 'session' && c.lastPick && c.lastPick.newValue) {
        chrome.storage.onChanged.removeListener(on);
        chrome.windows.getCurrent().then((w) => chrome.windows.update(w.id, { focused: true }));
        resolve(c.lastPick.newValue);
      }
    };
    chrome.storage.onChanged.addListener(on);
  });
}

$('#addType').onchange = async (e) => {
  const v = e.target.value; e.target.value = '';
  let step = null;
  if (v === 'open') { const u = await ask('Open a website', 'Type the address, or {{column}} to use your list.', 'https://'); if (u) step = { type: 'open', value: u.trim() }; }
  if (v === 'wait') { const s = await ask('Wait', 'How many seconds?', '1'); if (s) step = { type: 'wait', value: +s || 1 }; }
  if (v === 'downloadAll') { const k = await ask('Download everything on the page', 'Which kind? all, video, audio, image, document, archive, app', 'all'); if (k) step = { type: 'downloadAll', value: k.trim().toLowerCase() }; }
  if (v === 'loopStart') { const n = await ask('Start loop', 'How many times? Leave 0 to repeat until there is nothing left to tap.', '0'); if (n != null) step = { type: 'loopStart', value: +n || 0 }; }
  if (v === 'loopEnd') step = { type: 'loopEnd' };
  if (v === 'scrollAll') step = { type: 'scrollAll' };
  if (v === 'back') step = { type: 'back' };
  if (v.startsWith('pick')) {
    const kind = v === 'pickType' ? 'TYPE' : 'CLICK';
    const p = await pickOnPage(kind);
    if (v === 'pickType') { const val = await ask('Fill a box', 'What should Halo type? Use {{column}} for your list.', ''); if (val != null) step = { type: 'type', sig: p.sig, value: val }; }
    else step = { type: v === 'pickClickAll' ? 'clickAll' : v === 'pickWaitFor' ? 'waitFor' : 'click', sig: p.sig };
  }
  if (step) { step.id = uid(); cur.steps.push(step); refresh(); saveCur(); }
};

$('#steps').onclick = async (e) => {
  const b = e.target.closest('button[data-a]');
  if (!b) return;
  const i = +b.closest('li').dataset.i, s = cur.steps[i], a = b.dataset.a;
  if (a === 'every') s.type = s.type === 'clickAll' ? 'click' : 'clickAll';
  if (a === 'opt') s.optional = !s.optional;
  if (a === 'del') cur.steps.splice(i, 1);
  if (a === 'up' && i > 0) [cur.steps[i - 1], cur.steps[i]] = [cur.steps[i], cur.steps[i - 1]];
  if (a === 'down' && i < cur.steps.length - 1) [cur.steps[i + 1], cur.steps[i]] = [cur.steps[i], cur.steps[i + 1]];
  if (a === 'edit') {
    const labels = { open: 'Address to open', type: 'Text to type', select: 'Option to choose', wait: 'Seconds to wait', loopStart: 'Times to repeat (0 = until none left)', downloadAll: 'Kind (all, video, audio, image, document, archive, app)' };
    const v = await ask(describe(s)[0], (labels[s.type] || '') + '. Use {{column}} for your list.', s.value);
    if (v != null) s.value = ['wait', 'loopStart'].includes(s.type) ? +v || 0 : v;
  }
  if (a === 'show') {
    const t = await pickTarget();
    const r = await tabCmd(t.id, { op: 'preview', sig: s.sig, many: s.type === 'clickAll' ? 'buttons' : '' }).catch(() => null);
    await focusTab(t.id);
    if (r && r.ok) { const d = JSON.parse(r.data || '{}'); b.title = d.count + ' found on this page'; }
  }
  refresh(); saveCur();
};

// ---------- Lists ----------
function parseTable(text) {
  const lines = text.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  if (!lines.length) return { cols: [], rows: [] };
  if (lines.every((l) => /^https?:\/\/\S+$/i.test(l))) return { cols: ['link'], rows: lines.map((l) => ({ link: l })) };
  const sep = lines[0].includes('\t') ? '\t' : ',';
  const split = (l) => {
    if (sep === '\t') return l.split('\t');
    const out = []; let cell = '', q = false;
    for (let i = 0; i < l.length; i++) {
      const c = l[i];
      if (q) { if (c === '"' && l[i + 1] === '"') { cell += '"'; i++; } else if (c === '"') q = false; else cell += c; }
      else if (c === '"') q = true; else if (c === sep) { out.push(cell); cell = ''; } else cell += c;
    }
    out.push(cell);
    return out;
  };
  const cols = split(lines[0]).map((c, i) => c.trim() || 'column ' + (i + 1));
  const rows = lines.slice(1).map((l) => { const v = split(l), r = {}; cols.forEach((c, i) => (r[c] = (v[i] || '').trim())); return r; });
  return { cols, rows };
}
function fill(v, row) {
  return String(v == null ? '' : v).replace(/\{\{\s*([^}]+?)\s*\}\}/g, (m, k) => {
    const key = Object.keys(row).find((c) => c.toLowerCase() === k.toLowerCase());
    return key ? row[key] : m;
  });
}

// ---------- Running ----------
function log(line) {
  const t = new Date().toLocaleTimeString();
  const el = $('#log');
  el.textContent += `[${t}] ${line}\n`;
  el.scrollTop = el.scrollHeight;
}
function status(step, nums, frac) {
  $('#runStep').textContent = step;
  if (nums != null) $('#runNums').textContent = nums;
  if (frac != null) $('#runProg').style.width = Math.round(frac * 100) + '%';
}
function mark(i, cls) {
  document.querySelectorAll('#steps li').forEach((li) => li.classList.remove('run'));
  const li = document.querySelector(`#steps li[data-i="${i}"]`);
  if (li) li.classList.add(cls);
}

async function ensureReady(tabId) {
  for (let i = 0; i < 60; i++) {
    try {
      const r = await chrome.tabs.sendMessage(tabId, { type: 'ping' });
      if (r && r.ok) return true;
    } catch (e) {
      const t = await chrome.tabs.get(tabId).catch(() => null);
      if (t && t.status === 'complete' && /^https?:/.test(t.url)) {
        try { await chrome.scripting.executeScript({ target: { tabId }, files: ['lib/finder.js', 'lib/quality.js', 'lib/deep.js', 'content.js', 'lib/flow.js'] }); } catch (x) {}
      }
    }
    await sleep(500);
  }
  return false;
}
async function waitLoad(tabId, ms = 45000) {
  const start = Date.now();
  await sleep(400);
  while (Date.now() - start < ms) {
    const t = await chrome.tabs.get(tabId);
    if (t.status === 'complete') break;
    await sleep(300);
  }
  await ensureReady(tabId);
}
async function tabCmd(tabId, cmd) {
  await ensureReady(tabId);
  return chrome.tabs.sendMessage(tabId, { type: 'flow', cmd });
}
// After a tap: give the page a moment, and if it started loading a new page, wait for it.
async function settle(tabId) {
  await sleep(700);
  const t = await chrome.tabs.get(tabId);
  if (t.status === 'loading') await waitLoad(tabId);
}

class Stop extends Error {}
class NoneLeft extends Error {}

async function runStep(s, row, ctx) {
  const tab = ctx.tab;
  const wait = s.optional ? 4000 : 20000;
  switch (s.type) {
    case 'open': {
      let url = fill(s.value, row);
      if (ctx.rowLink && !ctx.openedRowLink && !/\{\{/.test(s.value)) { url = ctx.rowLink; ctx.openedRowLink = true; }
      log('open ' + url);
      await chrome.tabs.update(tab, { url });
      await waitLoad(tab);
      return;
    }
    case 'click': {
      if (ctx.loops.length) {
        // Inside a loop: tap the next matching one each round.
        const L = ctx.loops[ctx.loops.length - 1];
        L.done[s.id] = L.done[s.id] || [];
        const r = await tabCmd(tab, { op: 'clickNext', sig: s.sig, done: L.done[s.id], wait });
        if (!r.ok) { if (L.first || s.optional) { log('nothing left to tap: ' + what(s.sig)); throw new NoneLeft(); } throw new NoneLeft(); }
        L.done[s.id].push(r.data);
        log('tapped ' + what(s.sig) + ' (' + L.done[s.id].length + ')');
      } else {
        const r = await tabCmd(tab, { op: 'click', sig: s.sig, wait });
        if (!r.ok) { if (s.optional) { log('skipped (not on page): ' + what(s.sig)); return; } throw new Error('Couldn’t find “' + what(s.sig) + '” on the page'); }
        log('tapped ' + what(s.sig));
      }
      await settle(tab);
      return;
    }
    case 'clickAll': {
      // Tap every matching button, keep watching for ones that appear later, and stop
      // only when none are left and the site has stopped working.
      const done = [];
      const listUrl = (await chrome.tabs.get(tab)).url;
      let first = true;
      while (!ctx.stop.stop) {
        const r = await tabCmd(tab, { op: 'clickNext', sig: s.sig, done, wait: first ? wait : 5000 });
        if (r.ok) {
          first = false;
          done.push(r.data);
          status('Tapping ' + done.length + ' · ' + what(s.sig));
          log('tap ' + done.length + ' → ' + r.data);
          await sleep(900);
          const t = await chrome.tabs.get(tab);
          if (t.url !== listUrl) { log('page changed — going back'); await chrome.tabs.goBack(tab).catch(() => {}); await waitLoad(tab); }
          continue;
        }
        if (first) { if (s.optional) return; throw new Error('None of “' + what(s.sig) + '” on the page'); }
        // None ready right now. Is the site still working (queues, spinners) or will more appear?
        let more = false;
        const started = Date.now();
        while (!ctx.stop.stop && Date.now() - started < 10 * 60000) {
          const h = await tabCmd(tab, { op: 'hasNext', sig: s.sig, done });
          if (h.ok && h.data === '1') { more = true; break; }
          const b = await tabCmd(tab, { op: 'busy' });
          const busy = b.ok && JSON.parse(b.data || '{}');
          if (!busy || !busy.busy) {
            if (Date.now() - started > 6000) break;
          } else status('Waiting for the site: ' + busy.reasons.join(', '));
          await sleep(1500);
        }
        if (!more) break;
      }
      log('tapped ' + done.length + ' × ' + what(s.sig));
      return;
    }
    case 'type': {
      const r = await tabCmd(tab, { op: 'type', sig: s.sig, value: fill(s.value, row), wait });
      if (!r.ok && !s.optional) throw new Error('Couldn’t find the box “' + what(s.sig) + '”');
      log('typed into ' + what(s.sig));
      return;
    }
    case 'select': {
      const r = await tabCmd(tab, { op: 'select', sig: s.sig, value: fill(s.value, row), wait });
      if (!r.ok && !s.optional) throw new Error('Couldn’t choose “' + s.value + '”');
      return;
    }
    case 'wait':
      await sleep((+s.value || 1) * 1000);
      return;
    case 'waitFor': {
      const r = await tabCmd(tab, { op: 'waitFor', sig: s.sig, wait: 90000 });
      if (!r.ok && !s.optional) throw new Error('“' + what(s.sig) + '” never appeared');
      return;
    }
    case 'downloadAll': {
      const res = await chrome.tabs.sendMessage(tab, { type: 'collect' });
      const kind = (s.value || 'all').replace(/s$/, '');
      const list = (res.items || []).filter((it) => kind === 'all' || it.kind === kind);
      // Uses the quality chosen in the Halo popup (biggest copy by default).
      const { quality = 'best' } = await chrome.storage.local.get('quality');
      if (quality !== 'shown' && list.some((it) => it.page)) {
        status('Opening photo pages to find full-size pictures…');
        await HaloQuality.verify(list);
        await HaloDeep.upgradeAll(list, (url) => chrome.runtime.sendMessage({ type: 'fetchPage', url }), (url) => chrome.runtime.sendMessage({ type: 'renderPage', url }));
      }
      const batch = list.map((it) => {
        const c = it.candidates && it.candidates.length ? it.candidates : [it.url];
        const url = quality === 'shown' && it.shown ? it.shown : it.bestUrl || c[0];
        return { url, name: it.candidates ? HaloFinder.nameFrom(url) : it.name, referrer: res.url, fallbacks: c.filter((u) => u !== url) };
      });
      await chrome.runtime.sendMessage({ type: 'queue', items: batch, label: cur.name });
      ctx.downloads += list.length;
      log('downloading ' + list.length + ' files');
      return;
    }
    case 'scrollAll': {
      const r = await chrome.tabs.sendMessage(tab, { type: 'scrollAll' }).catch(() => null);
      log('scrolled to the end · ' + (r ? r.items.length : 0) + ' files on the page');
      return;
    }
    case 'back':
      await chrome.tabs.goBack(tab).catch(() => {});
      await waitLoad(tab);
      return;
  }
}

async function runSteps(steps, row, ctx) {
  for (let i = 0; i < steps.length; i++) {
    if (ctx.stop.stop) throw new Stop();
    const s = steps[i];
    mark(cur.steps.indexOf(s), 'run');
    status(describe(s).join(' '));
    if (s.type === 'loopStart') {
      // Find the matching "Repeat loop".
      let depth = 0, end = steps.length;
      for (let j = i + 1; j < steps.length; j++) {
        if (steps[j].type === 'loopStart') depth++;
        if (steps[j].type === 'loopEnd') { if (!depth) { end = j; break; } depth--; }
      }
      const body = steps.slice(i + 1, end);
      const L = { done: {}, first: true, url: (await chrome.tabs.get(ctx.tab)).url };
      ctx.loops.push(L);
      let n = 0;
      try {
        while (!ctx.stop.stop && (!+s.value || n < +s.value)) {
          n++;
          status('Loop round ' + n);
          try { await runSteps(body, row, ctx); } catch (e) { if (e instanceof NoneLeft) break; throw e; }
          L.first = false;
          // Back to where the loop started for the next round.
          const now = (await chrome.tabs.get(ctx.tab)).url;
          if (now !== L.url) {
            await chrome.tabs.goBack(ctx.tab).catch(() => {}); await waitLoad(ctx.tab);
            if ((await chrome.tabs.get(ctx.tab)).url !== L.url) { await chrome.tabs.update(ctx.tab, { url: L.url }); await waitLoad(ctx.tab); }
          }
        }
      } finally { ctx.loops.pop(); }
      log('loop finished after ' + n + ' round' + (n === 1 ? '' : 's'));
      i = end;
      continue;
    }
    if (s.type === 'loopEnd') continue;
    await runStep(s, row, ctx);
  }
}

async function startRun() {
  saveCur();
  if (running) return;
  if (!cur.steps.length) { alert('Add some steps first — record a flow or use “Add a step”.'); return; }
  const table = parseTable($('#table').value);
  const rows = table.rows.length ? table.rows : [{}];
  const linkCol = table.cols.find((c) => rows.every((r) => /^https?:\/\//i.test(r[c] || '')));
  const t = await pickTarget();
  targetTab = t.id;
  showTarget();
  running = { stop: false };
  $('#runbox').hidden = false; $('#log').textContent = ''; $('#run').disabled = true;
  log('Running “' + cur.name + '” · ' + rows.length + ' row' + (rows.length === 1 ? '' : 's'));
  // Pop-ups the site opens for downloads: let them work, then tidy them away.
  const popups = [];
  const onTab = (nt) => { if (nt.openerTabId === targetTab) { popups.push(nt.id); setTimeout(() => chrome.tabs.remove(nt.id).catch(() => {}), 15000); chrome.tabs.update(targetTab, { active: true }).catch(() => {}); } };
  chrome.tabs.onCreated.addListener(onTab);
  const before = new Set((await chrome.downloads.search({ startedAfter: new Date(Date.now() - 1000).toISOString() })).map((d) => d.id));
  const startedAt = new Date().toISOString();
  let ok = 0, failed = 0;
  // Keep the tab visible so the site doesn't slow down.
  await chrome.tabs.update(targetTab, { active: true });
  try {
    for (let r = 0; r < rows.length; r++) {
      if (running.stop) break;
      status('Starting', `Row ${r + 1} of ${rows.length}`, r / rows.length);
      const ctx = { tab: targetTab, loops: [], stop: running, downloads: 0, rowLink: linkCol ? rows[r][linkCol] : null, openedRowLink: false };
      if (ctx.rowLink && cur.steps[0].type !== 'open') { await chrome.tabs.update(targetTab, { url: ctx.rowLink }); await waitLoad(targetTab); ctx.openedRowLink = true; }
      try {
        log('— row ' + (r + 1) + (ctx.rowLink ? ' · ' + ctx.rowLink : ''));
        await runSteps(cur.steps, rows[r], ctx);
        ok++;
      } catch (e) {
        if (e instanceof Stop) break;
        failed++;
        log('ROW ' + (r + 1) + ' FAILED: ' + e.message);
        if (!cur.keepGoing) break;
      }
    }
    // Wait for downloads this run started.
    for (let i = 0; i < 1800 && !running.stop; i++) {
      const js = await chrome.runtime.sendMessage({ type: 'jobState' }).catch(() => null);
      const waiting = js && js.job && !js.job.finished ? js.queued + (js.job.preparing || 0) : 0;
      const active = (await chrome.downloads.search({ state: 'in_progress', startedAfter: startedAt })).length + waiting;
      if (!active) break;
      status('Waiting for ' + active + ' download' + (active === 1 ? '' : 's') + ' to finish');
      await sleep(1000);
    }
  } finally {
    chrome.tabs.onCreated.removeListener(onTab);
    const dls = await chrome.downloads.search({ startedAfter: startedAt });
    const bad = dls.filter((d) => d.state === 'interrupted');
    bad.forEach((d) => log('DOWNLOAD FAILED ' + (d.filename || d.url).split(/[\\/]/).pop() + ' — ' + d.error));
    const summary = (running.stop ? 'Stopped' : 'Finished') + ` · ${ok} row${ok === 1 ? '' : 's'} done, ${failed} failed · ${dls.length} downloads${bad.length ? ', ' + bad.length + ' failed' : ''}`;
    log(summary);
    status(summary, '', 1);
    mark(-1, 'run');
    running = null;
    $('#run').disabled = false;
    chrome.notifications.create({ type: 'basic', iconUrl: 'icons/128.png', title: 'Halo Automate', message: '“' + cur.name + '” ' + summary.toLowerCase() });
  }
}
$('#run').onclick = startRun;
$('#stop').onclick = () => { if (running) { running.stop = true; status('Stopping…'); } };
$('#copyLog').onclick = async () => {
  const steps = cur.steps.map((s, i) => `${i + 1}. ${describe(s).join(' ')}${s.optional ? ' (optional)' : ''}`).join('\n');
  await navigator.clipboard.writeText(`Halo Automate report\nFlow: ${cur.name}\n\nSTEPS\n${steps}\n\nLOG\n${$('#log').textContent}`);
  $('#copyLog').textContent = 'Copied';
  setTimeout(() => ($('#copyLog').textContent = 'Copy report'), 1500);
};

(async () => {
  await loadFlows();
  if (targetTab) showTarget();
  const { recTab } = await chrome.storage.session.get('recTab');
  if (recTab) { $('#home').hidden = true; $('#recording').hidden = false; const { recSteps = [] } = await chrome.storage.session.get('recSteps'); renderRec(recSteps); }
  else showHome();
})();
