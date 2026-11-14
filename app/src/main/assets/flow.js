// Halo Automate: records your actions on a page and performs flow steps.
// __BRIDGE__ and __TOKEN__ are filled in by the app.
(function () {
  if (window.__haloFlow) return;
  var B = window.__BRIDGE__;
  var T = '__TOKEN__';
  if (!B) return;

  // ---------- Describing elements ----------
  function norm(t) { return (t || '').replace(/\s+/g, ' ').trim().toLowerCase().slice(0, 80); }
  function gen(t) { return norm(t).replace(/\d+/g, '#'); }
  function shape(h) {
    if (!h) return '';
    try { var u = new URL(h, location.href); h = u.origin + u.pathname; } catch (e) { h = h.split('?')[0]; }
    return h.replace(/\d+/g, '#');
  }
  function text(el) {
    return norm(el.innerText || el.value && el.type !== 'text' && el.value || el.getAttribute('aria-label') || el.title || el.getAttribute('alt') || '');
  }
  function labelFor(el) {
    if (el.id) {
      var l = document.querySelector('label[for="' + CSS.escape(el.id) + '"]');
      if (l) return norm(l.innerText);
    }
    var p = el.closest('label');
    return p ? norm(p.innerText) : '';
  }
  function classes(el) {
    return String(el.className || '').split(/\s+/).filter(function (c) {
      return c && c.length < 40 && !/\d{4,}/.test(c) && c.indexOf('halo') < 0;
    });
  }
  function sig(el) {
    var tag = el.tagName.toLowerCase();
    var isField = /^(input|textarea|select)$/.test(tag) || el.isContentEditable;
    return {
      tag: tag,
      type: (el.getAttribute('type') || '').toLowerCase(),
      text: isField ? '' : text(el),
      label: isField ? labelFor(el) : '',
      placeholder: norm(el.getAttribute('placeholder') || ''),
      id: /\d{4,}/.test(el.id || '') ? '' : (el.id || ''),
      name: el.getAttribute('name') || '',
      cls: classes(el).slice(0, 10).join(' '),
      pshape: parentShape(el),
      href: tag === 'a' ? shape(el.getAttribute('href')) : '',
      role: el.getAttribute('role') || '',
      popup: !!overlayRoot(el)
    };
  }

  // Where an element sits: its parent's tag+classes and grandparent's tag. Buttons in the same list share it.
  function parentShape(el) {
    var p = el.parentElement, g = p && p.parentElement;
    return (p ? p.tagName + '.' + classes(p).slice(0, 4).join('.') : '') + '>' + (g ? g.tagName : '');
  }

  function visible(el) {
    var r = el.getBoundingClientRect();
    if (r.width < 1 || r.height < 1) return false;
    var cs = getComputedStyle(el);
    return cs.visibility !== 'hidden' && cs.display !== 'none' && cs.opacity !== '0';
  }
  // Off only if it really is: the disabled attribute, aria-disabled, a class that is exactly
  // "disabled" (not Tailwind's "disabled:..." styling hints), or pointer-events: none.
  function enabled(el) {
    if (el.disabled || el.getAttribute('aria-disabled') === 'true') return false;
    var toks = String(el.className && el.className.baseVal != null ? el.className.baseVal : el.className || '').split(/\s+/);
    for (var i = 0; i < toks.length; i++) {
      if (/^(disabled|is-disabled|btn-disabled|button-disabled)$/i.test(toks[i])) return false;
    }
    try { if (getComputedStyle(el).pointerEvents === 'none') return false; } catch (e) {}
    return true;
  }

  // ---------- Pop-ups ----------
  var POPUP_SEL = '[role=dialog],[role=alertdialog],[aria-modal=true],dialog[open],.modal,.popup,.overlay,' +
    '[class*=modal],[class*=popup],[class*=Popup],[class*=Modal],[id*=popup],[id*=modal],[class*=lightbox],[class*=interstitial]';
  function overlayRoot(el) {
    if (!el || !el.closest) return null;
    var p = el.closest(POPUP_SEL);
    if (p) return p;
    for (var cur = el; cur && cur !== document.body; cur = cur.parentElement) {
      var cs = getComputedStyle(cur);
      if ((cs.position === 'fixed' || cs.position === 'sticky') && (parseInt(cs.zIndex, 10) || 0) >= 10) return cur;
    }
    return null;
  }
  function rectOf(el) {
    var r = el.getBoundingClientRect(), vv = window.visualViewport, dpr = window.devicePixelRatio || 1;
    var sc = vv ? vv.scale : 1, ox = vv ? vv.offsetLeft : 0, oy = vv ? vv.offsetTop : 0;
    return { x: (r.left - ox) * sc * dpr, y: (r.top - oy) * sc * dpr, w: r.width * sc * dpr, h: r.height * sc * dpr };
  }
  var CLOSE_TEXT = /^(×|✕|✖|x|close|close ad|no thanks|no, thanks|not now|skip|skip ad|later|maybe later|dismiss|got it|cancel|i understand|ok)$/i;
  var lastRuleClick = new WeakMap();
  // Taps buttons you taught Halo to tap whenever their pop-up appears.
  function applyRules() {
    var rules = window.__haloRules || [];
    var hit = false;
    rules.forEach(function (s) {
      var el = best(s);
      if (!el || !enabled(el)) return;
      var t = lastRuleClick.get(el) || 0;
      if (Date.now() - t < 2500) return;
      lastRuleClick.set(el, Date.now());
      realClick(el);
      hit = true;
    });
    return hit;
  }
  // Closes whatever pop-up is in the way (used when a step can't find its button).
  function dismissPopups() {
    if (applyRules()) return true;
    var roots = Array.prototype.slice.call(document.querySelectorAll(POPUP_SEL)).filter(visible);
    var mid = document.elementFromPoint(innerWidth / 2, innerHeight / 2);
    var r = overlayRoot(mid);
    if (r && roots.indexOf(r) < 0) roots.push(r);
    for (var i = 0; i < roots.length; i++) {
      var cands = roots[i].querySelectorAll('button,a,[role=button],span,div,i,svg');
      for (var j = 0; j < cands.length; j++) {
        var c = cands[j];
        if (!visible(c)) continue;
        var label = (c.getAttribute('aria-label') || c.getAttribute('title') || '') + ' ' + String(c.className && c.className.baseVal != null ? c.className.baseVal : c.className || '');
        if (CLOSE_TEXT.test(text(c)) || /\b(close|dismiss)\b/i.test(label)) {
          realClick(c);
          return true;
        }
      }
    }
    var dlg = document.querySelector('dialog[open]');
    if (dlg && dlg.close) { dlg.close(); return true; }
    return false;
  }

  // How well an element matches the exact thing you tapped.
  function score(el, s) {
    var sc = 0, t = text(el);
    if (s.text) {
      if (t === s.text) sc += 6;
      else if (gen(t) === gen(s.text)) sc += 4;
      else if (t && t.length > 2 && (t.indexOf(s.text) >= 0 || s.text.indexOf(t) >= 0)) sc += 2;
    }
    if (s.id && el.id === s.id) sc += 5;
    if (s.name && el.getAttribute('name') === s.name) sc += 4;
    if (s.placeholder && norm(el.getAttribute('placeholder')) === s.placeholder) sc += 4;
    if (s.label && labelFor(el) === s.label) sc += 4;
    if (s.type && (el.getAttribute('type') || '').toLowerCase() === s.type) sc += 1;
    if (s.cls) {
      var mine = classes(el);
      s.cls.split(' ').forEach(function (c) { if (c && mine.indexOf(c) >= 0) sc += 1; });
    }
    if (s.href && shape(el.getAttribute('href')) === s.href) sc += 3;
    if (el.tagName.toLowerCase() === s.tag) sc += 1;
    return sc;
  }

  // How much an element is "the same kind of thing" — for "every one like this" and link loops.
  // Strict on purpose: same tag, same wording (numbers can differ), same look; never media players
  // or big page sections.
  function firstWord(t) { var m = (t || '').match(/[a-z\u00C0-\uFFFF]+/i); return m ? m[0].toLowerCase() : ''; }
  var CLICKY = /^(a|button|input)$/;
  function isClicky(el) { return CLICKY.test(el.tagName.toLowerCase()) || el.getAttribute('role') === 'button'; }
  function similar(el, s, loose) {
    var tag = el.tagName.toLowerCase();
    if (tag !== s.tag) {
      // A "Download" link and a "Download" button are the same kind of thing.
      if (!(s.text && !loose && isClicky(el) && CLICKY.test(s.tag) && gen(text(el)) === gen(s.text))) return 0;
    }
    if (/^(VIDEO|AUDIO|IFRAME|BODY|HTML|MAIN|SECTION|ARTICLE)$/.test(el.tagName)) return 0;
    if (el.closest('video,audio,[class*=player],[id*=player]')) return 0;
    var r = el.getBoundingClientRect();
    if (r.width * r.height > innerWidth * innerHeight * 0.4) return 0;
    var sc = 0;
    if (s.text && !loose) {
      var t = text(el);
      if (gen(t) === gen(s.text)) sc += 3;
      else if (firstWord(t) && firstWord(t) === firstWord(s.text) && t.length < s.text.length + 25) sc += 2;
      else return 0; // different wording = different kind of button
    }
    if (s.cls) {
      var want = s.cls.split(' ').filter(Boolean), mine = classes(el), hit = 0;
      want.forEach(function (c) { if (mine.indexOf(c) >= 0) hit++; });
      if (want.length && hit * 2 >= want.length) sc += 2;
      else if (want.length && hit === 0) sc -= 1;
    }
    if (s.type && (el.getAttribute('type') || '').toLowerCase() === s.type) sc += 2;
    // A form's submit button is never one of a list's buttons (and vice versa).
    var isSubmit = (el.getAttribute('type') || '').toLowerCase() === 'submit' || (el.tagName === 'BUTTON' && el.form && !el.getAttribute('type'));
    if (isSubmit && s.type !== 'submit') return 0;
    if (!isSubmit && s.type === 'submit') sc -= 2;
    if (s.name && el.getAttribute('name') === s.name) sc += 2;
    if (s.role && el.getAttribute('role') === s.role) sc += 1;
    if (s.href) {
      var h = shape(el.getAttribute('href'));
      if (h === s.href) sc += 3;
      else {
        var a = s.href.split('/').slice(0, 4).join('/'), b = h.split('/').slice(0, 4).join('/');
        if (a && a === b) sc += 1;
      }
    }
    return sc;
  }

  function candidates(s) {
    var sel = s.tag || 'a,button';
    // Links and buttons can stand in for each other ("Download" link vs "Download" button).
    // Form fields (inputs, checkboxes, selects) are only ever matched against their own tag.
    if (/^(a|button)$/.test(sel)) sel = 'a,button,input[type=button],input[type=submit],[role=button]';
    else if (/^(div|span|li|img)$/.test(sel)) sel += ',[role=button],input[type=button],input[type=submit]';
    return Array.prototype.slice.call(document.querySelectorAll(sel)).filter(function (el) {
      return !(el.classList && el.classList.contains('halo-dl'));
    });
  }
  function best(s) {
    var b = null, bs = 0;
    candidates(s).forEach(function (el) {
      if (!visible(el)) return;
      var sc = score(el, s);
      if (sc > bs) { bs = sc; b = el; }
    });
    var need = (s.text || s.id || s.name || s.placeholder || s.label) ? 5 : 3;
    return bs >= need ? b : null;
  }
  // loose = links to different items (titles differ, link shape is the same)
  // Stable identity of a matching button: its link, its text, and the row/card it sits in.
  // Stable identity: link + text + the text of the nearest parent that says more than the
  // button itself (the row: song title, file name…).
  function keyOf(el) {
    var own = text(el), ctx = '';
    for (var cur = el.parentElement, d = 0; cur && d < 6 && cur !== document.body; cur = cur.parentElement, d++) {
      var t = norm(cur.innerText || '');
      if (t && t !== own) {
        // Leave out the button's own label, which may change after a tap ("download" → "downloading").
        ctx = own ? t.split(own).join(' ').replace(/\s+/g, ' ').trim() : t;
        break;
      }
    }
    return (el.getAttribute('href') || '') + '|' + own + '|' + ctx;
  }

  function allLike(s, loose) {
    var list = candidates(s).filter(function (el) { return visible(el) && similar(el, s, loose) >= 3; });
    // Keep the innermost match when one contains another (a wrapper and its button).
    list = list.filter(function (el) {
      for (var i = 0; i < list.length; i++) if (list[i] !== el && el.contains(list[i])) return false;
      return true;
    });
    // Keep the buttons that sit in the same kind of place (the list), not a lone look-alike
    // elsewhere such as a search form's "Download".
    if (!loose && list.length > 2) {
      var groups = {}, bestKey = null;
      list.forEach(function (el) { var k = parentShape(el); (groups[k] = groups[k] || []).push(el); });
      if (s.pshape && groups[s.pshape]) bestKey = s.pshape;
      else Object.keys(groups).forEach(function (k) { if (!bestKey || groups[k].length > groups[bestKey].length) bestKey = k; });
      if (groups[bestKey].length >= 2) list = groups[bestKey];
    }
    return list.slice(0, 300);
  }

  // ---------- Diagnosis (for the shareable report) ----------
  var DL_WORDS = /download|descargar|t[ée]l[ée]charger|herunterladen|baixar|scarica|скачать|下载|下載|ダウンロード|다운로드|indir|pobierz|mirror|get link|get file/i;
  function why(el, s, loose) {
    var tag = el.tagName.toLowerCase();
    if (!visible(el)) return 'hidden (no size on screen)';
    if (tag !== s.tag && !(s.text && !loose && isClicky(el) && CLICKY.test(s.tag) && gen(text(el)) === gen(s.text))) return 'different kind of element (' + tag + ', recorded ' + s.tag + ')';
    if (/^(VIDEO|AUDIO|IFRAME|BODY|HTML|MAIN|SECTION|ARTICLE)$/.test(el.tagName)) return 'media or page section';
    if (el.closest('video,audio,[class*=player],[id*=player]')) return 'inside a video player';
    var r = el.getBoundingClientRect();
    if (r.width * r.height > innerWidth * innerHeight * 0.4) return 'too big (looks like a page section)';
    if (s.text && !loose) {
      var t = text(el);
      if (gen(t) !== gen(s.text) && !(firstWord(t) && firstWord(t) === firstWord(s.text) && t.length < s.text.length + 25)) return 'different wording';
    }
    var sc = similar(el, s, loose);
    if (sc < 3) return 'not similar enough (score ' + sc + ', needs 3)';
    if (!enabled(el)) return 'disabled';
    if (el.getAttribute('data-halo-done') === '1') return 'already tapped';
    return 'match';
  }
  function info(el, s, loose) {
    return {
      tag: el.tagName.toLowerCase(),
      text: text(el).slice(0, 60),
      cls: String(el.className && el.className.baseVal != null ? el.className.baseVal : el.className || '').slice(0, 80),
      href: (el.getAttribute('href') || '').slice(0, 120),
      score: similar(el, s, loose),
      enabled: enabled(el),
      key: keyOf(el).slice(0, 140),
      html: el.outerHTML.replace(/\s+/g, ' ').slice(0, 300)
    };
  }
  function diagnose(s, loose) {
    var matches = allLike(s, loose);
    var fw = firstWord(s.text || '');
    var near = [];
    var pool = document.querySelectorAll('a,button,input,[role=button],[onclick],div,span,li,td');
    for (var i = 0; i < pool.length && near.length < 40; i++) {
      var el = pool[i];
      if (matches.indexOf(el) >= 0) continue;
      var related = false;
      for (var q = 0; q < matches.length; q++) if (el.contains(matches[q]) || matches[q].contains(el)) { related = true; break; }
      if (related) continue;
      var t = text(el);
      if (!t || t.length > 80) continue;
      if (DL_WORDS.test(t) || (fw && t.indexOf(fw) >= 0)) {
        var o = info(el, s, loose);
        o.reason = why(el, s, loose);
        near.push(o);
      }
    }
    var shadow = 0, all = document.getElementsByTagName('*');
    for (var j = 0; j < all.length && j < 8000; j++) if (all[j].shadowRoot) shadow++;
    return {
      url: location.href,
      title: document.title,
      recorded: s,
      candidates: candidates(s).length,
      matchCount: matches.length,
      matches: matches.slice(0, 60).map(function (m) { return info(m, s, loose); }),
      nearMisses: near,
      iframes: Array.prototype.slice.call(document.querySelectorAll('iframe')).slice(0, 10).map(function (f) { return f.src || '(no src)'; }),
      shadowRoots: shadow,
      viewport: innerWidth + 'x' + innerHeight
    };
  }

  // Reveal more of a long list: scroll the page and any scrolling box around the last tapped
  // button, and press a "Load more" / "Show more" button if there is one.
  var MORE_TEXT = /^(load|show|view|see) (more|all)|^more (results|tracks|songs|items)$|^load more/i;
  function loadMore() {
    try { window.scrollBy(0, Math.max(300, innerHeight * 0.9)); } catch (e) {}
    var done = document.querySelectorAll('[data-halo-done="1"]');
    var last = done.length ? done[done.length - 1] : null;
    for (var cur = last && last.parentElement; cur && cur !== document.body; cur = cur.parentElement) {
      if (cur.scrollHeight > cur.clientHeight + 10) {
        var oy = getComputedStyle(cur).overflowY;
        if (oy === 'auto' || oy === 'scroll') { cur.scrollTop += Math.max(200, cur.clientHeight * 0.9); break; }
      }
    }
    var btns = document.querySelectorAll('button,a,[role=button]');
    for (var i = 0; i < btns.length; i++) {
      if (visible(btns[i]) && enabled(btns[i]) && MORE_TEXT.test(text(btns[i]))) { realClick(btns[i]); break; }
    }
  }

  var previewMarks = [];
  function preview(list) {
    previewMarks.forEach(function (m) { m.remove(); });
    previewMarks = [];
    list.forEach(function (el, i) {
      var r = el.getBoundingClientRect();
      var box = document.createElement('div');
      box.style.cssText = 'position:absolute;z-index:2147483646;pointer-events:none;border:3px solid #FF9500;border-radius:6px;' +
        'left:' + (r.left + scrollX - 3) + 'px;top:' + (r.top + scrollY - 3) + 'px;width:' + (r.width + 6) + 'px;height:' + (r.height + 6) + 'px';
      var tag = document.createElement('span');
      tag.textContent = String(i + 1);
      tag.style.cssText = 'position:absolute;left:-3px;top:-20px;background:#FF9500;color:#fff;font:700 11px/16px sans-serif;padding:0 5px;border-radius:4px';
      box.appendChild(tag);
      document.documentElement.appendChild(box);
      previewMarks.push(box);
    });
    if (list[0]) list[0].scrollIntoView({ block: 'center' });
    setTimeout(function () { previewMarks.forEach(function (m) { m.remove(); }); previewMarks = []; }, 9000);
  }

  // ---------- Doing things ----------
  function realClick(el) {
    el.scrollIntoView({ block: 'center' });
    el.style.outline = '3px solid #007AFF';
    el.style.outlineOffset = '2px';
    ['pointerdown', 'mousedown', 'pointerup', 'mouseup'].forEach(function (t) {
      try { el.dispatchEvent(new MouseEvent(t, { bubbles: true, cancelable: true, view: window })); } catch (x) {}
    });
    el.click();
    setTimeout(function () { el.style.outline = ''; }, 800);
  }
  function setValue(el, v) {
    el.focus();
    if (el.isContentEditable) {
      el.innerText = v;
    } else {
      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      var setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
      setter.call(el, v); // works with React/Vue controlled inputs
    }
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
    el.blur();
  }
  function choose(el, v) {
    var want = norm(v), opts = el.options || [];
    for (var i = 0; i < opts.length; i++) {
      if (norm(opts[i].text) === want || norm(opts[i].value) === want) {
        el.selectedIndex = i;
        el.dispatchEvent(new Event('input', { bubbles: true }));
        el.dispatchEvent(new Event('change', { bubbles: true }));
        return true;
      }
    }
    return false;
  }

  function done(id, ok, data) {
    try { B.flowResult(T, id, !!ok, data == null ? '' : String(data)); } catch (e) {}
  }

  // Waits until fn() returns something truthy, or gives up after ms.
  function waitUntil(fn, ms, cb) {
    var start = Date.now(), lastDismiss = 0;
    (function tick() {
      var r = null;
      try { r = fn(); } catch (e) {}
      if (r) return cb(r);
      if (Date.now() - start > ms) return cb(null);
      // Still not there after a moment? A random pop-up may be covering the page.
      if (Date.now() - start > 2000 && Date.now() - lastDismiss > 2500) {
        lastDismiss = Date.now();
        try { dismissPopups(); } catch (e) {}
      }
      setTimeout(tick, 400);
    })();
  }

  // Keep watching for taught pop-ups the whole time a flow runs on this page.
  function watch(rules) {
    window.__haloRules = rules || [];
    if (!window.__haloRuleTimer && window.__haloRules.length) {
      window.__haloRuleTimer = setInterval(function () { try { applyRules(); } catch (e) {} }, 700);
    }
  }

  function run(cmd) {
    var s = cmd.sig || {};
    watch(cmd.rules);
    switch (cmd.op) {
      case 'click':
        waitUntil(function () { var el = best(s); return el && enabled(el) ? el : null; }, cmd.wait, function (el) {
          if (!el) return done(cmd.id, false, 'not found');
          done(cmd.id, true, '');
          setTimeout(function () { realClick(el); }, 60);
        });
        break;

      case 'clickAll':
        waitUntil(function () { var l = allLike(s); return l.length ? l : null; }, cmd.wait, function (list) {
          if (!list) return done(cmd.id, false, 'none found');
          var i = 0, n = 0;
          (function next() {
            if (i >= list.length) return done(cmd.id, true, n);
            var el = list[i++];
            var isBox = el.tagName === 'INPUT' && /checkbox|radio/i.test(el.type);
            if (enabled(el) && !(isBox && el.checked)) { realClick(el); n++; }
            setTimeout(next, cmd.delay || 350);
          })();
        });
        break;

      case 'type':
        waitUntil(function () { return best(s); }, cmd.wait, function (el) {
          if (!el) return done(cmd.id, false, 'field not found');
          setValue(el, cmd.value || '');
          done(cmd.id, true, '');
        });
        break;

      case 'select':
        waitUntil(function () { return best(s); }, cmd.wait, function (el) {
          if (!el) return done(cmd.id, false, 'list not found');
          if (el.tagName === 'SELECT') done(cmd.id, choose(el, cmd.value || ''), '');
          else { realClick(el); done(cmd.id, true, ''); }
        });
        break;

      case 'count':
        waitUntil(function () { var l = allLike(s); return l.length ? l : null; }, cmd.wait, function (list) {
          done(cmd.id, !!list, list ? list.length : 0);
        });
        break;

      case 'clickNext':
        // The next matching button Halo hasn't tapped yet (survives buttons changing or vanishing).
        // If none are left on screen, scroll down / press "Load more" so long lists keep going.
        var doneKeys = cmd.done || [];
        var lastMore = Date.now();
        waitUntil(function () {
          var l = allLike(s), seen = {};
          for (var i = 0; i < l.length; i++) {
            var k = keyOf(l[i]);
            seen[k] = (seen[k] || 0) + 1;
            if (seen[k] > 1) k += '#' + seen[k];
            if (doneKeys.indexOf(k) < 0 && l[i].getAttribute('data-halo-done') !== '1' && enabled(l[i])) return { el: l[i], key: k };
          }
          if (Date.now() - lastMore > 900) { lastMore = Date.now(); loadMore(); }
          return null;
        }, cmd.wait, function (r) {
          if (!r) return done(cmd.id, false, 'none left');
          r.el.setAttribute('data-halo-done', '1');
          done(cmd.id, true, r.key);
          setTimeout(function () { realClick(r.el); }, 60);
        });
        break;

      case 'clickNth':
        waitUntil(function () { var l = allLike(s); return l.length > cmd.index ? l[cmd.index] : null; }, cmd.wait, function (el) {
          if (!el) return done(cmd.id, false, 'gone');
          done(cmd.id, true, '');
          setTimeout(function () { realClick(el); }, 60);
        });
        break;

      case 'busy':
        // Is the site still working? Counters like "1 downloading", "48 queued", and spinners.
        var reasons = [], seenTxt = {};
        var nodes = document.querySelectorAll('span,div,p,small,strong,b,li,td,label');
        // A number right before the word, not part of a time like "3:31".
        var re = /(^|[^\d:.])(\d+)\s*(downloading|queued|in queue|converting|processing|pending|preparing|remaining|in progress)\b/ig;
        for (var b = 0; b < nodes.length && b < 4000 && reasons.length < 6; b++) {
          var nd = nodes[b];
          var tc = (nd.textContent || '').replace(/\s+/g, ' ').trim();
          if (!tc || tc.length > 60) continue;
          var mm;
          re.lastIndex = 0;
          while ((mm = re.exec(tc))) {
            var r1 = mm[2] + ' ' + mm[3].toLowerCase();
            if (+mm[2] > 0 && !seenTxt[r1] && visible(nd)) { seenTxt[r1] = 1; reasons.push(r1); }
          }
        }
        var spins = Array.prototype.slice.call(document.querySelectorAll('[class*=animate-spin],[class*=spinner],[class*=loader],[aria-busy=true],progress')).filter(visible).length;
        if (spins) reasons.push(spins + ' loading indicator' + (spins > 1 ? 's' : ''));
        done(cmd.id, true, JSON.stringify({ busy: reasons.length > 0, reasons: reasons }));
        break;

      case 'diagnose':
        done(cmd.id, true, JSON.stringify(diagnose(s, cmd.many === 'links')));
        break;

      case 'hasNext':
        // Is there a matching button Halo hasn't tapped yet? (no tapping, no scrolling)
        var dk = cmd.done || [], ln = allLike(s), sn = {}, found = false;
        for (var q = 0; q < ln.length; q++) {
          var kq = keyOf(ln[q]);
          sn[kq] = (sn[kq] || 0) + 1;
          if (sn[kq] > 1) kq += '#' + sn[kq];
          if (dk.indexOf(kq) < 0 && ln[q].getAttribute('data-halo-done') !== '1' && enabled(ln[q])) { found = true; break; }
        }
        done(cmd.id, true, found ? '1' : '0');
        break;

      case 'clickKey':
        // Tap the same button again (first tap only opened a pop-up).
        waitUntil(function () {
          var l = allLike(s), seen = {};
          for (var i = 0; i < l.length; i++) {
            var k = keyOf(l[i]);
            seen[k] = (seen[k] || 0) + 1;
            if (seen[k] > 1) k += '#' + seen[k];
            if (k === cmd.key && enabled(l[i])) return l[i];
          }
          return null;
        }, cmd.wait, function (el) {
          if (!el) return done(cmd.id, false, 'gone');
          done(cmd.id, true, '');
          setTimeout(function () { realClick(el); }, 60);
        });
        break;

      case 'preview':
        var many = cmd.many ? allLike(s, cmd.many === 'links') : [];
        if (!cmd.many) { var one = best(s); if (one) many = [one]; }
        preview(many);
        done(cmd.id, true, JSON.stringify({ count: many.length, samples: many.slice(0, 5).map(function (e) { return text(e) || e.getAttribute('href') || e.tagName.toLowerCase(); }) }));
        break;

      case 'waitFor':
        waitUntil(function () { return best(s); }, cmd.wait, function (el) { done(cmd.id, !!el, ''); });
        break;

      case 'exists':
        var el = best(s);
        done(cmd.id, true, el && enabled(el) ? '1' : '0');
        break;

      case 'links':
        waitUntil(function () { var l = allLike(s, true); return l.length ? l : null; }, cmd.wait, function (list) {
          var seen = {}, out = [];
          (list || []).forEach(function (a) {
            var h = a.href;
            if (h && /^https?:/i.test(h) && !seen[h] && h.split('#')[0] !== location.href.split('#')[0]) { seen[h] = 1; out.push(h); }
          });
          done(cmd.id, out.length > 0, JSON.stringify(out));
        });
        break;

      default:
        done(cmd.id, false, 'unknown step');
    }
  }

  // ---------- Recording ----------
  function rec(o, el) {
    if (!window.__haloRecOn) return;
    o.url = location.href;
    if (el) { try { o.rect = rectOf(el); } catch (e) {} }
    try { B.flowRecord(T, JSON.stringify(o)); } catch (e) {}
  }
  function actionable(el) {
    if (!el || !el.closest) return null;
    var a = el.closest('a,button,input,select,textarea,[role=button],[role=checkbox],[role=tab],[role=option],[role=menuitem],[onclick],label,summary');
    if (a) return a;
    var cur = el;
    for (var d = 0; cur && d < 3; d++, cur = cur.parentElement) {
      if (getComputedStyle(cur).cursor === 'pointer') return cur;
    }
    return null;
  }
  document.addEventListener('click', function (e) {
    if (!e.isTrusted) return;
    var el = actionable(e.target);
    if (!el || (el.classList && el.classList.contains('halo-dl'))) return;
    var tag = el.tagName;
    // Clicking into a text box is not a step; typing into it is.
    if (tag === 'SELECT' || tag === 'TEXTAREA' || (tag === 'INPUT' && !/^(checkbox|radio|button|submit|image|reset|file)$/i.test(el.type))) return;
    if (tag === 'LABEL' && el.control) el = el.control;
    rec({ kind: 'click', sig: sig(el) }, el);
  }, true);
  document.addEventListener('change', function (e) {
    if (!e.isTrusted) return;
    var el = e.target;
    if (!el || !el.tagName) return;
    if (el.tagName === 'SELECT') {
      var o = el.options[el.selectedIndex];
      rec({ kind: 'select', sig: sig(el), value: o ? o.text.trim() : '' }, el);
    } else if (el.tagName === 'TEXTAREA' || (el.tagName === 'INPUT' && !/^(checkbox|radio|button|submit|file|hidden)$/i.test(el.type))) {
      var pw = (el.type || '').toLowerCase() === 'password';
      rec({ kind: 'type', sig: sig(el), value: pw ? '' : el.value, secret: pw }, el);
    }
  }, true);

  // ---------- Picking: "tap the box / button you mean" ----------
  function pickTarget(el, kind) {
    if (!el) return null;
    if (kind === 'TYPE') {
      var f = el.closest && el.closest('input,textarea,select,[contenteditable=true],[contenteditable=""]');
      if (f) return f;
      // Tapped a label or wrapper: find the field inside or next to it.
      var inner = el.querySelector && el.querySelector('input,textarea,select');
      if (inner) return inner;
      if (el.tagName === 'LABEL' && el.control) return el.control;
      return null;
    }
    return actionable(el) || el;
  }
  function onPick(e) {
    var kind = window.__haloPick;
    if (!kind || !e.isTrusted) return;
    var el = pickTarget(e.target, kind);
    if (!el) return;
    e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
    window.__haloPick = null;
    el.style.outline = '3px solid #34C759';
    el.style.outlineOffset = '2px';
    setTimeout(function () { el.style.outline = ''; }, 1200);
    try { B.flowPicked(T, JSON.stringify({ sig: sig(el), rect: rectOf(el), url: location.href })); } catch (x) {}
  }
  ['click', 'pointerdown', 'mousedown', 'touchstart'].forEach(function (t) {
    document.addEventListener(t, function (e) {
      if (!window.__haloPick) return;
      if (t === 'click') onPick(e);
      else if (e.isTrusted) { e.stopPropagation(); }
    }, true);
  });
  document.addEventListener('focusin', function (e) {
    if (window.__haloPick === 'TYPE' && e.isTrusted) onPick(e);
  }, true);

  window.__haloFlow = { run: run, watch: watch, dismiss: dismissPopups };
})();
