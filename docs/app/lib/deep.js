// "Open each photo": when a thumbnail links to its own photo page, look on that page for the
// full-size picture. Used by the popup, the page ⬇ buttons, Automate and the web app.
// Needs HaloFinder and HaloQuality. fetchHtml(url) → Promise<{html, url}|null>;
// renderPage(url) → Promise<{items}|null> (opens the page in a background tab, for sites that
// build the page with scripts).
(function (root) {
  'use strict';
  var F = root.HaloFinder, Q = root.HaloQuality;
  var IMG = /\.(jpe?g|png|gif|webp|bmp|tiff?|heic|avif)(\?|#|$)/i;
  var BIG_WORDS = /\b(download|original|full|high|hd|hi-?res|max|large|largest|view full)\b/i;

  // The photo's id: the longest run of digits, or the file name without size bits.
  function stem(u) {
    var n = (F.nameFrom(u) || '').replace(/\.[a-z0-9]+$/i, '');
    var d = (n.match(/\d{4,}/g) || []).sort(function (a, b) { return b.length - a.length; })[0];
    if (d) return d;
    n = n.replace(/([-_](\d{2,4}x\d{0,4}|x\d{2,4}|thumb(nail)?|small|medium|large|preview|sm|md|lg|t|s|m))+$/i, '');
    return n.length >= 5 ? n.toLowerCase() : '';
  }

  // Addresses on a photo page that might be the big picture, most likely first.
  function fromDoc(doc, base, thumb) {
    var key = thumb ? stem(thumb) : '';
    var out = [], seen = {};
    out.trusted = {};
    function push(u, front, trust) {
      try { u = new URL(u, base).href; } catch (e) { return; }
      if (!/^https?:/.test(u)) return;
      if (trust) out.trusted[u] = 1;
      if (seen[u]) return;
      seen[u] = 1;
      front ? out.unshift(u) : out.push(u);
    }
    // 1. "Download original" style links straight to a picture.
    Array.prototype.forEach.call(doc.querySelectorAll('a[href]'), function (a) {
      var h = a.getAttribute('href');
      if (IMG.test(h) && (a.hasAttribute('download') || BIG_WORDS.test((a.textContent || '') + ' ' + (a.getAttribute('title') || '') + ' ' + (a.className || '')))) push(F.upgrade(new URL(h, base).href), false, true);
    });
    // 2. Pictures on the page, the one matching this photo first, then the biggest declared.
    var imgs = Array.prototype.slice.call(doc.querySelectorAll('img')).map(function (im) {
      var c = F.imageCandidates(im, base);
      var w = +(im.getAttribute('width') || 0) || im.naturalWidth || 0;
      return { c: c, w: w, match: key && c.some(function (u) { return u.toLowerCase().indexOf(key) >= 0; }) };
    }).filter(function (x) { return x.c.length; });
    imgs.sort(function (a, b) { return (b.match - a.match) || (b.w - a.w); });
    imgs.slice(0, 6).forEach(function (x) { x.c.slice(0, 2).forEach(function (u) { push(u); }); });
    // 3. The page's preview picture (often the full photo).
    Array.prototype.forEach.call(doc.querySelectorAll('meta[property="og:image"], meta[property="og:image:url"], meta[property="og:image:secure_url"], meta[name="twitter:image"], meta[name="twitter:image:src"], link[rel="image_src"]'), function (m) {
      var v = m.getAttribute('content') || m.getAttribute('href');
      if (v) { var u = new URL(v, base).href; push(F.upgrade(u), !!(key && u.toLowerCase().indexOf(key) >= 0), true); push(u, false, true); }
    });
    var res = out.slice(0, 10);
    res.trusted = out.trusted;
    return res;
  }

  function aspectOk(d, item) {
    if (!item.shownW || !item.shownH) return true;
    var a = d.w / d.h, b = item.shownW / item.shownH;
    return Math.abs(a - b) / b < 0.2;
  }

  // Measures the candidates and returns the best {url, w, h}, or null. Only pictures that are
  // clearly this photo count: same id in the name, same shape as the thumbnail, or the page's
  // own "download original" / preview picture — never a banner or logo.
  async function choose(cands, item, thumb) {
    var key = thumb ? stem(thumb) : '';
    var trusted = cands.trusted || {};
    var best = null;
    for (var i = 0; i < cands.length && i < 8; i++) {
      var d = await Q.measure(cands[i], 15000);
      if (!d || Math.max(d.w, d.h) < 200) continue;
      var named = key && cands[i].toLowerCase().indexOf(key) >= 0;
      var shaped = aspectOk(d, item);
      if (!named && !shaped && !trusted[cands[i]]) continue;
      var score = d.w * d.h * (named ? 4 : 1) * (shaped ? 2 : 1);
      if (!best || score > best.score) best = { url: cands[i], w: d.w, h: d.h, score: score };
    }
    return best;
  }

  async function resolve(item, fetchHtml, renderPage) {
    if (!item.page) return null;
    var thumb = item.shown || item.url;
    var cands = [];
    try {
      var r = await fetchHtml(item.page);
      if (r && r.html) cands = fromDoc(new DOMParser().parseFromString(r.html, 'text/html'), r.url || item.page, thumb);
    } catch (e) {}
    var best = cands.length ? await choose(cands, item, thumb) : null;
    // Pages built by scripts: open the page for real and look again.
    if (!best && renderPage) {
      var res = await renderPage(item.page);
      if (res && res.items) {
        var list = [];
        res.items.filter(function (x) { return x.kind === 'image'; })
          .sort(function (a, b) { return (b.shownW * b.shownH || 0) - (a.shownW * a.shownH || 0); })
          .slice(0, 6).forEach(function (x) { (x.candidates || [x.url]).slice(0, 2).forEach(function (u) { if (list.indexOf(u) < 0) list.push(u); }); });
        best = await choose(list, item, thumb);
      }
    }
    return best;
  }

  // Runs resolve over many items (a few at a time) and updates each item that got bigger.
  async function upgradeAll(items, fetchHtml, renderPage, onUpdate) {
    // Already have a big copy (e.g. the site's original): no need to open the photo page.
    var queue = items.filter(function (it) {
      if (it.kind !== 'image' || !it.page || it.deepDone) return false;
      if (it.w && (Math.max(it.w, it.h) >= 2000 || (it.shownW && it.w >= it.shownW * 2))) { it.deepDone = true; return false; }
      return true;
    });
    async function worker() {
      while (queue.length) {
        var it = queue.shift();
        var r = await resolve(it, fetchHtml, renderPage).catch(function () { return null; });
        it.deepDone = true;
        if (r && (!it.w || r.w * r.h > it.w * it.h * 1.1)) {
          it.candidates = [r.url].concat((it.candidates || [it.url]).filter(function (u) { return u !== r.url; }));
          it.bestUrl = r.url; it.w = r.w; it.h = r.h; it.fromPage = true; it.checked = true;
          it.name = F.nameFrom(r.url);
        }
        if (onUpdate) onUpdate(it);
      }
    }
    await Promise.all([worker(), worker(), worker(), worker()]);
  }

  root.HaloDeep = { resolve: resolve, upgradeAll: upgradeAll, fromDoc: fromDoc, stem: stem };
})(typeof self !== 'undefined' ? self : this);
