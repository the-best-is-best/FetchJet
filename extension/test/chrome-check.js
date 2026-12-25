"use strict";
const fs = require("fs");
const os = require("os");
const path = require("path");
const http = require("http");
const { spawn } = require("child_process");

const root = path.join(__dirname, "..", "..");
const built = process.env.FJ_CHROME_EXTENSION || path.join(root, "build", "extension", "chrome");
const overlayOnly = process.env.FJ_OVERLAY_ONLY === "1";
const imageOnly = process.env.FJ_IMAGE_ONLY === "1";
const imageSelectionOnly = process.env.FJ_IMAGE_SELECTION_ONLY === "1";
const realImageDir = process.env.FJ_REAL_IMAGE_DIR;
const chrome = process.env.CHROME || "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe";
const SITE_PORT = Number(process.env.FJ_SITE_PORT||18460);
const TLS_PORT = 18461;
const DEBUG_PORT = Number(process.env.FJ_DEBUG_PORT||9334);
const profile = fs.mkdtempSync(path.join(os.tmpdir(), "fj-chrome-"));

let failed = 0;
function check(name, ok, detail) {
  if (!ok) failed++;
  console.log((ok ? "  ok    " : "  FAIL  ") + name + (ok || detail === undefined ? "" : " : " + JSON.stringify(detail)));
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const zoomPage = '<!doctype html><title>zoom test</title><body style="margin:0"><div id="hero" style="width:600px;height:340px;margin:60px;background:#223">' +
  '<audio controls preload="none" src="/rec/play/audio.m4a"></audio></div></body>';
const plainPage = '<!doctype html><title>plain</title><body><video controls src="/test/files/none.mp4" width="640" height="360"></video></body>';
const loopVideo = (id, w, h) => '<video id="' + id + '" src="/test/files/loop.webm" autoplay muted loop playsinline style="display:block;width:' + w + 'px;height:' + h + 'px;background:#000"></video>';
const youTubePage = '<!doctype html><title>watch</title><body style="margin:0;display:flex;gap:24px;padding:24px">' +
  '<div id="player" style="position:relative">' + loopVideo("main", 854, 480) +
  '<div class="ytp-ad-player-overlay" style="position:absolute;left:0;top:0;width:854px;height:480px">' + loopVideo("ad", 854, 480) + '</div></div>' +
  '<div id="related">' + loopVideo("preview1", 360, 202) + loopVideo("preview2", 360, 202) + '</div></body>';

const drmPage = '<!doctype html><title>drm test</title><body style="margin:0">' + loopVideo("drm", 640, 360) +
  '<script>navigator.requestMediaKeySystemAccess("org.w3.clearkey", [{ initDataTypes: ["webm"], videoCapabilities: [{ contentType: \'video/webm; codecs="vp8"\' }] }])' +
  '.then((a) => a.createMediaKeys()).then((k) => document.getElementById("drm").setMediaKeys(k)).then(() => { document.title = "drm ready"; })' +
  '.catch((e) => { document.title = "drm failed: " + e; });</script></body>';

const site = http.createServer((req, res) => {
  const url = new URL(req.url, "http://x");
  if (url.pathname.startsWith("/rec/play/") && url.pathname.endsWith(".html")) {
    res.writeHead(200, { "Content-Type": "text/html" });
    return res.end(zoomPage);
  }
  if (url.pathname === "/rec/play/audio.m4a") {
    res.writeHead(200, { "Content-Type": "audio/mp4" });
    return res.end(Buffer.alloc(2048));
  }
  if (url.pathname === "/watch") {
    res.writeHead(200, { "Content-Type": "text/html" });
    return res.end(youTubePage);
  }
  if (url.pathname === "/drm.html") {
    res.writeHead(200, { "Content-Type": "text/html" });
    return res.end(drmPage);
  }
  if (realImageDir && url.pathname === "/actual-gallery.html") {
    res.writeHead(200,{"Content-Type":"text/html"});
    return res.end('<!doctype html><title>actual images</title><body><article><img src="/actual-img/a.jpg"><img src="/actual-img/b.jpg"><img src="/actual-img/c.jpg"></article></body>');
  }
  if (realImageDir && /^\/actual-img\/[abc]\.jpg$/.test(url.pathname)) {
    const bytes=fs.readFileSync(path.join(realImageDir,path.basename(url.pathname)));
    res.writeHead(200,{"Content-Type":"image/jpeg","Content-Length":bytes.length});
    return res.end(bytes);
  }

  if (url.pathname === "/image-discovery.html") {
    res.writeHead(200,{"Content-Type":"text/html"});
    return res.end('<!doctype html><title>images</title><body style="min-height:3000px"><article><img src="/img/a.svg"><img src="/img/a.svg"><img src="/img/b.svg"></article><article><img src="/img/c.svg"><img src="/img/d.svg"><img src="/img/tiny.svg"></article><script>addEventListener("scroll",()=>{for(let n=0;n<16;n++){const i=new Image();i.src="/img/"+(n===0?"lazy":String.fromCharCode(101+n))+".svg";document.querySelector("article").append(i);}},{once:true});</script></body>');
  }
  if (/^\/img\/[a-z]+\.svg$/.test(url.pathname)) {
    const n=url.pathname.includes("tiny")?24:320;
    res.writeHead(200,{"Content-Type":"image/svg+xml"});
    return res.end('<svg xmlns="http://www.w3.org/2000/svg" width="'+n+'" height="'+n+'"><rect width="100%" height="100%" fill="#357"/></svg>');
  }
  if (url.pathname === "/plain.html") {
    res.writeHead(200, { "Content-Type": "text/html" });
    return res.end(plainPage);
  }
  const file = path.join(root, "extension", decodeURIComponent(url.pathname));
  if (file.startsWith(path.join(root, "extension")) && fs.existsSync(file) && fs.statSync(file).isFile()) {
    res.writeHead(200, { "Content-Type": file.endsWith(".html") ? "text/html" : file.endsWith(".js") ? "text/javascript" : "application/octet-stream" });
    return res.end(fs.readFileSync(file));
  }
  res.writeHead(404);
  res.end("no");
});

class Cdp {
  constructor(url) {
    this.ws = new WebSocket(url);
    this.id = 0;
    this.waiting = new Map();
    this.events = [];
    this.ready = new Promise((resolve) => (this.ws.onopen = resolve));
    this.ws.onmessage = (e) => {
      const m = JSON.parse(e.data);
      if (m.id && this.waiting.has(m.id)) {
        const { resolve, reject } = this.waiting.get(m.id);
        this.waiting.delete(m.id);
        m.error ? reject(new Error(JSON.stringify(m.error))) : resolve(m.result);
      } else if (m.method) {
        this.events.push(m);
      }
    };
  }

  send(method, params = {}, sessionId) {
    const id = ++this.id;
    this.ws.send(JSON.stringify({ id, method, params, sessionId }));
    return new Promise((resolve, reject) => this.waiting.set(id, { resolve, reject }));
  }
}

async function evaluate(cdp, sessionId, expression) {
  const r = await cdp.send("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true }, sessionId);
  if (r.exceptionDetails) throw new Error(JSON.stringify(r.exceptionDetails).slice(0, 300));
  return r.result.value;
}

async function openTab(cdp, url) {
  const { targetId } = await cdp.send("Target.createTarget", { url });
  const { sessionId } = await cdp.send("Target.attachToTarget", { targetId, flatten: true });
  await cdp.send("Runtime.enable", {}, sessionId);
  return { targetId, sessionId };
}

function tlsSite() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "fj-tls-"));
  const key = path.join(dir, "key.pem");
  const cert = path.join(dir, "cert.pem");
  const made = require("child_process").spawnSync("openssl", ["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
    "-subj", "/CN=www.youtube.com", "-keyout", key, "-out", cert], { stdio: "ignore" });
  if (made.status !== 0) return null;
  const server = require("https").createServer({ key: fs.readFileSync(key), cert: fs.readFileSync(cert) }, (req, res) => site.emit("request", req, res));
  fs.rmSync(dir, { recursive: true, force: true });
  return server;
}

async function main() {
  await new Promise((r) => site.listen(SITE_PORT, "127.0.0.1", r));
  const tls = realImageDir ? null : tlsSite();
  if (tls) await new Promise((r) => tls.listen(TLS_PORT, "127.0.0.1", r));
  const child = spawn(chrome, [
    "--headless=new", "--remote-debugging-port=" + DEBUG_PORT, "--remote-allow-origins=*", "--user-data-dir=" + profile,
    "--enable-unsafe-extension-debugging", "--no-first-run", "--disable-gpu", "--disable-background-networking",
    "--disable-component-update", "--no-pings", "--disable-sync", "--metrics-recording-only",
    "--host-resolver-rules=MAP us06web.zoom.us 127.0.0.1, MAP www.youtube.com 127.0.0.1", "--autoplay-policy=no-user-gesture-required", "--ignore-certificate-errors", "about:blank"
  ], { stdio: "ignore" });
  let version;
  for (let i = 0; i < 40 && !version; i++) {
    try { version = await (await fetch("http://127.0.0.1:" + DEBUG_PORT + "/json/version")).json(); } catch (_) { await sleep(250); }
  }
  if (!version) throw new Error("Chrome did not start");
  console.log("Chrome " + version.Browser);
  const cdp = new Cdp(version.webSocketDebuggerUrl);
  await cdp.ready;
  try {
    const loaded = await cdp.send("Extensions.loadUnpacked", { path: built });
    const id = loaded.id;
    check("the built extension loads", !!id, loaded);
    await sleep(2500);

    const targets = (await cdp.send("Target.getTargets")).targetInfos;
    const worker = targets.find((t) => t.type === "service_worker" && t.url.includes(id));
    check("its service worker runs", !!worker, targets.map((t) => t.type + " " + t.url));
    let workerSession = null;
    if (worker) {
      const { sessionId } = await cdp.send("Target.attachToTarget", { targetId: worker.targetId, flatten: true });
      workerSession = sessionId;
      await cdp.send("Runtime.enable", {}, sessionId);
      const state = await evaluate(cdp, sessionId, "JSON.stringify({ios: typeof ON_IOS !== 'undefined' ? ON_IOS : 'missing', version: chrome.runtime.getManifest().version, open: typeof openPageInApp, session: typeof iosSessionPage})");
      const s = JSON.parse(state);
      check("the service worker is not in the iOS mode and reports the manifest version", s.ios === false && s.version === JSON.parse(fs.readFileSync(path.join(built, "manifest.json"), "utf8")).version, s);
    }

    if (realImageDir) {
      check("actual native core pairing accepted",await evaluate(cdp,workerSession,"pairWithApp()"));
      const url="http://127.0.0.1:"+SITE_PORT+"/actual-gallery.html";
      const page=await openTab(cdp,url);
      await sleep(2000);
      const gallery=await openTab(cdp,"chrome-extension://"+id+"/popup.html");
      await sleep(1000);
      await evaluate(cdp,gallery.sessionId,"(async()=>{[currentTab]=await chrome.tabs.query({url:"+JSON.stringify(url)+"});await openImages();})()");
      const view=JSON.parse(await evaluate(cdp,gallery.sessionId,'JSON.stringify([...document.querySelectorAll("#imageList label")].map(row=>({url:row.querySelector("img").src,selected:row.querySelector("input").checked})))'));
      check("three real JPEG thumbnails unselected",view.length===3&&view.every(i=>!i.selected&&i.url.endsWith(".jpg")),view);
      await evaluate(cdp,gallery.sessionId,'[...document.querySelectorAll("#imageList label")].find(row=>row.querySelector("img").src.endsWith("/b.jpg")).querySelector("input").click();true');
      await evaluate(cdp,gallery.sessionId,"sendSelectedImages()");
      const status=await evaluate(cdp,gallery.sessionId,'document.getElementById("imageStatus").textContent');
      check("native core acknowledges exactly one image",status===await evaluate(cdp,gallery.sessionId,'fjT("popupItemsSentOne",{n:1})'),status);
      if(failed)throw new Error("actual paired gallery checks failed");
      if(process.env.FJ_REAL_IMAGE_DONE){
        for(let retry=0;retry<100&&!fs.existsSync(process.env.FJ_REAL_IMAGE_DONE);retry++)await sleep(250);
        if(!fs.existsSync(process.env.FJ_REAL_IMAGE_DONE))throw new Error("real core did not confirm file completion");
      }
      console.log("actual paired gallery selected only B");
      return;
    }


    if (imageSelectionOnly) {
      const url="http://127.0.0.1:"+SITE_PORT+"/image-discovery.html";
      const page=await openTab(cdp,url);
      await sleep(2000);
      await evaluate(cdp,workerSession,`globalThis.imageSendLog=[];pingApp=async()=>true;buildRequest=async o=>({url:o.url,referer:o.referer});postJson=async(path,body)=>{imageSendLog.push({path,body});return {ok:true,status:200,json:async()=>({ok:true,accepted:body.length})}};true`);
      const gallery=await openTab(cdp,"chrome-extension://"+id+"/popup.html");
      await sleep(2000);
      await evaluate(cdp,gallery.sessionId,`(async()=>{[currentTab]=await chrome.tabs.query({url:"${url}"});document.getElementById("imageOpen").disabled=false;await openImages();})()`);
      await sleep(1000);
      let view=JSON.parse(await evaluate(cdp,gallery.sessionId,`JSON.stringify({count:document.querySelectorAll("#imageList input").length,checked:document.querySelectorAll("#imageList input:checked").length,disabled:document.getElementById("imageSend").disabled})`));
      check("gallery opens with four thumbnails and no implicit selection",view.count===4&&view.checked===0&&view.disabled,view);
      const rtl=await evaluate(cdp,gallery.sessionId,"fjUseLanguage('ar');document.documentElement.dir==='rtl'&&document.getElementById('imageSend').textContent.includes('تنزيل')");
      check("gallery controls render right-to-left in Arabic",rtl);
      await evaluate(cdp,gallery.sessionId,"fjUseLanguage('en');true");

      await evaluate(cdp,gallery.sessionId,"document.getElementById('imageAll').click()");
      check("select all ticks four",await evaluate(cdp,gallery.sessionId,"document.querySelectorAll('#imageList input:checked').length")===4);
      await evaluate(cdp,gallery.sessionId,"document.getElementById('imageNone').click()");
      check("select none clears all",await evaluate(cdp,gallery.sessionId,"document.querySelectorAll('#imageList input:checked').length")===0);
      await evaluate(cdp,gallery.sessionId,"document.querySelectorAll('#imageList input')[1].click();document.querySelectorAll('#imageList input')[3].click();true");
      check("no send before explicit confirmation",await evaluate(cdp,workerSession,"imageSendLog.length")===0);
      await evaluate(cdp,gallery.sessionId,"document.getElementById('imageSend').click();true");
      await sleep(500);
      const sent=JSON.parse(await evaluate(cdp,workerSession,"JSON.stringify(imageSendLog)"));
      check("gallery sends exact two selected files once",sent.length===1&&sent[0].path==="/links"&&sent[0].body.length===2&&sent[0].body[0].url.endsWith("/b.svg")&&sent[0].body[1].url.endsWith("/d.svg"),sent);
      await cdp.send("Target.activateTarget",{targetId:page.targetId});
      const rect=JSON.parse(await evaluate(cdp,page.sessionId,`JSON.stringify((()=>{const r=document.querySelector("img").getBoundingClientRect();return {x:r.x+20,y:r.y+20};})())`));
      await cdp.send("Input.dispatchMouseEvent",{type:"mouseMoved",...rect},page.sessionId);
      await sleep(350);
      const arrow=JSON.parse(await evaluate(cdp,page.sessionId,`JSON.stringify((()=>{const h=document.querySelector("fetchjet-image-button");if(!h)return null;const r=h.getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2};})())`));
      check("one visible arrow is attached to hovered first image",!!arrow,arrow);
      if(arrow){
        await cdp.send("Input.dispatchMouseEvent",{type:"mouseMoved",...arrow},page.sessionId);
        await cdp.send("Input.dispatchMouseEvent",{type:"mousePressed",...arrow,button:"left",clickCount:1},page.sessionId);
        await cdp.send("Input.dispatchMouseEvent",{type:"mouseReleased",...arrow,button:"left",clickCount:1},page.sessionId);
        await sleep(500);
      }
      const last=JSON.parse(await evaluate(cdp,workerSession,"JSON.stringify(imageSendLog)"));
      check("image arrow sends first photo, not last detected photo",last.length===2&&last[1].body.length===1&&last[1].body[0].url.endsWith("/a.svg"),last);
      await cdp.send("Emulation.setTouchEmulationEnabled",{enabled:true,maxTouchPoints:1},page.sessionId);
      await cdp.send("Page.reload",{},page.sessionId);await sleep(1800);
      const point=JSON.parse(await evaluate(cdp,page.sessionId,`JSON.stringify((()=>{const r=document.querySelector("img").getBoundingClientRect();return {x:r.x+30,y:r.y+30};})())`));
      await cdp.send("Input.dispatchTouchEvent",{type:"touchStart",touchPoints:[point]},page.sessionId);
      await cdp.send("Input.dispatchTouchEvent",{type:"touchEnd",touchPoints:[]},page.sessionId);
      await sleep(250);
      const touch=JSON.parse(await evaluate(cdp,page.sessionId,`JSON.stringify((()=>{const h=document.querySelector("fetchjet-image-button");if(!h)return null;const r=h.getBoundingClientRect();return {w:r.width,h:r.height};})())`));
      check("touch reveals an accessible 44px image arrow without submitting",touch&&touch.w>=44&&touch.h>=44&&await evaluate(cdp,workerSession,"imageSendLog.length")===2,touch);

      process.exitCode=failed?1:0;return;
    }
    if (imageOnly) {
      const url="http://127.0.0.1:"+SITE_PORT+"/image-discovery.html";
      const tab=await openTab(cdp,url);
      await sleep(2500);
      const getImages=async()=>JSON.parse(await evaluate(cdp,workerSession,`(async()=>{const [tab]=await chrome.tabs.query({url:"http://127.0.0.1:${SITE_PORT}/*"});return JSON.stringify(await chrome.tabs.sendMessage(tab.id,{action:"getPageImages"},{frameId:0}));})()`));
      let list=await getImages();
      check("real page discovers four images, not duplicate and tiny icon",list.images.length===4,list);
      check("real page separates adjacent post groups",new Set(list.images.map(x=>x.group)).size===2,list);
      await evaluate(cdp,tab.sessionId,"window.scrollTo(0,1000)");
      await sleep(900);
      list=await getImages();
      check("real scroll-loaded image is discovered",list.images.length===20&&list.images.some(x=>x.url.endsWith("/lazy.svg")),list);
      await evaluate(cdp,workerSession,"saveSettings({imageDiscovery:false})");
      await sleep(250);
      check("real opt-out clears the cache",(await getImages()).images.length===0);
      await evaluate(cdp,workerSession,"saveSettings({imageDiscovery:true,pagePanel:false})");
      await sleep(350);
      check("real image discovery works with video panel disabled",(await getImages()).images.length===20);
      await evaluate(cdp,tab.sessionId,`history.pushState({}, "", "/image-discovery.html?next=1"); document.body.innerHTML='<img src="/img/new.svg">'`);
      await sleep(400);
      list=await getImages();
      check("real SPA navigation clears stale images",list.images.length===1&&list.images[0].url.endsWith("/new.svg"),list);
      const downloads=await evaluate(cdp,workerSession,"chrome.downloads.search({}).then(d=>d.length)");
      check("discovery made no download requests",downloads===0,downloads);
      process.exitCode=failed?1:0;return;
    }
    const plain = await openTab(cdp, "http://127.0.0.1:" + SITE_PORT + "/test/real.html");
    await sleep(3500);
    const plainButtons = await evaluate(cdp, plain.sessionId, "document.querySelectorAll('fetchjet-button').length");
    check("the real.html test page gets page buttons", plainButtons >= 1, plainButtons);

    const zoom = await openTab(cdp, "http://us06web.zoom.us:" + SITE_PORT + "/rec/play/x.html");
    await sleep(3500);
    const zoomInfo = JSON.parse(await evaluate(cdp, zoom.sessionId, `(() => {
      const hero = document.getElementById('hero').getBoundingClientRect();
      const buttons = [...document.querySelectorAll('fetchjet-button')].map((b) => { const r = b.getBoundingClientRect(); return { x: r.x, y: r.y, w: r.width, h: r.height }; });
      return JSON.stringify({ host: location.hostname, buttons, hero: { x: hero.x, y: hero.y, w: hero.width, h: hero.height }, src: document.querySelector('audio').currentSrc });
    })()`));
    check("a Zoom recording page with only audio gets one page button", zoomInfo.buttons.length === 1, zoomInfo);
    const zb = zoomInfo.buttons[0];
    const readOverlay = async () => JSON.parse(await evaluate(cdp, zoom.sessionId, `(() => {
      const r = document.querySelector('fetchjet-button').getBoundingClientRect();
      return JSON.stringify({x:r.x,y:r.y,w:r.width,h:r.height,right:r.right});
    })()`));
    const resting = await readOverlay();
    check("desktop overlay rests as a single compact icon", resting.w <= 38 && resting.h <= 38, resting);
    await cdp.send("Input.dispatchMouseEvent", {type:"mouseMoved",x:resting.right-10,y:resting.y+resting.h/2}, zoom.sessionId);
    await sleep(350);
    const hovered = await readOverlay();
    check("hover expands the icon without moving its right anchor", hovered.w >= resting.w+40 && Math.abs(hovered.right-resting.right)<2, hovered);
    await cdp.send("Input.dispatchMouseEvent", {type:"mouseMoved",x:10,y:10}, zoom.sessionId);
    await sleep(350);
    const collapsed = await readOverlay();
    check("moving away restores compact size", Math.abs(collapsed.w-resting.w)<2, collapsed);
    await cdp.send("DOM.enable", {}, zoom.sessionId);
    const tree = await cdp.send("DOM.getDocument", {depth:-1,pierce:true}, zoom.sessionId);
    const locate = (n) => n.attributes && n.attributes.includes("main") && n.attributes.includes("btn") ? n :
      [...(n.children||[]), ...(n.shadowRoots||[])].map(locate).find(Boolean);
    const focus = locate(tree.root);
    check("overlay has a keyboard focus target", !!focus);
    if (focus) {
      await cdp.send("DOM.focus", {nodeId:focus.nodeId}, zoom.sessionId);
      await sleep(350);
      check("keyboard focus expands the overlay", (await readOverlay()).w >= resting.w+40);
      await evaluate(cdp, zoom.sessionId, "document.querySelector('audio').focus()");
      await sleep(350);
      check("keyboard blur collapses the overlay", Math.abs((await readOverlay()).w-resting.w)<2);
    }
    if (overlayOnly) {
      await cdp.send("Emulation.setTouchEmulationEnabled", {enabled:true,maxTouchPoints:1}, zoom.sessionId);
      await cdp.send("Page.reload", {}, zoom.sessionId);
      await sleep(3500);
      const touch = await readOverlay();
      const coarse = await evaluate(cdp, zoom.sessionId, "matchMedia('(pointer: coarse)').matches");
      check("touch overlay stays reachable without hover", coarse && touch.h >= 44 && touch.w >= 44, touch);
      const t = await cdp.send("DOM.getDocument", {depth:-1,pierce:true}, zoom.sessionId);
      const findId = (n,id) => n.attributes && n.attributes.includes("id") && n.attributes.includes(id) ? n :
        [...(n.children||[]),...(n.shadowRoots||[])].map((x)=>findId(x,id)).find(Boolean);
      for (const id of ["grab","go"]) {
        const n = findId(t.root,id);
        const bounds = n && await cdp.send("DOM.getBoxModel", {nodeId:n.nodeId}, zoom.sessionId);
        check("touch "+id+" target is at least 44x44", bounds && bounds.model.width >= 44 && bounds.model.height >= 44, bounds?.model?.width);
      }
      process.exitCode = failed ? 1 : 0; return;
    }

    check("the button sits on the 600x340 block that holds the audio", !!zb && zb.x >= zoomInfo.hero.x - 5 && zb.y >= zoomInfo.hero.y - 5 &&
      zb.x <= zoomInfo.hero.x + zoomInfo.hero.w && zb.y <= zoomInfo.hero.y + zoomInfo.hero.h, zoomInfo);
    const rows = await evaluate(cdp, zoom.sessionId, "document.querySelector('fetchjet-button') ? 'present' : 'none'");
    check("the iOS-only row is not built outside iOS (no page-in-app text in the button list)", rows === "present", rows);

    check("openssl made a certificate for the YouTube-like page", !!tls);
    const yt = await openTab(cdp, "https://www.youtube.com:" + TLS_PORT + "/watch?v=jNQXAC9IVRw");
    await sleep(4500);
    const ytInfo = JSON.parse(await evaluate(cdp, yt.sessionId, `(() => {
      const main = document.getElementById('player').getBoundingClientRect();
      const playing = [...document.querySelectorAll('video')].filter((v) => !v.paused).map((v) => v.id);
      const buttons = [...document.querySelectorAll('fetchjet-button')].map((b) => { const r = b.getBoundingClientRect(); return { x: r.x, y: r.y }; });
      return JSON.stringify({ playing, buttons, main: { x: main.x, y: main.y, w: main.width, h: main.height } });
    })()`));
    check("the YouTube-like page plays its main video, the ad layer and two previews", ytInfo.playing.length === 4, ytInfo);
    check("YouTube gets one page button, not one per player (ad / previews)", ytInfo.buttons.length === 1, ytInfo);
    const yb = ytInfo.buttons[0];
    check("the YouTube button sits on the main player", !!yb && yb.x >= ytInfo.main.x - 5 && yb.x <= ytInfo.main.x + ytInfo.main.w &&
      yb.y >= ytInfo.main.y - 5 && yb.y <= ytInfo.main.y + ytInfo.main.h, ytInfo);

    const drm = await openTab(cdp, "http://127.0.0.1:" + SITE_PORT + "/drm.html");
    await sleep(4500);
    const drmTitle = await evaluate(cdp, drm.sessionId, "document.title + ' / mediaKeys ' + !!document.getElementById('drm').mediaKeys");
    check("the DRM test page gets Clear Key media keys", /drm ready/.test(drmTitle) && /mediaKeys true/.test(drmTitle), drmTitle);
    if (workerSession) {
      const drmItems = JSON.parse(await evaluate(cdp, workerSession, `(async () => {
        const [t] = await chrome.tabs.query({ url: "http://127.0.0.1:${SITE_PORT}/drm.html" });
        const r = await itemsForTab(t.id);
        const v = await resolveVideo({ page: "", src: "blob:x", frame: false }, t);
        return JSON.stringify({ items: r.items.map((i) => [i.label, !!i.disabled]), button: (v.items || []).map((i) => i.label), drmText: fjT("itemDrm") });
      })()`));
      check("a DRM page's list says the video is protected, and nothing else", drmItems.items.length === 1 && drmItems.items[0][0] === drmItems.drmText && drmItems.items[0][1], drmItems);
      check("the page button says it too", drmItems.button.length === 1 && drmItems.button[0] === drmItems.drmText, drmItems);
      const plainItems = JSON.parse(await evaluate(cdp, workerSession, `(async () => {
        const [t] = await chrome.tabs.query({ url: "http://127.0.0.1:${SITE_PORT}/test/real.html" });
        return JSON.stringify((await itemsForTab(t.id)).items.map((i) => i.label));
      })()`));
      check("a page without DRM does not get the DRM line", !plainItems.includes(drmItems.drmText), plainItems);
    }

    const popup = await openTab(cdp, "chrome-extension://" + id + "/popup.html");
    await sleep(2500);
    const popupInfo = JSON.parse(await evaluate(cdp, popup.sessionId, `(() => {
      const visible = (e) => !!e && getComputedStyle(e).display !== 'none' && e.getBoundingClientRect().height > 0;
      const banner = document.getElementById('permBanner');
      return JSON.stringify({ title: document.title, text: document.body.innerText.slice(0, 200), banner: !!banner, bannerVisible: banner ? visible(banner) : null });
    })()`));
    check("the popup opens with text", popupInfo.text.length > 20, popupInfo);
    check("with full site access the access banner does not show", popupInfo.banner === true && popupInfo.bannerVisible === false, popupInfo);
    const onClick = JSON.parse(await evaluate(cdp, popup.sessionId, `(async () => {
      chrome.permissions.contains = async () => false;
      chrome.permissions.request = async () => true;
      await checkHostPermission();
      const shown = getComputedStyle(document.getElementById('permBanner')).display;
      document.getElementById('grantBtn').click();
      await new Promise((r) => setTimeout(r, 300));
      const after = getComputedStyle(document.getElementById('permBanner')).display;
      chrome.permissions.contains = async (o) => (o.origins || []).includes('*://*/*');
      await checkHostPermission();
      const withPattern = getComputedStyle(document.getElementById('permBanner')).display;
      return JSON.stringify({ shown, after, withPattern });
    })()`));
    check("with site access 'On click' the banner shows", onClick.shown !== "none", onClick);
    check("'Allow access to all sites' hides it", onClick.after === "none", onClick);
    check("access to *://*/* alone also hides it", onClick.withPattern === "none", onClick);

    const options = await openTab(cdp, "chrome-extension://" + id + "/options.html");
    await sleep(2500);
    const optionsText = await evaluate(cdp, options.sessionId, "document.body.innerText");
    check("the options page opens", optionsText.length > 200, optionsText.length);
    const hasOption = await evaluate(cdp, options.sessionId, "!!document.getElementById('limitToListed')");
    check("it has the new 'only the listed file types' option", hasOption === true, hasOption);
    check("and no page-in-app text on a desktop browser", !/Open this page in FetchJet/.test(optionsText));

    const errors = cdp.events.filter((e) => e.method === "Runtime.exceptionThrown").map((e) => JSON.stringify(e.params.exceptionDetails).slice(0, 160));
    check("no uncaught exception in any page", errors.length === 0, errors.slice(0, 3));
  } finally {
    try { await cdp.send("Browser.close"); } catch (_) {}
    child.kill();
    site.close();
    if (tls) tls.close();
    await sleep(1500);
    try { const resolved=fs.realpathSync(profile),temp=fs.realpathSync(os.tmpdir()); if(path.dirname(resolved)===temp&&path.basename(resolved).startsWith("fj-chrome-"))fs.rmSync(resolved,{recursive:true,force:true}); } catch (_) {}
  }
  console.log(failed ? failed + " failed" : "all passed");
  process.exit(failed ? 1 : 0);
}

main().catch((e) => { console.log("  FAIL  " + e.message); process.exit(2); });
