"use strict";
const fs = require("fs");
const path = require("path");
const vm = require("vm");

let failed = 0;
function check(name, ok, detail) {
  if (!ok) failed++;
  console.log((ok ? "  ok    " : "  FAIL  ") + name + (ok || detail === undefined ? "" : " : " + JSON.stringify(detail)));
}

class Node {
  constructor(tag) {
    this.tagName = String(tag).toUpperCase();
    this.localName = String(tag).toLowerCase();
    this.attrs = {}; this.children = []; this.parentNode = null; this.listeners = {}; this.style = {}; this._text = "";
    this.isConnected = true; this.hidden = false; this.shadow = null;
    const self = this;
    this.classList = {
      toggle(c, on) { const l = (self.attrs.class || "").split(/\s+/).filter(Boolean).filter((x) => x !== c); if (on) l.push(c); self.attrs.class = l.join(" "); },
      add(c) { this.toggle(c, true); },
      remove(c) { this.toggle(c, false); },
      contains(c) { return (self.attrs.class || "").split(/\s+/).includes(c); }
    };
  }
  get parentElement() { return this.parentNode; }
  get nextElementSibling() { return null; }
  set textContent(v) { this._text = String(v); this.children = []; }
  get textContent() { return this._text + this.children.map((c) => c.textContent).join(""); }
  get title() { return this.attrs.title || ""; }
  set title(v) { this.attrs.title = String(v); }
  get href() { return this.attrs.href || ""; }
  setAttribute(k, v) { this.attrs[k] = String(v); }
  getAttribute(k) { return k in this.attrs ? this.attrs[k] : null; }
  hasAttribute(k) { return k in this.attrs; }
  append(...kids) { for (const k of kids) this.appendChild(typeof k === "string" ? Object.assign(new Node("#text"), { _text: k }) : k); }
  appendChild(k) { if (k.parentNode) k.remove(); k.parentNode = this; this.children.push(k); return k; }
  replaceChildren(...kids) { this.children = []; this.append(...kids); }
  remove() { if (this.parentNode) this.parentNode.children = this.parentNode.children.filter((c) => c !== this); this.parentNode = null; }
  addEventListener(type, fn) { (this.listeners[type] = this.listeners[type] || []).push(fn); }
  fire(type, extra) {
    const e = Object.assign({ type, isTrusted: true, key: "", preventDefault() {}, stopPropagation() {}, stopImmediatePropagation() {} }, extra);
    for (const fn of this.listeners[type] || []) fn(e);
  }
  attachShadow() { this.shadow = new Node("#shadow"); return this.shadow; }
  find(pred, out = []) { for (const c of this.children) { if (pred(c)) out.push(c); c.find(pred, out); } return out; }
  getElementById(id) { return this.find((n) => n.attrs.id === id)[0] || null; }
  matches(sel) {
    if (sel[0] === ".") return this.classList.contains(sel.slice(1));
    if (sel[0] === "#") return this.attrs.id === sel.slice(1);
    if (sel === "a[href]") return this.localName === "a" && !!this.attrs.href;
    return this.localName === sel.toLowerCase();
  }
  querySelectorAll(sel) {
    if (/^[.#]?[\w-]+$/.test(sel) || sel === "a[href]") return this.find((n) => n.matches(sel));
    return [];
  }
  querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }
  contains(n) { return n === this || this.find((c) => c === n).length > 0; }
  closest() { return null; }
  getBoundingClientRect() { return this.rect || { left: 0, top: 0, right: 0, bottom: 0, width: 0, height: 0 }; }
}

function makeVideo(topOffset) {
  const v = new Node("video");
  v.rect = { left: 100, top: topOffset, right: 740, bottom: topOffset + 360, width: 640, height: 360 };
  v.paused = false; v.ended = false; v.duration = 600; v.currentSrc = "blob:x"; v.src = "";
  return v;
}

function makePage({ href, hostname, buildDom, reply, top = true }) {
  const sent = [];
  const handlers = [];
  const timers = [];
  const html = new Node("html");
  buildDom(html);
  const document = {
    createElement: (t) => new Node(t),
    createElementNS: (ns, t) => new Node(t),
    querySelectorAll: (s) => html.querySelectorAll(s),
    querySelector: (s) => html.querySelector(s),
    addEventListener() {},
    elementsFromPoint: () => [],
    documentElement: html,
    body: html,
    title: "Test Page",
    contentType: "text/html"
  };
  const win = {
    top: null,
    addEventListener() {},
    location: { href, hostname, ancestorOrigins: [] },
    innerWidth: 1280,
    innerHeight: 1600,
    getSelection: () => null
  };
  const api = {
    runtime: {
      sendMessage(msg) {
        sent.push(msg);
        if (msg.action === "getSettings") return Promise.resolve({ enabled: true });
        if (msg.action === "resolveVideo") return Promise.resolve(reply || { items: [] });
        if (msg.action === "openPageDialog") return Promise.resolve({ ok: true });
        if (msg.action === "downloadItem") return Promise.resolve({ ok: true });
        return Promise.resolve({});
      },
      onMessage: { addListener(fn) { handlers.push(fn); } }
    },
    storage: { onChanged: { addListener() {} }, local: { get: () => Promise.resolve({}), set: () => Promise.resolve() } }
  };
  const context = {
    window: win, document, chrome: api,
    navigator: { userAgent: "Mozilla/5.0 (Linux; Android 14) Chrome/130 Mobile", maxTouchPoints: 0 },
    location: win.location, innerWidth: 1280, innerHeight: 1600, console,
    URL, Map, Set, Promise, Array, Object, String, Number, RegExp, Math, JSON, Date, Error,
    setTimeout, clearTimeout, setInterval: (fn) => { timers.push(fn); return timers.length; }, clearInterval() {},
    addEventListener() {}, MouseEvent: function () {},
    PerformanceObserver: function () { this.observe = () => {}; },
    performance: { getEntriesByType: () => [] },
    fjT: (k) => k, fjIsRtl: () => false, fjOnLanguage() {}, fjReason: (r) => r, fjTheme: () => "dark", fjOnTheme() {},
    getComputedStyle: () => ({}),
    MutationObserver: function () { this.observe = () => {}; },
    requestAnimationFrame: (fn) => fn()
  };
  context.window.window = context.window;
  win.top = top ? win : {};
  context.self = context.window;
  vm.createContext(context);
  vm.runInContext(fs.readFileSync(path.join(__dirname, "..", "content.js"), "utf8"), context, { filename: "content.js" });
  return { sent, handlers, timers, html };
}

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const bubblesOf = (html) => html.children.filter((c) => c.localName === "fetchjet-button");
const rowsOf = (root) => root.find((n) => n.attrs.class && n.attrs.class.split(" ").includes("item"));

(async () => {
  const lecture = "https://www.udemy.com/course/x/learn/lecture/1";
  const single = makePage({
    href: lecture,
    hostname: "www.udemy.com",
    buildDom: (html) => { html.appendChild(makeVideo(100)); },
    reply: { items: [{ kind: "media", label: "Video stream", sub: "https://v.example/x.m3u8", url: "https://v.example/x.m3u8", stream: true }] }
  });
  await wait(30);
  single.handlers[0]({ action: "openPanel" }, {}, () => {});
  await wait(60);
  const singleRoot = bubblesOf(single.html)[0]?.shadow;
  check("single non-regex video: bubble created", !!singleRoot);
  check("single non-regex video: lookUp calls resolveVideo with page + fromVideo", single.sent.some((m) => m.action === "resolveVideo" && m.page === lecture && m.fromVideo === true), single.sent);
  single.sent.length = 0;
  const cut = singleRoot.find((n) => n.attrs.class === "cut")[0];
  check("single non-regex video: captured row has .cut arrow", !!cut);
  if (cut) {
    cut.fire("click");
    await wait(20);
  }
  check("captured stream row arrow: sends downloadItem with review: true", single.sent.length === 1 && single.sent[0].action === "downloadItem" && single.sent[0].item.review === true && single.sent[0].item.url === "https://v.example/x.m3u8", single.sent);
  single.sent.length = 0;
  singleRoot.getElementById("go").fire("click");
  await wait(20);
  check("single non-regex video: #go sends openPageDialog with page + fromVideo", single.sent.length === 1 && single.sent[0].action === "openPageDialog" && single.sent[0].page === lecture && single.sent[0].fromVideo === true, single.sent);

  const feedUrl = "https://example.com/feed";
  const multi = makePage({
    href: feedUrl,
    hostname: "example.com",
    buildDom: (html) => {
      html.appendChild(makeVideo(80));
      html.appendChild(makeVideo(520));
    },
    reply: { items: [{ kind: "media", label: "Wrong", url: "https://v.example/wrong.mp4" }] }
  });
  await wait(30);
  multi.handlers[0]({ action: "openPanel" }, {}, () => {});
  await wait(60);
  const multiBubbles = bubblesOf(multi.html);
  check("multi video without ownLink: bubbles created", multiBubbles.length >= 1, multiBubbles.length);
  const mb = multiBubbles[0].shadow;
  check("multi video without ownLink: lookUp sends zero resolveVideo", !multi.sent.some((m) => m.action === "resolveVideo"), multi.sent);
  check("multi video without ownLink: shows errCantGet", mb.textContent.includes("errCantGet"), mb.textContent);
  multi.sent.length = 0;
  mb.getElementById("go").fire("click");
  await wait(20);
  check("multi video without ownLink: #go fails closed with zero sends", multi.sent.length === 0, multi.sent);
  const pageRow = rowsOf(mb).find((r) => r.textContent.includes("itemOpenApp"));
  check("multi video without ownLink: explicit page row present", !!pageRow);
  if (pageRow) {
    pageRow.fire("click");
    await wait(20);
  }
  check("multi video without ownLink: explicit page row sends openPageDialog without fromVideo", multi.sent.length === 1 && multi.sent[0].action === "openPageDialog" && multi.sent[0].page === feedUrl && !multi.sent[0].fromVideo, multi.sent);

  const ambig = makePage({
    href: lecture,
    hostname: "www.udemy.com",
    buildDom: (html) => {
      const card = new Node("article");
      const a1 = new Node("a"); a1.setAttribute("href", "https://www.youtube.com/watch?v=11111111111");
      const a2 = new Node("a"); a2.setAttribute("href", "https://www.youtube.com/watch?v=22222222222");
      card.append(a1, makeVideo(100), a2);
      html.appendChild(card);
    }
  });
  await wait(30);
  ambig.handlers[0]({ action: "openPanel" }, {}, () => {});
  await wait(60);
  const ab = bubblesOf(ambig.html)[0]?.shadow;
  check("ambiguous container (2 links): lookUp sends zero resolveVideo", !ambig.sent.some((m) => m.action === "resolveVideo"), ambig.sent);
  ambig.sent.length = 0;
  ab.getElementById("go").fire("click");
  await wait(20);
  check("ambiguous container (2 links): #go fails closed with zero sends", ambig.sent.length === 0, ambig.sent);

  const linkA = "https://www.youtube.com/watch?v=aaaaaaaaaaa";
  const linkB = "https://www.youtube.com/watch?v=bbbbbbbbbbb";
  const cards = makePage({
    href: feedUrl,
    hostname: "example.com",
    buildDom: (html) => {
      const c1 = new Node("article");
      const a1 = new Node("a"); a1.setAttribute("href", linkA);
      c1.append(a1, makeVideo(80));
      const c2 = new Node("article");
      const a2 = new Node("a"); a2.setAttribute("href", linkB);
      c2.append(a2, makeVideo(520));
      html.append(c1, c2);
    },
    reply: { items: [] }
  });
  await wait(30);
  for (const fn of cards.timers) { try { fn(); } catch (_) {} }
  await wait(30);
  const cbs = bubblesOf(cards.html);
  check("two cards with unique links: two bubbles created", cbs.length === 2, cbs.length);
  cards.sent.length = 0;
  cbs[0].shadow.getElementById("go").fire("click");
  await wait(20);
  cbs[1].shadow.getElementById("go").fire("click");
  await wait(20);
  const cardPages = cards.sent.filter((m) => m.action === "openPageDialog").map((m) => m.page);
  check("two cards with unique links: each #go targets its own link", cardPages.length === 2 && cardPages.includes(linkA) && cardPages.includes(linkB), cards.sent);

  console.log(failed ? failed + " FAILED" : "all ok");
  process.exit(failed ? 1 : 0);
})();
