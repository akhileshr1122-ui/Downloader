// Halo Downloader for Chrome — background worker.
// Saves downloads into "Halo Downloader/<site>/", checks every finished download, keeps the
// pop-up shield and ad blocking set up, and relays messages between pages and Halo's screens.
importScripts('lib/scanner.js');

const DEFAULTS = { buttons: true, buttonsOff: [], shield: true, popupsOk: [], checkDownloads: true };

async function settings() {
  return chrome.storage.local.get(DEFAULTS);
}

function sanitize(name) {
  name = (name || '').replace(/[\u0000-\u001f\u007f"*/:<>?\\|]+/g, '_').replace(/^[.\s]+|[.\s]+$/g, '').slice(0, 150);
  return name || 'download';
}
function siteOf(url) {
  try { return new URL(url).hostname.replace(/^www\./, ''); } catch (e) { return 'web'; }
}
function nameFromUrl(u) {
  try {
    const url = new URL(u);
    const q = url.searchParams.get('filename') || url.searchParams.get('file');
    if (q && /\.[a-z0-9]{2,5}$/i.test(q)) return q;
    return decodeURIComponent(url.pathname.split('/').pop() || '');
  } catch (e) { return ''; }
}

// ---------- Downloads ----------
// If a bigger copy of a picture doesn't exist after all, try the next address.
const fallbacks = new Map();
chrome.downloads.onChanged.addListener((d) => {
  if (!d.state || d.state.current !== 'interrupted' || !fallbacks.has(d.id)) return;
  const f = fallbacks.get(d.id);
  fallbacks.delete(d.id);
  const err = (d.error && d.error.current) || '';
  if (!/^(SERVER_|NETWORK_)/.test(err) || !f.rest.length) return;
  chrome.downloads.erase({ id: d.id }).catch(() => {});
  download(f.rest[0], f.name, f.referrer, f.rest.slice(1));
});

async function download(url, name, referrer, rest) {
  const folder = 'Halo Downloader/' + sanitize(siteOf(referrer || url));
  const file = sanitize(name || nameFromUrl(url));
  try {
    const id = await chrome.downloads.download({
      url,
      filename: file && file !== 'download' ? folder + '/' + file : undefined,
      conflictAction: 'uniquify',
      saveAs: false,
    });
    if (rest && rest.length) fallbacks.set(id, { rest, name, referrer });
    const { mine = [] } = await chrome.storage.local.get('mine');
    mine.unshift(id);
    await chrome.storage.local.set({ mine: mine.slice(0, 500) });
    return { ok: true, id };
  } catch (e) {
    // Some sites refuse a folder in the name; fall back to Chrome's own choice.
    try {
      const id = await chrome.downloads.download({ url, conflictAction: 'uniquify' });
      return { ok: true, id };
    } catch (e2) {
      return { ok: false, error: String(e2.message || e2) };
    }
  }
}

// Every finished download (Halo's or any other) gets its name and type checked.
chrome.downloads.onChanged.addListener(async (d) => {
  if (!d.state || d.state.current !== 'complete') return;
  const s = await settings();
  if (!s.checkDownloads) return;
  const [item] = await chrome.downloads.search({ id: d.id });
  if (!item) return;
  const r = self.HaloScanner.checkName(item.filename, item.mime);
  if (r.verdict === 'clean') return;
  const { warnings = {} } = await chrome.storage.local.get('warnings');
  warnings[d.id] = { verdict: r.verdict, findings: r.findings, name: item.filename.split(/[\\/]/).pop(), url: item.finalUrl || item.url, at: Date.now() };
  await chrome.storage.local.set({ warnings });
  chrome.notifications.create('halo-' + d.id, {
    type: 'basic',
    iconUrl: 'icons/128.png',
    title: r.verdict === 'dangerous' ? 'Harmful download: ' + warnings[d.id].name : 'Check this download: ' + warnings[d.id].name,
    message: r.findings[0].text,
    priority: 2,
    buttons: [{ title: 'Delete it' }, { title: 'Keep it' }],
  });
  chrome.action.setBadgeBackgroundColor({ color: '#FF3B30' });
  chrome.action.setBadgeText({ text: '!' });
});

chrome.notifications.onButtonClicked.addListener(async (nid, btn) => {
  if (!nid.startsWith('halo-')) return;
  const id = +nid.slice(5);
  if (btn === 0) {
    try { await chrome.downloads.removeFile(id); } catch (e) {}
    try { await chrome.downloads.erase({ id }); } catch (e) {}
  }
  const { warnings = {} } = await chrome.storage.local.get('warnings');
  delete warnings[id];
  await chrome.storage.local.set({ warnings });
  chrome.notifications.clear(nid);
});

// ---------- Pop-up shield and ad blocking ----------
async function applyShield() {
  const s = await settings();
  try { await chrome.scripting.unregisterContentScripts({ ids: ['halo-shield'] }); } catch (e) {}
  if (s.shield) {
    const exclude = [];
    s.popupsOk.forEach((h) => exclude.push('*://' + h + '/*', '*://*.' + h + '/*'));
    await chrome.scripting.registerContentScripts([{
      id: 'halo-shield',
      js: ['shield.js'],
      matches: ['http://*/*', 'https://*/*'],
      excludeMatches: exclude,
      runAt: 'document_start',
      world: 'MAIN',
      allFrames: false,
    }]);
  }
  await chrome.declarativeNetRequest.updateEnabledRulesets(
    s.shield ? { enableRulesetIds: ['ads'] } : { disableRulesetIds: ['ads'] },
  );
}
chrome.runtime.onInstalled.addListener(() => {
  applyShield();
  chrome.contextMenus.removeAll(() => {
    chrome.contextMenus.create({ id: 'halo-link', title: 'Download with Halo', contexts: ['link', 'image', 'video', 'audio'] });
    chrome.contextMenus.create({ id: 'halo-page', title: 'Find all files on this page', contexts: ['page'] });
  });
});
chrome.runtime.onStartup.addListener(applyShield);
// Also whenever the worker wakes up, in case Chrome dropped the registration.
chrome.scripting.getRegisteredContentScripts({ ids: ['halo-shield'] }).then((r) => { if (!r.length) applyShield(); }).catch(applyShield);
chrome.storage.onChanged.addListener((c, area) => {
  if (area === 'local' && (c.shield || c.popupsOk)) applyShield();
});

chrome.contextMenus.onClicked.addListener((info, tab) => {
  if (info.menuItemId === 'halo-link') download(info.srcUrl || info.linkUrl, '', info.pageUrl);
  if (info.menuItemId === 'halo-page') openList(tab);
});

async function openList(tab) {
  try { await chrome.action.openPopup(); return; } catch (e) {}
  chrome.windows.create({ url: 'popup.html?tab=' + (tab ? tab.id : ''), type: 'popup', width: 440, height: 680 });
}

// Opens a page in a background tab (for sites that build pages with scripts), lists its files, closes it.
let renderSlots = 2;
async function renderPage(url) {
  while (renderSlots <= 0) await new Promise((r) => setTimeout(r, 300));
  renderSlots--;
  let t;
  try {
    t = await chrome.tabs.create({ url, active: false });
    for (let i = 0; i < 100; i++) {
      await new Promise((r) => setTimeout(r, 300));
      const cur = await chrome.tabs.get(t.id);
      if (cur.status === 'complete') break;
    }
    await new Promise((r) => setTimeout(r, 1500));
    let res = null;
    for (let i = 0; i < 6 && !res; i++) {
      try { res = await chrome.tabs.sendMessage(t.id, { type: 'collect' }); } catch (e) { await new Promise((r) => setTimeout(r, 500)); }
    }
    return res;
  } catch (e) {
    return null;
  } finally {
    renderSlots++;
    if (t) chrome.tabs.remove(t.id).catch(() => {});
  }
}

// ---------- Messages ----------
chrome.runtime.onMessage.addListener((msg, sender, reply) => {
  const tab = sender.tab;
  (async () => {
    switch (msg.type) {
      case 'download':
        return download(msg.url, msg.name, msg.referrer, msg.fallbacks || []);
      case 'count':
        if (tab) {
          const { warnings = {} } = await chrome.storage.local.get('warnings');
          if (!Object.keys(warnings).length) {
            chrome.action.setBadgeBackgroundColor({ color: '#007AFF', tabId: tab.id });
            chrome.action.setBadgeText({ text: msg.count ? String(msg.count > 999 ? '999+' : msg.count) : '', tabId: tab.id });
          }
        }
        return { ok: true };
      case 'openList':
        return openList(tab);
      case 'fetchPage': {
        try {
          const res = await fetch(msg.url, { credentials: 'include', redirect: 'follow' });
          const type = res.headers.get('content-type') || '';
          if (!/html|xml|text\/plain/i.test(type)) return { error: 'That link is a file, not a page', file: true, url: res.url, type };
          const html = (await res.text()).slice(0, 6e6);
          return { html, url: res.url, status: res.status };
        } catch (e) {
          return { error: 'Couldn’t open that page (' + (e.message || e) + ')' };
        }
      }
      case 'probe': {
        // Is this link really a file? (asks the server without downloading it)
        try {
          const res = await fetch(msg.url, { method: 'HEAD', credentials: 'include', redirect: 'follow' });
          const type = res.headers.get('content-type') || '';
          const disp = res.headers.get('content-disposition') || '';
          const size = +res.headers.get('content-length') || 0;
          const m = /filename\*?=(?:UTF-8'')?"?([^";]+)/i.exec(disp);
          const isFile = /attachment/i.test(disp) || (type && !/text\/html|xhtml/i.test(type));
          return { isFile, type, size, name: m ? decodeURIComponent(m[1]) : '', url: res.url };
        } catch (e) {
          return { isFile: false };
        }
      }
      case 'renderPage':
        return renderPage(msg.url);
      case 'hello': {
        const { recTab } = await chrome.storage.session.get('recTab');
        return { recording: !!tab && recTab === tab.id };
      }
      case 'recorded': {
        const { recTab, recSteps = [] } = await chrome.storage.session.get(['recTab', 'recSteps']);
        if (!tab || tab.id !== recTab) return { ok: false };
        recSteps.push(msg.step);
        await chrome.storage.session.set({ recSteps });
        return { ok: true };
      }
      case 'picked':
        await chrome.storage.session.set({ lastPick: { ...msg.pick, at: Date.now(), tab: tab && tab.id } });
        return { ok: true };
    }
  })().then(reply, (e) => reply({ error: String(e) }));
  return true;
});

// Pages that open while recording: remember them as "Open" steps only when you typed the address.
chrome.webNavigation && chrome.webNavigation.onCommitted.addListener(async (d) => {
  if (d.frameId !== 0) return;
  const { recTab, recSteps = [] } = await chrome.storage.session.get(['recTab', 'recSteps']);
  if (d.tabId !== recTab) return;
  if (d.transitionType === 'typed' || d.transitionType === 'auto_bookmark' || d.transitionType === 'generated') {
    recSteps.push({ kind: 'open', url: d.url });
    await chrome.storage.session.set({ recSteps });
  }
});
