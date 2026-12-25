"use strict";
const fs = require("fs");
const path = require("path");
const vm = require("vm");

let failed = 0;
function check(name, ok, detail) {
  if (!ok) failed++;
  console.log((ok ? "  ok    " : "  FAIL  ") + name + (ok || detail === undefined ? "" : " : " + JSON.stringify(detail)));
}

function makePage(options) {
  const listeners = [];
  const sent = [];
  const timers = [];
  const messages = [];
  const storageChanges = [];
  const anchor = (href, attrs) => {
    const a = {
      tagName: "A", href, parentElement: null,
      hasAttribute: (n) => !!(attrs && n in attrs),
      getAttribute: (n) => (attrs && n in attrs ? attrs[n] : null),
      querySelectorAll: () => []
    };
    return a;
  };
  const shownNodes = new Set();
  const node = (tag) => ({
    localName: tag || "", style: {}, children: [], appendChild() {}, append() {}, remove() { shownNodes.delete(this); }, setAttribute() {}, addEventListener() {},
    attachShadow() { return { append() {}, getElementById: () => node(), querySelector: () => node(), querySelectorAll: () => [], contains: () => false }; },
    getBoundingClientRect: () => ({ left: 0, top: 0, right: 0, bottom: 0, width: 0, height: 0 }),
    querySelectorAll: () => [], classList: { toggle() {}, add() {}, remove() {} }
  });
  const document = {
    addEventListener(type, fn, capture) { listeners.push({ target: "document", type, fn, capture: !!capture }); },
    createElement: (t) => node(t),
    createElementNS: () => node(),
    querySelectorAll: () => [],
    get images() { return options.images || []; },
    documentElement: node(),
    body: node(),
    elementsFromPoint: () => [],
    title: "",
    contentType: "text/html"
  };
  const win = {
    addEventListener(type, fn, capture) { listeners.push({ target: "window", type, fn, capture: !!capture }); },
    location: { href: "https://example.com/page", hostname: "example.com", ancestorOrigins: [] },
    innerWidth: 1280, innerHeight: 800,
    getSelection: () => null
  };
  if (options.top) win.top = win;
  const api = {
    runtime: {
      sendMessage(msg) {
        sent.push(msg);
        if (msg.action === "getSettings") return Promise.resolve(options.settings);
        if (msg.action === "sendToFetchJet") return Promise.resolve({ ok: true });
        return Promise.resolve({});
      },
      onMessage: { addListener(fn) { messages.push(fn); } }
    },
    storage: { onChanged: { addListener(fn) { storageChanges.push(fn); } }, local: { get: () => Promise.resolve({}), set: () => Promise.resolve() } }
  };
  const context = {
    window: win, document, chrome: api, navigator: { userAgent: "Mozilla/5.0 Windows", maxTouchPoints: 0 },
    location: win.location, innerWidth: 1280, innerHeight: 800, console,
    URL, Map, Set, Promise, Array, Object, String, Number, RegExp, Math, JSON, Date, Error,
    setTimeout: (fn) => { timers.push(fn); return timers.length; }, clearTimeout() {},
    setInterval: () => 1, clearInterval() {},
    addEventListener: win.addEventListener, MouseEvent: function () {}, PerformanceObserver: function () { this.observe = () => {}; },
    performance: { getEntriesByType: () => [] },
    fjT: (k) => k, fjIsRtl: () => false, fjOnLanguage() {}, fjReason: (r) => r, fjTheme: () => "dark", fjOnTheme() {},
    getComputedStyle: () => ({}), MutationObserver: function () { this.observe = () => {}; },
    requestAnimationFrame: (fn) => fn()
  };
  context.window.window = context.window;
  context.self = context.window;
  vm.createContext(context);
  const code = fs.readFileSync(path.join(__dirname, "..", "content.js"), "utf8");
  vm.runInContext(code, context, { filename: "content.js" });
  document.documentElement.appendChild = (n) => { shownNodes.add(n); };
  const picker = () => [...shownNodes].find((n) => n.localName === "fetchjet-selection") || null;
  const settle = () => { for (const fn of timers.splice(0)) fn(); };
  return { listeners, sent, anchor, win, document, messages, timers, picker, settle, storageChanges };
}

function click(page, target, extra) {
  const state = { prevented: false, stopped: false };
  const event = Object.assign({
    isTrusted: true, button: 0, target, defaultPrevented: false,
    altKey: false, ctrlKey: false, shiftKey: false, metaKey: false,
    composedPath: () => [target],
    preventDefault() { state.prevented = true; },
    stopPropagation() { state.stopped = true; },
    stopImmediatePropagation() { state.stopped = true; }
  }, extra || {});
  const handlers = page.listeners.filter((l) => l.type === "click");
  return { state, handlers, event };
}

const settings = { enabled: true, captureLinks: true, extensions: ["zip", "pdf", "exe"], excludedHosts: [], holdKey: "alt" };

async function imageDiscovery() {
  const image = (url,w=480,h=320,group=null) => ({
    tagName:"IMG",localName:"img",currentSrc:url,complete:true,isConnected:true,naturalWidth:w,naturalHeight:h,
    getBoundingClientRect:()=>({width:w,height:h}),closest:()=>group
  });
  const group1={},group2={};
  const first=image("https://img.example/a.jpg",480,320,group1);
  const small=image("https://img.example/icon.png",24,24);
  const other=image("https://img.example/another.jpg",480,320,group2);
  const variant=image("https://pbs.twimg.com/media/photo?format=jpg&name=small",320,240,group1);
  const orig=image("https://pbs.twimg.com/media/photo?format=jpg&name=orig",1200,800,group1);
  const images=[first,small,first,other,variant,orig,image("blob:no"),image("https://img.example/private?signature=a"),image("https://img.example/private?signature=b")];
  const pg=makePage({settings:{...settings,imageDiscovery:true},top:true,images});
  await new Promise(r=>setImmediate(r)); pg.settle();
  function collected() {
    let response;
    pg.messages.forEach(f=>f({action:"getPageImages"},{},r=>{response=r;}));
    return response || {images:[],truncated:false};
  }
  let result=collected();
  check("image discovery sees loaded photos, not tiny/icon/blob or duplicates",result.images.length===5,result);
  check("known X image variants keep original resolution",result.images.some(x=>x.url.endsWith("name=orig"))&&!result.images.some(x=>x.url.endsWith("name=small")));
  check("signed query variants are kept distinct",result.images.filter(x=>x.url.includes("signature=")).length===2);
  check("adjacent posts have separate scope",result.images.find(x=>x.url.endsWith("/a.jpg"))?.group!==result.images.find(x=>x.url.endsWith("/another.jpg"))?.group);
  const lazy=image("https://img.example/lazy.jpg");
  pg.listeners.filter(l=>l.type==="load").forEach(l=>l.fn({target:lazy}));
  check("lazy image load is retained even after element leaves DOM",collected().images.some(x=>x.url.endsWith("/lazy.jpg")));
  check("discovery never starts downloads",!pg.sent.some(m=>/download|sendToFetchJet|handoff/i.test(m.action)));
  for (let i=0;i<300;i++) images.push(image("https://img.example/"+i+".jpg"));
  result=collected();
  check("image cache is bounded and reports partial when capped",result.images.length===256&&result.truncated===true,result.images.length);
  pg.storageChanges.forEach(f=>f({settings:{newValue:{...settings,imageDiscovery:false}}},"local"));
  check("image setting independently stops discovery",collected().images.length===0);
  pg.storageChanges.forEach(f=>f({settings:{newValue:{...settings,imageDiscovery:true,pagePanel:false}}},"local"));
  check("video-panel switch does not disable images",collected().images.length>0);
  pg.win.location.href="https://example.com/new";
  images.splice(0,images.length,image("https://img.example/new.jpg"));
  result=collected();
  check("navigation clears previous images",result.images.length===1&&result.images[0].url.endsWith("/new.jpg"));
  const failedSettings=makePage({settings:null,top:true,images:[first]});
  await new Promise(r=>setImmediate(r)); failedSettings.settle();
  let unavailable;
  failedSettings.messages.forEach(f=>f({action:"getPageImages"},{},r=>{unavailable=r;}));
  check("image discovery stays off until settings are available",unavailable?.images.length===0);
}

async function run() {
  await imageDiscovery();
  const page = makePage({ settings });
  await new Promise((r) => setImmediate(r));
  await new Promise((r) => setImmediate(r));

  const clickHandlers = page.listeners.filter((l) => l.type === "click");
  check("one click listener on the window", clickHandlers.length >= 1 && clickHandlers.some((l) => l.target === "window"), clickHandlers.map((l) => l.target + ":" + l.capture));
  const taker = clickHandlers.find((l) => l.target === "window" && !l.capture);
  check("it runs after the page's own code (bubble phase)", !!taker, clickHandlers.map((l) => l.target + ":" + l.capture));
  if (!taker) return;
  const fire = (target, extra) => {
    const before = page.sent.filter((m) => m.action === "sendToFetchJet").length;
    const c = click(page, target, extra);
    taker.fn(c.event);
    return { state: c.state, sent: page.sent.filter((m) => m.action === "sendToFetchJet").length - before };
  };

  let r = fire(page.anchor("https://example.com/a.zip", {}));
  check("a zip link click is sent to the app, the default is prevented", r.sent === 1 && r.state.prevented, r);
  check("the click is not stopped for the page", !r.state.stopped, r);

  r = fire(page.anchor("https://example.com/a.zip", {}), { defaultPrevented: true });
  check("a click the page already handled stays with the page", r.sent === 0 && !r.state.prevented, r);

  r = fire(page.anchor("https://example.com/a.zip", {}), { isTrusted: false });
  check("a click made by a script is ignored", r.sent === 0, r);

  r = fire(page.anchor("https://example.com/a.zip", {}), { button: 2 });
  check("a right click is ignored", r.sent === 0, r);

  r = fire(page.anchor("https://example.com/a.zip", {}), { altKey: true });
  check("the hold key (Alt) leaves the click to the browser", r.sent === 0 && !r.state.prevented, r);

  const press = (target, extra) => {
    const before = page.sent.filter((m) => m.action === "holdBypass").length;
    const c = click(page, target, extra);
    for (const l of c.handlers.filter((h) => h.target === "window").sort((a, b) => b.capture - a.capture)) l.fn(c.event);
    return { state: c.state, held: page.sent.filter((m) => m.action === "holdBypass").length - before };
  };
  const button = { tagName: "BUTTON", parentElement: null };
  let h = press(button, { altKey: true });
  check("Alt on a download button is told to the background", h.held === 1 && !h.state.prevented, h);
  h = press(page.anchor("https://example.com/get?id=7", {}), { altKey: true });
  check("Alt on a link that is not a file name is told too", h.held === 1, h);
  h = press(button, { altKey: true, defaultPrevented: true });
  check("Alt on a click the page handles is told too", h.held === 1, h);
  h = press(page.anchor("https://example.com/a.zip", {}), { altKey: true });
  check("Alt on a file link is told once", h.held === 1 && !h.state.prevented, h);
  h = press(button, {});
  check("a click without the key tells nothing", h.held === 0, h);
  h = press(button, { altKey: true, isTrusted: false });
  check("a script's Alt click tells nothing", h.held === 0, h);

  r = fire(page.anchor("https://example.com/book.pdf", {}));
  check("a plain PDF link is left to the browser's viewer", r.sent === 0 && !r.state.prevented, r);

  r = fire(page.anchor("https://example.com/book.pdf", { download: "" }));
  check("a PDF link marked as a download is taken", r.sent === 1, r);

  r = fire(page.anchor("https://example.com/get?id=7", { download: "" }));
  check("a nameless link marked with download is taken", r.sent === 1, r);

  r = fire(page.anchor("https://example.com/page2", {}));
  check("an ordinary page link is not touched", r.sent === 0 && !r.state.prevented, r);

  const inner = { tagName: "SPAN", parentElement: null };
  const link = page.anchor("https://example.com/b.exe", {});
  r = fire(inner, { composedPath: () => [inner, link] });
  check("the link is found through the event path (shadow DOM)", r.sent === 1, r);

  const collect = (selectionOnly) => {
    let answer = null;
    for (const fn of page.messages) fn({ action: "collectLinks", selectionOnly }, {}, (r) => { answer = r; });
    return answer ? answer.links.map((l) => l.url) : null;
  };
  const select = (text, anchors = []) => {
    const container = { nodeType: 1, querySelectorAll: () => anchors };
    page.win.getSelection = () => ({
      rangeCount: text ? 1 : 0,
      toString: () => text,
      containsNode: () => true,
      getRangeAt: () => ({ cloneContents: () => ({ querySelectorAll: () => [] }), commonAncestorContainer: container })
    });
  };
  const same = (name, got, want) => check(name, JSON.stringify(got) === JSON.stringify(want), got);

  select("first https://example.com/a.zip, then\nftp://files.example.com/b.iso. And magnet:?xt=urn:btih:abc123&dn=x");
  same("links written as text are collected", collect(true),
    ["https://example.com/a.zip", "ftp://files.example.com/b.iso", "magnet:?xt=urn:btih:abc123&dn=x"]);
  select("see (https://example.com/c.zip) or <https://example.com/d_(1).zip>، https://example.com/e.zip؟");
  same("brackets and punctuation around a link are left out", collect(true),
    ["https://example.com/c.zip", "https://example.com/d_(1).zip", "https://example.com/e.zip"]);
  select("https://example.com/page2 and https://example.com/very-long… and notes.zip");
  same("text links follow the same file filter; a shortened one is skipped", collect(true), []);
  const shown = page.anchor("https://t.example.com/x/real.zip", {});
  shown.textContent = " https://example.com/shown.zip ";
  select("https://example.com/shown.zip", [shown]);
  same("a link's own text is not taken a second time", collect(true), ["https://t.example.com/x/real.zip"]);
  select("https://example.com/a.zip https://example.com/a.zip");
  same("the same link twice is one", collect(true), ["https://example.com/a.zip"]);
  select("");
  page.document.activeElement = { tagName: "TEXTAREA", value: "https://example.com/no.zip\nhttps://example.com/yes.zip", selectionStart: 27, selectionEnd: 54 };
  same("links selected inside a text box are collected, only the selected part", collect(true), ["https://example.com/yes.zip"]);
  page.document.activeElement = { tagName: "INPUT", type: "password", value: "https://example.com/secret.zip", selectionStart: 0, selectionEnd: 30 };
  same("a password box is never read", collect(true), []);
  page.document.activeElement = null;
  select("https://example.com/a.zip");
  same("all links of the page does not read plain text", collect(false), []);

  const emit = (target, type, extra) => {
    const c = click(page, button, Object.assign({ type }, extra));
    for (const l of target.listeners.filter((h) => h.type === type).sort((a, b) => b.capture - a.capture)) {
      l.fn(c.event);
      if (c.state.stopped) break;
    }
    return c.state;
  };
  const release = (extra) => { page.timers.length = 0; emit(page, "mouseup", Object.assign({ clientX: 300, clientY: 200 }, extra)); page.settle(); return page.picker(); };
  const asked = () => page.sent.filter((m) => m.action === "sendSelection").length;

  page.document.activeElement = null;
  select("just some ordinary words");
  check("no button for a selection without a link", !release(), page.picker());
  select("get https://example.com/a.zip now");
  let p = release();
  check("a button appears for a selection with a link", !!p && p.style.top === "214px" && p.style.left === "300px", p && p.style);
  check("it sends nothing by itself", asked() === 0, asked());
  let s = emit(page, "mousedown", { composedPath: () => [p] });
  check("pressing the button keeps the selection and hides it from the page", s.prevented && s.stopped && page.picker() === p, s);
  emit(page, "click", { composedPath: () => [p], isTrusted: false });
  check("a script's press on it does nothing", asked() === 0, asked());
  emit(page, "click", { composedPath: () => [p] });
  check("a press sends the selection and removes the button", asked() === 1 && !page.picker(), asked());
  release();
  emit(page, "mousedown");
  check("a press anywhere else removes it", !page.picker());
  release();
  emit(page, "scroll");
  check("scrolling removes it", !page.picker());
  release();
  emit(page, "keydown", { key: "Escape" });
  check("Escape removes it", !page.picker());
  release();
  select("");
  for (const l of page.listeners.filter((h) => h.type === "selectionchange")) l.fn({});
  check("clearing the selection removes it", !page.picker());
  select("get https://example.com/a.zip now");
  check("no button after a right button release", !release({ button: 2 }));
  p = release({ clientX: 1275, clientY: 795 });
  check("it stays inside the window", !!p && p.style.left === "1238px" && p.style.top === "749px", p && p.style);
  emit(page, "mousedown");

  for (const [name, change] of [["the page button is off", { pagePanel: false }], ["the site is hidden", { hiddenSites: ["example.com"] }], ["the extension is off", { enabled: false }], ["the host is excluded", { excludedHosts: ["example.com"] }]]) {
    const quiet = makePage({ settings: Object.assign({}, settings, change) });
    await new Promise((r2) => setImmediate(r2));
    await new Promise((r2) => setImmediate(r2));
    quiet.win.getSelection = () => ({ rangeCount: 1, toString: () => "https://other.test/a.zip", containsNode: () => true, getRangeAt: () => ({ cloneContents: () => ({ querySelectorAll: () => [] }), commonAncestorContainer: { nodeType: 1, querySelectorAll: () => [] } }) });
    quiet.timers.length = 0;
    for (const l of quiet.listeners.filter((h) => h.type === "mouseup")) l.fn({ isTrusted: true, button: 0, clientX: 10, clientY: 10, composedPath: () => [], stopImmediatePropagation() {} });
    quiet.settle();
    check("no button when " + name, !quiet.picker());
  }

  const forcing = async (change) => {
    const f = makePage({ settings: Object.assign({}, settings, { forceKey: "shift" }, change || {}) });
    await new Promise((r2) => setImmediate(r2));
    await new Promise((r2) => setImmediate(r2));
    return f;
  };
  const go = (f, target, extra) => {
    const from = f.sent.length;
    const c = click(f, target, extra);
    for (const l of c.handlers.filter((x) => x.target === "window").sort((a, b) => b.capture - a.capture)) l.fn(c.event);
    const got = f.sent.slice(from);
    return { prevented: c.state.prevented, taken: got.filter((m) => m.action === "sendToFetchJet"), force: got.filter((m) => m.action === "holdForce").length, hold: got.filter((m) => m.action === "holdBypass").length };
  };
  const f = await forcing();
  const shift = { shiftKey: true };
  for (const [name, url] of [["a page link", "https://example.com/page2"], ["a PDF link", "https://example.com/book.pdf"], ["an unlisted file", "https://example.com/model.stl"]]) {
    const g = go(f, f.anchor(url, {}), shift);
    check("force key: " + name + " is sent, marked as forced", g.taken.length === 1 && g.taken[0].forced === true && g.prevented, g);
  }
  let g = go(f, button, shift);
  check("force key on a download button is told to the background", g.force === 1 && g.hold === 0 && !g.prevented, g);
  g = go(f, f.anchor("https://example.com/page2", {}), Object.assign({ defaultPrevented: true }, shift));
  check("force key: a click the page handles stays with the page", g.taken.length === 0 && g.force === 1, g);
  g = go(f, f.anchor("https://example.com/page#part", { href: "#part" }), shift);
  check("force key: a jump inside the page is left alone", g.taken.length === 0 && !g.prevented, g);
  g = go(f, f.anchor("javascript:void(0)", {}), shift);
  check("force key: a script link is left alone", g.taken.length === 0 && !g.prevented, g);
  g = go(f, f.anchor("https://example.com/a.zip", {}));
  check("without the key a link is not marked forced", g.taken.length === 1 && !g.taken[0].forced && g.force === 0, g);
  g = go(f, f.anchor("https://example.com/page2", {}), { shiftKey: true, altKey: true });
  check("with both keys the skip key wins", g.taken.length === 0 && g.hold === 1 && g.force === 0, g);
  const same2 = await forcing({ forceKey: "alt" });
  g = go(same2, same2.anchor("https://example.com/page2", {}), { altKey: true });
  check("the same key for both means skip", g.taken.length === 0 && g.hold === 1 && g.force === 0, g);
  const unset = await forcing({ forceKey: undefined });
  g = go(unset, unset.anchor("https://example.com/page2", {}), shift);
  check("the force key is off until chosen", g.taken.length === 0 && g.force === 0 && !g.prevented, g);
  for (const [name, change, want] of [["link capture off", { captureLinks: false }, 1], ["an excluded host", { excludedHosts: ["example.com"] }, 1], ["the extension off", { enabled: false }, 0]]) {
    const x = await forcing(change);
    g = go(x, x.anchor("https://example.com/a.zip", {}), shift);
    check("force key with " + name + (want ? " still sends" : " sends nothing"), g.taken.length === want && (want || g.force === 0), g);
  }

  const off = makePage({ settings: Object.assign({}, settings, { captureLinks: false }) });
  await new Promise((r2) => setImmediate(r2));
  await new Promise((r2) => setImmediate(r2));
  const t2 = off.listeners.find((l) => l.type === "click" && l.target === "window");
  const c2 = click(off, off.anchor("https://example.com/a.zip", {}));
  if (t2) t2.fn(c2.event);
  check("nothing is taken when link capture is off", off.sent.filter((m) => m.action === "sendToFetchJet").length === 0);

  console.log(failed ? "FAILED: " + failed : "all passed");
  process.exit(failed ? 1 : 0);
}

run().catch((e) => { console.log("  FAIL  harness error: " + (e && e.stack || e)); process.exit(1); });
