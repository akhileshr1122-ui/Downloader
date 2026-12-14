// Picks which copy of each picture or video to download, and checks the real size of images.
// Modes: "best" = biggest copy that exists, "large" = best but leave out small images,
// "shown" = the copy shown on the page.
(function (root) {
  'use strict';
  var LARGE = 1000; // a "large" picture is at least this wide or tall

  // Loads an image just to read its size (works for pictures on other sites).
  function measure(url, ms) {
    return new Promise(function (resolve) {
      var im = new Image(), done = false;
      var t = setTimeout(function () { if (!done) { done = true; im.src = ''; resolve(null); } }, ms || 12000);
      im.onload = function () { if (done) return; done = true; clearTimeout(t); resolve(im.naturalWidth ? { w: im.naturalWidth, h: im.naturalHeight } : null); };
      im.onerror = function () { if (done) return; done = true; clearTimeout(t); resolve(null); };
      im.referrerPolicy = 'no-referrer-when-downgrade';
      im.src = url;
    });
  }

  // For each image, finds the biggest copy that actually loads. Calls onUpdate as results come in.
  async function verify(items, onUpdate) {
    var queue = items.filter(function (it) { return it.kind === 'image' && !it.checked; });
    async function worker() {
      while (queue.length) {
        var it = queue.shift();
        var cands = it.candidates && it.candidates.length ? it.candidates : [it.url];
        var best = null;
        for (var i = 0; i < cands.length && i < 6; i++) {
          var d = await measure(cands[i]);
          if (d && (!best || d.w * d.h > best.d.w * best.d.h)) best = { u: cands[i], d: d };
          // The first copy that loads and is clearly bigger than what's shown is the one.
          if (best && (!it.shownW || best.d.w >= it.shownW * 1.2 || i === cands.length - 1)) break;
        }
        it.checked = true;
        if (best) { it.bestUrl = best.u; it.w = best.d.w; it.h = best.d.h; }
        else { it.bestUrl = cands[0]; }
        if (root.HaloFinder && it.bestUrl) it.name = root.HaloFinder.nameFrom(it.bestUrl);
        if (onUpdate) onUpdate(it);
      }
    }
    var ws = []; for (var k = 0; k < 6; k++) ws.push(worker());
    await Promise.all(ws);
  }

  // The address to download for an item in a mode, plus addresses to try if it fails.
  function pick(it, mode) {
    var cands = (it.candidates && it.candidates.length ? it.candidates : [it.url]).slice();
    if (mode === 'shown' && it.shown) return { url: it.shown, fallbacks: [] };
    var first = it.bestUrl || cands[0];
    return { url: first, fallbacks: cands.filter(function (u) { return u !== first; }) };
  }

  // Should this item be listed in this mode?
  function keep(it, mode) {
    if (it.kind !== 'image') return true;
    // Icons and spacer images aren't worth listing.
    if (it.checked && it.w && Math.max(it.w, it.h) < 100) return false;
    if (mode !== 'large') return true;
    if (!it.checked) return true;
    return Math.max(it.w || 0, it.h || 0) >= LARGE;
  }

  function sizeText(it, mode) {
    if (it.kind === 'image') {
      if (mode === 'shown') return it.shownW ? it.shownW + ' × ' + it.shownH : '';
      if (!it.checked) return 'checking size…';
      if (!it.w) return '';
      var up = it.fromPage ? ' (from its photo page)' : it.shownW && it.w > it.shownW * 1.2 ? ' (full size)' : '';
      return it.w + ' × ' + it.h + up;
    }
    if (it.kind === 'video' && it.quality) return mode === 'shown' ? 'as shown' : it.quality;
    return '';
  }

  root.HaloQuality = { measure: measure, verify: verify, pick: pick, keep: keep, sizeText: sizeText, LARGE: LARGE };
})(typeof self !== 'undefined' ? self : this);
