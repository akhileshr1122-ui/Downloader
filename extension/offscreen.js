// Hidden page that finds full-size pictures for a big batch, so the work carries on after the
// popup closes. Each picture is queued for download as soon as its full size is known.
const fetchHtml = (url) => chrome.runtime.sendMessage({ type: 'fetchPage', url });
const renderPage = (url) => chrome.runtime.sendMessage({ type: 'renderPage', url });

chrome.runtime.onMessage.addListener((msg) => {
  if (msg.target !== 'offscreen' || msg.type !== 'deep') return;
  const items = msg.items;
  HaloDeep.upgradeAll(items, fetchHtml, renderPage, (it) => {
    const c = it.candidates && it.candidates.length ? it.candidates : [it.url];
    const url = it.bestUrl || c[0];
    chrome.runtime.sendMessage({
      type: 'prepared',
      item: { url, name: HaloFinder.nameFrom(url), referrer: msg.referrer, fallbacks: c.filter((u) => u !== url) },
    });
  });
});
