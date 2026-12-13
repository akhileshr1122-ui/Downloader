// Finds every downloadable file in a page: file links, media, full-size images, og: tags and
// file URLs hidden in scripts. Works on the live page or on HTML fetched from another page.
(function (root) {
  'use strict';
  var KINDS = {
    video: /^(mp4|m4v|mkv|webm|mov|avi|wmv|flv|3gp|mpg|mpeg|ts|m3u8)$/,
    audio: /^(mp3|m4a|aac|wav|flac|ogg|oga|opus|wma|aiff?)$/,
    image: /^(jpe?g|png|gif|webp|bmp|svg|tiff?|heic|avif)$/,
    document: /^(pdf|docx?|xlsx?|pptx?|odt|ods|odp|rtf|txt|csv|epub|mobi|azw3|cbz|cbr|srt|json|xml|md)$/,
    archive: /^(zip|rar|7z|tar|gz|tgz|bz2|xz|iso)$/,
    app: /^(apk|apks|xapk|exe|msi|dmg|pkg|deb|rpm|appimage)$/,
    other: /^(torrent|bin|dat|psd|ai|sketch|fig|blend|stl|obj|ttf|otf|woff2?)$/
  };
  var ANY = /\.(mp4|m4v|mkv|webm|mov|avi|wmv|flv|3gp|mpg|mpeg|mp3|m4a|aac|wav|flac|ogg|opus|wma|pdf|docx?|xlsx?|pptx?|odt|ods|odp|rtf|csv|epub|mobi|azw3|cbz|cbr|zip|rar|7z|tar|gz|tgz|bz2|xz|iso|apk|apks|xapk|exe|msi|dmg|pkg|deb|jpe?g|png|gif|webp|bmp|tiff?|heic|avif|torrent|srt|psd|stl)(\?|#|$)/i;
  var DL_WORD = /\b(download|descargar|t[ée]l[ée]charger|herunterladen|baixar|скачать|下载)\b/i;

  function abs(u, base) { try { return new URL(u, base).href; } catch (e) { return null; } }
  function nameFrom(u) {
    try {
      var url = new URL(u);
      var q = url.searchParams.get('filename') || url.searchParams.get('file') || url.searchParams.get('name') || url.searchParams.get('title');
      if (q && /\.[a-z0-9]{2,5}$/i.test(q)) return q;
      var p = url.pathname;
      return decodeURIComponent(p.substring(p.lastIndexOf('/') + 1)) || url.hostname;
    } catch (e) { return ''; }
  }
  function extOf(u) {
    var n = nameFrom(u);
    var m = /\.([a-z0-9]{2,8})$/i.exec(n);
    return m ? m[1].toLowerCase() : '';
  }
  function kindOf(u, hint) {
    var e = extOf(u);
    for (var k in KINDS) if (KINDS[k].test(e)) return k;
    return hint || '';
  }

  function find(doc, base, opts) {
    opts = opts || {};
    base = base || (doc.location && doc.location.href);
    var out = [], seen = {};
    function add(u, kind, label, extra) {
      u = abs(u, base);
      if (!u || !/^https?:/i.test(u) || seen[u]) return;
      var k = kindOf(u, kind);
      if (!k) return;
      seen[u] = 1;
      var it = { url: u, name: nameFrom(u), kind: k, label: (label || '').replace(/\s+/g, ' ').trim().slice(0, 120) };
      if (extra) for (var x in extra) it[x] = extra[x];
      out.push(it);
    }
    var i, list;

    list = doc.querySelectorAll('a[href]');
    for (i = 0; i < list.length; i++) {
      var a = list[i], h = a.getAttribute('href');
      if (!h || /^(javascript|mailto|tel):/i.test(h)) continue;
      var full = abs(h, base);
      if (!full) continue;
      var dlName = a.getAttribute('download');
      if (ANY.test(full)) add(full, '', a.textContent);
      else if (dlName !== null) {
        seen[full] = 1;
        out.push({ url: full, name: dlName || nameFrom(full), kind: kindOf(dlName || '', 'other'), label: (a.textContent || '').trim().slice(0, 120) });
      } else if (opts.links && DL_WORD.test((a.textContent || '') + ' ' + (a.getAttribute('title') || '') + ' ' + h) && !seen[full]) {
        seen[full] = 1;
        out.push({ url: full, name: nameFrom(full), kind: 'link', label: (a.textContent || '').trim().slice(0, 120) });
      }
    }

    list = doc.querySelectorAll('video, audio, video source, audio source, track');
    for (i = 0; i < list.length; i++) {
      var m = list[i];
      var src = m.getAttribute('src') || (m.currentSrc || '');
      if (src && !/^(blob|data|mediasource):/i.test(src)) add(src, m.closest('video') || m.tagName === 'VIDEO' ? 'video' : 'audio', '');
      var poster = m.getAttribute('poster');
      if (poster) add(poster, 'image', 'Poster');
    }

    list = doc.querySelectorAll('img');
    for (i = 0; i < list.length; i++) {
      var im = list[i];
      var best = im.getAttribute('data-src') || im.getAttribute('data-original') || im.getAttribute('data-lazy-src') || im.getAttribute('src');
      var ss = im.getAttribute('srcset') || im.getAttribute('data-srcset');
      if (ss) {
        var top = 0;
        ss.split(',').forEach(function (part) {
          var bits = part.trim().split(/\s+/), w = parseFloat(bits[1]) || 1;
          if (bits[0] && w >= top) { top = w; best = bits[0]; }
        });
      }
      // On the live page, skip icons and tiny images.
      if (im.naturalWidth && im.naturalWidth < 120 && !ss) continue;
      if (best && !/^data:/i.test(best)) add(best, 'image', im.getAttribute('alt'));
    }

    list = doc.querySelectorAll('meta[property^="og:video"], meta[property^="og:audio"], meta[property="og:image"], meta[name="twitter:player:stream"]');
    for (i = 0; i < list.length; i++) {
      var p = list[i].getAttribute('property') || list[i].getAttribute('name');
      var c = list[i].getAttribute('content');
      if (c && /^og:(video|audio|image)(:url|:secure_url)?$|stream/.test(p)) add(c, /video|stream/.test(p) ? 'video' : /audio/.test(p) ? 'audio' : 'image', 'From page info');
    }

    list = doc.querySelectorAll('script:not([src])');
    var re = /https?:\\?\/\\?\/[^\s"'<>()]+?\.(mp4|m4v|webm|mov|mkv|mp3|m4a|wav|flac|pdf|docx?|xlsx?|pptx?|zip|rar|7z|apk|exe|dmg|epub)(\?[^\s"'<>]*)?(?=["'\s<]|$)/gi;
    for (i = 0; i < list.length && i < 200; i++) {
      var t = list[i].textContent || '';
      if (t.length > 2e6) continue;
      var mm;
      while ((mm = re.exec(t))) add(mm[0].replace(/\\\//g, '/'), '', 'Found in page code');
    }

    list = doc.querySelectorAll('iframe[src], embed[src], object[data]');
    for (i = 0; i < list.length; i++) {
      var s = list[i].getAttribute('src') || list[i].getAttribute('data');
      if (s && ANY.test(abs(s, base) || '')) add(s, '', 'Embedded');
    }
    return out;
  }

  // Same-site pages linked from this page (for "Scan linked pages").
  function pageLinks(doc, base, max) {
    var out = [], seen = {}, host;
    try { host = new URL(base).hostname.replace(/^www\./, ''); } catch (e) { return out; }
    var list = doc.querySelectorAll('a[href]');
    for (var i = 0; i < list.length && out.length < (max || 25); i++) {
      var u = abs(list[i].getAttribute('href'), base);
      if (!u || !/^https?:/i.test(u) || ANY.test(u)) continue;
      u = u.split('#')[0];
      try { if (new URL(u).hostname.replace(/^www\./, '') !== host) continue; } catch (e) { continue; }
      if (u === base.split('#')[0] || seen[u]) continue;
      if (/\/(login|signin|signup|register|logout|cart|account|privacy|terms|contact)\b/i.test(u)) continue;
      seen[u] = 1;
      out.push(u);
    }
    return out;
  }

  root.HaloFinder = { find: find, pageLinks: pageLinks, nameFrom: nameFrom, kindOf: kindOf, ANY: ANY };
})(typeof self !== 'undefined' ? self : this);
