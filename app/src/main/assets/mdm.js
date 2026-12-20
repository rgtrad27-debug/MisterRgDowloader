/* Mister Download (Android): the page-side script, the counterpart of the extension's video.js/page.js.
   - "Download video" button over each video (drag the dots to another corner; the arrow opens the qualities)
   - helpers the app calls: __mdmImages(), __mdmLinks(mode), __mdmSelection() */
(function () {
  if (window.__mdm || !window.MDM) return;
  window.__mdm = true;
  var host = location.hostname, cfg = {};
  try { cfg = JSON.parse(MDM.cfg(host)); } catch (e) {}

  // ---------- helpers the app calls ----------
  function abs(u) { try { return new URL(u, location.href).href; } catch (e) { return null; } }
  function typeOf(u) {
    var m = /\.(jpe?g|png|webp|gif|svg|avif|bmp|ico)(\?|#|$)/i.exec(u || "");
    return m ? m[1].toLowerCase().replace("jpg", "jpeg") : "other";
  }
  function largest(srcset) {
    var best = null, bw = -1;
    (srcset || "").split(",").forEach(function (p) {
      var a = p.trim().split(/\s+/); if (!a[0]) return;
      var w = a[1] ? parseFloat(a[1]) : 0; if (a[1] && /x$/.test(a[1])) w = w * 1000;
      if (w >= bw) { bw = w; best = a[0]; }
    });
    return best ? { u: best, w: bw } : null;
  }
  window.__mdmImages = function () {
    var seen = {}, out = [];
    function put(u, w, h) {
      u = abs(u); if (!u || /^data:/.test(u) && u.length < 200 || seen[u]) return;
      seen[u] = 1; out.push({ u: u, w: w || 0, h: h || 0, t: typeOf(u) });
    }
    document.querySelectorAll("img").forEach(function (i) {
      var l = largest(i.srcset), u = (l && l.u) || i.currentSrc || i.src;
      put(u, i.naturalWidth, i.naturalHeight);
    });
    document.querySelectorAll("picture source").forEach(function (s) { var l = largest(s.srcset); if (l) put(l.u, 0, 0); });
    document.querySelectorAll("a[href]").forEach(function (a) { if (typeOf(a.href) !== "other") put(a.href, 0, 0); });
    document.querySelectorAll('meta[property="og:image"]').forEach(function (m) { put(m.content, 0, 0); });
    document.querySelectorAll("[style*='background']").forEach(function (e) {
      var m = /url\((['"]?)(.*?)\1\)/.exec(e.getAttribute("style") || ""); if (m) put(m[2], 0, 0);
    });
    return JSON.stringify(out);
  };
  function linksOf(nodes) {
    var out = [], seen = {};
    nodes.forEach(function (a) { var u = abs(a.getAttribute("href") || a.getAttribute("src")); if (u && /^(https?|magnet):/.test(u) && !seen[u]) { seen[u] = 1; out.push(u); } });
    return out;
  }
  window.__mdmLinks = function (mode) {
    if (mode === "selected") {
      var s = window.getSelection(), out = [], seen = {};
      if (!s || s.isCollapsed) return "[]";
      document.querySelectorAll("a[href]").forEach(function (a) { try { if (s.containsNode(a, true)) { var u = abs(a.getAttribute("href")); if (u && !seen[u]) { seen[u] = 1; out.push(u); } } } catch (e) {} });
      (s.toString().match(/https?:\/\/[^\s"'<>]+/g) || []).forEach(function (u) { if (!seen[u]) { seen[u] = 1; out.push(u); } });
      return JSON.stringify(out);
    }
    return JSON.stringify(linksOf([].slice.call(document.querySelectorAll("a[href], video[src], audio[src], source[src]"))));
  };
  window.__mdmSelection = function () { var s = window.getSelection(); return s ? s.toString() : ""; };

  if (cfg.off) return;

  // ---------- the button over videos ----------
  var items = new Map(), hiddenVideos = new WeakSet();
  var css = "all:initial;position:fixed;z-index:2147483647;display:none;font:600 13px system-ui,sans-serif;" +
    "background:#1565c0;color:#fff;border-radius:18px;box-shadow:0 2px 8px rgba(0,0,0,.45);align-items:center;overflow:hidden;";
  function part(txt, extra) {
    var b = document.createElement("span");
    b.textContent = txt; b.style.cssText = "all:initial;font:inherit;color:#fff;padding:7px 10px;cursor:pointer;" + (extra || "");
    return b;
  }
  function make(v) {
    var root = document.createElement("div"); root.style.cssText = css;
    var grip = part("⠿", "touch-action:none;opacity:.8;padding:7px 8px"), main = part(cfg.label || "Download video"), more = part("▾", "border-left:1px solid rgba(255,255,255,.35)");
    root.appendChild(grip); root.appendChild(main); root.appendChild(more);
    document.documentElement.appendChild(root);
    var src = function () { return v.currentSrc || v.src || ""; };
    main.addEventListener("click", function (e) { e.stopPropagation(); MDM.video(location.href, src(), v.currentTime || 0, document.title, false); });
    more.addEventListener("click", function (e) { e.stopPropagation(); MDM.video(location.href, src(), v.currentTime || 0, document.title, true); });
    // drag the dots to another corner of the video
    var dragging = false;
    grip.addEventListener("pointerdown", function (e) { dragging = true; grip.setPointerCapture(e.pointerId); e.preventDefault(); });
    grip.addEventListener("pointerup", function (e) {
      if (!dragging) return; dragging = false;
      var r = v.getBoundingClientRect(), x = e.clientX - r.left < r.width / 2 ? "l" : "r", y = e.clientY - r.top < r.height / 2 ? "t" : "b";
      cfg.corner = y + x; MDM.corner(host, cfg.corner); place();
    });
    return { root: root, v: v };
  }
  function place() {
    document.querySelectorAll("video").forEach(function (v) { if (!items.has(v)) items.set(v, make(v)); });
    var fs = document.fullscreenElement || document.webkitFullscreenElement;
    items.forEach(function (it, v) {
      var r = v.getBoundingClientRect(), root = it.root;
      var show = v.isConnected && r.width >= 200 && r.height >= 110 && r.bottom > 0 && r.top < innerHeight && !hiddenVideos.has(v);
      if (show && fs && cfg.hideFs) show = false;
      if (show && !cfg.mini && /youtube\.com$/.test(host) && v.closest("ytd-miniplayer, .ytp-miniplayer-ui")) show = false;
      if (!v.isConnected) { root.remove(); items.delete(v); return; }
      if (!show) { root.style.display = "none"; return; }
      root.style.display = "flex";
      var c = cfg.corner || "tr", w = root.offsetWidth || 150, h = root.offsetHeight || 30;
      root.style.left = Math.max(0, (c[1] === "l" ? r.left + 8 : r.right - w - 8)) + "px";
      root.style.top = Math.max(0, (c[0] === "t" ? r.top + 8 : r.bottom - h - 8)) + "px";
    });
  }
  window.__mdmHide = function () { items.forEach(function (it, v) { hiddenVideos.add(v); }); place(); };
  setInterval(place, 400);
  addEventListener("scroll", place, true); addEventListener("resize", place);
})();
