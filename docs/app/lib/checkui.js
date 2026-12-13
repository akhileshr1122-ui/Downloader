// Drop-a-file checker UI, shared by the extension's check page and the Halo web app.
// Needs an element with id "drop", a hidden file input with id "pick" and a list with id "check-results".
(function () {
  'use strict';
  var drop = document.getElementById('drop'), pick = document.getElementById('pick'), out = document.getElementById('check-results');
  if (!drop) return;
  function esc(s) { return String(s || '').replace(/[&<>"]/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]; }); }
  function size(n) { var u = ['B', 'KB', 'MB', 'GB'], i = 0; while (n >= 1024 && i < 3) { n /= 1024; i++; } return (i && n < 10 ? n.toFixed(1) : Math.round(n)) + ' ' + u[i]; }
  var LOOK = {
    clean: ['✅', 'Nothing harmful found', 'ok'],
    suspicious: ['⚠️', 'Be careful with this file', 'sus'],
    dangerous: ['⛔', 'Harmful — don’t open it', 'bad']
  };
  async function check(file) {
    var row = document.createElement('div');
    row.className = 'result';
    row.innerHTML = '<div class="rhead"><span class="rico">⏳</span><div class="rt"><b>' + esc(file.name) + '</b><small>Checking… ' + size(file.size) + '</small></div></div>';
    out.prepend(row);
    try {
      var limit = 200 * 1024 * 1024;
      var buf = new Uint8Array(await (file.size > limit ? file.slice(0, limit) : file).arrayBuffer());
      var r = HaloScanner.checkBytes(file.name, buf);
      var hash = file.size <= limit ? await HaloScanner.sha256(buf) : '';
      var look = LOOK[r.verdict];
      var notes = r.findings.map(function (f) {
        return '<li class="' + f.level + '">' + esc(f.text) + '</li>';
      }).join('');
      row.className = 'result ' + look[2];
      row.innerHTML = '<div class="rhead"><span class="rico">' + look[0] + '</span><div class="rt"><b>' + esc(file.name) + '</b><small>' + look[1] + ' · ' + size(file.size) + '</small></div></div>' +
        (notes ? '<ul>' + notes + '</ul>' : '<p class="calm">Halo looked for disguised programs, fake names, booby-trapped PDFs, macros, risky archives and harmful scripts.</p>') +
        (hash ? '<p class="vt"><a href="https://www.virustotal.com/gui/file/' + hash + '" target="_blank" rel="noopener">Check this file’s fingerprint on VirusTotal (70+ antivirus engines) ↗</a><br><span>Only the fingerprint is looked up — the file isn’t uploaded.</span></p>' : '') +
        (file.size > limit ? '<p class="calm">Only the first 200 MB was checked.</p>' : '');
    } catch (e) {
      row.className = 'result sus';
      row.querySelector('small').textContent = 'Couldn’t read this file: ' + e.message;
    }
  }
  function take(files) { Array.prototype.forEach.call(files, check); }
  drop.addEventListener('click', function () { pick.click(); });
  drop.addEventListener('keydown', function (e) { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); pick.click(); } });
  pick.addEventListener('change', function () { take(pick.files); pick.value = ''; });
  ['dragenter', 'dragover'].forEach(function (t) { drop.addEventListener(t, function (e) { e.preventDefault(); drop.classList.add('over'); }); });
  ['dragleave', 'drop'].forEach(function (t) { drop.addEventListener(t, function (e) { e.preventDefault(); drop.classList.remove('over'); }); });
  drop.addEventListener('drop', function (e) { take(e.dataTransfer.files); });
})();
