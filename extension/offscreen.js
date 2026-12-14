// Hidden page that finds full-size pictures for a big batch, so the work carries on after the
// popup closes. Each picture is queued for download as soon as its full size is known.
const fetchHtml = (url) => chrome.runtime.sendMessage({ type: 'fetchPage', url });
const renderPage = (url) => chrome.runtime.sendMessage({ type: 'renderPage', url });

function prepared(it, referrer) {
  const c = it.candidates && it.candidates.length ? it.candidates : [it.url];
  const url = it.bestUrl || c[0];
  chrome.runtime.sendMessage({
    type: 'prepared',
    item: { url, name: HaloFinder.nameFrom(url), referrer, fallbacks: c.filter((u) => u !== url) },
  });
}

chrome.runtime.onMessage.addListener((msg) => {
  if (msg.target !== 'offscreen' || msg.type !== 'deep') return;
  const items = msg.items;
  const sent = new Set();
  const send = (it) => { if (!sent.has(it)) { sent.add(it); prepared(it, msg.referrer); } };
  (async () => {
    // Real sizes first (a picture may already be full size without opening its page)…
    await HaloQuality.verify(items);
    // …then photo pages for the rest. Every picture is queued exactly once.
    await HaloDeep.upgradeAll(items, fetchHtml, renderPage, send);
    items.forEach(send);
  })().catch(() => items.forEach(send));
});
