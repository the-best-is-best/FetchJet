// FetchJet - content script: intercepts clicks on file links, collects links for
// "Download all links", and lets the user bypass capture by holding a key.
(function () {
  if (window.__fetchjetContentLoaded) return;
  window.__fetchjetContentLoaded = true;

  const api = typeof browser !== "undefined" ? browser : chrome;

  let settings = {
    enabled: true,
    captureLinks: true,
    imageDiscovery: true,
    extensions: [],
    excludedHosts: [],
    holdKey: "alt",
    forceKey: "none"
  };

  let settingsReady = false, imageSettingsReady = false;
  function refreshSettings() {
    try {
      api.runtime.sendMessage({ action: "getSettings" }).then((s) => { if (s) { settings = s; imageSettingsReady = true; } settingsReady = true; scheduleImageScan(); }).catch(() => { settingsReady = true; });
    } catch (_) { settingsReady = true; }
  }
  refreshSettings();
  try {
    api.storage.onChanged.addListener((changes, area) => {
      if (area === "local" && changes.settings && changes.settings.newValue) { settings = { ...settings, ...changes.settings.newValue }; imageSettingsReady=true; resetImageScope(); scheduleImageScan(); }
    });
  } catch (_) {}

  // Safari on iPhone / iPad has no webRequest to see the media a page loads: read the same
  // URLs (HLS/DASH playlists, mp4, audio) from the Performance API and hand them to the
  // background, which lists them in the popup and the page button like on desktop.
  const ON_IOS = /iPhone|iPad|iPod/i.test(navigator.userAgent) ||
    (/Macintosh/i.test(navigator.userAgent) && (navigator.maxTouchPoints || 0) > 1);
  if (ON_IOS) {
    const MEDIA_PATH = /\.(m3u8|mpd|mp4|m4v|webm|mov|mkv|mp3|m4a|aac|ogg|opus|flac|wav)$/i;
    const seenMedia = new Set();
    const reportMedia = (entries) => {
      const urls = [];
      for (const e of entries) {
        const u = e && e.name;
        if (!u || seenMedia.has(u) || !/^https?:/i.test(u)) continue;
        let path = "";
        try { path = new URL(u).pathname; } catch (_) { continue; }
        if (!MEDIA_PATH.test(path)) continue;
        seenMedia.add(u);
        urls.push(u);
      }
      if (urls.length) {
        try { api.runtime.sendMessage({ action: "mediaSeen", urls }).catch(() => {}); } catch (_) {}
      }
    };
    try {
      reportMedia(performance.getEntriesByType("resource"));
      new PerformanceObserver((list) => reportMedia(list.getEntries())).observe({ type: "resource", buffered: true });
    } catch (_) {}
  }

  async function readPlaylist(url) {
    const get = typeof content !== "undefined" && content.fetch ? content.fetch.bind(content) : fetch;
    const read = async () => {
      const res = await get(url);
      if (!res.ok) return {};
      const text = await res.text();
      return text.length > 512 * 1024 ? {} : { text: String(text), url: String(res.url || url) };
    };
    return Promise.race([read(), new Promise(r => setTimeout(() => r({}), 8000))]).catch(() => ({}));
  }

  // ---- helpers ------------------------------------------------------------

  function isArchiveOrgDirectoryOrDetails(url) {
    try {
      const parsed = new URL(url, window.location.href);
      if (!parsed.hostname.includes("archive.org")) return false;
      const parts = parsed.pathname.split("/").filter(Boolean);
      return (parts[0] === "download" || parts[0] === "details") && parts.length <= 2;
    } catch (_) { return false; }
  }

  function extensionSet() {
    return new Set((settings.extensions || []).map(e => String(e).toLowerCase().replace(/^\./, "")));
  }

  function extOf(path) {
    const m = /\.([a-z0-9]{1,8})$/i.exec(path.replace(/\/+$/, ""));
    return m ? m[1].toLowerCase() : "";
  }

  function isExcludedHost(hostname) {
    const host = (hostname || "").toLowerCase();
    return (settings.excludedHosts || []).some(h => {
      const x = String(h).trim().toLowerCase();
      return x && (host === x || host.endsWith("." + x));
    });
  }

  function isDownloadable(url) {
    if (!url) return false;
    const lower = url.toLowerCase();
    if (lower.startsWith("blob:") || lower.startsWith("data:") || lower.startsWith("javascript:") || lower.startsWith("mailto:")) return false;
    if (lower.startsWith("magnet:")) return true;
    if (isArchiveOrgDirectoryOrDetails(url)) return false;
    try {
      const parsed = new URL(url, window.location.href);
      if (!/^https?:$/.test(parsed.protocol)) return false;
      if (isExcludedHost(parsed.hostname)) return false;
      const exts = extensionSet();
      if (exts.size === 0) return false;
      const e = extOf(parsed.pathname);
      if (e && exts.has(e)) return true;
      // ?file=name.zip / &download=name.rar
      for (const [, v] of parsed.searchParams) {
        const ve = extOf(v);
        if (ve && exts.has(ve) && v.includes(".")) return true;
      }
    } catch (_) {}
    return false;
  }

  const keyDown = (name, event) => !!({ alt: event.altKey, ctrl: event.ctrlKey, shift: event.shiftKey, meta: event.metaKey })[name];

  function holdKeyPressed(event) {
    const name = (settings.holdKey || "alt").toLowerCase();
    if (name === "none") return false;
    return keyDown(["ctrl", "shift", "meta"].includes(name) ? name : "alt", event);
  }

  function forceKeyPressed(event) {
    return !holdKeyPressed(event) && keyDown(String(settings.forceKey || "none").toLowerCase(), event);
  }

  function isForceable(anchor) {
    if (String(anchor.getAttribute("href") || "").startsWith("#")) return false;
    return /^(https?:|ftps?:|magnet:)/i.test(anchor.href);
  }

  // ---- click interception -------------------------------------------------

  window.addEventListener("click", (event) => {
    if (!settings.enabled || !event.isTrusted || event.button !== 0) return;
    const action = holdKeyPressed(event) ? "holdBypass" : (forceKeyPressed(event) ? "holdForce" : "");
    if (!action) return;
    try { api.runtime.sendMessage({ action }).catch(() => {}); } catch (_) {}
  }, true);

  // Taken after the page's own click code has run (bubble phase, nothing stopped): a site whose
  // click code makes the link work (sets a cookie, builds the address) no longer answers 403.
  // A click the page already handled (defaultPrevented) or stopped stays with the page; the
  // browser's download is then handed over by the background.
  window.addEventListener("click", (event) => {
    const forced = forceKeyPressed(event);
    if (!settings.enabled || (!settings.captureLinks && !forced)) return;
    // Only the user's own clicks: a page script's a.click() must not send links with cookies.
    if (!event.isTrusted) return;
    if (event.button !== 0) return;
    if (event.defaultPrevented) return;
    let target = null;
    const path = event.composedPath ? event.composedPath() : [];
    for (const n of path) { if (n && n.tagName === "A" && n.href) { target = n; break; } }
    if (!target) {
      target = event.target;
      while (target && target.tagName !== "A") target = target.parentElement;
    }
    if (!target || !target.href) return;

    const href = target.href;
    if (isArchiveOrgDirectoryOrDetails(href)) return;
    if (forced) {
      if (!isForceable(target)) return;
    } else {
      if (isExcludedHost(window.location.hostname)) return;

      const direct = isDownloadable(href);
      const hasDownloadAttr = target.hasAttribute("download") && /^https?:|^magnet:/i.test(href);
      if (!direct && !hasDownloadAttr) return;
      // A PDF link the page does not mark as a download is meant to be read in the browser.
      if (!hasDownloadAttr) { try { if (/\.pdf$/i.test(new URL(href).pathname)) return; } catch (_) {} }
    }

    if (holdKeyPressed(event)) return;

    event.preventDefault();
    const fileName = target.getAttribute("download") || "";
    // If FetchJet cannot take it (not running, launch disabled), give the click back to the
    // browser so the file still downloads.
    const browserFallback = () => {
      try { api.runtime.sendMessage({ action: "bypassOnce", url: href }).catch(() => {}); } catch (_) {}
      const a = document.createElement("a");
      a.href = href; if (fileName) a.download = fileName; a.rel = "noopener"; a.style.display = "none";
      document.documentElement.appendChild(a); a.click(); a.remove();
    };
    try {
      api.runtime.sendMessage({ action: "sendToFetchJet", url: href, referer: window.location.href, fileName, ...(forced ? { forced: true } : {}) })
        .then((r) => { if (!r || !r.ok) browserFallback(); })
        .catch(browserFallback);
    } catch (_) { browserFallback(); }
  });

  // ---- link collection ("Download all / selected links") ------------------

  const TEXT_LINK = /\b(?:https?|ftps?):\/\/[^\s<>"'`]+|\bmagnet:\?[^\s<>"'`]+/gi;

  function linksInText(text) {
    const unopened = (s, open, close) => s.endsWith(close) && s.split(close).length > s.split(open).length;
    const found = [];
    for (let link of String(text || "").match(TEXT_LINK) || []) {
      if (link.includes("…") || link.endsWith("...")) continue;
      while (/[.,;:!?،؛؟»”’。，、]$/.test(link) || unopened(link, "(", ")") || unopened(link, "[", "]") || unopened(link, "{", "}")) link = link.slice(0, -1);
      found.push(link);
    }
    return found;
  }

  function selectedInTextBox() {
    const box = document.activeElement;
    if (!box || !(box.tagName === "TEXTAREA" || (box.tagName === "INPUT" && /^(text|search|url)$/i.test(box.type)))) return "";
    return String(box.value || "").slice(box.selectionStart || 0, box.selectionEnd || 0);
  }

  function collectLinks(selectionOnly) {
    const out = new Map();
    const marked = (abs) => {
      try { const u = new URL(abs); return /^https?:$/.test(u.protocol) && !isExcludedHost(u.hostname) && !isArchiveOrgDirectoryOrDetails(abs); } catch (_) { return false; }
    };
    const push = (url, name, asked) => {
      try {
        const abs = new URL(url, window.location.href).href;
        if (!out.has(abs) && (isDownloadable(abs) || (asked && marked(abs)) || /^magnet:|^ftps?:\/\/.*[^\/]$/i.test(abs))) out.set(abs, { url: abs, fileName: name || "" });
      } catch (_) {}
    };
    const DATA_LINKS = "[data-href],[data-url],[data-download],[data-file],[data-link]";

    let roots = [document];
    const linkTexts = new Set();
    const pushAnchor = (a) => {
      for (const link of linksInText(a.textContent)) linkTexts.add(link);
      push(a.href, a.getAttribute("download"), a.hasAttribute("download"));
    };
    if (selectionOnly) {
      const sel = window.getSelection();
      roots = [];
      if (sel && sel.rangeCount > 0) {
        for (let i = 0; i < sel.rangeCount; i++) {
          const frag = sel.getRangeAt(i).cloneContents();
          roots.push(frag);
          // Anchors partially inside the selection
          const container = sel.getRangeAt(i).commonAncestorContainer;
          const el = container.nodeType === 1 ? container : container.parentElement;
          if (el) {
            const around = el.closest && el.closest("a[href]");
            if (around) pushAnchor(around);
            el.querySelectorAll("a[href]").forEach(a => { if (sel.containsNode(a, true)) pushAnchor(a); });
          }
        }
      }
    }
    const onSoundCloud = /(^|\.)soundcloud\.com$/i.test(location.hostname);
    const pushTrack = (href) => {
      try {
        const u = new URL(href, window.location.href);
        if (!/(^|\.)soundcloud\.com$/i.test(u.hostname)) return;
        const parts = u.pathname.replace(/^\/n\//, "/").split("/").filter(Boolean);
        if (parts.length !== 2 || parts[1] === "sets") return;
        const clean = "https://soundcloud.com/" + parts.join("/");
        if (!out.has(clean) && isVideoPage(clean)) out.set(clean, { url: clean, fileName: "" });
      } catch (_) {}
    };
    for (const root of roots) {
      root.querySelectorAll && root.querySelectorAll("a[href]").forEach(a => {
        push(a.href, a.getAttribute("download"), a.hasAttribute("download"));
        if (onSoundCloud) pushTrack(a.getAttribute("href"));
      });
      root.querySelectorAll && root.querySelectorAll(DATA_LINKS).forEach(n => {
        for (const key of ["href", "url", "download", "file", "link"]) {
          const v = n.getAttribute("data-" + key);
          if (v && v.length < 2048 && !/\s/.test(v)) push(v, "");
        }
      });
      if (!selectionOnly) {
        root.querySelectorAll("video[src], audio[src], video source[src], audio source[src]").forEach(m => {
          const src = m.getAttribute("src");
          if (src && !src.startsWith("blob:")) push(src, "");
        });
      }
    }
    if (selectionOnly) {
      const sel = window.getSelection();
      for (const link of linksInText(sel ? String(sel) : "")) if (!linkTexts.has(link)) push(link, "");
      for (const link of linksInText(selectedInTextBox())) push(link, "");
    }
    return Array.from(out.values()).map(l => ({ ...l, referer: window.location.href }));
  }

  // ---- "Download this video" bubbles ---------------------------------------
  // One button on every video of the page (also inside frames and shadow DOM),
  // placed over the video's top-right corner, draggable, with the quality menu.

  const TOP = window.top === window;

  const IMAGE_LIMIT = 256;
  const IMAGE_SCAN_LIMIT = 1500;
  const imageCache = new Map();
  let imagePage = "", imageGeneration = "", nextImageId = 0, imageTruncated = false, pendingImageScan = false;
  let imageGroups = new WeakMap(), nextImageGroup = 0;
  function imageDiscoveryOn() {
    return TOP && imageSettingsReady && settings.enabled && settings.imageDiscovery !== false &&
      !isExcludedHost(window.location.hostname);
  }
  function resetImageScope() {
    const current = window.location.href;
    if (current !== imagePage || !imageDiscoveryOn()) {
      imageCache.clear();
      hideImageArrow();
      imagePage = current;
      imageGeneration = Date.now().toString(36)+Math.random().toString(36).slice(2);
      nextImageId = 0;
      imageTruncated = false;
      imageGroups = new WeakMap();
      nextImageGroup = 0;
    }
  }
  function imageGroup(img) {
    const scope = img.closest?.('article,[role="article"]') || img.closest?.('figure');
    if (!scope) return "page";
    if (!imageGroups.has(scope)) imageGroups.set(scope,"group-"+(++nextImageGroup));
    return imageGroups.get(scope);
  }
  function imageVariantKey(url) {
    if (url.hostname !== "pbs.twimg.com" || !url.pathname.startsWith("/media/")) return url.href;
    const name = url.searchParams.get("name");
    if (name && /^(?:orig|large|medium|small|thumb|\d+x\d+)$/.test(name)) {
      const key = new URL(url.href);
      key.searchParams.delete("name");
      return key.href;
    }
    return url.href;
  }
  function recordImage(img) {
    resetImageScope();
    if (!imageDiscoveryOn() || img?.tagName !== "IMG" || !img.complete || !img.isConnected) return;
    const width = Number(img.naturalWidth), height = Number(img.naturalHeight);
    if (!Number.isFinite(width) || !Number.isFinite(height) || width < 120 || height < 120 || width*height < 25000) return;
    const rect = img.getBoundingClientRect();
    if (rect.width < 48 || rect.height < 48) return;
    const raw = String(img.currentSrc || "");
    if (!raw || raw.length > 8192) return;
    let url;
    try { url = new URL(raw, window.location.href); } catch (_) { return; }
    if (!/^https?:$/.test(url.protocol) || url.username || url.password || isExcludedHost(url.hostname)) return;
    const group = imageGroup(img);
    const key = group+"\n"+imageVariantKey(url);
    const old = imageCache.get(key);
    const originalVariant = url.hostname === "pbs.twimg.com" && url.searchParams.get("name") === "orig";
    if (old && (old.originalVariant || (!originalVariant && old.width*old.height >= width*height))) return old;
    if (!old && imageCache.size >= IMAGE_LIMIT) { imageTruncated = true; return; }
    const entry={id:old?.id || ++nextImageId,url:url.href,width,height,group,originalVariant};
    imageCache.set(key,entry);
    return entry;
  }
  let imageArrowHost=null, imageArrowNode=null, imageArrowEntry=null, imageArrowEpoch="", imageArrowBusy=false;
  function hideImageArrow() {
    imageArrowHost?.remove();
    imageArrowHost=null; imageArrowNode=null; imageArrowEntry=null;
  }
  function positionImageArrow() {
    if(!imageArrowHost || !imageArrowNode?.isConnected || !imageDiscoveryOn() || imageArrowEpoch!==imageGeneration) {hideImageArrow();return;}
    const r=imageArrowNode.getBoundingClientRect();
    if(r.bottom<=0||r.top>=innerHeight||r.right<=0||r.left>=innerWidth){hideImageArrow();return;}
    const tap=typeof matchMedia==="function"&&matchMedia("(pointer: coarse)").matches?44:34;
    imageArrowHost.style.left=Math.max(4,Math.min(innerWidth-tap-4,r.right-tap-4))+"px";
    imageArrowHost.style.top=Math.max(4,Math.min(innerHeight-tap-4,r.top+4))+"px";
  }
  function showImageArrow(img,entry) {
    if(imageArrowBusy) return;
    if(imageArrowNode===img&&imageArrowEntry?.id===entry.id&&imageArrowEpoch===imageGeneration){positionImageArrow();return;}
    hideImageArrow();
    imageArrowNode=img;imageArrowEntry=entry;imageArrowEpoch=imageGeneration;
    const host=document.createElement("fetchjet-image-button");
    host.style.cssText="all:initial;position:fixed;z-index:2147483647";
    const root=host.attachShadow({mode:"closed"});
    const style=document.createElement("style");
    style.textContent=`button{font:700 12px/1.3 system-ui;color:white;border:0;border-radius:999px;background:linear-gradient(135deg,#6366f1,#a855f7);height:34px;width:34px;cursor:pointer;box-shadow:0 2px 8px #0007;display:flex;align-items:center;justify-content:center;position:relative}button span{font-size:18px}button:focus-visible{outline:2px solid white;outline-offset:2px}button:disabled{opacity:.6}button:hover::after,button:focus-visible::after{content:attr(aria-label);position:absolute;right:100%;margin-right:5px;padding:7px 8px;background:#0f172a;border-radius:8px;white-space:nowrap}@media(pointer:coarse){button{width:44px;height:44px}button::after{display:none}}`;
    const button=document.createElement("button");
    button.setAttribute("type","button");button.setAttribute("aria-label",fjT("menuImage"));button.title=fjT("menuImage");
    const mark=document.createElement("span");mark.textContent="↓";button.append(mark);
    button.addEventListener("click",async e=>{
      if(!e.isTrusted||imageArrowBusy)return;
      e.preventDefault();e.stopPropagation();
      const target=imageArrowNode,epoch=imageArrowEpoch;
      const selected=recordImage(target);
      if(!selected||epoch!==imageGeneration||selected.id!==imageArrowEntry?.id){hideImageArrow();return;}
      imageArrowBusy=true;button.disabled=true;
      try {
        const r=await api.runtime.sendMessage({action:"submitPageImages",generation:epoch,ids:[selected.id]});
        button.title=r?.handedOff?fjT("popupOpened"):r?.ok?(r.already&&!r.accepted?fjT("popupImagesAlready",{n:r.already}):fjT("popupSent")):r?.uncertain?fjT("popupImagesUncertain"):fjT("popupCouldNotSend");
        button.setAttribute("aria-label",button.title);
        mark.textContent=r?.ok?"✓":"!";
      } catch (_) {button.title=fjT("popupImagesUncertain");mark.textContent="!";}
      finally {imageArrowBusy=false;button.disabled=false;}
    });
    root.append(style,button);document.documentElement.appendChild(host);imageArrowHost=host;positionImageArrow();
  }
  function hoverImage(e) {
    if(!e.isTrusted||!imageDiscoveryOn())return;
    const path=e.composedPath?.()||[e.target];
    if(imageArrowHost&&path.includes(imageArrowHost))return;
    const img=path.find(n=>n?.tagName==="IMG");
    const entry=recordImage(img);
    if(entry)showImageArrow(img,entry);else if(!imageArrowBusy)hideImageArrow();
  }
  document.addEventListener("pointerover",hoverImage,true);
  document.addEventListener("focusin",hoverImage,true);
  addEventListener("scroll",positionImageArrow,{passive:true,capture:true});
  addEventListener("resize",positionImageArrow,{passive:true});
  function scanImages() {
    resetImageScope();
    if (!imageDiscoveryOn()) return;
    let scanned = 0;
    const scanDoc = (doc) => {
      const imgs = doc?.images || [];
      for (let i = 0; i < imgs.length; i++) {
        if (scanned >= IMAGE_SCAN_LIMIT) { imageTruncated = true; return; }
        scanned++;
        recordImage(imgs[i]);
      }
      const frames = doc?.querySelectorAll ? doc.querySelectorAll("iframe") : [];
      for (let f = 0; f < frames.length && scanned < IMAGE_SCAN_LIMIT; f++) {
        try {
          const child = frames[f].contentDocument;
          if (child && child !== doc) scanDoc(child);
        } catch (_) {}
      }
    };
    scanDoc(document);
  }
  function scheduleImageScan() {
    resetImageScope();
    if (!imageDiscoveryOn() || pendingImageScan) return;
    pendingImageScan = true;
    setTimeout(()=>{pendingImageScan=false;scanImages();},150);
  }
  document.addEventListener("load",e=>{if(e.target?.tagName==="IMG") recordImage(e.target);},true);
  addEventListener("scroll",scheduleImageScan,{passive:true,capture:true});
  addEventListener("pageshow",scheduleImageScan);
  addEventListener("popstate",scheduleImageScan);
  addEventListener("hashchange",scheduleImageScan);
  try { new MutationObserver(records=>{if(window.location.href!==imagePage||records.some(r=>r.type==="attributes"&&r.target?.tagName==="IMG"||Array.from(r.addedNodes||[]).some(n=>n.tagName==="IMG"||n.querySelector?.("img")))) scheduleImageScan();}).observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:["src","srcset","sizes"]}); } catch (_) {}

  let items = [];            // what the background found for this tab (main video)
  const bubbles = new Map(); // video -> bubble
  let lastPage = "";

  // The site the user is on: a frame takes the tab's site, so "Hide on this site" and the
  // remembered button position follow the page, not the embedded player.
  function ancestorHost(top) {
    if (TOP) return location.hostname;
    try { const a = location.ancestorOrigins; if (a && a.length) return new URL(a[top ? a.length - 1 : 0]).hostname; } catch (_) {}
    try { if (document.referrer) return new URL(document.referrer).hostname; } catch (_) {}
    return top ? location.hostname : "";
  }
  const SITE = ancestorHost(true);
  // Google Drive covers its player frame with its own layer: the Drive page draws the button.
  const DRIVE_PLAYER = !TOP && ancestorHost(false) === "drive.google.com";
  const siteHidden = () => !!SITE && (settings.hiddenSites || []).includes(SITE);
  const buttonOff = () => !settingsReady || !settings.enabled || settings.pagePanel === false || siteHidden() || DRIVE_PLAYER;
  const CANVA_HOST = /(^|\.)canva\.(com|cn)$/i;
  const onCanvaDesign = () => CANVA_HOST.test(location.hostname) && /^\/design\//i.test(location.pathname);
  const canvaPage = () => onCanvaDesign() || (!TOP && CANVA_HOST.test(SITE));
  const isCanvaAnchor = (v) => !!v && v.tagName !== "VIDEO" && canvaPage();
  const CANVA_FILE = /^(.*?\.(?:mp4|m4v|mov|webm|mkv|avi|wmv|mpe?g|3gp|mp3|m4a|wav|aac|ogg|oga|flac))(?=$|[\s,;)\]])/i;
  const CANVA_AUDIO_NAME = /\.(mp3|m4a|wav|aac|ogg|oga|flac)$/i;
  function canvaName(f) {
    let name = (f.getAttribute("aria-label") || "").trim();
    if (!name) name = (f.getAttribute("aria-labelledby") || "").split(/\s+/).filter(Boolean).map((id) => { const e = document.getElementById(id); return e ? e.textContent || "" : ""; }).join(" ").trim();
    if (!name) name = (f.getAttribute("title") || "").trim();
    if (!name) { const c = f.querySelector("figcaption"); name = c ? (c.textContent || "").trim() : ""; }
    const m = CANVA_FILE.exec(name);
    return m ? m[1].trim() : "";
  }
  function canvaTokens(text, out) {
    let s = String(text || "");
    for (let i = 0; i < 2; i++) { try { s = decodeURIComponent(s); } catch (_) { break; } }
    for (const m of s.matchAll(/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/gi)) out.add(m[0].toLowerCase());
    for (const m of s.matchAll(/(?:^|[^A-Za-z0-9_-])([VM][A-Z][A-Za-z0-9_-]{9})(?=$|[^A-Za-z0-9_-])/g)) out.add(m[1]);
    for (const part of s.split(/[/:?&=#"'(), ]/)) {
      const seg = part.replace(/\.[A-Za-z0-9]{2,5}$/, "");
      if (/^[A-Za-z0-9_-]{16,}$/.test(seg) && /\d/.test(seg) && /[a-z]/i.test(seg)) out.add(seg);
    }
    return out;
  }
  const canvaNodes = (root) => [root, ...root.querySelectorAll("*")].slice(0, 300);
  const areaOf = (r) => Math.max(0, r.width) * Math.max(0, r.height);
  function canvaIds(root) {
    const ids = new Set();
    for (const e of canvaNodes(root)) {
      for (const a of e.attributes || []) {
        if (!/^(src|srcset|href|xlink:href|poster|style|data-[\w-]+)$/i.test(a.name)) continue;
        const v = String(a.value || "");
        if (v.length <= 4000) canvaTokens(v, ids);
      }
    }
    return [...ids].slice(0, 12);
  }
  function canvaThumb(root) {
    for (const e of canvaNodes(root)) {
      const src = e.tagName === "IMG" ? (e.getAttribute("src") || "") : "";
      if (/^https:/i.test(src)) return src;
      const m = /url\(\s*["']?(https:[^"')]+)/i.exec((e.getAttribute && e.getAttribute("style")) || "");
      if (m) return m[1];
    }
    return "";
  }
  function canvaPageInfo(f) {
    for (let e = f.parentElement, i = 0; e && i < 40; e = e.parentElement, i++) {
      if (e.getAttribute && e.getAttribute("role") === "group") {
        const label = e.getAttribute("aria-label") || "";
        const m = /(\d+)/.exec(label);
        if (m) return { n: Number(m[1]), title: label.replace(/^[^,،]*\d+\s*[,،]?\s*/, "").trim() };
      }
    }
    const r = f.getBoundingClientRect ? f.getBoundingClientRect() : null;
    if (r && r.width > 0 && r.height > 0) {
      const cx = r.left + r.width / 2, cy = r.top + r.height / 2;
      for (const g of document.querySelectorAll('[role="group"][aria-label]')) {
        const label = g.getAttribute("aria-label") || "";
        const m = /^\D{0,12}?(\d+)\s*[,،]/.exec(label);
        if (!m) continue;
        const q = g.getBoundingClientRect();
        if (cx >= q.left && cx <= q.right && cy >= q.top && cy <= q.bottom) return { n: Number(m[1]), title: label.slice(m[0].length).trim() };
      }
    }
    return { n: 0, title: "" };
  }
  const canvaPageOf = (f) => canvaPageInfo(f).n;
  const canvaVideoFigs = new WeakMap();
  function canvaVideoFigure(v) {
    const kept = canvaVideoFigs.get(v);
    if (kept && kept.page) return kept;
    const p = canvaPageInfo(v);
    if (kept && !p.n) return kept;
    const base = (p.title || document.title.replace(/\s+[-–]\s+[^-–]*$/, "") || "Canva").replace(/[\\/:*?"<>|]+/g, " ").trim();
    const fig = { el: v, name: `${base}${p.n ? ` - ${p.n}` : ""}.mp4`, page: p.n, synthetic: true };
    canvaVideoFigs.set(v, fig);
    return fig;
  }
  let canvaSent = "", canvaPicked = null, canvaClickAt = 0, canvaHover = null, canvaHoverLeft = 0, canvaPlaying = null, canvaVideo = null;
  function canvaScope(el) {
    let best = el;
    for (let e = el.parentElement, i = 0; e && i < 4; e = e.parentElement, i++) {
      if (e === document.body || e === document.documentElement) break;
      if ([...e.querySelectorAll('figure, [role="figure"]')].filter((f) => canvaName(f)).length !== 1) break;
      best = e;
    }
    return best;
  }
  const rectArr = (r) => [r.left, r.top, r.width, r.height].map((n) => Math.round(n || 0));
  const canvaLast = new Map();
  const canvaFrom = new WeakMap();
  let canvaVideos = [];
  function canvaUnion(el) {
    let l = Infinity, t = Infinity, r = -Infinity, b = -Infinity;
    for (const e of canvaNodes(el)) {
      if (e === el) continue;
      const q = e.getBoundingClientRect();
      if (areaOf(q) <= 0) continue;
      l = Math.min(l, q.left); t = Math.min(t, q.top); r = Math.max(r, q.right); b = Math.max(b, q.bottom);
    }
    return r > l && b > t ? { left: l, top: t, right: r, bottom: b, width: r - l, height: b - t } : null;
  }
  function canvaVideoRect(trace) {
    const list = [canvaVideo, ...canvaVideos.filter((v) => v !== canvaVideo && !v.paused && !v.ended)];
    for (const v of list) {
      if (!v || !v.isConnected) continue;
      const q = v.getBoundingClientRect();
      if (trace) trace.push(["video", rectArr(q)]);
      if (areaOf(q) > 0) return q;
    }
    return null;
  }
  function canvaMeasure(el, trace) {
    const name = canvaName(el), page = canvaPageOf(el), key = `${page}|${name}`;
    const done = (rect, from) => {
      if (from !== "last" && areaOf(rect) > 0) canvaLast.set(key, rect);
      canvaFrom.set(el, from);
      return rect;
    };
    const big = (q) => areaOf(q) < 0.6 * innerWidth * innerHeight;
    if (canvaPlaying && canvaPlaying.name === name && canvaPlaying.page === page) {
      const q = canvaVideoRect(trace);
      if (q) return done(q, "video");
    }
    const own = el.getBoundingClientRect();
    if (trace) trace.push(["figure", rectArr(own)]);
    if (areaOf(own) > 0) return done(own, "figure");
    const kids = canvaUnion(el);
    if (trace) trace.push(["children", kids ? rectArr(kids) : null]);
    if (kids) return done(kids, "children");
    const scope = canvaScope(el);
    if (scope !== el) {
      const q = scope.getBoundingClientRect();
      if (trace) trace.push(["wrapper", rectArr(q)]);
      if (areaOf(q) > 0 && big(q)) return done(q, "wrapper");
      const u = canvaUnion(scope);
      if (trace) trace.push(["wrapper-children", u ? rectArr(u) : null]);
      if (u && big(u)) return done(u, "wrapper-children");
    }
    const last = canvaLast.get(key);
    if (trace) trace.push(["last", last ? rectArr(last) : null]);
    if (last) return done(last, "last");
    return done(own, "none");
  }
  const canvaRect = (el) => canvaMeasure(el);
  const canvaShown = (el) => { const r = canvaRect(el); return areaOf(r) > 0 && r.bottom > 0 && r.top < innerHeight && r.right > 0 && r.left < innerWidth; };
  const canvaAnchors = new WeakMap();
  function canvaAnchor(el) {
    let a = canvaAnchors.get(el);
    if (!a) {
      a = { tagName: "FIGURE", el, getBoundingClientRect: () => canvaRect(el), contains: (n) => el.contains(n) };
      Object.defineProperty(a, "isConnected", { get: () => el.isConnected });
      canvaAnchors.set(el, a);
    }
    return a;
  }
  let canvaFollowing = false;
  function canvaFollow() {
    if (canvaFollowing) return;
    canvaFollowing = true;
    requestAnimationFrame(() => {
      canvaFollowing = false;
      let any = false;
      for (const b of bubbles.values()) if (b.video.el && !b.dismissed) { any = true; placeOne(b); }
      if (any) canvaFollow();
    });
  }
  const canvaDurations = new Map();
  function canvaFigureEls() {
    const out = [];
    for (const f of document.querySelectorAll('figure, [role="figure"]')) { const name = canvaName(f); if (name) out.push({ el: f, name, page: canvaPageOf(f) }); }
    return out;
  }
  function canvaFigureIn(path) {
    for (const n of path) {
      if (!n || !n.getAttribute || !(n.tagName === "FIGURE" || n.getAttribute("role") === "figure")) continue;
      const name = canvaName(n);
      if (name) return { el: n, name, page: canvaPageOf(n) };
    }
    return null;
  }
  function canvaFigureAt(x, y) {
    let best = null, size = Infinity;
    for (const f of canvaFigureEls()) {
      const r = canvaRect(f.el);
      if (areaOf(r) <= 0 || x < r.left || x > r.right || y < r.top || y > r.bottom) continue;
      if (areaOf(r) < size) { best = f; size = areaOf(r); }
    }
    return best;
  }
  function canvaInfo(f) {
    const r = canvaRect(f.el);
    let ids = canvaIds(f.el), thumb = canvaThumb(f.el);
    if (!ids.length || !thumb) {
      const scope = canvaScope(f.el);
      if (scope !== f.el) { if (!ids.length) ids = canvaIds(scope); if (!thumb) thumb = canvaThumb(scope); }
    }
    return { name: f.name, page: f.page, ids, thumb, duration: canvaDurations.get(f.el) || 0, visible: canvaShown(f.el), box: rectArr(r), boxFrom: canvaFrom.get(f.el) || "" };
  }
  function reportCanva(extra) {
    if (!onCanvaDesign()) return;
    const figures = canvaFigureEls().map(canvaInfo);
    const key = JSON.stringify(figures.map((f) => [f.name, f.page, f.ids, f.thumb, f.duration, f.visible]));
    if (!extra && (!figures.length || key === canvaSent)) return;
    canvaSent = key;
    try { api.runtime.sendMessage({ action: "canvaFigures", figures, ...(extra || {}) }).catch(() => {}); } catch (_) {}
  }
  function canvaFigureOf(v) {
    const all = canvaFigureEls();
    for (const f of all) if (f.el.contains(v)) return f;
    const r = v.getBoundingClientRect();
    let best = null, area = 0;
    for (const f of all) {
      const q = canvaRect(f.el);
      const a = Math.max(0, Math.min(r.right, q.right) - Math.max(r.left, q.left)) * Math.max(0, Math.min(r.bottom, q.bottom) - Math.max(r.top, q.top));
      if (a > area) { best = f; area = a; }
    }
    if (best && area >= 0.3 * areaOf(r)) return best;
    if (canvaPicked && canvaPicked.el.isConnected) return canvaPicked;
    const videos = all.filter((f) => !CANVA_AUDIO_NAME.test(f.name));
    const shown = videos.filter((f) => canvaShown(f.el));
    if (shown.length === 1) return shown[0];
    if (!shown.length && videos.length === 1) return videos[0];
    return canvaVideoFigure(v);
  }
  const canvaSeen = new WeakMap();
  const canvaHooked = new WeakSet();
  function canvaPlayed(v, polled) {
    if (!onCanvaDesign() || !v || v.tagName !== "VIDEO") return;
    const src = v.currentSrc || v.src || "";
    if (canvaSeen.get(v) === src) return;
    canvaSeen.set(v, src);
    canvaPlaying = null;
    canvaVideo = v;
    const f = canvaFigureOf(v);
    if (f) {
      canvaPlaying = f;
      if (v.duration > 0 && isFinite(v.duration)) canvaDurations.set(f.el, v.duration);
    }
    const at = Date.now();
    const since = at - canvaClickAt < 15000 ? canvaClickAt : at - (polled ? 5000 : 3000);
    const duration = v.duration > 0 && isFinite(v.duration) ? v.duration : 0;
    const named = f && !(f.synthetic && !f.page);
    reportCanva({ play: { name: named ? f.name : "", page: named ? f.page : 0, ids: f && !f.synthetic ? canvaInfo(f).ids : [], duration, at, since } });
    place();
  }
  function canvaWatch() {
    if (!onCanvaDesign()) return;
    canvaVideos = allVideos().filter((v) => v.tagName === "VIDEO");
    for (const v of canvaVideos) {
      if (!canvaHooked.has(v)) {
        canvaHooked.add(v);
        for (const t of ["play", "playing"]) v.addEventListener(t, () => canvaPlayed(v, false));
      }
      if (!v.paused && !v.ended) canvaPlayed(v, true);
    }
  }
  addEventListener("pointerdown", (e) => {
    if (!e.isTrusted || !onCanvaDesign()) return;
    canvaClickAt = Date.now();
    const f = canvaFigureIn(e.composedPath ? e.composedPath() : []) || canvaFigureAt(e.clientX, e.clientY);
    if (f) canvaPicked = f;
  }, true);
  addEventListener("mouseover", (e) => {
    if (!onCanvaDesign()) return;
    const path = e.composedPath ? e.composedPath() : [];
    for (const b of bubbles.values()) if (path.includes(b.host)) { canvaHoverLeft = 0; return; }
    const f = canvaFigureIn(path) || (typeof e.clientX === "number" ? canvaFigureAt(e.clientX, e.clientY) : null);
    if (!f) { if (canvaHover && !canvaHoverLeft) canvaHoverLeft = Date.now(); return; }
    const changed = !canvaHover || canvaHover.name !== f.name || canvaHover.page !== f.page || canvaHoverLeft;
    canvaHover = f; canvaHoverLeft = 0;
    if (changed) place();
  }, true);
  for (const t of ["play", "playing"]) document.addEventListener(t, (e) => canvaPlayed(e.target, false), true);
  function canvaItemsFor(f) {
    const mine = items.filter((i) => i.canva && i.figure === f.name && (!i.page || !f.page || i.page === f.page));
    if (mine.length) return mine.map((i) => ({ ...i, title: f.name }));
    const free = items.filter((i) => i.canva && !i.figure && !i.disabled).map((i) => ({ ...i, title: f.name, bindTo: { name: f.name, page: f.page } }));
    return free.length ? free : [{ label: fjT("itemCanvaWait"), sub: fjT("itemCanvaWaitSub"), disabled: true, title: f.name }];
  }
  function placeCanva() {
    const figs = onCanvaDesign() ? canvaFigureEls() : [];
    if (canvaPlaying && canvaPlaying.synthetic && canvaPlaying.el.isConnected && !figs.some((f) => f.name === canvaPlaying.name && f.page === canvaPlaying.page)) figs.push(canvaPlaying);
    const targets = [];
    if (canvaHover && (!canvaHoverLeft || Date.now() - canvaHoverLeft < 1500)) targets.push(canvaHover);
    if (canvaPicked) targets.push(canvaPicked);
    if (canvaPlaying) targets.push(canvaPlaying);
    for (const b of bubbles.values()) if (b.open && b.video.fig) targets.push(b.video.fig);
    for (const i of items) if (i.canva && i.playing && i.figure) targets.push({ name: i.figure, page: i.page || 0 });
    const wanted = (f) => targets.some((x) => x.name === f.name && (!x.page || !f.page || x.page === f.page));
    const keep = new Set(figs.filter(wanted).map((f) => f.el));
    for (const [v, b] of bubbles) if (!v.el || !keep.has(v.el)) { b.host.remove(); bubbles.delete(v); }
    for (const f of figs) {
      if (!keep.has(f.el)) continue;
      const a = canvaAnchor(f.el);
      a.fig = { name: f.name, page: f.page };
      const b = bubbles.get(a) || makeBubble(a);
      const own = canvaItemsFor(f);
      const sig = JSON.stringify(own.map((i) => [i.url, i.fileName, i.sub, i.label]));
      if (b.canvaSig !== sig) { b.canvaSig = sig; b.own = own; renderOne(b); }
      if (!b.dismissed) placeOne(b);
    }
    if (bubbles.size) canvaFollow();
  }
  async function hideSite() {
    if (!SITE) return;
    try {
      const r = await api.runtime.sendMessage({ action: "hideSite" });
      if (!r || r.ok !== true) return;
      const hiddenSites = [...new Set([...(settings.hiddenSites || []), SITE])];
      settings = { ...settings, hiddenSites };
      removeAll();
    } catch (_) {}
  }

  // Where the user dragged the button, per site: [x, y] as parts of the video's width / height.
  let spot = null;
  const readSpot = (all) => { const p = all && all[SITE]; spot = Array.isArray(p) && p.length === 2 ? p : null; };
  try { api.storage.local.get("buttonSpots").then((r) => { readSpot(r && r.buttonSpots); bubbles.forEach(b => placeOne(b)); }).catch(() => {}); } catch (_) {}
  function saveSpot() {
    if (!SITE || !spot) return;
    const mine = spot;
    try {
      api.storage.local.get("buttonSpots").then((r) => api.storage.local.set({ buttonSpots: { ...((r && r.buttonSpots) || {}), [SITE]: mine } })).catch(() => {});
    } catch (_) {}
  }

  // A Google Drive file page: the file itself can be handed to the app as a plain download.
  function driveId() {
    try {
      const u = new URL(location.href);
      if (!/^(drive|docs)\.google\.com$/i.test(u.hostname)) return "";
      const m = /\/file\/d\/([\w-]{10,})/.exec(u.pathname);
      if (m) return m[1];
      const id = /(^|\/)(uc|open)$/.test(u.pathname) ? (u.searchParams.get("id") || "") : "";
      return /^[\w-]{10,}$/.test(id) ? id : "";
    } catch (_) { return ""; }
  }
  let fileHero = null;
  function driveHero() {
    if (!driveId()) return (fileHero = null);
    const shown = (e) => {
      if (!e.isConnected) return false;
      const r = e.getBoundingClientRect();
      return r.width >= 200 && r.height >= 100 && r.bottom > 60 && r.top < innerHeight - 60 &&
        (!e.checkVisibility || e.checkVisibility({ visibilityProperty: true, checkVisibilityCSS: true }));
    };
    if (fileHero && shown(fileHero)) return fileHero;
    let best = null, area = 0;
    for (const sel of ["video, iframe", "img, canvas, embed, object"]) {
      for (const e of document.querySelectorAll(sel)) {
        if (!shown(e)) continue;
        const r = e.getBoundingClientRect();
        if (r.width * r.height > area) { best = e; area = r.width * r.height; }
      }
      if (best) break;
    }
    return (fileHero = best);
  }
  const isFileAnchor = (v) => v === fileHero && !/^(VIDEO|IFRAME)$/.test(v.tagName);

  let zoomEl = null;
  const zoomRecording = () => /(^|\.)zoom\.us$/i.test(location.hostname) && /^\/rec\/(play|share)\//i.test(location.pathname);
  const isZoomMedia = (v) => !!v && v.tagName === "VIDEO" && zoomRecording() && /^https?:/i.test(v.currentSrc || v.src || "") &&
    /\.(m4a|mp3|aac|ogg|opus|wav)(\?|$)/i.test(new URL(v.currentSrc || v.src, location.href).pathname + "?");
  function zoomAudio() {
    try {
      if (!/(^|\.)zoom\.us$/i.test(location.hostname) || !/^\/rec\/(play|share)\//i.test(location.pathname)) return null;
      for (const m of document.querySelectorAll("audio, video")) {
        if (!/^https?:/i.test(m.currentSrc || m.src || "")) continue;
        const r = m.getBoundingClientRect();
        if (m.tagName === "VIDEO" && r.width >= 200 && r.height >= 100) return null;
        return m;
      }
      return null;
    } catch (_) { return null; }
  }
  function zoomHero() {
    const a = zoomAudio();
    if (!a) return (zoomEl = null);
    let e = a.parentElement;
    for (let i = 0; e && i < 8; i++, e = e.parentElement) {
      const r = e.getBoundingClientRect();
      if (r.width >= 200 && r.height >= 100) return (zoomEl = e);
    }
    return (zoomEl = null);
  }

  function fmtSize(n) {
    if (!n) return "";
    const u = ["B", "KB", "MB", "GB"]; let i = 0;
    while (n >= 1024 && i < u.length - 1) { n /= 1024; i++; }
    return `${n.toFixed(i ? 1 : 0)} ${u[i]}`;
  }
  const sanitizeTitle = (t) => (t || "").replace(/^\(\d+\)\s*/, "").replace(/\s*-\s*YouTube\s*$/i, "").replace(/^Course[:_]\s*/i, "")
    .replace(/[<>:"/\\|?*\u0000-\u001f]/g, "_").replace(/\s+/g, " ").trim().slice(0, 120);
  const textOf = (sel) => { try { const e = document.querySelector(sel); return e ? (e.textContent || "").trim() : ""; } catch (_) { return ""; } };
  // The name of what is playing, not of the whole page: course sites show the course in the
  // tab title and the current lesson only in the playlist / heading.
  const mediaTitle = () => {
    const h = location.hostname;
    let t = "";
    if (/udemy\.com$/.test(h)) {
      t = textOf('[class*="curriculum-item-link--is-current"] [data-purpose="item-title"]') ||
          textOf('[aria-current="true"] [data-purpose="item-title"]') ||
          textOf('[data-purpose="curriculum-item-title"]');
    } else if (/coursera\.org$/.test(h) || /linkedin\.com$/.test(h) || /skillshare\.com$/.test(h) || /pluralsight\.com$/.test(h)) {
      t = textOf("h1");
    }
    if (!t) {
      // YouTube and most sites: the tab title is the video's; an <h1> may be an ad or a header.
      const og = /youtube\.com$|youtu\.be$/.test(h) ? null : document.querySelector('meta[property="og:title"]');
      t = document.title || (og && og.content) || "";
    }
    return sanitizeTitle(t) || "video";
  };
  const cleanTitle = mediaTitle;

  // Videos of the page, also those inside shadow DOM (players built as web components).
  let shadowVideos = [], deepRound = 0;
  function collectShadow(root, out, depth) {
    if (depth > 6) return;
    for (const el of root.querySelectorAll("*")) {
      const sr = el.shadowRoot;
      if (!sr) continue;
      out.push(...sr.querySelectorAll("video"));
      collectShadow(sr, out, depth + 1);
    }
  }
  const AUDIO_HERO = [[/soundcloud\.com\//i, () => {
    const h1 = document.querySelector("main h1");
    return document.querySelector(".fullListenHero") || (h1 && h1.closest("section"));
  }]];
  function audioPageUrl() {
    try {
      const u = new URL(location.href);
      if (/(^|\.)soundcloud\.com$/i.test(u.hostname)) return "https://soundcloud.com" + u.pathname.replace(/^\/n\//, "/");
    } catch (_) {}
    return location.href;
  }
  function audioHero() {
    const page = audioPageUrl();
    if (!isVideoPage(page)) return null;
    for (const [re, find] of AUDIO_HERO) if (re.test(page)) return find();
    return null;
  }
  function allVideos() {
    const list = [...document.querySelectorAll("video")];
    if (deepRound++ % 4 === 0) { const found = []; try { collectShadow(document, found, 0); } catch (_) {} shadowVideos = found; }
    for (const v of shadowVideos) if (v.isConnected && !list.includes(v)) list.push(v);
    for (const hero of [audioHero(), driveHero(), zoomHero()]) if (hero && !list.includes(hero)) list.push(hero);
    return list;
  }
  // The video the user is watching: a playing one first, else the biggest on screen.
  function biggestVideo() {
    let best = null, score = 0;
    for (const v of allVideos()) {
      const r = v.getBoundingClientRect();
      if (r.width < 200 || r.height < 100) continue;
      const visible = Math.max(0, Math.min(r.bottom, innerHeight) - Math.max(r.top, 0));
      if (visible < 60) continue;
      const sc = r.width * visible * (!v.paused && !v.ended ? 4 : 1);
      if (sc > score) { best = v; score = sc; }
    }
    return best;
  }
  const playing = (v) => !v.paused && !v.ended && v.duration > 3;
  const isMain = (v) => TOP && v === biggestVideo();
  function directSrc(video) {
    const src = video.currentSrc || video.src || "";
    return /^https?:/i.test(src) && !/\.m3u8|\.mpd/i.test(src) ? src : "";
  }

  // Pages that are one video: their own address is the best link for it.
  const VIDEO_PAGE = [
    /youtube\.com\/(watch|shorts\/|live\/|embed\/)/i, /youtube-nocookie\.com\/embed\//i, /youtu\.be\//i,
    /tiktok\.com\/@[^/]+\/(video|photo)\//i, /instagram\.com\/(reels?|p|tv)\//i,
    /facebook\.com\/(.+\/videos\/|watch|reel\/|share\/[vr]\/|plugins\/video)/i, /fb\.watch\//i,
    /(twitter|x)\.com\/[^/]+\/status\//i, /vimeo\.com\/\d+/i, /player\.vimeo\.com\/video\//i,
    /dailymotion\.com\/(video\/|embed\/video\/)/i, /dai\.ly\//i, /reddit\.com\/r\/[^/]+\/comments\//i,
    /twitch\.tv\/(videos\/|[^/]+\/clip\/)/i, /clips\.twitch\.tv\//i, /pinterest\.[a-z.]+\/pin\//i,
    /snapchat\.com\/(spotlight|add)\//i, /linkedin\.com\/(posts|feed\/update)\//i, /streamable\.com\//i, /rumble\.com\//i, /odysee\.com\//i,
    /9gag\.com\/gag\//i, /kick\.com\/[^/]+\/(videos|clips)\//i,
    /soundcloud\.com\/(?!(you|discover|stream|search|upload|charts|pages|settings|messages|notifications|tags|getstarted|company|jobs|imprint|terms-of-use|creators|artists|people|popular|feed|library|n)\/)[^/?#]+\/(?!(tracks|albums|reposts|likes|followers|following|popular-tracks|comments|spotlight|toptracks)(?:[/?#]|$))[^/?#]+/i
  ];
  const isVideoPage = (u) => VIDEO_PAGE.some(r => r.test(u));
  // In feeds (Facebook, Instagram, X...) many videos share a page: the post link next to the video.
  function ownLinkInfo(video) {
    let el = video;
    for (let depth = 0; el && depth < 12; depth++) {
      const links = el.querySelectorAll ? el.querySelectorAll("a[href]") : [];
      const found = new Set();
      for (const a of links) {
        if (isVideoPage(a.href)) found.add(a.href.split("#")[0]);
        if (found.size > 1) return { url: "", ambiguous: true };
      }
      if (found.size === 1) return { url: [...found][0], ambiguous: false };
      if (el.tagName === "ARTICLE") break;
      el = el.parentElement || (el.parentNode && el.parentNode.host) || null;
    }
    if (!TOP && isVideoPage(location.href)) return { url: location.href, ambiguous: false };
    return { url: "", ambiguous: false };
  }
  const ownLink = (video) => ownLinkInfo(video).url;
  function videoPageTarget(b) {
    if (b.link) return b.link;
    const info = ownLinkInfo(b.video);
    if (info.url) return info.url;
    if (info.ambiguous || !TOP) return "";
    if (isVideoPage(location.href)) return location.href;
    const vids = allVideos().filter((v) => v.tagName === "VIDEO");
    return vids.length === 1 && vids[0] === b.video ? location.href : "";
  }
  const linkFor = (video) => isVideoPage(location.href) ? location.href : (ownLink(video) || location.href);

  // A player that asks the browser for a decryption key (DRM): nothing on the page can be downloaded.
  let drmFor = "";
  function reportDrm() {
    if (drmFor === location.href) return;
    drmFor = location.href;
    try {
      api.runtime.sendMessage({ action: "drmSeen" }).then(() => {
        for (const b of bubbles.values()) {
          if (!b.own || b.loading) continue;
          b.own = null;
          if (b.open) lookUp(b); else renderOne(b);
        }
      }).catch(() => {});
    } catch (_) {}
  }
  function checkDrm() {
    for (const v of document.querySelectorAll("video, audio")) if (v.mediaKeys) return reportDrm();
  }
  document.addEventListener("encrypted", reportDrm, true);

  // Tell the background which video page is being watched, so it asks yt-dlp for the qualities.
  function watchVideos() {
    if (!settings.enabled) return;
    if (canvaPage()) { canvaWatch(); reportCanva(); return; }
    checkDrm();
    const v = biggestVideo();
    if (!v) return;
    if (isFileAnchor(v) || v === zoomEl || (v.paused && !(v.duration > 3) && !v.currentSrc)) return;
    const page = v.tagName !== "VIDEO" ? audioPageUrl() : TOP ? linkFor(v) : (isVideoPage(location.href) ? location.href : "");
    const key = (TOP ? "" : "frame:") + page;
    if (key === lastPage) return;
    lastPage = key;
    try { api.runtime.sendMessage({ action: "videoSeen", page, frame: !TOP }).catch(() => {}); } catch (_) {}
  }

  const STYLE = `
    :host { all: initial; }
    .wrap { font: 12px/1.3 -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; color: #e2e8f0; display: inline-block; }
    /* Compact round icon in the app's colours; the label only appears on hover so it
       covers as little of the video as possible. */
    .btn { position: relative; display: inline-flex; align-items: center; color: #fff; background: linear-gradient(135deg, #6366f1, #a855f7); border-radius: 999px; box-shadow: 0 2px 10px rgba(0,0,0,.5), 0 0 0 1.5px rgba(255,255,255,.35); font-weight: 700; opacity: .82; user-select: none; white-space: nowrap; transition: opacity .15s, padding .15s; }
    .btn:hover, .btn.open, .btn.drag { opacity: 1; }
    .part { display: inline-flex; align-items: center; gap: 0; padding: 0; width: 34px; height: 34px; justify-content: center; cursor: grab; border-radius: 999px; }
    .btn.drag .part { cursor: grabbing; }
    .ico { width: 18px; height: 18px; flex: none; }
    #label { display: none; font-size: 12px; padding-right: 10px; }
    .btn:hover #label, .btn.open #label { display: inline; }
    .btn:hover .part, .btn.open .part { width: auto; padding: 0 6px 0 9px; gap: 6px; }
    .btn:focus-visible { opacity: 1; outline: 2px solid #fff; outline-offset: 2px; }
    .btn:focus-visible #label { display: inline; }
    .btn:focus-visible .part { width: auto; padding: 0 6px 0 9px; gap: 6px; }
    .item:focus-visible, .act:focus-visible, .cut:focus-visible { outline: 2px solid #38bdf8; outline-offset: -2px; }
    .go { display: inline-flex; align-items: center; justify-content: center; width: 30px; height: 34px; cursor: pointer; border-left: 1px solid rgba(255,255,255,.28); border-radius: 0 999px 999px 0; }
    .go:hover { background: rgba(255,255,255,.18); }
    .go .arrow { width: 16px; height: 16px; flex: none; }
    .go:focus-visible { outline: 2px solid #fff; outline-offset: -3px; }
    .wrap[dir="rtl"] .go { border-left: 0; border-right: 1px solid rgba(255,255,255,.28); border-radius: 999px 0 0 999px; }
    .wrap[dir="rtl"] .go .arrow { transform: scaleX(-1); }
    .count { position: absolute; top: -5px; right: -5px; min-width: 16px; height: 16px; padding: 0 4px; border-radius: 8px; background: #0f172a; color: #fff; font-size: 10px; line-height: 16px; text-align: center; border: 1.5px solid #a855f7; display: none; }
    .count.on { display: block; }
    .side { position: absolute; top: -7px; left: -7px; width: 16px; height: 16px; border-radius: 50%; background: #0f172a; color: #e2e8f0; font-size: 9px; line-height: 16px; text-align: center; cursor: pointer; display: none; border: 1px solid rgba(255,255,255,.3); }
    .btn:hover .side { display: block; }
    .side:hover { background: #ef4444; }
    .spin { width: 14px; height: 14px; border: 2px solid rgba(255,255,255,.4); border-top-color: #fff; border-radius: 50%; animation: r .8s linear infinite; }
    @keyframes r { to { transform: rotate(360deg); } }
    .spin.row { display: inline-block; border-color: rgba(148,163,184,.35); border-top-color: #818cf8; }
    .wrap { position: relative; }
    .wrap.start .list { right: auto; left: 0; }
    .list { position: absolute; right: 0; top: 40px; width: 340px; background: #0f172a; color: #f1f5f9; border: 1px solid rgba(255,255,255,.12); border-radius: 10px; box-shadow: 0 12px 40px rgba(0,0,0,.55); max-height: 380px; overflow-y: auto; }
    .head { padding: 8px 12px; background: #141a2e; border-bottom: 1px solid rgba(255,255,255,.08); font-weight: 700; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .item { padding: 8px 12px; cursor: pointer; border-bottom: 1px solid rgba(255,255,255,.05); display: flex; gap: 8px; }
    .item:last-child { border-bottom: 0; }
    .item:hover { background: #1e293b; }
    .item.off { cursor: default; opacity: .65; }
    .item.off:hover { background: transparent; }
    .foot { justify-content: center; color: #94a3b8; font-size: 11px; padding: 6px 12px; }
    .num { color: #94a3b8; min-width: 18px; text-align: right; }
    .cut { margin-left: auto; align-self: center; flex: 0 0 auto; width: 28px; height: 28px; border-radius: 8px; border: 1px solid rgba(255,255,255,.12); background: transparent; color: #cbd5e1; cursor: pointer; font-size: 14px; line-height: 26px; text-align: center; }
    .cut:hover { background: #334155; color: #fff; }
    .body { flex: 1; min-width: 0; }
    .t { font-weight: 600; display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
    .s { color: #94a3b8; font-size: 11px; overflow-wrap: anywhere; }
    .tag { font-size: 10px; font-weight: 800; padding: 0 5px; border-radius: 4px; background: #334155; color: #fff; line-height: 15px; }
    .tag.HD { background: #15803d; } .tag.FullHD { background: #1d4ed8; } .tag.K2 { background: #6d28d9; } .tag.K4 { background: #c2410c; } .tag.K8 { background: #b91c1c; }
    .all { color: #a5b4fc; font-weight: 700; }
    .msg { padding: 10px 12px; color: #4ade80; }
    .msg.err { color: #f87171; }
    .wrap[dir="rtl"] .s { text-align: right; }
    .wrap[data-theme="light"] { color: #0f172a; }
    .wrap[data-theme="light"] .btn { color: #3730a3; background: linear-gradient(135deg, #e0e7ff, #f5e8ff); box-shadow: 0 2px 10px rgba(15,23,42,.28), 0 0 0 1.5px rgba(99,102,241,.55); }
    .wrap[data-theme="light"] .ico path { fill: #3730a3; }
    .wrap[data-theme="light"] .arrow path { stroke: #3730a3; }
    .wrap[data-theme="light"] .go { border-color: rgba(67,56,202,.35); }
    .wrap[data-theme="light"] .go:hover { background: rgba(67,56,202,.12); }
    .wrap[data-theme="light"] .go:focus-visible { outline-color: #4338ca; }
    .wrap[data-theme="light"] .spin { border-color: rgba(67,56,202,.3); border-top-color: #4338ca; }
    .wrap[data-theme="light"] .btn:focus-visible { outline-color: #4338ca; }
    .wrap[data-theme="light"] .list { background: #ffffff; color: #0f172a; border-color: rgba(15,23,42,.14); box-shadow: 0 12px 40px rgba(15,23,42,.25); }
    .wrap[data-theme="light"] .head { background: #f1f5f9; border-bottom-color: rgba(15,23,42,.10); }
    .wrap[data-theme="light"] .item { border-bottom-color: rgba(15,23,42,.08); }
    .wrap[data-theme="light"] .item:hover { background: #eef2ff; }
    .wrap[data-theme="light"] .item.off:hover { background: transparent; }
    .wrap[data-theme="light"] .foot, .wrap[data-theme="light"] .num, .wrap[data-theme="light"] .s { color: #64748b; }
    .wrap[data-theme="light"] .cut { border-color: rgba(15,23,42,.18); color: #334155; }
    .wrap[data-theme="light"] .cut:hover { background: #e2e8f0; color: #0f172a; }
    .wrap[data-theme="light"] .tag { background: #e2e8f0; color: #0f172a; }
    .wrap[data-theme="light"] .all { color: #4338ca; }
    .wrap[data-theme="light"] .msg { color: #15803d; }
    .wrap[data-theme="light"] .msg.err { color: #b91c1c; }
    .wrap[data-theme="light"] .count { background: #ffffff; color: #0f172a; }
    .wrap[data-theme="light"] .side { background: #ffffff; color: #0f172a; border-color: rgba(15,23,42,.25); }
    .wrap[data-theme="light"] .side:hover { background: #ef4444; color: #fff; }
    .act { margin-top: 6px; display: inline-block; background: #6366f1; color: #fff; border-radius: 6px; padding: 4px 10px; cursor: pointer; }
    /* The labelled bar (a mouse and room for it): the words are always there, close is its last part. */
    .wrap.bar .btn { border-radius: 8px; opacity: .96; }
    .wrap.bar .btn:hover, .wrap.bar .btn.open, .wrap.bar .btn.drag { opacity: 1; }
    .wrap.bar .part, .wrap.bar .btn:hover .part, .wrap.bar .btn.open .part, .wrap.bar .btn:focus-visible .part { width: auto; height: 30px; padding: 0 12px 0 10px; gap: 7px; border-radius: 8px; }
    .wrap.bar #label { display: inline; padding: 0; font-size: 12.5px; }
    .wrap.bar .ico { width: 16px; height: 16px; }
    .wrap.bar .go { height: 30px; border-radius: 0; }
    .wrap.bar .side, .wrap.bar .btn:hover .side { position: static; display: inline-flex; align-items: center; justify-content: center; width: 28px; height: 30px; font-size: 11px; line-height: 30px; background: transparent; color: inherit; border: 0; border-inline-start: 1px solid rgba(255,255,255,.28); border-radius: 0; border-start-end-radius: 8px; border-end-end-radius: 8px; }
    .wrap.bar .side:hover, .wrap.bar .btn .side:hover { background: #ef4444; color: #fff; }
    .wrap.bar .list { top: 36px; }
    .wrap.bar[data-theme="light"] .side { background: transparent; color: #3730a3; border-color: rgba(67,56,202,.35); }
    .wrap.bar[data-theme="light"] .btn .side:hover { background: #ef4444; color: #fff; }
    /* The page above this frame shows the bar: only the menu is drawn here, under it. */
    .wrap.remote { visibility: hidden; }
    .wrap.above .list { top: auto; bottom: calc(100% + 6px); }
    @media (hover: hover) and (pointer: fine) {
      .wrap .btn, .wrap.bar .btn { flex-direction: row-reverse; border-radius: 999px; }
      .wrap[dir="rtl"] .btn, .wrap.bar[dir="rtl"] .btn { flex-direction: row; }
      .wrap .btn .part, .wrap.bar .btn .part { flex-direction: row-reverse; width: auto; min-width: 34px; height: 34px; padding: 0; gap: 0; }
      .wrap[dir="rtl"] .btn .part, .wrap.bar[dir="rtl"] .btn .part { flex-direction: row; }
      .wrap .btn #label, .wrap.bar .btn #label { display: inline-block; padding: 0; max-width: 0; overflow: hidden; opacity: 0; transition: max-width .15s, opacity .15s, padding .15s; }
      .wrap .btn:is(:hover,:focus-within,.open) #label { max-width: 180px; padding-inline: 8px; opacity: 1; text-overflow: ellipsis; }
      .wrap .btn .go, .wrap.bar .btn .go { max-width: 0; height: 34px; border: 0; opacity: 0; overflow: hidden; visibility: hidden; border-radius: 999px; transition: max-width .15s, opacity .15s; }
      .wrap .btn:is(:hover,:focus-within,.open) .go { max-width: 30px; opacity: 1; visibility: visible; }
      .wrap.bar .btn .side { max-width: 0; height: 34px; border: 0; opacity: 0; overflow: hidden; visibility: hidden; transition: max-width .15s, opacity .15s; }
      .wrap.bar .btn:is(:hover,:focus-within,.open) .side { max-width: 28px; opacity: 1; visibility: visible; }
      .wrap .btn:focus-within { opacity: 1; }
      .wrap.bar .list { top: 40px; }
      @media (prefers-reduced-motion: reduce) {
        .wrap .btn #label, .wrap .btn .go, .wrap.bar .btn .side { transition: none; }
      }
    }
    @media (pointer: coarse) {
      .wrap .btn, .wrap .part, .wrap .go { min-height: 44px; }
      .wrap .part, .wrap .go { min-width: 44px; }
    }`;

  function layer() {
    const f = document.fullscreenElement || document.webkitFullscreenElement;
    return f && f.tagName !== "VIDEO" ? f : document.documentElement;
  }
  // The browser's top layer: above every z-index, so a see-through advert layer that a page lays
  // over everything cannot take the presses. Moving the element closes it, so it is asked again.
  function lift(host) {
    if (!host.showPopover || !host.isConnected) return;
    try {
      if (!host.hasAttribute("popover")) host.setAttribute("popover", "manual");
      if (!host.matches(":popover-open")) host.showPopover();
    } catch (_) {}
  }
  const el = (tag, props = {}, ...kids) => {
    const e = document.createElement(tag);
    for (const [k, v] of Object.entries(props)) { if (k === "text") e.textContent = v; else e.setAttribute(k, v); }
    e.append(...kids);
    return e;
  };

  // FetchJet mark: a download arrow onto a tray, drawn in SVG (no text, no emoji).
  function icon() {
    const ns = "http://www.w3.org/2000/svg";
    const svg = document.createElementNS(ns, "svg");
    svg.setAttribute("class", "ico"); svg.setAttribute("id", "ico"); svg.setAttribute("viewBox", "0 0 24 24");
    const path = document.createElementNS(ns, "path");
    path.setAttribute("d", "M12 3v10.2l3.6-3.6 1.4 1.4-6 6-6-6 1.4-1.4 3.6 3.6V3h2zM4 17h16v2H4z");
    path.setAttribute("fill", "#fff");
    svg.appendChild(path);
    return svg;
  }

  function arrowIcon() {
    const ns = "http://www.w3.org/2000/svg";
    const svg = document.createElementNS(ns, "svg");
    svg.setAttribute("class", "arrow"); svg.setAttribute("viewBox", "0 0 24 24");
    const path = document.createElementNS(ns, "path");
    path.setAttribute("d", "M7 17 17 7M9 7h8v8");
    path.setAttribute("fill", "none"); path.setAttribute("stroke", "#fff"); path.setAttribute("stroke-width", "2.4"); path.setAttribute("stroke-linecap", "round"); path.setAttribute("stroke-linejoin", "round");
    svg.appendChild(path);
    return svg;
  }

  const isAudioAnchor = (v) => (v.tagName !== "VIDEO" && v !== fileHero && !isCanvaAnchor(v)) || isZoomMedia(v);
  const byKind = (v, key) => fjT(key + (isFileAnchor(v) ? "File" : isAudioAnchor(v) ? "Audio" : "Video"));

  let drag = null;

  // A finger has no hover and a phone no room: there the button stays the small round one.
  const TOUCH = ON_IOS || (typeof matchMedia === "function" && matchMedia("(pointer: coarse)").matches);
  const BAR_MIN_VIDEO = 320;

  function makeBubble(video) {
    const host = document.createElement("fetchjet-button");
    host.style.cssText = "all:initial;position:fixed;z-index:2147483647;";
    const root = host.attachShadow({ mode: "closed" });
    const list = el("div", { class: "list", id: "list" }); list.hidden = true;
    const spin = el("span", { class: "spin", id: "spin" }); spin.hidden = true;
    root.append(
      el("style", { text: STYLE }),
      el("div", { class: "wrap" },
        el("div", { class: "btn", id: "main", title: byKind(video, "btnTitle") },
          el("span", { class: "part", id: "grab" }, icon(), spin, el("span", { id: "label", text: byKind(video, "btnDownload") })),
          ...(ON_IOS ? [] : [el("span", { class: "go", id: "go", title: fjT("openInApp"), role: "button", "aria-label": fjT("openInApp") }, arrowIcon())]),
          el("span", { class: "count", id: "count" }),
          el("span", { class: "side", id: "close", title: fjT("hideButton"), text: "✕" })),
        list));
    const b = { host, root, video, open: false, own: null, loading: false, dismissed: false, lifts: 0, hover: false, lastRect: null };
    host.addEventListener("mouseenter", () => { b.hover = true; if (b.video.tagName === "VIDEO") b.link = ownLink(b.video); });
    host.addEventListener("mouseleave", () => { b.hover = false; if (!b.open) b.link = ""; setTimeout(place, 0); });
    fjOnTheme((theme) => { const w = root.querySelector(".wrap"); if (w) w.setAttribute("data-theme", theme); });
    root.querySelector(".wrap").setAttribute("data-theme", fjTheme());
    const mainEl = root.getElementById("main");
    mainEl.tabIndex = 0;
    mainEl.setAttribute("role", "button");
    mainEl.addEventListener("keydown", (e) => {
      if (!e.isTrusted) return;
      if (e.key === "Enter" || e.key === " ") { e.preventDefault(); e.stopPropagation(); clicked(b); }
    });
    const goEl = root.getElementById("go");
    if (goEl) {
      goEl.tabIndex = 0;
      goEl.addEventListener("click", (e) => { e.stopPropagation(); openInApp(b); });
      goEl.addEventListener("keydown", (e) => {
        if (!e.isTrusted) return;
        if (e.key === "Enter" || e.key === " ") { e.preventDefault(); e.stopPropagation(); openInApp(b); }
      });
    }
    root.getElementById("grab").addEventListener("mousedown", (e) => {
      if (e.button !== 0) return;
      const hr = host.getBoundingClientRect();
      drag = { b, x: e.clientX, y: e.clientY, ox: e.clientX - hr.left, oy: e.clientY - hr.top, moved: false };
      e.preventDefault();
    });
    root.getElementById("close").addEventListener("click", () => { b.dismissed = true; host.remove(); });
    layer().appendChild(host);
    bubbles.set(video, b);
    renderOne(b); placeOne(b);
    return b;
  }

  const itemsOf = (b) => b.own ? b.own : (isMain(b.video) ? items : []);

  // Another video on the page (or nothing found yet): look it up now.
  function lookUp(b, tries = 0) {
    b.loading = true; b.open = true;
    renderOne(b, byKind(b.video, "looking"));
    const anchor = b.video.tagName !== "VIDEO";
    const zoom = anchor && b.video === zoomEl ? zoomAudio() : null;
    const page = zoom ? "" : anchor ? audioPageUrl() : videoPageTarget(b);
    const src = zoom ? (zoom.currentSrc || zoom.src) : anchor ? "" : directSrc(b.video);
    if (!page && !src) {
      b.loading = false;
      return renderOne(b, fjT("errCantGet"), true);
    }
    const msg = { action: "resolveVideo", page, src, frame: !TOP, main: !anchor && b.video === biggestVideo(), fromVideo: true };
    if (tries) msg.poll = true;
    api.runtime.sendMessage(msg).then((res) => {
      if (res && (res.pending || (res.error && !TOP && !res.notRunning && !/not running/i.test(res.error))) && tries < 40) {
        setTimeout(() => lookUp(b, tries + 1), 2500);
        return;
      }
      b.loading = false;
      if (!res) return notRunning(b, () => lookUp(b));
      if (res.pending) return renderOne(b, fjT("errCantGet"), true);
      if (res.error) return res.notRunning || /not running/i.test(res.error) ? notRunning(b, () => lookUp(b)) : renderOne(b, res.error, true);
      b.own = res.items || [];
      if (!b.own.length && /(^|\.)telegram\.org$/i.test(SITE)) return renderOne(b, fjT("telegramNote"), true);
      if (res.more) addAll(b, msg, b.own);
      renderOne(b);
    }).catch(() => { b.loading = false; renderOne(b, fjT("extReloaded"), true); });
  }

  // What the browser has is listed already; the app's qualities join it when yt-dlp is done.
  function addAll(b, msg, now) {
    const waiting = [...now, { label: fjT("itemGettingAll"), sub: fjT("itemGettingAllSub"), disabled: true, wait: true }];
    b.own = waiting;
    const settle = (items) => {
      if (b.own !== waiting) return;
      b.own = items && items.some((i) => !i.disabled) ? items : now;
      renderOne(b);
    };
    api.runtime.sendMessage({ ...msg, full: true }).then((res) => settle(res && res.items)).catch(() => settle(null));
  }

  function openInApp(b) {
    const anchor = b.video.tagName !== "VIDEO";
    const page = anchor ? audioPageUrl() : videoPageTarget(b);
    if (!page) {
      b.open = true;
      renderOne(b, fjT("errCantGet"), true);
      return;
    }
    sendOne(b, { action: "openPageDialog", page, frame: !TOP, main: !anchor && b.video === biggestVideo(), fromVideo: true });
  }

  function clicked(b) {
    if (!itemsOf(b).length && !b.loading && !isFileAnchor(b.video)) return lookUp(b);
    b.open = !b.open;
    renderOne(b);
  }

  function notRunning(b, retry) {
    b.open = true;
    renderOne(b, fjT("appNotRunning"), true, {
      text: fjT("startApp"), run: () => {
        renderOne(b, fjT("startingApp"));
        api.runtime.sendMessage({ action: "launchApp" }).then((r) => { if (r && r.online) retry(); else renderOne(b, fjT("appDidNotStart"), true); }).catch(() => {});
      }
    });
  }

  const heightOf = (q) => { const m = /^(\d{3,4})p/.exec(q || ""); return m ? Number(m[1]) : 0; };
  const tagOf = (h) => (!h ? "" : h >= 4320 ? "8K" : h >= 2160 ? "4K" : h >= 1440 ? "2K" : h >= 1080 ? "Full HD" : h >= 720 ? "HD" : "SD");

  function fileRow(b) {
    const id = driveId();
    if (!id) return null;
    const row = el("div", { class: "item" }, el("span", { class: "num", text: "↓" }),
      el("div", { class: "body" }, el("div", { class: "t all", text: fjT("originalFile") }), el("div", { class: "s", text: fjT("originalFileSub") })));
    row.addEventListener("click", () => {
      const name = sanitizeTitle(document.title.replace(/\s+[-–]\s+Google\s+\S+\s*$/, ""));
      sendOne(b, { action: "sendToFetchJet", url: `https://drive.google.com/uc?export=download&id=${id}`, referer: location.href, fileName: /\.[a-z0-9]{1,8}$/i.test(name) ? name : "" });
    });
    return row;
  }
  function pageInAppRow(b) {
    if (!ON_IOS && itemsOf(b).some((i) => i.kind === "openApp")) return null;
    const row = el("div", { class: "item" }, el("span", { class: "num", text: "↗" }),
      el("div", { class: "body" }, el("div", { class: "t", text: fjT(ON_IOS ? "openPageInApp" : "itemOpenApp") }), el("div", { class: "s", text: fjT(ON_IOS ? "openPageInAppSub" : "itemOpenAppSub") })));
    row.addEventListener("click", () => {
      if (ON_IOS) { try { api.runtime.sendMessage({ action: "openPageInApp", page: TOP ? location.href : "" }).catch(() => {}); } catch (_) {} }
      else {
        const anchor = b.video.tagName !== "VIDEO";
        sendOne(b, { action: "openPageDialog", page: TOP ? location.href : "", frame: !TOP, main: !anchor && b.video === biggestVideo() });
      }
    });
    return row;
  }
  function footRow() {
    const row = el("div", { class: "item foot", text: fjT("hideOnSite") });
    row.addEventListener("click", hideSite);
    return row;
  }

  function renderOne(b, note, isError, action) {
    b.menuVersion = (b.menuVersion || 0) + 1;
    const list = itemsOf(b);
    const usable = list.filter(i => !i.disabled);
    const busy = b.loading || (!usable.length && list.some(i => i.disabled && /Getting/.test(i.label)));
    const protectedOnly = !usable.length && list.some(i => i.kind === "drm");
    const several = usable.length > 1 && !b.root.querySelector(".wrap").classList.contains("bar");
    b.root.getElementById("label").textContent = protectedOnly ? fjT("itemDrm") : several ? fjT("downloadOptions", { n: usable.length }) : byKind(b.video, "btnDownload");
    b.root.getElementById("main").title = byKind(b.video, "btnTitle");
    b.root.getElementById("close").title = fjT("hideButton");
    const goBtn = b.root.getElementById("go");
    if (goBtn) { goBtn.title = fjT("openInApp"); goBtn.setAttribute("aria-label", fjT("openInApp")); }
    b.root.querySelector(".wrap").dir = fjIsRtl() ? "rtl" : "ltr";
    b.root.querySelector(".wrap").setAttribute("data-theme", fjTheme());
    const count = b.root.getElementById("count");
    count.textContent = String(usable.length);
    count.classList.toggle("on", usable.length > 1 && !b.open);
    b.root.getElementById("spin").hidden = !busy;
    b.root.getElementById("ico").style.display = busy ? "none" : "";
    b.root.getElementById("main").classList.toggle("open", b.open);
    const box = b.root.getElementById("list");
    box.hidden = !b.open;
    box.replaceChildren();
    const file = fileRow(b);
    const tail = () => { if (file) box.appendChild(file); const pg = pageInAppRow(b); if (pg) box.appendChild(pg); box.appendChild(footRow()); pressable(box); };
    if (note) {
      const d = el("div", { class: "msg" + (isError ? " err" : ""), text: note });
      if (action) { const a = el("div", { class: "act", text: action.text }); a.addEventListener("click", action.run); d.append(el("br"), a); }
      box.appendChild(d); tail(); return;
    }
    if (!list.length) {
      if (!isFileAnchor(b.video)) box.appendChild(el("div", { class: "msg", text: byKind(b.video, "looking") }));
      tail(); return;
    }
    const title = (list.find(m => m.title) || {}).title || cleanTitle();
    box.appendChild(el("div", { class: "head", title, text: title }));
    if (file) box.appendChild(file);
    const files = usable.filter(m => m.kind === "media" && !m.stream);
    if (files.length >= 2) {
      const row = el("div", { class: "item" }, el("span", { class: "num", text: "⇊" }), el("div", { class: "body" }, el("div", { class: "t all", text: fjT("downloadAllFiles", { n: files.length }) })));
      row.addEventListener("click", () => files.forEach((m, i) => setTimeout(() => download(b, m), i * 300)));
      box.appendChild(row);
    }
    let n = 0;
    for (const m of list) {
      const h = heightOf(m.quality);
      const tag = m.kind === "ytdlp" || m.kind === "captured" || m.kind === "hls" ? tagOf(h) : "";
      const t = el("div", { class: "t" }, el("span", { text: m.label }));
      if (tag && !/HD|SD|K/.test(m.label)) t.append(el("span", { class: "tag " + tag.replace(/\s/g, "").replace(/^(\d)K$/, "K$1"), text: tag }));
      const subText = m.sub || (m.size ? fmtSize(m.size) : "");
      const row = el("div", { class: "item" + (m.disabled ? " off" : "") },
        m.wait ? el("span", { class: "num" }, el("span", { class: "spin row" })) : el("span", { class: "num", dir: "ltr", text: m.disabled ? "" : `${++n}.` }),
        el("div", { class: "body" }, t, el("div", { class: "s", dir: "ltr", text: subText.length > 110 ? subText.slice(0, 110) + "…" : subText })));
      if (!m.disabled) row.addEventListener("click", () => download(b, m));
      if (!m.disabled && m.kind === "ytdlp") {
        // Open FetchJet on this quality with the Add dialog, instead of downloading at once.
        const cut = el("button", { class: "cut", text: "↗", title: fjT("clipTitle") });
        cut.addEventListener("click", (e) => { e.stopPropagation(); download(b, { ...m, openClip: true }); });
        row.appendChild(cut);
      }
      if (!m.disabled && (m.kind === "captured" || m.kind === "hls" || (m.kind === "media" && m.stream))) {
        const go = el("button", { class: "cut", text: "↗", title: fjT("openInApp") });
        go.addEventListener("click", (e) => { e.stopPropagation(); download(b, { ...m, review: true }); });
        row.appendChild(go);
      }
      box.appendChild(row);
    }
    const pg = protectedOnly ? null : pageInAppRow(b);
    if (pg) box.appendChild(pg);
    box.appendChild(footRow());
    pressable(box);
  }

  function pressable(box) {
    box.querySelectorAll(".item:not(.off), .act, .cut").forEach((n) => {
      n.tabIndex = 0;
      n.addEventListener("keydown", (e) => {
        if (!e.isTrusted) return;
        if (e.key === "Enter" || e.key === " ") { e.preventDefault(); e.stopPropagation(); n.click(); }
      });
    });
  }

  const download = (b, m) => {
    if (m.bindTo) {
      const base = sanitizeTitle(String(m.bindTo.name).replace(/\.[a-z0-9]{2,5}$/i, "")) || "video";
      try { api.runtime.sendMessage({ action: "canvaFigures", figures: [], bind: { key: m.clipKey, name: m.bindTo.name, page: m.bindTo.page } }).catch(() => {}); } catch (_) {}
      m = { ...m, fileName: `${base}.${m.ext || "mp4"}`, bindTo: undefined };
    }
    sendOne(b, { action: "downloadItem", item: { ...m, title: m.title || (TOP ? cleanTitle() : "") } });
  };
  function sendOne(b, msg) {
    api.runtime.sendMessage(msg).then((res) => {
      if (!res || !res.ok) {
        if (res && /not running|did not start/i.test(res.reason || "")) return notRunning(b, () => sendOne(b, msg));
        return flashOne(b, fjT("couldNotSendReason", { reason: fjReason(res && res.reason) }), true);
      }
      flashOne(b, fjT("sentToApp"));
    }).catch(() => flashOne(b, fjT("cantReachExtension"), true));
  }
  function flashOne(b, text, isError) {
    b.open = true; renderOne(b, text, isError);
    setTimeout(() => { b.open = false; renderOne(b); }, 2500);
  }

  function snapSpot(b) {
    const r = b.video.getBoundingClientRect();
    if (!spot || !r.width || !r.height) return;
    const near = 24;
    spot = [
      spot[0] * r.width < near ? 0 : (1 - spot[0]) * r.width < near ? 1 : spot[0],
      spot[1] * r.height < near ? 0 : (1 - spot[1]) * r.height < near ? 1 : spot[1]
    ];
  }

  function placeOne(b) {
    if (b.dismissed) return;
    const fs = document.fullscreenElement || document.webkitFullscreenElement;
    let r = b.video.getBoundingClientRect();
    const small = isCanvaAnchor(b.video);
    let onScreen = r.bottom > 0 && r.top < innerHeight && r.width >= (small ? 48 : 200) && r.height >= (small ? 32 : 100) && b.video.isConnected &&
      !(fs && fs.tagName === "VIDEO") && (!fs || fs.contains(b.video.el || b.video) || fs.shadowRoot);
    if (onScreen) b.lastRect = r;
    else if ((b.hover || b.open) && b.lastRect) { r = b.lastRect; onScreen = true; }
    b.host.style.display = onScreen ? "block" : "none";
    if (!onScreen) return;
    const top = layer(), next = b.host.nextElementSibling;
    if (b.host.parentNode !== top) top.appendChild(b.host);
    else if (next && next.localName !== "fetchjet-button" && b.lifts < 6) { b.lifts++; top.appendChild(b.host); }
    lift(b.host);
    const wrapNow = b.root.querySelector(".wrap");
    const bar = !TOUCH && !small && r.width >= BAR_MIN_VIDEO;
    if (wrapNow && wrapNow.classList.contains("bar") !== bar) { wrapNow.classList.toggle("bar", bar); renderOne(b); }
    const barWidth = bar ? Math.ceil(b.host.getBoundingClientRect().width) || 220 : 0;
    const w = b.open ? 340 : bar ? barWidth : TOUCH ? (ON_IOS ? 44 : 88) : 34; // keep the anchor stable while the label expands on hover
    const h = TOUCH ? 44 : 34;
    const sp = spot;
    // The bar sits on top of the video's edge, covering none of it; with no room there (the top of
    // the window or of the player's frame, full screen) it goes inside the corner.
    const above = bar && !sp && !fs && r.top - h - 3 >= 4;
    let y = sp ? r.top + sp[1] * r.height : above ? r.top - h - 3 : r.top + 10;
    if (!above) y = Math.max(r.top, Math.min(y, r.bottom - h));
    b.host.style.top = `${Math.max(4, Math.min(y, innerHeight - h - 4))}px`;
    const wantsOut = !TOP && !fs;
    if (wantsOut) {
      if (!b.out) b.out = { nonce: newNonce(), ackAt: 0, sentAt: 0, sig: "" };
      announce(b.out, r, barState(b));
    } else b.out = null;
    if (wrapNow) wrapNow.classList.toggle("remote", wantsOut && isRemote(b.out));
    if (!sp) {
      // Anchored to the video's top-right corner: the label grows to the left on hover,
      // so it never spills outside the video.
      const view = (document.documentElement && document.documentElement.clientWidth) || innerWidth;
      b.host.style.left = "auto";
      b.host.style.right = `${Math.max(4, view - r.right + (above ? 0 : 10))}px`;
      b.host.style.flexDirection = "row-reverse";
    } else {
      let x = r.left + sp[0] * r.width;
      x = Math.max(r.left, Math.min(x, r.right - (bar ? barWidth : TOUCH ? (ON_IOS ? 44 : 88) : 34)));
      b.host.style.right = "auto";
      b.host.style.left = `${Math.max(4, Math.min(x, innerWidth - w))}px`;
    }
    // Near the left edge the menu opens to the right of the button instead of being cut off.
    if (!b.open) {
      const hr = b.host.getBoundingClientRect();
      const wrapEl = b.root.querySelector(".wrap");
      if (wrapEl) wrapEl.classList.toggle("start", hr.right - 340 < 4 && hr.left + 340 <= innerWidth - 4);
    }
  }

  // A video that is "on screen" but hidden under the page's own content (a fixed background video
  // that the sections scroll over): nothing of it can be seen, so it gets no button.
  function pinned(v) {
    for (let e = v; e && e.nodeType === 1; e = e.parentElement) {
      let pos = "";
      try { pos = getComputedStyle(e).position; } catch (_) {}
      if (pos === "fixed" || pos === "sticky") return true;
    }
    return false;
  }
  // Does this element (or one of its wrappers up to the video's own) hide what is behind it: a
  // solid background or a picture, not a clear layer or a gradient?
  function paintsOver(el, v) {
    for (let n = el; n && n.nodeType === 1 && !n.contains(v); n = n.parentElement) {
      let cs = null;
      try { cs = getComputedStyle(n); } catch (_) { return false; }
      const m = /rgba?\(([^)]+)\)/.exec(cs.backgroundColor || "");
      if (m) { const a = m[1].split(",")[3]; if (a === undefined || parseFloat(a) >= 0.9) return true; }
      if (cs.backgroundImage && cs.backgroundImage !== "none" && !/gradient/.test(cs.backgroundImage)) return true;
      if (/^(IMG|VIDEO|CANVAS|IFRAME)$/.test(n.tagName)) return true;
    }
    return false;
  }
  function covered(v) {
    if (v.tagName !== "VIDEO" || !pinned(v)) return false;
    const r = v.getBoundingClientRect();
    // The player: the video's own box plus the wrappers that are about its size (a site draws its
    // controls and gradients over the video inside them).
    let box = v;
    for (let e = v.parentElement; e && e !== document.body && e !== document.documentElement; e = e.parentElement) {
      const er = e.getBoundingClientRect();
      if (er.width > r.width * 1.25 || er.height > r.height * 1.25) break;
      box = e;
    }
    const pts = [[0.12, 0.12], [0.88, 0.12], [0.12, 0.88], [0.88, 0.88]];
    let seen = 0, tested = 0;
    for (const [fx, fy] of pts) {
      const x = r.left + fx * r.width, y = r.top + fy * r.height;
      if (x < 0 || y < 0 || x >= innerWidth || y >= innerHeight) continue;
      let stack = [];
      try { stack = document.elementsFromPoint(x, y); } catch (_) { return false; }
      const top = stack.find(e => e.localName !== "fetchjet-button");
      if (!top) continue;
      tested++;
      if (top === v || box.contains(top) || top.contains(v) || !paintsOver(top, v)) seen++;
    }
    return tested > 0 && seen === 0;
  }

  // Pages stack several videos in one place (a hero that cross-fades clips, a clip inside a
  // laptop picture): one button for the group, on the main or playing one, then the biggest.
  function distinct(vids) {
    const rects = new Map(vids.map(v => [v, v.getBoundingClientRect()]));
    const area = (r) => r.width * r.height;
    const common = (a, b) => Math.max(0, Math.min(a.right, b.right) - Math.max(a.left, b.left)) * Math.max(0, Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top));
    const rank = (v) => (isMain(v) ? 2 : 0) + (v.tagName === "VIDEO" && playing(v) ? 1 : 0);
    const ranked = vids.slice().sort((a, b) => (rank(b) - rank(a)) || (area(rects.get(b)) - area(rects.get(a))));
    const kept = [];
    for (const v of ranked) {
      const r = rects.get(v);
      if (kept.some(k => common(rects.get(k), r) > 0.5 * Math.min(area(rects.get(k)), area(r)))) continue;
      kept.push(v);
    }
    return kept;
  }

  function place() {
    if (buttonOff()) return;
    if (canvaPage()) return placeCanva();
    const all = allVideos();
    const seen = all.filter(v => { const r = v.getBoundingClientRect(); return r.width >= 200 && r.height >= 100 && !covered(v); });
    const vids = distinct(seen);
    const held = (b) => b.hover || b.open;
    for (const [v, b] of bubbles) if (!held(b) && (!v.isConnected || (v.tagName !== "VIDEO" && !all.includes(v)))) { b.host.remove(); bubbles.delete(v); }
    for (const [v, b] of bubbles) if (!held(b) && !b.dismissed && !vids.includes(v)) { b.host.remove(); bubbles.delete(v); }
    for (const b of bubbles.values()) if (held(b) && !b.dismissed && !vids.includes(b.video)) placeOne(b);
    const oneVideoSite = /(^|\.)youtube\.com$/i.test(location.hostname);
    for (const v of vids.slice(0, 12)) {
      if (oneVideoSite && !isMain(v)) {
        const old = bubbles.get(v);
        if (old) { old.host.remove(); bubbles.delete(v); }
        continue;
      }
      let b = bubbles.get(v);
      if (!b) {
        // main video: once the background found something or it plays; others: as soon as they are real players
        const show = v.tagName !== "VIDEO" || v === fileHero || isZoomMedia(v) || (isMain(v) ? (items.length || playing(v)) : !(v.paused && !(v.duration > 3) && !directSrc(v)));
        if (!show) continue;
        b = makeBubble(v);
      }
      if (TOP && v.tagName === "VIDEO" && !b.hover) {
        const link = linkFor(v);
        if (link && b.boundLink && link !== b.boundLink) {
          b.own = null; b.open = false; b.loading = false; b.link = "";
          if (isMain(v)) items = [];
          renderOne(b);
        }
        if (link) b.boundLink = link;
      }
      if (!b.dismissed) placeOne(b);
    }
  }

  function removeAll() { for (const b of bubbles.values()) b.host.remove(); bubbles.clear(); }

  function update(newItems) {
    if (!TOP) return; // frames look up their own videos
    items = newItems || [];
    if (!items.length) { removeAll(); return; }
    if (buttonOff()) return;
    place();
    for (const b of bubbles.values()) if (!b.own && !b.loading) renderOne(b);
  }

  // click elsewhere / Escape closes an open menu
  addEventListener("mousedown", (e) => {
    const path = e.composedPath ? e.composedPath() : [];
    for (const b of bubbles.values()) if (b.open && !path.includes(b.host)) { b.open = false; renderOne(b); }
  }, true);
  addEventListener("mousemove", (e) => {
    if (!drag) return;
    if (!drag.moved && Math.abs(e.clientX - drag.x) + Math.abs(e.clientY - drag.y) < 5) return;
    drag.moved = true;
    drag.b.root.getElementById("main").classList.add("drag");
    const r = drag.b.video.getBoundingClientRect();
    if (!r.width || !r.height) return;
    spot = [(e.clientX - drag.ox - r.left) / r.width, (e.clientY - drag.oy - r.top) / r.height].map(n => Math.round(Math.max(0, Math.min(1, n)) * 1000) / 1000);
    bubbles.forEach(b => placeOne(b));
  }, true);
  function endDrag() {
    if (!drag) return;
    const d = drag; drag = null;
    d.b.root.getElementById("main").classList.remove("drag");
    if (d.moved) { snapSpot(d.b); bubbles.forEach(b => placeOne(b)); saveSpot(); } else clicked(d.b);
  }
  addEventListener("mouseup", endDrag, true);
  // ---------------------------------------------------------------------------
  // A player that fills its frame has no room above it inside that frame, and nothing can be drawn
  // outside a frame: the page above draws the bar for it. The menu still opens in the frame, under
  // the bar. The frame says where the video is; postMessage only tells the page above which of its
  // frames that is, everything else goes through the extension.
  // ---------------------------------------------------------------------------
  const REMOTE_MS = 2500;
  const proxies = new Map();   // nonce of the frame below -> the bar drawn (or passed on) for it
  const frameOf = new Map();   // nonce -> the window that posted it
  let proxyDrag = null;

  const newNonce = () => "fj" + Math.random().toString(36).slice(2) + Math.random().toString(36).slice(2);
  const isRemote = (out) => !!out && Date.now() - out.ackAt < REMOTE_MS;

  function announce(out, rect, state) {
    const plain = { top: rect.top, left: rect.left, right: rect.right, bottom: rect.bottom, width: rect.width, height: rect.height };
    const sig = JSON.stringify([plain, state]);
    if (sig === out.sig && Date.now() - out.sentAt < 600) return;
    out.sig = sig; out.sentAt = Date.now();
    try {
      window.parent.postMessage({ fetchjetBar: out.nonce }, "*");
      api.runtime.sendMessage({ action: "barUp", nonce: out.nonce, rect: plain, state }).catch(() => {});
    } catch (_) {}
  }

  function barState(b) {
    const get = (id) => b.root.getElementById(id);
    const wrapEl = b.root.querySelector(".wrap");
    return {
      label: get("label").textContent, title: get("main").title, close: get("close").title,
      go: get("go") ? get("go").title : "", count: get("count").textContent, countOn: get("count").classList.contains("on"),
      busy: !get("spin").hidden, open: !!b.open, dir: wrapEl.dir, theme: wrapEl.getAttribute("data-theme"),
      menuVersion: b.menuVersion, menu: b.open ? exportMenu(get("list")) : null
    };
  }

  const menuActions = ".item:not(.off), .act, .cut";
  const menuTags = new Set(["div", "span", "button", "br"]);
  const menuAttributes = ["class", "title", "dir"];

  function exportMenu(list) {
    const actions = [...list.querySelectorAll(menuActions)];
    const encode = (node) => {
      if (node.nodeType === 3) return node.textContent.slice(0, 300);
      if (!menuTags.has(node.localName)) return "";
      const props = {};
      for (const key of menuAttributes) if (node.hasAttribute(key)) props[key] = node.getAttribute(key);
      return { tag: node.localName, props, action: actions.indexOf(node), children: [...node.childNodes].map(encode) };
    };
    return [...list.childNodes].map(encode);
  }

  function importMenu(p, list, menu) {
    const build = (node) => {
      if (typeof node === "string") return document.createTextNode(node);
      if (!node || !menuTags.has(node.tag)) return document.createTextNode("");
      const props = {};
      for (const key of menuAttributes) if (typeof node.props?.[key] === "string") props[key] = node.props[key];
      const item = el(node.tag, props, ...((node.children || []).map(build)));
      if (Number.isInteger(node.action) && node.action >= 0) {
        item.addEventListener("click", (event) => {
          event.stopPropagation();
          tell(p, "menu", [p.menuVersion, node.action]);
        });
      }
      return item;
    };
    list.replaceChildren(...menu.map(build));
    pressable(list);
  }

  function bubbleCommand(b, cmd, at) {
    if (cmd === "ack") {
      const was = isRemote(b.out);
      b.out.ackAt = Date.now();
      if (!was) placeOne(b);
      return;
    }
    if (cmd === "no") { b.out.ackAt = 0; placeOne(b); return; }
    if (cmd === "toggle") clicked(b);
    else if (cmd === "menu" && b.open && Array.isArray(at) && at[0] === b.menuVersion && Number.isInteger(at[1])) {
      b.root.getElementById("list").querySelectorAll(menuActions)[at[1]]?.click();
    }
    else if (cmd === "go") openInApp(b);
    else if (cmd === "close") { b.dismissed = true; b.host.remove(); return; }
    else if (cmd === "outside") { if (!b.open) return; b.open = false; renderOne(b); }
    else if (cmd === "spot" && Array.isArray(at) && at.every((n) => n >= 0 && n <= 1)) {
      spot = [at[0], at[1]];
      snapSpot(b);
      bubbles.forEach((one) => placeOne(one));
      saveSpot();
      return;
    }
    placeOne(b);
  }

  function barCommand(msg) {
    for (const b of bubbles.values()) if (b.out && b.out.nonce === msg.nonce) return bubbleCommand(b, msg.cmd, msg.spot);
    for (const p of proxies.values()) {
      if (!p.out || p.out.nonce !== msg.nonce) continue;
      if (msg.cmd === "ack") { p.out.ackAt = Date.now(); removeProxyHost(p); tell(p, "ack"); }
      else if (msg.cmd === "no") { p.out.ackAt = 0; tell(p, "no"); }
      else {
        tell(p, msg.cmd, msg.spot);
        if (msg.cmd === "spot" || msg.cmd === "close") dropProxy(p);
      }
      return;
    }
  }

  function tell(p, cmd, at) {
    try { api.runtime.sendMessage({ action: "barDown", to: p.from, nonce: p.nonce, cmd, spot: at }).catch(() => {}); } catch (_) {}
  }

  addEventListener("message", (e) => {
    const nonce = e.data && e.data.fetchjetBar;
    if (typeof nonce !== "string" || nonce.length > 60 || !e.source || e.source === window) return;
    frameOf.delete(nonce);
    frameOf.set(nonce, e.source);
    if (frameOf.size > 60) frameOf.delete(frameOf.keys().next().value);
  });

  function frameElement(win, root = document, depth = 0) {
    for (const f of root.querySelectorAll("iframe, frame")) if (f.contentWindow === win) return f;
    if (depth > 4) return null;
    for (const e of root.querySelectorAll("*")) {
      const found = e.shadowRoot && frameElement(win, e.shadowRoot, depth + 1);
      if (found) return found;
    }
    return null;
  }

  function barFromChild(msg) {
    const win = frameOf.get(msg.nonce);
    if (!win || !msg.rect || !msg.state) return;
    let p = proxies.get(msg.nonce);
    if (!p) {
      const frame = frameElement(win);
      if (!frame) return;
      p = { nonce: msg.nonce, frame, from: msg.from, host: null, root: null, out: null, told: "" };
      proxies.set(msg.nonce, p);
    }
    p.child = msg.rect; p.state = msg.state; p.at = Date.now();
    placeProxy(p, true);
  }

  function removeProxyHost(p) { if (p.host) { p.host.remove(); p.host = null; p.root = null; } }
  function dropProxy(p) { removeProxyHost(p); proxies.delete(p.nonce); }

  function rectInPage(p) {
    const fr = p.frame.getBoundingClientRect();
    if (!fr.width || !fr.height) return null;
    const scale = p.frame.offsetWidth ? fr.width / p.frame.offsetWidth : 1;
    const cs = getComputedStyle(p.frame);
    const x = fr.left + (p.frame.clientLeft + (parseFloat(cs.paddingLeft) || 0)) * scale;
    const y = fr.top + (p.frame.clientTop + (parseFloat(cs.paddingTop) || 0)) * scale;
    const c = p.child;
    const top = Math.max(y, y + c.top * scale);
    const bottom = Math.min(fr.bottom, y + c.bottom * scale);
    const left = Math.max(x, x + c.left * scale);
    const right = Math.min(fr.right, x + c.right * scale);
    return right > left && bottom > top ? { top, bottom, left, right, width: right - left, height: bottom - top } : null;
  }

  // `asked`: the frame just spoke and waits for an answer. Otherwise it hears only of a change.
  function placeProxy(p, asked) {
    if (proxyDrag && proxyDrag.p === p && proxyDrag.moved) { if (asked) tell(p, "ack"); return; }
    if (!p.frame.isConnected || Date.now() - p.at > REMOTE_MS) return dropProxy(p);
    const fs = document.fullscreenElement || document.webkitFullscreenElement;
    const r = buttonOff() || fs ? null : rectInPage(p);
    const room = TOP && !!r && r.bottom > 0 && r.top < innerHeight && r.right > 0 && r.left < innerWidth;
    if (room) {
      p.out = null; p.rect = r;
      drawProxy(p);
      if (asked || p.told !== "ack") tell(p, p.told = "ack");
      return;
    }
    removeProxyHost(p);
    if (r && !TOP) {
      if (!p.out) p.out = { nonce: newNonce(), ackAt: 0, sentAt: 0, sig: "" };
      announce(p.out, r, p.state);
      if (asked && isRemote(p.out)) tell(p, p.told = "ack");
      return;
    }
    p.out = null;
    if (p.told !== "no") tell(p, p.told = "no");
  }

  function drawProxy(p) {
    if (!p.host) makeProxy(p);
    const s = p.state, get = (id) => p.root.getElementById(id);
    const wrapEl = p.root.querySelector(".wrap");
    wrapEl.dir = s.dir === "rtl" ? "rtl" : "ltr";
    wrapEl.setAttribute("data-theme", s.theme === "light" ? "light" : "dark");
    get("label").textContent = String(s.label || "");
    get("main").title = String(s.title || "");
    get("main").classList.toggle("open", !!s.open);
    get("close").title = String(s.close || "");
    get("go").title = String(s.go || "");
    get("go").setAttribute("aria-label", String(s.go || ""));
    get("count").textContent = String(s.count || "");
    get("count").classList.toggle("on", !!s.countOn);
    get("spin").hidden = !s.busy;
    get("ico").style.display = s.busy ? "none" : "";
    const list = get("list");
    if (s.open && Array.isArray(s.menu) && p.menuVersion !== s.menuVersion) {
      p.menuVersion = s.menuVersion;
      importMenu(p, list, s.menu);
    }
    list.hidden = !s.open;
    const top = layer();
    if (p.host.parentNode !== top) top.appendChild(p.host);
    lift(p.host);
    const view = (document.documentElement && document.documentElement.clientWidth) || innerWidth;
    const buttonHeight = get("main").getBoundingClientRect().height || 36;
    const y = Math.max(4, Math.min(p.rect.top - buttonHeight - 3, innerHeight - buttonHeight - 4));
    p.host.style.top = `${y}px`;
    p.host.style.left = "auto";
    const buttonWidth = Math.min(view - 8, get("main").getBoundingClientRect().width);
    p.host.style.right = `${Math.max(4, Math.min(view - p.rect.right, view - buttonWidth - 4))}px`;
    const below = innerHeight - y - buttonHeight - 10;
    const above = y - 10;
    const up = below < 180 && above > below;
    wrapEl.classList.toggle("above", up);
    list.style.top = up ? "auto" : `${buttonHeight + 6}px`;
    list.style.width = `${Math.min(340, view - 12)}px`;
    list.style.maxHeight = `${Math.max(0, Math.min(380, up ? above : below))}px`;
    const position = p.host.getBoundingClientRect();
    list.style.right = `${Math.min(0, position.right - Math.min(340, view - 12) - 6)}px`;
  }

  function makeProxy(p) {
    const host = document.createElement("fetchjet-button");
    host.style.cssText = "all:initial;position:fixed;z-index:2147483647;display:block;";
    const root = host.attachShadow({ mode: "closed" });
    const spin = el("span", { class: "spin", id: "spin" }); spin.hidden = true;
    root.append(
      el("style", { text: STYLE }),
      el("div", { class: "wrap bar frame-overlay" },
        el("div", { class: "btn", id: "main" },
          el("span", { class: "part", id: "grab" }, icon(), spin, el("span", { id: "label" })),
          el("span", { class: "go", id: "go", role: "button" }, arrowIcon()),
          el("span", { class: "count", id: "count" }),
          el("span", { class: "side", id: "close", text: "\u2715" })),
        el("div", { class: "list", id: "list", hidden: "" })));
    p.host = host; p.root = root; p.menuVersion = null;
    const press = (node, cmd) => node.addEventListener("keydown", (e) => {
      if (!e.isTrusted || (e.key !== "Enter" && e.key !== " ")) return;
      e.preventDefault(); e.stopPropagation(); tell(p, cmd);
    });
    const main = root.getElementById("main"), go = root.getElementById("go");
    main.tabIndex = 0; main.setAttribute("role", "button"); press(main, "toggle");
    go.tabIndex = 0; press(go, "go");
    go.addEventListener("click", (e) => { e.stopPropagation(); tell(p, "go"); });
    root.getElementById("close").addEventListener("click", () => { tell(p, "close"); dropProxy(p); });
    const grab = root.getElementById("grab");
    if (TOUCH) grab.addEventListener("click", () => tell(p, "toggle"));
    else grab.addEventListener("mousedown", (e) => {
      if (e.button !== 0) return;
      const hr = host.getBoundingClientRect();
      const shield = document.createElement("fetchjet-shield");
      shield.style.cssText = "all:initial;position:fixed;inset:0;z-index:2147483646;cursor:grabbing;";
      layer().appendChild(shield);
      proxyDrag = { p, x: e.clientX, y: e.clientY, ox: e.clientX - hr.left, oy: e.clientY - hr.top, moved: false, shield };
      e.preventDefault();
    });
    layer().appendChild(host);
  }

  // Over a frame the page gets no mouse moves: a clear sheet holds them while the bar is dragged.
  addEventListener("mousemove", (e) => {
    const d = proxyDrag;
    if (!d || !d.p.host) return;
    if (!d.moved && Math.abs(e.clientX - d.x) + Math.abs(e.clientY - d.y) < 5) return;
    d.moved = true;
    d.p.host.style.right = "auto";
    d.p.host.style.left = `${e.clientX - d.ox}px`;
    d.p.host.style.top = `${e.clientY - d.oy}px`;
  }, true);
  // Dropped: it lives in the video from here on, at that spot, drawn by the frame again.
  function endProxyDrag() {
    const d = proxyDrag;
    if (!d) return;
    proxyDrag = null;
    d.shield.remove();
    if (!d.moved) return tell(d.p, "toggle");
    if (!d.p.host || !d.p.rect) return;
    const hr = d.p.host.getBoundingClientRect(), r = d.p.rect;
    const at = [(hr.left - r.left) / r.width, (hr.top - r.top) / r.height].map((n) => Math.round(Math.max(0, Math.min(1, n)) * 1000) / 1000);
    tell(d.p, "spot", at);
    dropProxy(d.p);
  }
  addEventListener("mouseup", endProxyDrag, true);

  const closeRemoteMenus = (path) => { for (const p of proxies.values()) if (p.state && p.state.open && !(path && path.includes(p.host))) tell(p, "outside"); };
  addEventListener("mousedown", (e) => closeRemoteMenus(e.composedPath ? e.composedPath() : []), true);
  addEventListener("keydown", (e) => { if (e.key === "Escape") closeRemoteMenus(); });
  const placeProxies = () => { for (const p of [...proxies.values()]) placeProxy(p, false); };
  addEventListener("scroll", placeProxies, { passive: true, capture: true });
  addEventListener("resize", placeProxies, { passive: true });
  setInterval(() => { if (proxies.size) placeProxies(); }, 500);

  const PICKER_SIZE = 34;
  const PICKER_STYLE = `
    button { display: block; width: ${PICKER_SIZE}px; height: ${PICKER_SIZE}px; padding: 0; border: 0; border-radius: 9px; cursor: pointer; background: #0f172a; box-shadow: 0 2px 10px rgba(0,0,0,.45), 0 0 0 1px rgba(255,255,255,.25); overflow: hidden; }
    canvas { display: block; width: 100%; height: 100%; }`;
  const PICKER_LOGO = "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";

  // Painted from the bytes: a page that forbids outside pictures would block an image address.
  function logo() {
    const canvas = el("canvas", { width: "48", height: "48" });
    try {
      const bytes = Uint8Array.from(atob(PICKER_LOGO), (c) => c.charCodeAt(0));
      createImageBitmap(new Blob([bytes], { type: "image/png" })).then((picture) => canvas.getContext("2d").drawImage(picture, 0, 0, 48, 48)).catch(() => {});
    } catch (_) {}
    return canvas;
  }

  let picker = null;

  function hidePicker() {
    if (!picker) return;
    picker.remove();
    picker = null;
  }

  const hasSelection = () => !!(String(window.getSelection() || "").trim() || selectedInTextBox().trim());

  function showPicker(x, y) {
    hidePicker();
    if (buttonOff() || ON_IOS || isExcludedHost(window.location.hostname) || !hasSelection() || !collectLinks(true).length) return;
    const host = document.createElement("fetchjet-selection");
    host.style.position = "fixed";
    host.style.zIndex = "2147483647";
    host.style.margin = host.style.padding = "0";
    host.style.border = "0";
    host.style.background = "transparent";
    host.style.overflow = "visible";
    host.style.left = Math.max(8, Math.min(x, window.innerWidth - PICKER_SIZE - 8)) + "px";
    host.style.top = (y + 14 + PICKER_SIZE + 8 > window.innerHeight ? y - 14 - PICKER_SIZE + 2 : y + 14) + "px";
    host.style.right = host.style.bottom = "auto";
    const root = host.attachShadow({ mode: "closed" });
    const label = fjT("menuSelection");
    const button = el("button", { type: "button", title: label, "aria-label": label }, logo());
    root.append(el("style", { text: PICKER_STYLE }), button);
    picker = host;
    layer().appendChild(host);
    lift(host);
  }

  addEventListener("mouseup", (e) => {
    if (!e.isTrusted || e.button !== 0) return;
    const x = e.clientX, y = e.clientY;
    setTimeout(() => showPicker(x, y), 0);
  }, true);
  addEventListener("mousedown", (e) => { if (!e.composedPath().includes(picker)) hidePicker(); }, true);
  addEventListener("scroll", hidePicker, true);
  addEventListener("resize", hidePicker);
  addEventListener("keydown", (e) => { if (e.key === "Escape") hidePicker(); }, true);
  document.addEventListener("selectionchange", () => { if (picker && !hasSelection()) hidePicker(); });

  // Presses on the button or its menu stay inside it: players that listen for every press in
  // their area (Google Drive) or on the whole window (ad scripts) would take them. Our own
  // handlers get a copy that never leaves the shadow tree. guard.js calls this before any
  // listener of the page; the listeners of this file that come after never see such a press,
  // so what they would do for it is done here.
  function keepPress(e) {
    if (!e.isTrusted) return;
    const type = e.type;
    if (type === "mouseup" && (drag || proxyDrag)) {
      e.stopImmediatePropagation();
      endDrag();
      endProxyDrag();
      return;
    }
    const path = e.composedPath ? e.composedPath() : [];
    if (picker && path.includes(picker)) {
      e.stopImmediatePropagation();
      if (type === "mousedown") e.preventDefault();
      if (type === "click" && e.button === 0) {
        hidePicker();
        try { api.runtime.sendMessage({ action: "sendSelection" }).catch(() => {}); } catch (_) {}
      }
      return;
    }
    let b = null;
    for (const one of [...bubbles.values(), ...proxies.values()]) if (one.host && path.includes(one.host)) { b = one; break; }
    if (!b) return;
    e.stopImmediatePropagation();
    if (type !== "mousedown" && type !== "click") return;
    if (type === "mousedown") {
      for (const other of bubbles.values()) if (other.open && other !== b) { other.open = false; renderOne(other); }
      closeRemoteMenus(path);
    }
    let inner = b.root.elementFromPoint ? b.root.elementFromPoint(e.clientX, e.clientY) : null;
    if (!inner || !b.root.contains(inner)) inner = b.root.getElementById("main");
    const copy = new MouseEvent(type, { bubbles: true, cancelable: true, composed: false, clientX: e.clientX, clientY: e.clientY, button: e.button });
    if (!inner.dispatchEvent(copy)) e.preventDefault();
  }
  const guard = window.__fetchjetGuard;
  if (guard) guard.handler = keepPress;
  else for (const type of ["pointerdown", "pointerup", "mousedown", "mouseup", "click", "auxclick", "dblclick", "touchstart", "touchend"]) addEventListener(type, keepPress, true);
  addEventListener("keydown", (e) => { if (e.key === "Escape") for (const b of bubbles.values()) if (b.open) { b.open = false; renderOne(b); } });
  for (const ev of ["fullscreenchange", "webkitfullscreenchange"]) document.addEventListener(ev, () => setTimeout(() => bubbles.forEach(b => placeOne(b)), 50));
  addEventListener("scroll", place, { passive: true, capture: true });
  addEventListener("resize", place, { passive: true });
  setInterval(place, 700);
  setInterval(watchVideos, 1500);
  document.addEventListener("play", () => setTimeout(() => { watchVideos(); place(); }, 300), true);
  addEventListener("popstate", () => setTimeout(watchVideos, 500));
  try {
    api.storage.onChanged.addListener((changes, area) => {
      if (area !== "local") return;
      if (changes.settings && changes.settings.newValue) {
        if (buttonOff()) removeAll(); else place();
      }
      if (changes.buttonSpots && !drag) { readSpot(changes.buttonSpots.newValue); bubbles.forEach(b => placeOne(b)); }
    });
  } catch (_) {}
  if (TOP) {
    // media / qualities the background found before this script loaded
    try { api.runtime.sendMessage({ action: "getItems", videoPage: isVideoPage(location.href) }).then((r) => { if (r && r.items) update(r.items); }).catch(() => {}); } catch (_) {}
  }

  fjOnLanguage(() => { for (const b of bubbles.values()) renderOne(b); });

  api.runtime.onMessage.addListener((request, sender, sendResponse) => {
    if (request && request.action === "getPageImages") {
      if (sender?.id && api.runtime.id && sender.id !== api.runtime.id) return false;
      scanImages();
      sendResponse({generation:imageGeneration,images:[...imageCache.values()].map(({id,url,width,height,group,originalVariant})=>({id,url,width,height,group,originalVariant})),truncated:imageTruncated});
      return false;
    }
    if (request && request.action === "fetchjetItems") {
      update(request.items);
      return false;
    }
    if (request && request.action === "barFromChild") {
      if (request.nonce) barFromChild(request);
      return false;
    }
    if (request && request.action === "barCommand") {
      barCommand(request);
      return false;
    }
    if (request && request.action === "readPlaylist") {
      readPlaylist(request.url).then(sendResponse);
      return true;
    }
    if (request && request.action === "openPanel") {
      const v = buttonOff() || canvaPage() ? null : biggestVideo();
      if (!v) return false;
      let b = bubbles.get(v) || makeBubble(v);
      b.dismissed = false; layer().appendChild(b.host); b.open = true;
      if (!itemsOf(b).length && !isFileAnchor(v)) lookUp(b); else renderOne(b);
      placeOne(b);
      return false;
    }
    if (request && request.action === "collectLinks") {
      sendResponse({ links: collectLinks(!!request.selectionOnly) });
      return false;
    }
    if (request && request.action === "pageCookie") {
      if (!TOP) return false;
      let cookie = "";
      try { cookie = document.cookie || ""; } catch (_) {}
      sendResponse({ cookie, page: window.location.href });
      return false;
    }
    if (request && request.action === "canvaDebug") {
      if (!onCanvaDesign()) return false;
      const vids = [...new Set([...document.querySelectorAll("video"), ...canvaVideos])];
      sendResponse({
        figures: canvaFigureEls().map((f) => { const tried = []; const r = canvaMeasure(f.el, tried); return { label: f.name, page: f.page, box: rectArr(r), from: canvaFrom.get(f.el) || "", tried }; }),
        videos: vids.map((v) => ({ rect: rectArr(v.getBoundingClientRect()), paused: !!v.paused, src: String(v.currentSrc || v.src || "").slice(0, 40), inShadow: !document.documentElement.contains(v), connected: !!v.isConnected })),
        playing: canvaPlaying ? { label: canvaPlaying.name, page: canvaPlaying.page } : null,
        buttons: [...bubbles.values()].map((b) => ({ display: b.host.style.display, top: b.host.style.top, left: b.host.style.left, right: b.host.style.right, parent: b.host.parentNode ? b.host.parentNode.nodeName : "" }))
      });
      return false;
    }
    if (request && request.action === "pageInfo") {
      sendResponse({ title: mediaTitle(), url: window.location.href });
      return false;
    }
    return false;
  });
})();
