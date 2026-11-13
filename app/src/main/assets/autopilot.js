// Repeats one learned tap: waits for the matching button to appear (countdowns included),
// then presses it. __BRIDGE__ and __TOKEN__ are filled in by the app.
(function () {
  var B = window.__BRIDGE__;
  var T = '__TOKEN__';
  if (!B || window.__haloRun) return;

  function norm(t) { return (t || '').replace(/\s+/g, ' ').trim().toLowerCase().slice(0, 80); }
  function gen(t) { return norm(t).replace(/\d+/g, '#'); }
  function text(el) { return norm(el.innerText || el.value || el.getAttribute('aria-label') || el.title || ''); }
  function shape(h) { return (h || '').split('?')[0].replace(/\d+/g, '#'); }
  function visible(el) {
    var r = el.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return false;
    var cs = getComputedStyle(el);
    return cs.visibility !== 'hidden' && cs.display !== 'none' && cs.opacity !== '0';
  }
  function enabled(el) {
    return !el.disabled && el.getAttribute('aria-disabled') !== 'true' && !/\bdisabled\b/i.test(String(el.className || ''));
  }

  window.__haloRun = function (step) {
    if (window.__haloRunTimer) clearInterval(window.__haloRunTimer);
    var s = step.sig || {};
    var started = Date.now();

    function score(el) {
      var sc = 0, t = text(el);
      if (s.text) {
        if (t === s.text) sc += 6;
        else if (gen(t) === gen(s.text)) sc += 4;
        else if (t && t.length > 2 && (t.indexOf(s.text) >= 0 || s.text.indexOf(t) >= 0)) sc += 2;
      }
      if (s.id && el.id === s.id) sc += 4;
      if (s.cls) {
        var mine = String(el.className || '').split(/\s+/);
        s.cls.split(' ').forEach(function (c) { if (c && mine.indexOf(c) >= 0) sc += 1; });
      }
      if (s.href && shape(el.getAttribute('href')) === s.href) sc += 3;
      if (s.name && el.getAttribute('name') === s.name) sc += 2;
      if (el.tagName.toLowerCase() === s.tag) sc += 1;
      return sc;
    }

    function find() {
      if (step.action === 'halo-media') {
        var m = document.querySelectorAll('video,audio');
        for (var i = 0; i < m.length; i++) if (m[i].currentSrc || m[i].src) return m[i];
        return null;
      }
      var sel = 'a,button,input[type=button],input[type=submit],[role=button]';
      if (s.tag && !/^(a|button|input)$/.test(s.tag)) sel += ',' + s.tag;
      var list = document.querySelectorAll(sel);
      var best = null, bs = 0;
      for (var j = 0; j < list.length; j++) {
        var el = list[j];
        if (el.classList && el.classList.contains('halo-dl')) continue;
        if (!visible(el)) continue;
        var sc = score(el);
        if (sc > bs) { bs = sc; best = el; }
      }
      return bs >= (s.text ? 5 : 4) ? best : null;
    }

    function act(el) {
      if (step.action === 'halo-link') {
        var h = el.href || el.getAttribute('href');
        if (h) B.download(T, new URL(h, location.href).href, el.getAttribute('download') || '');
        return;
      }
      if (step.action === 'halo-media') {
        var u = el.currentSrc || el.src;
        if (u && !/^blob:/i.test(u)) B.download(T, u, ''); else B.stream(T);
        return;
      }
      el.scrollIntoView({ block: 'center' });
      el.style.outline = '3px solid #007AFF';
      el.style.outlineOffset = '2px';
      setTimeout(function () {
        ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function (t) {
          try { el.dispatchEvent(new MouseEvent(t, { bubbles: true, cancelable: true, view: window })); } catch (x) {}
        });
        el.click();
      }, 350);
    }

    window.__haloRunTimer = setInterval(function () {
      var el = find();
      if (el && enabled(el)) {
        clearInterval(window.__haloRunTimer);
        act(el);
        B.autoDone(T, step.index);
        return;
      }
      if (Date.now() - started > step.wait) {
        clearInterval(window.__haloRunTimer);
        B.autoMissing(T, step.index);
      }
    }, 500);
  };
})();
