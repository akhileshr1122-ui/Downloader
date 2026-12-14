// Halo Downloader for Chrome — runs on every page.
// Adds ⬇ buttons to files, shows "N on this page · Get all", answers the popup and the
// Automate page, records your taps for flows, and talks to the Halo web app.
(function () {
  'use strict';
  if (window.__haloExt) return;
  window.__haloExt = true;

  var F = self.HaloFinder;
  var settings = { buttons: true };
  var items = [];

  function send(msg) {
    try { return chrome.runtime.sendMessage(msg).catch(function () {}); } catch (e) { return Promise.resolve(); }
  }

  // ---------- ⬇ buttons ----------
  var css = document.createElement('style');
  css.textContent =
    '.halo-dl{all:initial;box-sizing:border-box;display:inline-flex;align-items:center;justify-content:center;gap:4px;' +
    'font:600 12px/1 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;color:#fff !important;background:#007AFF !important;' +
    'border-radius:14px;padding:5px 9px;margin:0 4px;box-shadow:0 2px 8px rgba(0,0,0,.25);cursor:pointer;' +
    'z-index:2147483646;pointer-events:auto;vertical-align:middle;white-space:nowrap}' +
    '.halo-dl:hover{background:#0062cc !important}' +
    '.halo-dl-layer{position:absolute;left:0;top:0;width:0;height:0;overflow:visible;z-index:2147483646;pointer-events:none}' +
    '.halo-dl.halo-float{position:absolute;margin:0}' +
    '.halo-chip{all:initial;position:fixed;right:18px;bottom:18px;z-index:2147483647;display:flex;align-items:center;gap:10px;' +
    'background:#1d1d1f;color:#fff;font:600 13px/1 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;' +
    'padding:8px 8px 8px 14px;border-radius:99px;box-shadow:0 8px 28px rgba(0,0,0,.28);cursor:default}' +
    '.halo-chip b{all:unset;background:#007AFF;color:#fff;padding:7px 12px;border-radius:99px;cursor:pointer;font:600 12px/1 inherit}' +
    '.halo-chip i{all:unset;cursor:pointer;opacity:.6;padding:0 4px;font:400 16px/1 inherit}';
  (document.head || document.documentElement).appendChild(css);

  var layer, chip, floats = [], seen = new WeakSet();

  function dl(url, name, fallbacks) { send({ type: 'download', url: url, name: name, referrer: location.href, fallbacks: fallbacks || [] }); }

  function makeBtn(label, onClick) {
    var b = document.createElement('span');
    b.className = 'halo-dl';
    b.setAttribute('role', 'button');
    b.title = 'Download with Halo';
    b.textContent = '⬇' + (label ? ' ' + label : '');
    b.addEventListener('click', function (e) {
      e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
      onClick();
    }, true);
    ['mousedown', 'mouseup', 'pointerdown', 'pointerup'].forEach(function (t) {
      b.addEventListener(t, function (e) { e.stopPropagation(); }, true);
    });
    return b;
  }
  function mediaSrc(m) {
    var s = m.currentSrc || m.src;
    if (!s) { var so = m.querySelector('source[src]'); if (so) s = so.src; }
    return s || '';
  }
  function addFloat(el, label, getUrl) {
    if (seen.has(el)) return;
    seen.add(el);
    var b = makeBtn(label, function () {
      var u = getUrl();
      // Pictures come as a list: the full-size copy first, then smaller ones to fall back on.
      if (Array.isArray(u)) { if (u.length) { dl(u[0], '', u.slice(1)); toast('Downloading the full-size picture'); } return; }
      if (u && u.item) {
        var it = u.item, cands = it.candidates || [it.url];
        if (!it.page) { dl(cands[0], '', cands.slice(1)); toast('Downloading the full-size picture'); return; }
        // The thumbnail links to its own photo page: get the full size from there.
        toast('Opening the photo\u2019s page to find the full size…');
        HaloDeep.resolve(it, function (url) { return send({ type: 'fetchPage', url: url }); }, function (url) { return send({ type: 'renderPage', url: url }); })
          .then(function (r) {
            if (r) { dl(r.url, '', cands); toast('Downloading the full-size picture (' + r.w + ' × ' + r.h + ')'); }
            else { dl(cands[0], '', cands.slice(1)); toast('Downloading the biggest copy Halo could find'); }
          });
        return;
      }
      if (!u || /^(blob|data|mediasource):/i.test(u)) toast('This video streams in pieces, so there is no single file to save.');
      else dl(u, '');
    });
    b.classList.add('halo-float');
    layer.appendChild(b);
    floats.push({ el: el, btn: b });
  }

  function addButtons() {
    if (!settings.buttons) return;
    if (!layer) {
      layer = document.createElement('div');
      layer.className = 'halo-dl-layer';
      document.documentElement.appendChild(layer);
    }
    var i, list = document.querySelectorAll('video');
    for (i = 0; i < list.length; i++) (function (v) {
      addFloat(v, 'Video', function () {
        // Several sizes offered: take the biggest.
        var found = F.find(document, location.href).filter(function (x) { return x.kind === 'video' && x.candidates && x.candidates.indexOf(mediaSrc(v)) >= 0; })[0];
        return found ? found.candidates : mediaSrc(v);
      });
    })(list[i]);
    list = document.querySelectorAll('audio');
    for (i = 0; i < list.length; i++) (function (a) { addFloat(a, 'Audio', function () { return mediaSrc(a); }); })(list[i]);
    list = document.querySelectorAll('img');
    for (i = 0, n = 0; i < list.length && n < 80; i++) {
      var im = list[i];
      if (seen.has(im)) { n++; continue; }
      var r = im.getBoundingClientRect();
      if (im.naturalWidth >= 300 && r.width >= 160 && r.height >= 120) {
        n++;
        (function (im) {
          addFloat(im, '', function () {
            var it = F.find({ querySelectorAll: function (q) { return q === 'img' ? [im] : []; } }, location.href)[0];
            return it ? { item: it } : F.imageCandidates(im, location.href);
          });
        })(im);
      }
    }
    var n;
    list = document.querySelectorAll('a[href]');
    for (i = 0; i < list.length; i++) {
      var a = list[i];
      if (seen.has(a) || !/^https?:/i.test(a.href)) continue;
      if (F.ANY.test(a.href) || a.hasAttribute('download')) {
        seen.add(a);
        (function (a, h) {
          a.insertAdjacentElement('afterend', makeBtn('', function () { dl(h, a.getAttribute('download') || ''); }));
        })(a, a.href);
      }
    }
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

  function removeButtons() {
    document.querySelectorAll('.halo-dl').forEach(function (b) { b.remove(); });
    floats = []; seen = new WeakSet();
    if (chip) { chip.remove(); chip = null; }
  }

  function scan() {
    items = F.find(document, location.href);
    send({ type: 'count', count: items.length });
    addButtons();
    showChip();
  }

  var chipClosed = false;
  function showChip() {
    if (!settings.buttons || chipClosed || items.length < 3 || window.top !== window) {
      if (chip && (items.length < 3 || !settings.buttons)) { chip.remove(); chip = null; }
      return;
    }
    if (!chip) {
      chip = document.createElement('div');
      chip.className = 'halo-chip';
      chip.innerHTML = '<span></span><b>Get all</b><i title="Hide">×</i>';
      chip.querySelector('b').addEventListener('click', function () { send({ type: 'openList' }); });
      chip.querySelector('i').addEventListener('click', function () { chipClosed = true; chip.remove(); chip = null; });
      document.documentElement.appendChild(chip);
    }
    chip.firstChild.textContent = '⬇ ' + items.length + ' on this page';
  }

  var toastEl, toastTimer;
  function toast(msg) {
    if (!toastEl) {
      toastEl = document.createElement('div');
      toastEl.style.cssText = 'all:initial;position:fixed;left:50%;bottom:24px;transform:translateX(-50%);z-index:2147483647;background:#1d1d1f;color:#fff;font:500 13px/1.4 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;padding:10px 16px;border-radius:12px;box-shadow:0 8px 28px rgba(0,0,0,.25);max-width:80vw';
    }
    toastEl.textContent = msg;
    document.documentElement.appendChild(toastEl);
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { toastEl.remove(); }, 3500);
  }

  // ---------- Automate bridge (flow.js talks to the extension through this) ----------
  var pending = {};
  window.__BRIDGE__ = {
    flowResult: function (t, id, ok, data) {
      var p = pending[id];
      if (p) { delete pending[id]; p({ ok: ok, data: data }); }
    },
    flowRecord: function (t, json) { send({ type: 'recorded', step: JSON.parse(json) }); },
    flowPicked: function (t, json) { send({ type: 'picked', pick: JSON.parse(json) }); }
  };
  function flow(cmd) {
    return new Promise(function (resolve) {
      if (!window.__haloFlow) return resolve({ ok: false, data: 'page not ready' });
      cmd.id = cmd.id || String(Math.random()).slice(2);
      pending[cmd.id] = resolve;
      try { window.__haloFlow.run(cmd); } catch (e) { delete pending[cmd.id]; resolve({ ok: false, data: String(e) }); }
    });
  }

  // ---------- Infinite scroll: keep scrolling until nothing new loads ----------
  var scrolling = null;
  function scrollAll(onProgress) {
    if (scrolling) return scrolling.promise;
    var state = { stop: false };
    var all = {}, order = [];
    function grab() {
      F.find(document, location.href, { links: true }).forEach(function (it) {
        if (!all[it.url]) { all[it.url] = it; order.push(it.url); }
      });
    }
    // The page may scroll inside a box instead of the window: use whichever is tallest.
    function scroller() {
      var best = document.scrollingElement, bestH = best.scrollHeight - innerHeight;
      document.querySelectorAll('main, [class*=scroll], [class*=Scroll], [style*=overflow]').forEach(function (el) {
        var cs = getComputedStyle(el);
        if (/(auto|scroll)/.test(cs.overflowY) && el.scrollHeight - el.clientHeight > bestH) { best = el; bestH = el.scrollHeight - el.clientHeight; }
      });
      return best;
    }
    var promise = (async function () {
      var sc = scroller(), lastH = 0, still = 0, t0 = Date.now();
      var view = sc === document.scrollingElement ? innerHeight : sc.clientHeight;
      while (!state.stop && Date.now() - t0 < 15 * 60000) {
        grab();
        sc.scrollTop += view * 0.9;
        await new Promise(function (r) { setTimeout(r, 700); });
        var h = sc.scrollHeight, atEnd = sc.scrollTop + view >= h - 5;
        // At the bottom and nothing new for ~4 seconds: try a "Load more" button, else done.
        if (atEnd && h === lastH) {
          if (++still === 3) {
            var more = Array.prototype.find.call(document.querySelectorAll('button, a, [role=button]'), function (b) {
              return /^\s*(load|show|view|see)\s+more\b|^\s*more\s+(photos|images|results|items)/i.test(b.textContent || '') && b.offsetParent;
            });
            if (more) { more.click(); still = 0; }
          }
          if (still >= 6) break;
        } else still = 0;
        lastH = h;
        if (onProgress) onProgress(order.length, Math.round((Date.now() - t0) / 1000));
      }
      grab();
      scrolling = null;
      return order.map(function (u) { return all[u]; });
    })();
    scrolling = { promise: promise, state: state };
    return promise;
  }

  chrome.runtime.onMessage.addListener(function (msg, sender, reply) {
    switch (msg && msg.type) {
      case 'scrollAll':
        toast('Scrolling to the end to load everything…');
        scrollAll(function (n, secs) { send({ type: 'scrollProgress', count: n, secs: secs }); }).then(function (list) {
          items = list;
          toast('Loaded everything: ' + list.length + ' files');
          showChip();
          reply({ items: list, title: document.title, url: location.href });
        });
        return true;
      case 'scrollStop':
        if (scrolling) scrolling.state.stop = true;
        reply({ ok: true });
        return;
      case 'collect':
        items = F.find(document, location.href, { links: !!msg.links });
        if (scrolling) { reply({ items: items, title: document.title, url: location.href, links: [], scrolling: true }); return; }
        reply({ items: items, title: document.title, url: location.href, links: msg.deep ? F.pageLinks(document, location.href, 25) : [] });
        return;
      case 'ping':
        reply({ ok: true, url: location.href, ready: document.readyState });
        return;
      case 'flow':
        // Tell the page's pop-up shield that Halo, not an ad, is tapping.
        document.documentElement.setAttribute('data-halo-auto', String(Date.now()));
        flow(msg.cmd).then(reply);
        return true;
      case 'record':
        window.__haloRecOn = !!msg.on;
        if (msg.on) toast('Halo is recording. Do the task, then press Done in Halo Automate.');
        reply({ ok: true });
        return;
      case 'pick':
        window.__haloPick = msg.kind || 'CLICK';
        toast(msg.kind === 'TYPE' ? 'Click the box Halo should fill.' : 'Click the button Halo should tap.');
        reply({ ok: true });
        return;
      case 'settings':
        settings = msg.settings;
        if (settings.buttons) scan(); else removeButtons();
        reply({ ok: true });
        return;
      case 'toast':
        toast(msg.text);
        reply({ ok: true });
        return;
    }
  });

  // ---------- The Halo web app (on the Halo website) can use the extension ----------
  var HALO_SITE = /^(https:\/\/akhileshr1122-ui\.github\.io|http:\/\/localhost(:\d+)?|http:\/\/127\.0\.0\.1(:\d+)?)$/;
  if (HALO_SITE.test(location.origin) || location.protocol === 'file:') {
    document.documentElement.setAttribute('data-halo-extension', chrome.runtime.getManifest().version);
    window.addEventListener('message', function (e) {
      if (e.source !== window || !e.data || e.data.halo !== 'request') return;
      var d = e.data;
      function answer(result) { window.postMessage({ halo: 'response', id: d.id, result: result }, '*'); }
      if (d.action === 'scan') {
        send({ type: 'fetchPage', url: d.url }).then(function (res) {
          if (!res || res.error) return answer({ error: (res && res.error) || 'Couldn’t open that page' });
          var doc = new DOMParser().parseFromString(res.html, 'text/html');
          var found = F.find(doc, res.url, { links: true });
          if (!d.deep) return answer({ items: found, title: doc.title, url: res.url });
          var pages = F.pageLinks(doc, res.url, 25), seenUrl = {};
          found.forEach(function (x) { seenUrl[x.url] = 1; });
          Promise.all(pages.map(function (p) {
            return send({ type: 'fetchPage', url: p }).then(function (r2) {
              if (!r2 || r2.error) return;
              F.find(new DOMParser().parseFromString(r2.html, 'text/html'), r2.url).forEach(function (x) {
                if (!seenUrl[x.url]) { seenUrl[x.url] = 1; x.from = r2.url; found.push(x); }
              });
            });
          })).then(function () { answer({ items: found, title: doc.title, url: res.url, pages: pages.length }); });
        });
      } else if (d.action === 'download') {
        send({ type: 'queue', items: (d.items || []).map(function (it) { return { url: it.url, name: it.name, referrer: d.referrer, fallbacks: it.fallbacks || [] }; }), label: 'Halo web app' });
        answer({ ok: true, count: (d.items || []).length });
      } else if (d.action === 'fetch') {
        send({ type: 'fetchPage', url: d.url }).then(answer);
      } else if (d.action === 'render') {
        send({ type: 'renderPage', url: d.url }).then(answer);
      } else if (d.action === 'hello') {
        answer({ version: chrome.runtime.getManifest().version });
      }
    });
  }

  // ---------- Start ----------
  chrome.storage.local.get({ buttons: true, buttonsOff: [] }).then(function (s) {
    settings.buttons = s.buttons && s.buttonsOff.indexOf(location.hostname) < 0 && !document.querySelector('meta[name=halo-app]');
    scan();
    setTimeout(scan, 1500);
  });
  send({ type: 'hello' }).then(function (r) {
    if (r && r.recording) window.__haloRecOn = true;
  });
  window.addEventListener('scroll', place, { passive: true, capture: true });
  window.addEventListener('resize', place);
  document.addEventListener('loadedmetadata', function () { scan(); }, true);
  var timer = 0;
  new MutationObserver(function (muts) {
    // Ignore our own buttons being added.
    for (var i = 0; i < muts.length; i++) {
      var t = muts[i].target;
      if (t !== layer && !(t.classList && (t.classList.contains('halo-chip') || t.classList.contains('halo-dl-layer')))) {
        clearTimeout(timer);
        timer = setTimeout(scan, 700);
        return;
      }
    }
  }).observe(document.documentElement, { childList: true, subtree: true });
})();
