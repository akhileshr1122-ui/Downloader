// Halo pop-up shield (runs inside the page). Stops pop-ups and pop-unders that open when you
// click somewhere that isn't a link or button — the "click anywhere" ad trick.
(function () {
  'use strict';
  if (window.__haloShield) return;
  window.__haloShield = true;
  var lastGood = 0;
  var blocked = 0;

  function actionable(el) {
    return !!(el && el.closest && el.closest('a[href],button,input[type=button],input[type=submit],[role=button],[role=link],summary,label,select'));
  }
  document.addEventListener('click', function (e) {
    if (e.isTrusted && actionable(e.target)) lastGood = Date.now();
  }, true);
  document.addEventListener('pointerdown', function (e) {
    if (e.isTrusted && actionable(e.target)) lastGood = Date.now();
  }, true);

  function allowed() {
    if (Date.now() - lastGood < 1500) return true;
    // Halo Automate is tapping: let the site open the pop-up it needs for the download.
    var auto = +document.documentElement.getAttribute('data-halo-auto') || 0;
    return Date.now() - auto < 8000;
  }

  var realOpen = window.open;
  window.open = function () {
    if (allowed()) return realOpen.apply(window, arguments);
    blocked++;
    document.documentElement.setAttribute('data-halo-blocked', String(blocked));
    // Pretend a window opened so page scripts don't break.
    return { closed: false, close: function () {}, focus: function () {}, blur: function () {}, postMessage: function () {}, document: { write: function () {}, close: function () {} }, location: { href: '' } };
  };

  // Links that open a new tab from an invisible overlay (a common pop-under trick).
  document.addEventListener('click', function (e) {
    if (!e.isTrusted) return;
    var a = e.target && e.target.closest && e.target.closest('a[target=_blank]');
    if (!a) return;
    var r = a.getBoundingClientRect();
    var huge = r.width >= innerWidth * 0.9 && r.height >= innerHeight * 0.9;
    var invisible = getComputedStyle(a).opacity === '0' || (!a.textContent.trim() && !a.querySelector('img,svg,video'));
    if (huge && invisible) {
      e.preventDefault(); e.stopImmediatePropagation();
      blocked++;
      document.documentElement.setAttribute('data-halo-blocked', String(blocked));
    }
  }, true);
})();
