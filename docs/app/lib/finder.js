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

  // ---------- Full-size images ----------
  // Image services shrink pictures through the address (photo-300x200.jpg, ?w=400, =s220…).
  // These rules ask for the original instead. Signed addresses are left alone.
  var SIGNED = /[?&](sig|signature|token|expires|x-amz-[a-z-]+|oh|oe|_nc_[a-z]+|hmac|key|policy)=/i;
  function upgrade(u) {
    var x = u;
    try {
      var url = new URL(u), h = url.hostname;
      if (/\/wikipedia\/|upload\.wikimedia\.org/.test(u)) x = x.replace(/\/thumb(\/[0-9a-f]\/[0-9a-f]{2}\/[^/]+)\/[^/]+$/, '$1');
      if (/pbs\.twimg\.com/.test(h)) { url.searchParams.set('name', 'orig'); x = url.href; }
      else if (/googleusercontent\.com|ggpht\.com|bp\.blogspot\.com/.test(h)) x = x.replace(/=(w|s|h)\d+[^/?#]*$/, '=s0').replace(/\/(s|w)\d+(-[a-z]+)*\//, '/s0/');
      else if (/pinimg\.com/.test(h)) x = x.replace(/\/(\d+x(\d+)?|\d+x)\//, '/originals/');
      else if (/(^|\.)preview\.redd\.it$/.test(h)) x = 'https://i.redd.it' + url.pathname;
      else if (/media-amazon\.com|images-amazon\.com|ssl-images-amazon/.test(h)) x = x.replace(/\._[^/]*?_\.(jpe?g|png|gif|webp)/i, '.$1');
      else if (/res\.cloudinary\.com/.test(h)) x = x.replace(/\/upload\/((?:[a-z]{1,3}_[^/,]+,?)+)\//, '/upload/');
      else if (/ytimg\.com/.test(h)) x = x.replace(/\/(default|mqdefault|hqdefault|sddefault)\.jpg/, '/maxresdefault.jpg');
      // WordPress and many shops: name-300x200.jpg, name_400x.jpg, name_small.jpg
      x = x.replace(/-\d{2,4}x\d{2,4}(\.(jpe?g|png|webp|gif))(\?|$)/i, '$1$3')
           .replace(/_(\d{2,4}x\d{0,4}|x\d{2,4}|pico|icon|thumb|small|compact|medium|large|grande)(@\dx)?(_crop_[a-z]+)?(\.(jpe?g|png|webp|gif))(\?|$)/i, '$4$6');
      // Size settings in the address (only when it isn't signed).
      if (!SIGNED.test(x)) {
        var u2 = new URL(x), changed = false;
        ['w', 'h', 'width', 'height', 'resize', 'fit', 'crop', 'size', 'quality', 'q', 'dpr', 'auto', 'sz', 'imwidth', 'im', 'strip'].forEach(function (k) {
          if (u2.searchParams.has(k)) { u2.searchParams.delete(k); changed = true; }
        });
        if (changed) x = u2.href.replace(/\?$/, '');
      }
    } catch (e) {}
    return x;
  }
  // Sites that keep each picture in several named sizes at the same address: every bigger size,
  // biggest first (the first one the owner allows is used).
  function sizeLadder(u) {
    // SmugMug: …/i-ID/0/KEY/XL/name-XL.jpg → O (original), 5K, 4K, X5, X4, X3
    var m = /^(https?:\/\/[^/]*smugmug\.com\/.*\/)(Ti|Th|S|M|L|XL|X2|X3|X4|X5|4K|5K|D)\/(.+?)(?:-\2)?(\.[a-z0-9]+)(\?.*)?$/i.exec(u);
    if (m) {
      return ['O', '5K', '4K', 'X5', 'X4', 'X3'].map(function (sz) {
        return m[1] + sz + '/' + m[3] + (sz === 'O' ? '' : '-' + sz) + m[4];
      });
    }
    // Zenfolio: …-4.jpg … -11.jpg (bigger number = bigger picture)
    m = /^(https?:\/\/[^/]*(zenfolio|photoshelter)\.com\/.*-)(\d{1,2})(\.jpe?g)$/i.exec(u);
    if (m) return ['11', '7', '6', '5'].filter(function (n) { return +n > +m[3]; }).map(function (n) { return m[1] + n + m[4]; });
    // Flickr: …_q.jpg / _n.jpg / _z.jpg → _b (large) — bigger sizes use a different secret.
    m = /^(https?:\/\/live\.staticflickr\.com\/.*?)(_[sqtmnwzc])?\.jpg$/i.exec(u);
    if (m) return [m[1] + '_b.jpg'];
    return [];
  }

  // Biggest entry of a srcset ("a.jpg 300w, b.jpg 1200w" → b.jpg).
  function srcsetBest(ss) {
    var best = null, top = -1;
    (ss || '').split(/,\s+(?=\S)/).forEach(function (part) {
      var bits = part.trim().split(/\s+/), d = bits[1] || '1x';
      var n = parseFloat(d) * (/x$/.test(d) ? 1000 : 1);
      if (bits[0] && n >= top) { top = n; best = bits[0]; }
    });
    return best;
  }
  var FULL_ATTRS = ['data-full', 'data-full-src', 'data-fullsrc', 'data-large', 'data-large-src', 'data-large_image', 'data-zoom-image', 'data-zoom-src', 'data-zoom', 'data-hires', 'data-highres', 'data-hi-res', 'data-src-large', 'data-orig-file', 'data-original-src', 'data-image-full', 'data-big', 'data-max'];
  var IMG_EXT = /\.(jpe?g|png|gif|webp|bmp|tiff?|heic|avif)(\?|#|$)/i;

  // Every address this picture might be available at, biggest first. The last one is
  // what's shown on the page, used if the bigger ones don't exist.
  function imageCandidates(im, base) {
    var c = [];
    function push(u) { u = u && abs(u, base); if (u && /^https?:/i.test(u) && c.indexOf(u) < 0) c.push(u); }
    var link = im.closest && im.closest('a[href]');
    if (link && IMG_EXT.test(link.getAttribute('href') || '')) push(link.getAttribute('href'));
    FULL_ATTRS.forEach(function (a) { push(im.getAttribute(a)); if (link) push(link.getAttribute(a)); });
    var pic = im.closest && im.closest('picture');
    var sets = [im.getAttribute('srcset'), im.getAttribute('data-srcset')];
    if (pic) Array.prototype.forEach.call(pic.querySelectorAll('source[srcset]'), function (s) { sets.push(s.getAttribute('srcset')); });
    var shown = im.currentSrc || im.getAttribute('src');
    var raw = [];
    sets.forEach(function (ss) { var b = srcsetBest(ss); if (b) raw.push(b); });
    raw.push(im.getAttribute('data-src'), im.getAttribute('data-original'), im.getAttribute('data-lazy-src'), im.getAttribute('src'));
    raw.forEach(function (u) { if (u && !/^data:/i.test(u)) { var a = abs(u, base); if (a) sizeLadder(a).forEach(push); } });
    raw.forEach(function (u) { if (u && !/^data:/i.test(u)) { var a = abs(u, base); if (a) push(upgrade(a)); } });
    raw.forEach(function (u) { if (u && !/^data:/i.test(u)) push(u); });
    if (shown && !/^data:/i.test(shown)) { var s = abs(shown, base); var i = c.indexOf(s); if (i >= 0) c.splice(i, 1); push(s); }
    return c;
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

    // Videos offered in several sizes: list the biggest first.
    Array.prototype.forEach.call(doc.querySelectorAll('video'), function (v) {
      var srcs = Array.prototype.map.call(v.querySelectorAll('source[src]'), function (so) {
        var lab = (so.getAttribute('size') || so.getAttribute('res') || so.getAttribute('label') || so.getAttribute('data-quality') || so.getAttribute('title') || '') + ' ' + so.getAttribute('src');
        var m = /(\d{3,4})p|(\d{3,4})x(\d{3,4})|\b(4k|2160|1440|1080|720|480|360|240)\b/i.exec(lab);
        var n = m ? (m[1] ? +m[1] : m[3] ? +m[3] : m[4] === '4k' ? 2160 : +m[4]) : 0;
        return { u: abs(so.getAttribute('src'), base), n: n, label: m ? (n + 'p') : '' };
      }).filter(function (x) { return x.u && /^https?:/.test(x.u); });
      if (srcs.length > 1) {
        srcs.sort(function (a, b) { return b.n - a.n; });
        var cands = srcs.map(function (x) { return x.u; });
        add(srcs[0].u, 'video', srcs[0].label ? 'Best: ' + srcs[0].label : '', { candidates: cands, shown: abs(v.currentSrc || '', base) || cands[cands.length - 1], quality: srcs[0].label });
        cands.forEach(function (u) { seen[u] = 1; });
      }
    });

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
      var cands = imageCandidates(im, base);
      if (!cands.length) continue;
      // On the live page, skip icons and tiny pictures that have nothing bigger behind them.
      if (im.naturalWidth && im.naturalWidth < 120 && cands.length < 2) continue;
      var shownUrl = cands[cands.length - 1];
      // A link to the full picture is already listed: give it this picture as its preview.
      var dup = null;
      for (var j = 0; j < out.length; j++) if (cands.indexOf(out[j].url) >= 0) { dup = out[j]; break; }
      if (dup) {
        dup.kind = 'image'; dup.shown = dup.shown || shownUrl;
        dup.candidates = dup.candidates || cands.slice(cands.indexOf(dup.url));
        if (im.naturalWidth) { dup.shownW = im.naturalWidth; dup.shownH = im.naturalHeight; }
        continue;
      }
      // A thumbnail that links to its own photo page: the full size is probably there.
      var plink = im.closest && im.closest('a[href]'), page = '';
      if (plink) {
        var ph = abs(plink.getAttribute('href'), base);
        if (ph && /^https?:/i.test(ph) && !ANY.test(ph) && ph.split('#')[0] !== String(base).split('#')[0]) page = ph;
      }
      add(cands[0], 'image', im.getAttribute('alt'), {
        candidates: cands, shown: shownUrl, page: page,
        shownW: im.naturalWidth || +im.getAttribute('width') || 0, shownH: im.naturalHeight || +im.getAttribute('height') || 0
      });
      cands.forEach(function (u) { seen[u] = 1; });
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

  root.HaloFinder = { find: find, pageLinks: pageLinks, nameFrom: nameFrom, kindOf: kindOf, ANY: ANY, upgrade: upgrade, sizeLadder: sizeLadder, imageCandidates: imageCandidates };
})(typeof self !== 'undefined' ? self : this);
