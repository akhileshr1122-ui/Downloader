// Adds Halo download buttons to the page: on videos, audio, large images and file links.
// __BRIDGE__ and __TOKEN__ are filled in by the app for every page.
(function () {
  if (window.__haloDl) return;
  window.__haloDl = true;
  var B = window.__BRIDGE__;
  var T = '__TOKEN__';
  if (!B) return;

  var EXT = /\.(mp4|m4v|mkv|webm|mov|avi|wmv|flv|3gp|mpg|mpeg|mp3|m4a|aac|wav|flac|ogg|opus|wma|pdf|docx?|xlsx?|pptx?|odt|ods|odp|rtf|txt|csv|epub|mobi|azw3|cbz|cbr|zip|rar|7z|tar|gz|tgz|bz2|xz|iso|apk|apks|xapk|exe|msi|dmg|pkg|deb|jpe?g|png|gif|webp|bmp|svg|tiff?|heic|avif|torrent|srt)(\?|#|$)/i;

  var css = document.createElement('style');
  css.textContent =
    '.halo-dl{all:initial;box-sizing:border-box;display:inline-flex;align-items:center;justify-content:center;gap:4px;' +
    'font:600 12px/1 -apple-system,Roboto,"Segoe UI",sans-serif;color:#fff !important;background:#007AFF !important;' +
    'border-radius:14px;padding:6px 10px;margin:0 4px;box-shadow:0 2px 8px rgba(0,0,0,.28);cursor:pointer;' +
    'z-index:2147483647;pointer-events:auto;vertical-align:middle;white-space:nowrap;-webkit-tap-highlight-color:transparent}' +
    '.halo-dl:active{opacity:.75}' +
    '.halo-dl-layer{position:absolute;left:0;top:0;width:0;height:0;overflow:visible;z-index:2147483647;pointer-events:none}' +
    '.halo-dl.halo-float{position:absolute;margin:0}';
  (document.head || document.documentElement).appendChild(css);

  var layer = document.createElement('div');
  layer.className = 'halo-dl-layer';
  document.documentElement.appendChild(layer);

  var floats = [];
  var seen = new WeakSet();
  var urls = {};
  var count = 0;

  function abs(u) {
    try { return new URL(u, location.href).href; } catch (e) { return null; }
  }
  function nameFrom(u) {
    try {
      var p = new URL(u).pathname;
      return decodeURIComponent(p.substring(p.lastIndexOf('/') + 1));
    } catch (e) { return ''; }
  }
  function track(u) {
    if (u && !urls[u]) { urls[u] = 1; count++; }
  }
  function dl(u, name) {
    B.download(T, u, name || nameFrom(u));
  }
  function makeBtn(label, onClick) {
    var b = document.createElement('span');
    b.className = 'halo-dl';
    b.setAttribute('role', 'button');
    b.setAttribute('aria-label', 'Download' + (label ? ' ' + label : ''));
    b.textContent = '⬇' + (label ? ' ' + label : '');
    b.addEventListener('click', function (e) {
      e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
      onClick();
    }, true);
    ['mousedown', 'mouseup', 'touchstart', 'touchend', 'pointerdown', 'pointerup'].forEach(function (t) {
      b.addEventListener(t, function (e) { e.stopPropagation(); }, true);
    });
    return b;
  }
  function mediaSrc(m) {
    var s = m.currentSrc || m.src;
    if (!s) {
      var so = m.querySelector('source[src]');
      if (so) s = so.src;
    }
    return s || '';
  }
  function addFloat(el, label, getUrl) {
    if (seen.has(el)) return;
    seen.add(el);
    var b = makeBtn(label, function () {
      if (/^(video|audio)$/i.test(el.tagName)) record(el, 'halo-media', true);
      var u = getUrl();
      if (!u || /^(blob|data|mediasource):/i.test(u)) B.stream(T);
      else dl(u, '');
    });
    b.classList.add('halo-float');
    layer.appendChild(b);
    floats.push({ el: el, btn: b });
  }

  function scan() {
    var i, list;
    list = document.querySelectorAll('video');
    for (i = 0; i < list.length; i++) (function (v) {
      addFloat(v, 'Video', function () { return abs(mediaSrc(v)); });
      var s = mediaSrc(v);
      track(s && !/^blob:/i.test(s) ? abs(s) : 'video:' + i);
    })(list[i]);

    list = document.querySelectorAll('audio');
    for (i = 0; i < list.length; i++) (function (a) {
      addFloat(a, 'Audio', function () { return abs(mediaSrc(a)); });
      track(abs(mediaSrc(a)) || 'audio:' + i);
    })(list[i]);

    list = document.querySelectorAll('img');
    var n = 0;
    for (i = 0; i < list.length && n < 80; i++) {
      var im = list[i];
      if (seen.has(im)) { n++; continue; }
      var r = im.getBoundingClientRect();
      if (im.naturalWidth >= 300 && r.width >= 140 && r.height >= 100) {
        n++;
        (function (im) {
          addFloat(im, '', function () { return abs(im.currentSrc || im.src); });
          track(abs(im.currentSrc || im.src));
        })(im);
      }
    }

    list = document.querySelectorAll('a[href]');
    for (i = 0; i < list.length; i++) {
      var a = list[i];
      if (seen.has(a)) continue;
      var h = a.href;
      if (!h || !/^https?:/i.test(h)) continue;
      if (EXT.test(h) || a.hasAttribute('download')) {
        seen.add(a);
        track(h);
        (function (a, h) {
          a.insertAdjacentElement('afterend', makeBtn('', function () {
            record(a, 'halo-link', true);
            dl(h, a.getAttribute('download') || '');
          }));
        })(a, h);
      }
    }
    B.found(T, count);
    place();
  }

  var raf = 0;
  function place() {
    if (raf) return;
    raf = requestAnimationFrame(function () {
      raf = 0;
      var sx = window.scrollX, sy = window.scrollY;
      for (var i = floats.length - 1; i >= 0; i--) {
        var f = floats[i];
        if (!f.el.isConnected) { f.btn.remove(); floats.splice(i, 1); continue; }
        var r = f.el.getBoundingClientRect();
        if (r.width < 40 || r.height < 30) { f.btn.style.display = 'none'; continue; }
        f.btn.style.display = 'inline-flex';
        f.btn.style.left = (r.right + sx - f.btn.offsetWidth - 8) + 'px';
        f.btn.style.top = (r.top + sy + 8) + 'px';
      }
    });
  }

  // Tell the app when you tap something that looks like a download control, so a pop-up
  // or redirect it opens is treated as yours, not as an ad.
  var KW = /download|descargar|t[ée]l[ée]charger|herunterladen|baixar|scarica|скачать|下载|下載|ダウンロード|다운로드|indir|pobierz|direct link|get link|get file|mirror/i;
  function looksLikeDownload(el) {
    var cur = el, depth = 0;
    while (cur && cur.nodeType === 1 && depth < 4) {
      var txt = (cur.innerText || cur.value || '').slice(0, 200) + ' ' +
        (cur.getAttribute('title') || '') + ' ' + (cur.getAttribute('aria-label') || '') + ' ' +
        String(cur.className || '') + ' ' + (cur.id || '') + ' ' + (cur.getAttribute('href') || '');
      if (KW.test(txt)) return true;
      cur = cur.parentElement; depth++;
    }
    return false;
  }
  // ---- Learning: remember the real taps you make, so the app can repeat them later ----
  function norm(t) { return (t || '').replace(/\s+/g, ' ').trim().toLowerCase().slice(0, 80); }
  function sig(el) {
    var href = el.getAttribute && el.getAttribute('href');
    return {
      tag: el.tagName.toLowerCase(),
      text: norm(el.innerText || el.value || el.getAttribute('aria-label') || el.title || ''),
      id: /\d{4,}/.test(el.id || '') ? '' : (el.id || ''),
      cls: String(el.className || '').split(/\s+/).filter(function (c) { return c && c.length < 40 && !/\d{4,}/.test(c) && c.indexOf('halo') < 0; }).slice(0, 6).join(' '),
      href: href ? href.split('?')[0].replace(/\d+/g, '#') : '',
      name: el.getAttribute('name') || ''
    };
  }
  function actionable(el) {
    if (!el || !el.closest) return null;
    var a = el.closest('a,button,input[type=button],input[type=submit],[role=button],[onclick],label');
    if (a) return a;
    var cur = el;
    for (var d = 0; cur && d < 3; d++, cur = cur.parentElement) {
      if (getComputedStyle(cur).cursor === 'pointer') return cur;
    }
    return null;
  }
  function record(el, action, dlish) {
    try { B.record(T, JSON.stringify({ url: location.href, sig: sig(el), action: action, dl: !!dlish })); } catch (x) {}
  }
  document.addEventListener('click', function (e) {
    if (!e.isTrusted) return; // ignore clicks made by scripts (including Halo's own auto-clicks)
    var el = actionable(e.target);
    if (!el || (el.classList && el.classList.contains('halo-dl'))) return;
    record(el, 'click', looksLikeDownload(el));
  }, true);

  ['click', 'pointerup', 'touchend'].forEach(function (type) {
    document.addEventListener(type, function (e) {
      try { B.tap(T, !!(e.target && looksLikeDownload(e.target))); } catch (err) {}
    }, true);
  });

  window.addEventListener('scroll', place, { passive: true, capture: true });
  window.addEventListener('resize', place);
  document.addEventListener('loadedmetadata', function () { scan(); }, true);
  var timer = 0;
  new MutationObserver(function () {
    clearTimeout(timer);
    timer = setTimeout(scan, 600);
  }).observe(document.documentElement, { childList: true, subtree: true });

  scan();
  setTimeout(scan, 1500);
})();
