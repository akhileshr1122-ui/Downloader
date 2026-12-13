// Halo file check: looks inside a file (on your own device — nothing is uploaded) for the tricks
// harmful downloads rely on. Shared by the Chrome extension and the Halo web app.
(function (root) {
  'use strict';
  var RISKY_EXT = /\.(exe|scr|com|pif|bat|cmd|vbs|vbe|js|jse|wsf|wsh|hta|ps1|psm1|msi|msp|lnk|jar|reg|cpl|dll|apk|apks|xapk|sh|app|dmg|pkg|iso|img|vhd)$/i;
  var DOC_EXT = /\.(pdf|docx?|xlsx?|pptx?|rtf|txt|csv|jpe?g|png|gif|webp|bmp|heic|mp[34]|m4a|mov|avi|mkv|wav|zip|rar|7z|epub)$/i;
  var EICAR = 'X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*';
  var SCRIPT_RULES = [
    [/-e(nc|ncodedcommand)?\s+[A-Za-z0-9+\/=]{40,}/i, 'runs hidden encoded commands'],
    [/(DownloadString|DownloadFile|Invoke-WebRequest|\biwr\b|Start-BitsTransfer|bitsadmin)/i, 'downloads more files from the internet'],
    [/(\bIEX\b|Invoke-Expression|eval\s*\(\s*atob)/i, 'runs code it downloads'],
    [/(WScript\.Shell|Shell\.Application|CreateObject\("Scripting)/i, 'controls Windows directly'],
    [/certutil\s+-(decode|urlcache)/i, 'misuses certutil to fetch or unpack programs'],
    [/(curl|wget)[^\n|]*\|\s*(ba)?sh/i, 'downloads and runs code in one step'],
    [/(vssadmin\s+delete\s+shadows|cipher\s+\/w|rm\s+-rf\s+\/(\s|$))/i, 'deletes backups or wipes files'],
    [/(Set-MpPreference\s+-Disable|DisableRealtimeMonitoring)/i, 'turns off Windows Defender']
  ];

  function ext(name) { var m = /\.([^.\/\\]+)$/.exec(name || ''); return m ? m[1].toLowerCase() : ''; }
  function latin1(bytes, start, end) {
    var s = '', e = Math.min(end == null ? bytes.length : end, bytes.length);
    for (var i = start || 0; i < e; i += 8192) s += String.fromCharCode.apply(null, bytes.subarray(i, Math.min(e, i + 8192)));
    return s;
  }
  function u16(b, o) { return b[o] | (b[o + 1] << 8); }
  function u32(b, o) { return (b[o] | (b[o + 1] << 8) | (b[o + 2] << 16) | (b[o + 3] << 24)) >>> 0; }

  function kindOf(b) {
    if (b.length < 4) return '';
    if (b[0] === 0x4d && b[1] === 0x5a) return 'windows-program';
    if (b[0] === 0x7f && b[1] === 0x45 && b[2] === 0x4c && b[3] === 0x46) return 'linux-program';
    var m = u32(b, 0);
    if (m === 0xfeedface || m === 0xfeedfacf || m === 0xcefaedfe || m === 0xcffaedfe || m === 0xbebafeca) return 'mac-program';
    if (b[0] === 0x25 && b[1] === 0x50 && b[2] === 0x44 && b[3] === 0x46) return 'pdf';
    if (b[0] === 0x50 && b[1] === 0x4b && (b[2] === 3 || b[2] === 5)) return 'zip';
    if (b[0] === 0xd0 && b[1] === 0xcf && b[2] === 0x11 && b[3] === 0xe0) return 'ole';
    if (b[0] === 0x23 && b[1] === 0x21) return 'script';
    if (b[0] === 0x52 && b[1] === 0x61 && b[2] === 0x72 && b[3] === 0x21) return 'rar';
    return '';
  }

  // Reads the zip's table of contents (no unpacking).
  function zipEntries(b) {
    var eocd = -1;
    for (var i = b.length - 22; i >= Math.max(0, b.length - 65557); i--) {
      if (b[i] === 0x50 && b[i + 1] === 0x4b && b[i + 2] === 5 && b[i + 3] === 6) { eocd = i; break; }
    }
    if (eocd < 0) return null;
    var count = u16(b, eocd + 10), off = u32(b, eocd + 16), out = [];
    for (var n = 0; n < count && off + 46 <= b.length; n++) {
      if (u32(b, off) !== 0x02014b50) break;
      var flags = u16(b, off + 8), csize = u32(b, off + 20), usize = u32(b, off + 24);
      var nlen = u16(b, off + 28), xlen = u16(b, off + 30), clen = u16(b, off + 32);
      var name = new TextDecoder().decode(b.subarray(off + 46, off + 46 + nlen));
      out.push({ name: name, encrypted: !!(flags & 1), csize: csize, usize: usize });
      off += 46 + nlen + xlen + clen;
    }
    return out;
  }

  function verdictOf(findings) {
    var v = 'clean';
    findings.forEach(function (f) {
      if (f.level === 'danger') v = 'dangerous';
      else if (f.level === 'warn' && v === 'clean') v = 'suspicious';
    });
    return v;
  }

  // Checks just a file name (and the type the server said it is). Used for every download.
  function checkName(name, mime) {
    var f = [];
    var base = (name || '').split(/[\\\/]/).pop();
    if (/[‪-‮⁦-⁩]/.test(base)) f.push({ level: 'danger', text: 'Its name hides its real type with reversed text' });
    if (/\.(pdf|docx?|xlsx?|jpe?g|png|gif|mp[34]|txt|zip)\.(exe|scr|com|bat|cmd|vbs|js|hta|ps1|lnk|msi|jar)$/i.test(base))
      f.push({ level: 'danger', text: 'Fake file name: looks like a document but ends in .' + ext(base) });
    else if (RISKY_EXT.test(base)) f.push({ level: 'info', text: 'A program or script (.' + ext(base) + '). Only open it if you trust where it came from.' });
    if (mime && /x-msdownload|x-msdos-program|x-executable|x-dosexec|vnd\.microsoft\.portable-executable/i.test(mime) && DOC_EXT.test(base))
      f.push({ level: 'danger', text: 'Named like a .' + ext(base) + ' file, but the server sent a Windows program' });
    return { verdict: verdictOf(f), findings: f };
  }

  // Full check of the file's contents. `bytes` is a Uint8Array.
  function checkBytes(name, bytes) {
    var r = checkName(name);
    var f = r.findings.filter(function (x) { return x.level !== 'info'; });
    var e = ext(name), kind = kindOf(bytes);
    var head = latin1(bytes, 0, Math.min(bytes.length, 4 * 1024 * 1024));

    if (head.indexOf(EICAR) >= 0) f.push({ level: 'danger', text: 'The EICAR antivirus test file (harmless, but every antivirus flags it)' });

    if (/program$/.test(kind)) {
      var what = kind === 'windows-program' ? 'a Windows program' : kind === 'linux-program' ? 'a Linux program' : 'a Mac program';
      if (DOC_EXT.test(name)) f.push({ level: 'danger', text: 'Disguised: named .' + e + ' but it is really ' + what });
      else f.push({ level: 'info', text: 'This is ' + what + '. Only run it if you trust where it came from.' });
    }
    if (kind === 'script' && DOC_EXT.test(name)) f.push({ level: 'danger', text: 'Disguised: named .' + e + ' but it is really a script' });

    if (kind === 'pdf') {
      var pdfRules = [
        [/\/JavaScript|\/JS\s*[(<\[]/, 'danger', 'Contains JavaScript (PDFs rarely need it)'],
        [/\/Launch/, 'danger', 'Can launch programs on your computer'],
        [/\/OpenAction|\/AA\s*<</, 'warn', 'Runs actions by itself when opened'],
        [/\/EmbeddedFile/, 'warn', 'Has files hidden inside it'],
        [/\/RichMedia|\/XFA/, 'warn', 'Has interactive content that is often abused']
      ];
      var body = latin1(bytes, 0, Math.min(bytes.length, 30 * 1024 * 1024));
      pdfRules.forEach(function (p) { if (p[0].test(body)) f.push({ level: p[1], text: p[2] }); });
    }

    if (kind === 'zip') {
      var list = zipEntries(bytes) || [];
      var names = list.map(function (z) { return z.name; });
      var isApk = names.indexOf('AndroidManifest.xml') >= 0 && names.some(function (n) { return /^classes\d*\.dex$/.test(n); });
      var isOffice = names.some(function (n) { return /^(word|xl|ppt)\//.test(n); });
      if (isApk) {
        if (!/^(apk|apks|xapk|zip)$/.test(e)) f.push({ level: 'danger', text: 'Disguised: named .' + e + ' but it is really an Android app' });
        else f.push({ level: 'info', text: 'An Android app. Install only from sources you trust.' });
      } else if (isOffice) {
        if (names.some(function (n) { return /vbaProject\.bin$/i.test(n); })) f.push({ level: 'warn', text: 'Contains macros (small programs that run inside Office)' });
        if (names.some(function (n) { return /oleObject\d*\.bin$/i.test(n); })) f.push({ level: 'warn', text: 'Has other files embedded in it' });
      } else {
        var risky = names.filter(function (n) { return RISKY_EXT.test(n); });
        if (risky.length) f.push({ level: 'warn', text: 'Contains programs or scripts: ' + risky.slice(0, 4).join(', ') + (risky.length > 4 ? ' +' + (risky.length - 4) + ' more' : '') });
        var fake = names.filter(function (n) { return checkName(n).verdict === 'dangerous'; });
        if (fake.length) f.push({ level: 'danger', text: 'Contains a file with a fake name: ' + fake[0] });
        if (list.some(function (z) { return z.encrypted; })) f.push({ level: 'warn', text: 'Password-protected, so its contents can’t be checked' });
        var total = list.reduce(function (s, z) { return s + z.usize; }, 0);
        if (total > 2e9 && total / Math.max(1, bytes.length) > 100) f.push({ level: 'danger', text: 'A "zip bomb": unpacks to ' + Math.round(total / 1e9) + ' GB to freeze your device' });
      }
    }

    if (kind === 'ole' && /\.(doc|xls|ppt|dot|xlt)$/i.test(name)) {
      if (/_VBA_PROJECT|V\0B\0A\0|Attribute VB_/.test(head)) f.push({ level: 'warn', text: 'Contains macros (small programs that run inside Office)' });
    }

    if (/^(ps1|psm1|bat|cmd|vbs|vbe|js|jse|wsf|hta|sh|py)$/.test(e) || kind === 'script') {
      var text = latin1(bytes, 0, Math.min(bytes.length, 2 * 1024 * 1024));
      SCRIPT_RULES.forEach(function (sr) { if (sr[0].test(text)) f.push({ level: 'danger', text: 'Script ' + sr[1] }); });
    }

    return { verdict: verdictOf(f), findings: f, kind: kind };
  }

  async function sha256(bytes) {
    var d = await crypto.subtle.digest('SHA-256', bytes);
    return Array.prototype.map.call(new Uint8Array(d), function (x) { return ('0' + x.toString(16)).slice(-2); }).join('');
  }

  root.HaloScanner = { checkName: checkName, checkBytes: checkBytes, sha256: sha256 };
})(typeof self !== 'undefined' ? self : this);
