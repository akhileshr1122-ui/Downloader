// The Halo popup: every file on the current page, your Halo downloads, and settings.
const $ = (s) => document.querySelector(s);
const ICON = { video: '🎬', audio: '🎵', image: '🖼', document: '📄', archive: '🗜', app: '📦', other: '📎', link: '🔗' };
const LABEL = { video: 'Videos', audio: 'Audio', image: 'Images', document: 'Documents', archive: 'Archives', app: 'Apps', other: 'Other', link: 'Download links' };
const params = new URLSearchParams(location.search);
if (params.get('tab')) document.body.classList.add('window');

let tab = null;
let items = [];
let filter = 'all';
let picked = new Set();
let quality = 'best';
let deepWork = null;
const fetchHtml = (url) => chrome.runtime.sendMessage({ type: 'fetchPage', url });
const renderPage = (url) => chrome.runtime.sendMessage({ type: 'renderPage', url });

function esc(s) { return String(s || '').replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c])); }
function host(u) { try { return new URL(u).hostname.replace(/^www\./, ''); } catch (e) { return ''; } }
function bytes(n) {
  if (!n) return '';
  const u = ['B', 'KB', 'MB', 'GB']; let i = 0;
  while (n >= 1024 && i < 3) { n /= 1024; i++; }
  return (n < 10 && i ? n.toFixed(1) : Math.round(n)) + ' ' + u[i];
}

async function currentTab() {
  if (params.get('tab')) return chrome.tabs.get(+params.get('tab'));
  const [t] = await chrome.tabs.query({ active: true, currentWindow: true });
  return t;
}

function visible() {
  const q = $('#q').value.trim().toLowerCase();
  return items.filter((it) => (filter === 'all' || it.kind === filter) && HaloQuality.keep(it, quality) &&
    (!q || (it.name + ' ' + it.label + ' ' + it.url).toLowerCase().includes(q)));
}

function render() {
  const counts = {};
  items.forEach((it) => { counts[it.kind] = (counts[it.kind] || 0) + 1; });
  const chips = [['all', 'All ' + items.length]].concat(Object.keys(LABEL).filter((k) => counts[k]).map((k) => [k, LABEL[k] + ' ' + counts[k]]));
  $('#chips').innerHTML = items.length ? chips.map(([k, t]) => `<button class="chip ${filter === k ? 'on' : ''}" data-k="${k}">${esc(t)}</button>`).join('') : '';
  const vis = visible();
  $('#list').innerHTML = vis.map((it) => {
    const thumb = it.kind === 'image' ? `<img src="${esc(it.shown || it.url)}" loading="lazy" alt="">` : ICON[it.kind] || '📎';
    const sub = [HaloQuality.sizeText(it, quality) || (LABEL[it.kind] ? LABEL[it.kind].replace(/s$/, '') : ''), bytes(it.size), it.label && it.label !== it.name ? it.label : host(it.url)].filter(Boolean).join(' · ');
    return `<label class="item" title="${esc(it.url)}">
      <input type="checkbox" data-u="${esc(it.url)}" ${picked.has(it.url) ? 'checked' : ''}>
      <span class="ico">${thumb}</span>
      <span class="t"><b>${esc(it.name || it.url)}</b><small>${esc(sub)}</small></span>
      <button class="one" data-one="${esc(it.url)}" title="Download now">⬇</button>
    </label>`;
  }).join('');
  $('#empty').hidden = items.length > 0;
  // Quality applies to every picture and video at once.
  const media = items.filter((it) => it.kind === 'image' || (it.kind === 'video' && it.candidates));
  $('#qrow').hidden = !media.length;
  document.querySelectorAll('#quality button').forEach((b) => b.classList.toggle('on', b.dataset.q === quality));
  const checking = items.filter((it) => it.kind === 'image' && !it.checked).length;
  const opening = items.filter((it) => it.kind === 'image' && it.page && !it.deepDone).length;
  const hidden = items.filter((it) => !HaloQuality.keep(it, quality)).length;
  const bigger = items.filter((it) => it.kind === 'image' && it.w && it.shownW && it.w > it.shownW * 1.2).length;
  $('#qnote').textContent = checking ? `Finding the biggest copy of ${checking} picture${checking === 1 ? '' : 's'}…`
    : opening && quality !== 'shown' ? `Opening ${opening} photo page${opening === 1 ? '' : 's'} to find the full size…`
    : quality === 'large' && hidden ? `${hidden} small picture${hidden === 1 ? '' : 's'} left out (under ${HaloQuality.LARGE}px).`
    : quality !== 'shown' && bigger ? `${bigger} picture${bigger === 1 ? ' is' : 's are'} bigger than shown on the page.` : '';
  $('#all').checked = vis.length > 0 && vis.every((it) => picked.has(it.url));
  const n = items.filter((it) => picked.has(it.url)).length;
  $('#go').disabled = n === 0;
  $('#go').textContent = n ? `Download ${n}` : 'Download';
}

function merge(found) {
  const known = new Set(items.map((i) => i.url));
  found.forEach((f) => { if (!known.has(f.url)) { known.add(f.url); items.push(f); } });
}

async function load() {
  tab = await currentTab();
  if (!tab || !/^(https?|file):/.test(tab.url || '')) {
    $('#ptitle').textContent = 'Open a web page to find its files';
    $('#empty').hidden = false;
    $('.deep').hidden = true;
    return;
  }
  $('#ptitle').textContent = tab.title || tab.url;
  let res;
  try { res = await chrome.tabs.sendMessage(tab.id, { type: 'collect', links: true }); } catch (e) {}
  if (!res) {
    // The page was open before Halo was installed: add Halo to it now.
    try {
      await chrome.scripting.executeScript({ target: { tabId: tab.id }, files: ['lib/finder.js', 'lib/quality.js', 'lib/deep.js', 'content.js', 'lib/flow.js'] });
      res = await chrome.tabs.sendMessage(tab.id, { type: 'collect', links: true });
    } catch (e) {}
  }
  items = res ? res.items : [];
  let pending = 0;
  const later = () => { if (!pending) pending = setTimeout(() => { pending = 0; render(); }, 150); };
  // Check real sizes, then open the photo page behind each thumbnail for the full-size picture.
  deepWork = HaloQuality.verify(items, later)
    .then(() => HaloDeep.upgradeAll(items, fetchHtml, renderPage, later))
    .then(() => { deepWork = null; render(); });
  $('#pcount').textContent = items.length ? `${items.length} file${items.length === 1 ? '' : 's'} on this page` : '';
  render();
}

// ---------- Infinite scroll ----------
// Pages that load more as you scroll: scroll to the end so everything is listed.
let scrollingNow = false;
$('#scroll').onclick = async () => {
  if (scrollingNow) { chrome.tabs.sendMessage(tab.id, { type: 'scrollStop' }); return; }
  scrollingNow = true;
  $('#scroll').textContent = '■ Stop scrolling';
  $('#deepStatus').textContent = 'Scrolling the page to load everything…';
  const res = await chrome.tabs.sendMessage(tab.id, { type: 'scrollAll' }).catch(() => null);
  scrollingNow = false;
  $('#scroll').textContent = '⇣ Scroll to the end';
  if (!res) { $('#deepStatus').textContent = 'Couldn\u2019t scroll this page.'; return; }
  const before = items.length;
  merge(res.items);
  $('#pcount').textContent = `${items.length} files on this page`;
  $('#deepStatus').textContent = `Loaded everything — ${items.length - before} more found.`;
  render();
  // New pictures need their full size found too.
  let pending = 0;
  const later = () => { if (!pending) pending = setTimeout(() => { pending = 0; render(); }, 150); };
  deepWork = HaloQuality.verify(items, later).then(() => HaloDeep.upgradeAll(items, fetchHtml, renderPage, later)).then(() => { deepWork = null; render(); });
};
chrome.runtime.onMessage.addListener((msg, sender) => {
  if (msg.type === 'scrollProgress' && tab && sender.tab && sender.tab.id === tab.id) {
    $('#deepStatus').textContent = `Scrolling… ${msg.count} files so far (${msg.secs}s)`;
  }
});

// ---------- Look deeper ----------
$('#deep').onclick = async () => {
  const btn = $('#deep'); btn.disabled = true;
  const st = $('#deepStatus');
  let res;
  try { res = await chrome.tabs.sendMessage(tab.id, { type: 'collect', deep: true }); } catch (e) {}
  const pages = res ? res.links : [];
  if (!pages.length) { st.textContent = 'No other pages on this site are linked here.'; return; }
  let done = 0;
  const before = items.length;
  await Promise.all(pages.map(async (p) => {
    const r = await chrome.runtime.sendMessage({ type: 'fetchPage', url: p });
    done++;
    st.textContent = `Looking in ${done} of ${pages.length} pages…`;
    if (!r || r.error) return;
    const doc = new DOMParser().parseFromString(r.html, 'text/html');
    merge(HaloFinder.find(doc, r.url).map((x) => ({ ...x, label: x.label || 'From ' + new URL(r.url).pathname })));
    render();
  }));
  st.textContent = `Found ${items.length - before} more in ${pages.length} linked pages.`;
};

$('#probe').onclick = async () => {
  const btn = $('#probe'); btn.disabled = true;
  const st = $('#deepStatus');
  let res;
  try { res = await chrome.tabs.sendMessage(tab.id, { type: 'collect', deep: true }); } catch (e) {}
  // Links that might hide a download (download.php?id=12 and so on), plus ones we haven't sized yet.
  const cands = items.filter((i) => i.kind === 'link' || !i.size).map((i) => i.url).concat(res ? res.links : []).slice(0, 80);
  let done = 0, found = 0;
  const queue = cands.slice();
  async function worker() {
    while (queue.length) {
      const u = queue.shift();
      const r = await chrome.runtime.sendMessage({ type: 'probe', url: u });
      done++;
      st.textContent = `Checked ${done} of ${cands.length} links…`;
      if (!r || !r.isFile) continue;
      const it = items.find((i) => i.url === u);
      const name = r.name || (it && it.name) || HaloFinder.nameFrom(r.url);
      const kind = HaloFinder.kindOf(name, 'other');
      if (it) { it.size = r.size; it.name = name; it.kind = kind; } else { items.push({ url: u, name, kind, size: r.size, label: 'Found by checking links' }); found++; }
      render();
    }
  }
  await Promise.all([worker(), worker(), worker(), worker(), worker(), worker()]);
  st.textContent = `Checked ${cands.length} links${found ? ` · ${found} more files found` : ''}.`;
};

// ---------- Picking and downloading ----------
$('#quality').onclick = (e) => {
  const q = e.target.dataset.q;
  if (!q) return;
  quality = q;
  chrome.storage.local.set({ quality });
  render();
};
chrome.storage.local.get({ quality: 'best' }).then((s) => { quality = s.quality; render(); });
$('#chips').onclick = (e) => { const k = e.target.dataset.k; if (k) { filter = k; render(); } };
$('#q').oninput = render;
$('#list').addEventListener('change', (e) => {
  const u = e.target.dataset.u;
  if (!u) return;
  e.target.checked ? picked.add(u) : picked.delete(u);
  render();
});
$('#list').addEventListener('click', (e) => {
  const u = e.target.dataset.one;
  if (!u) return;
  e.preventDefault();
  const it = items.find((i) => i.url === u);
  const p = it ? HaloQuality.pick(it, quality) : { url: u, fallbacks: [] };
  chrome.runtime.sendMessage({ type: 'download', url: p.url, name: it && it.kind !== 'image' ? it.name : HaloFinder.nameFrom(p.url), referrer: tab.url, fallbacks: p.fallbacks });
  e.target.textContent = '✓';
});
$('#all').onchange = (e) => {
  visible().forEach((it) => (e.target.checked ? picked.add(it.url) : picked.delete(it.url)));
  render();
};
// Download: the whole selection goes to Halo's background, which downloads a few at a time and
// keeps going after this popup closes. Pictures whose full size is on a photo page are finished
// there too.
$('#go').onclick = async () => {
  const list = items.filter((it) => picked.has(it.url) && HaloQuality.keep(it, quality));
  const job = list.map((it) => {
    if (quality !== 'shown' && it.kind === 'image' && it.page && !it.deepDone) {
      return { needsDeep: true, kind: 'image', url: it.url, page: it.page, shown: it.shown, shownW: it.shownW, shownH: it.shownH,
        candidates: it.candidates, bestUrl: it.bestUrl, w: it.w, h: it.h, checked: it.checked };
    }
    const p = HaloQuality.pick(it, quality);
    return { url: p.url, name: it.kind === 'image' || it.candidates ? HaloFinder.nameFrom(p.url) : it.name, fallbacks: p.fallbacks };
  });
  $('#go').disabled = true;
  await chrome.runtime.sendMessage({ type: 'startJob', items: job, referrer: tab.url, label: tab.title });
  picked.clear();
  render();
  showJob();
};

async function showJob() {
  const r = await chrome.runtime.sendMessage({ type: 'jobState' }).catch(() => null);
  const j = r && r.job;
  const box = $('#job');
  if (!j || (j.finished && Date.now() - (j.finishedAt || 0) > 10 * 60000)) { box.hidden = true; return; }
  box.hidden = false;
  const finished = j.done + j.failed;
  box.className = 'job' + (j.finished ? (j.failed ? ' bad' : ' done') : '');
  $('#jobText').textContent = j.finished
    ? (j.failed ? `Downloaded ${j.done} of ${j.total}` : `Downloaded all ${j.total} files`)
    : `Downloading ${finished} of ${j.total}`;
  $('#jobBar').style.width = (j.total ? Math.round((finished / j.total) * 100) : 0) + '%';
  $('#jobSub').textContent = j.finished
    ? (j.failed ? `${j.failed} couldn\u2019t be downloaded: ${j.failedNames.slice(0, 3).join(', ')}${j.failed > 3 ? '…' : ''}` : 'Saved to Downloads/Halo Downloader')
    : [j.preparing ? `finding the full size of ${j.preparing} picture${j.preparing === 1 ? '' : 's'}` : '', `${r.active} downloading now`, r.queued ? `${r.queued} waiting` : '', j.failed ? `${j.failed} failed` : ''].filter(Boolean).join(' · ') + ' — you can close this.';
  $('#jobCancel').hidden = j.finished;
}
$('#jobCancel').onclick = async () => { await chrome.runtime.sendMessage({ type: 'cancelJob' }); showJob(); };
showJob();
setInterval(showJob, 1000);

// ---------- Downloads tab ----------
async function renderFiles() {
  const { mine = [], warnings = {} } = await chrome.storage.local.get(['mine', 'warnings']);
  $('#warns').innerHTML = Object.entries(warnings).map(([id, w]) => `
    <div class="warn ${w.verdict === 'dangerous' ? '' : 'sus'}">
      <span>${w.verdict === 'dangerous' ? '⛔' : '⚠️'}</span>
      <span class="t"><b class="ellipsis">${esc(w.name)}</b><small>${esc(w.findings[0].text)}</small></span>
      <button class="del" data-del="${id}">Delete</button><button data-keep="${id}">Keep</button>
    </div>`).join('');
  $('#warnDot').hidden = !Object.keys(warnings).length;
  const list = mine.length ? await chrome.downloads.search({ orderBy: ['-startTime'], limit: 200 }) : [];
  const mineSet = new Set(mine);
  const rows = list.filter((d) => mineSet.has(d.id)).slice(0, 60);
  $('#dls').innerHTML = rows.map((d) => {
    const name = (d.filename || d.url).split(/[\\/]/).pop();
    const pct = d.totalBytes > 0 ? Math.round((d.bytesReceived / d.totalBytes) * 100) : 0;
    const status = d.state === 'complete' ? (d.exists === false ? 'Deleted' : bytes(d.fileSize || d.totalBytes) || 'Done')
      : d.state === 'interrupted' ? `<span class="status-bad">Failed · ${esc((d.error || '').toLowerCase().replace(/_/g, ' '))}</span>`
      : `${pct}% · ${bytes(d.bytesReceived)} of ${bytes(d.totalBytes) || '?'}`;
    return `<div class="item">
      <span class="ico">${ICON[HaloFinder.kindOf(name, 'other')] || '📎'}</span>
      <span class="t"><b>${esc(name)}</b><small>${status} · ${esc(host(d.finalUrl || d.url))}</small>
      ${d.state === 'in_progress' ? `<div class="prog"><i style="width:${pct}%"></i></div>` : ''}</span>
      ${d.state === 'complete' && d.exists !== false ? `<button class="one" data-show="${d.id}" title="Show in folder">📁</button>` : ''}
      ${d.state === 'interrupted' ? `<button class="one" data-retry="${d.id}" title="Try again">↻</button>` : ''}
    </div>`;
  }).join('');
  $('#dlEmpty').hidden = rows.length > 0;
}
$('#files').addEventListener('click', async (e) => {
  const t = e.target.dataset;
  if (t.show) chrome.downloads.show(+t.show);
  if (t.retry) {
    const [d] = await chrome.downloads.search({ id: +t.retry });
    if (d) chrome.runtime.sendMessage({ type: 'download', url: d.url, name: d.filename.split(/[\\/]/).pop(), referrer: d.referrer });
    setTimeout(renderFiles, 500);
  }
  if (t.del || t.keep) {
    const id = +(t.del || t.keep);
    if (t.del) { try { await chrome.downloads.removeFile(id); } catch (x) {} }
    const { warnings = {} } = await chrome.storage.local.get('warnings');
    delete warnings[id];
    await chrome.storage.local.set({ warnings });
    if (!Object.keys(warnings).length) chrome.action.setBadgeText({ text: '' });
    renderFiles();
  }
});
$('#openCheck').onclick = () => chrome.tabs.create({ url: 'check.html' });
$('#openFolder').onclick = () => chrome.downloads.showDefaultFolder();
// Automate opens in its own small window, so the page it works on stays visible (and full speed).
$('#openAuto').onclick = () => chrome.windows.create({ url: 'automate.html' + (tab ? '?tab=' + tab.id : ''), type: 'popup', width: 560, height: 820 });

document.querySelector('.seg').onclick = (e) => {
  const k = e.target.closest('button') && e.target.closest('button').dataset.tab;
  if (!k) return;
  document.querySelectorAll('.seg button').forEach((b) => b.classList.toggle('on', b.dataset.tab === k));
  $('#page').hidden = k !== 'page';
  $('#files').hidden = k !== 'files';
  if (k === 'files') renderFiles();
};

// ---------- Settings ----------
async function loadSettings() {
  const s = await chrome.storage.local.get({ buttons: true, shield: true, popupsOk: [], checkDownloads: true });
  $('#sButtons').checked = s.buttons;
  $('#sShield').checked = s.shield;
  $('#sCheck').checked = s.checkDownloads;
  const h = tab && host(tab.url);
  if (h && s.shield) {
    $('#siteRow').hidden = false;
    $('#siteName').textContent = h;
    $('#sSiteOk').checked = s.popupsOk.includes(h);
  }
}
$('#sButtons').onchange = async (e) => {
  await chrome.storage.local.set({ buttons: e.target.checked });
  if (tab) chrome.tabs.sendMessage(tab.id, { type: 'settings', settings: { buttons: e.target.checked } }).catch(() => {});
};
$('#sShield').onchange = async (e) => { await chrome.storage.local.set({ shield: e.target.checked }); loadSettings(); };
$('#sCheck').onchange = (e) => chrome.storage.local.set({ checkDownloads: e.target.checked });
$('#sSiteOk').onchange = async (e) => {
  const h = host(tab.url);
  const { popupsOk = [] } = await chrome.storage.local.get('popupsOk');
  const next = e.target.checked ? [...new Set(popupsOk.concat(h))] : popupsOk.filter((x) => x !== h);
  await chrome.storage.local.set({ popupsOk: next });
};

load().then(loadSettings);
chrome.storage.local.get('warnings').then(({ warnings = {} }) => { $('#warnDot').hidden = !Object.keys(warnings).length; });
