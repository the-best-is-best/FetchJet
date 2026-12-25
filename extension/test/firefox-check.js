"use strict";
const fs = require("fs");
const path = require("path");
const http = require("http");
const { spawn } = require("child_process");

const root = path.join(__dirname, "..", "..");
const built = process.env.FJ_FIREFOX_EXTENSION || path.join(root, "build", "extension", "firefox");
const GECKO = process.env.GECKODRIVER || "E:\\tools\\probes\\geckodriver\\geckodriver.exe";
const FIREFOX = process.env.FIREFOX_BIN ||
  "C:\\Program Files\\WindowsApps\\Mozilla.Firefox_160.0.0.0_x64__n80bbvh6b1yt2\\VFS\\ProgramFiles\\Firefox Package Root\\firefox.exe";
const SITE_PORT = 18461;
const GECKO_PORT = 4478;

let failed = 0;
function check(name, ok, detail) {
  if (!ok) failed++;
  console.log((ok ? "  ok    " : "  FAIL  ") + name + (ok || detail === undefined ? "" : " : " + JSON.stringify(detail)));
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const zoomPage = '<!doctype html><title>zoom test</title><body style="margin:0"><div id="hero" style="width:600px;height:340px;margin:60px;background:#223">' +
  '<audio controls preload="none" src="/rec/play/audio.m4a"></audio></div></body>';

const site = http.createServer((req, res) => {
  if (req.url === "/images") {
    res.writeHead(200,{"Content-Type":"text/html"});
    return res.end('<!doctype html><title>images</title><article><img src="/image/a.svg"><img src="/image/a.svg"><img src="/image/b.svg"></article><article><img src="/image/c.svg"><img src="/image/d.svg"><img src="/image/tiny.svg"></article>');
  }
  if (/^\/image\/[a-z]+\.svg$/.test(req.url)) {
    const n=req.url.includes("tiny")?24:320;
    res.writeHead(200,{"Content-Type":"image/svg+xml"});
    return res.end('<svg xmlns="http://www.w3.org/2000/svg" width="'+n+'" height="'+n+'"><rect width="100%" height="100%" fill="#357"/></svg>');
  }

  const url = new URL(req.url, "http://x");
  if (url.pathname === "/frame-overlay") {
    res.writeHead(200, { "Content-Type": "text/html" });
    return res.end('<!doctype html><iframe style="position:absolute;left:100px;top:120px;width:290px;height:180px;border:0" src="/frame-player"></iframe>');
  }
  if (url.pathname === "/frame-player") {
    res.writeHead(200, { "Content-Type": "text/html" });
    return res.end('<!doctype html><style>body{margin:0}video{display:block;width:100vw;height:100vh;background:#234}</style><video muted autoplay></video><script>const c=document.createElement("canvas");setInterval(()=>c.getContext("2d").fillRect(0,0,20,20),100);document.querySelector("video").srcObject=c.captureStream(5)</script>');
  }
  if (url.pathname.startsWith("/rec/play/") && url.pathname.endsWith(".html")) {
    res.writeHead(200, { "Content-Type": "text/html" });
    return res.end(zoomPage);
  }
  if (url.pathname === "/rec/play/audio.m4a") {
    res.writeHead(200, { "Content-Type": "audio/mp4" });
    return res.end(Buffer.alloc(2048));
  }
  const file = path.join(root, "extension", decodeURIComponent(url.pathname));
  if (file.startsWith(path.join(root, "extension")) && fs.existsSync(file) && fs.statSync(file).isFile()) {
    res.writeHead(200, { "Content-Type": file.endsWith(".html") ? "text/html" : file.endsWith(".js") ? "text/javascript" : "application/octet-stream" });
    return res.end(fs.readFileSync(file));
  }
  res.writeHead(404);
  res.end("no");
});

async function wd(method, url, body) {
  const r = await fetch("http://127.0.0.1:" + GECKO_PORT + url, {
    method, headers: { "Content-Type": "application/json" }, body: body === undefined ? undefined : JSON.stringify(body)
  });
  const j = await r.json();
  if (j.value && j.value.error) throw new Error(j.value.error + ": " + j.value.message);
  return j.value;
}

async function main() {
  await new Promise((r) => site.listen(SITE_PORT, "127.0.0.1", r));
  const driver = spawn(GECKO, ["--port", String(GECKO_PORT)], { stdio: "ignore", env: { ...process.env, MOZ_REMOTE_ALLOW_SYSTEM_ACCESS: "1" } });
  await sleep(1500);
  let session;
  try {
    const created = await wd("POST", "/session", {
      capabilities: {
        alwaysMatch: {
          browserName: "firefox",
          "moz:firefoxOptions": {
            binary: FIREFOX,
            args: ["-headless"],
            prefs: {
              "network.dns.localDomains": "us06web.zoom.us",
              "app.update.auto": false, "app.update.enabled": false, "datareporting.healthreport.uploadEnabled": false,
              "toolkit.telemetry.enabled": false, "browser.safebrowsing.malware.enabled": false, "extensions.update.enabled": false
            }
          }
        }
      }
    });
    session = created.sessionId;
    console.log("Firefox " + created.capabilities.browserVersion);
    const S = "/session/" + session;
    const addon = await wd("POST", S + "/moz/addon/install", { path: built, temporary: true });
    check("the built Firefox extension installs (temporary)", !!addon, addon);
    await wd("POST", S + "/moz/context", { context: "chrome" });
    const uuids = await wd("POST", S + "/execute/sync", { script: "return Services.prefs.getStringPref('extensions.webextensions.uuids');", args: [] });
    const uuid = JSON.parse(uuids)[addon];
    check("it has a moz-extension address", !!uuid, uuids);
    await wd("POST", S + "/moz/context", { context: "content" });

    await wd("POST", S + "/url", { url: "moz-extension://" + uuid + "/popup.html" });
    await sleep(2500);
    const popup = await wd("POST", S + "/execute/sync", {
      script: "const b=document.getElementById('permBanner'); return {text: document.body.innerText.slice(0,160), banner: !!b, shown: b ? getComputedStyle(b).display : null};",
      args: []
    });
    check("the popup opens with text", popup.text.length > 20, popup);
    console.log("  info  the popup banner display with the default Firefox grant: " + popup.shown);
    const onClick = await wd("POST", S + "/execute/async", {
      script: `const done = arguments[arguments.length - 1];
        (async () => {
          browser.permissions.contains = async () => false;
          browser.permissions.request = async () => true;
          await checkHostPermission();
          const shown = getComputedStyle(document.getElementById('permBanner')).display;
          document.getElementById('grantBtn').click();
          await new Promise((r) => setTimeout(r, 300));
          const after = getComputedStyle(document.getElementById('permBanner')).display;
          browser.permissions.contains = async (o) => (o.origins || []).includes('*://*/*');
          await checkHostPermission();
          const withPattern = getComputedStyle(document.getElementById('permBanner')).display;
          done({ shown, after, withPattern });
        })();`,
      args: []
    });
    check("with site access 'On click' the banner shows", onClick.shown !== "none", onClick);
    check("'Allow access to all sites' hides it", onClick.after === "none", onClick);
    check("access to *://*/* alone also hides it", onClick.withPattern === "none", onClick);

    await wd("POST", S + "/url", { url: "moz-extension://" + uuid + "/options.html" });
    await sleep(2000);
    const options = await wd("POST", S + "/execute/sync", {
      script: "return {limit: !!document.getElementById('limitToListed'), iosRow: /Open this page in FetchJet/.test(document.body.innerText), length: document.body.innerText.length};",
      args: []
    });
    check("the options page opens with the new option and no iOS row", options.limit && !options.iosRow && options.length > 200, options);
    const images=await wd("POST",S+"/execute/async",{script:`const done=arguments[arguments.length-1];(async()=>{
      const tab=await browser.tabs.create({url:"http://127.0.0.1:${SITE_PORT}/images",active:false});
      try {
        await new Promise(r=>setTimeout(r,2000));
        const read=()=>browser.tabs.sendMessage(tab.id,{action:"getPageImages"},{frameId:0});
        const initial=await read();
        await browser.runtime.sendMessage({action:"saveSettings",settings:{imageDiscovery:false}});
        await new Promise(r=>setTimeout(r,250));const off=await read();
        await browser.runtime.sendMessage({action:"saveSettings",settings:{imageDiscovery:true,pagePanel:false}});
        await new Promise(r=>setTimeout(r,350));const independent=await read();
        done({initial:initial.images.length,groups:new Set(initial.images.map(x=>x.group)).size,off:off.images.length,independent:independent.images.length,downloads:(await browser.downloads.search({})).length});
      }catch(e){done({error:String(e)});}finally{await browser.tabs.remove(tab.id);await browser.runtime.sendMessage({action:"saveSettings",settings:{imageDiscovery:true,pagePanel:true}});}
    })();`,args:[]});
    check("Firefox real image discovery deduplicates and groups",images.initial===4&&images.groups===2,images);
    check("Firefox images can be switched independently",images.off===0&&images.independent===4,images);
    check("Firefox discovery starts no download",images.downloads===0,images);
    const galleryTab=await wd("POST",S+"/execute/async",{script:`const done=arguments[arguments.length-1];browser.tabs.create({url:"http://127.0.0.1:${SITE_PORT}/images",active:false}).then(t=>done(t.id),e=>done(null));`,args:[]});
    await wd("POST", S+"/url", {url:"moz-extension://"+uuid+"/popup.html"});
    await sleep(2000);
    const gallery=await wd("POST",S+"/execute/async",{script:`const done=arguments[arguments.length-1];(async()=>{
       currentTab=await browser.tabs.get(arguments[0]);
       await browser.runtime.sendMessage({action:"saveSettings",settings:{imageDiscovery:true,pagePanel:true}});
       await new Promise(r=>setTimeout(r,750));
       const direct=await browser.tabs.sendMessage(currentTab.id,{action:"getPageImages"},{frameId:0}).catch(e=>({error:String(e)}));
       const via=await browser.runtime.sendMessage({action:"getPageImagesSnapshot",tabId:currentTab.id}).catch(e=>({error:String(e)}));
       await openImages(currentTab);
       const list=document.querySelectorAll("#imageList input");const count=list.length,initial=document.querySelectorAll("#imageList input:checked").length;
       document.getElementById("imageAll").click();const all=document.querySelectorAll("#imageList input:checked").length;
       document.getElementById("imageNone").click();const none=document.querySelectorAll("#imageList input:checked").length;
       let mocked=false,accepted=0,selected=false;
       try{
          const bg=await browser.runtime.getBackgroundPage();
          if(bg&&typeof bg.submitPageImages==="function"&&list.length===4){
             const log=[];bg.pingApp=async()=>true;bg.buildRequest=async o=>({url:o.url,referer:o.referer});bg.postJson=async(path,body)=>{log.push({path,body});return{ok:true,status:200,json:async()=>({ok:true,accepted:body.length})}};
             mocked=true;list[1].click();list[3].click();await sendSelectedImages();
             accepted=log[0]?.body.length||0;selected=log.length===1&&log[0].body[0].url.endsWith("/b.svg")&&log[0].body[1].url.endsWith("/d.svg");
          }
       }catch(_){}
       await browser.tabs.remove(arguments[0]);
       done({count,initial,all,none,mocked,accepted,selected,direct:direct.images?.length??direct.error,via:via.images?.length??via.error,status:document.getElementById("imageStatus").textContent,tabId:currentTab.id});
    })().catch(e=>done({error:String(e)}));`,args:[galleryTab]});
    check("Firefox gallery initial selection is empty; select all/none work",gallery.count===4&&gallery.initial===0&&gallery.all===4&&gallery.none===0,gallery);
    if(gallery.mocked)check("Firefox gallery sends exactly the chosen two items to mocked bridge",gallery.accepted===2&&gallery.selected,gallery);



    await wd("POST", S + "/url", { url: "http://127.0.0.1:" + SITE_PORT + "/test/real.html" });
    await sleep(4500);
    const real = await wd("POST", S + "/execute/sync", { script: "return document.querySelectorAll('fetchjet-button').length;", args: [] });
    console.log("  info  fetchjet-button elements on real.html: " + real);
    check("real.html gets page buttons (needs the all-sites grant in Firefox)", real >= 1, real);

    await wd("POST", S + "/url", { url: "http://us06web.zoom.us:" + SITE_PORT + "/rec/play/x.html" });
    await sleep(4500);
    const zoom = await wd("POST", S + "/execute/sync", {
      script: `const hero = document.getElementById('hero').getBoundingClientRect();
        const b = [...document.querySelectorAll('fetchjet-button')].map((e) => { const r = e.getBoundingClientRect(); return {x: r.x, y: r.y, w: r.width, h: r.height}; });
        return {host: location.hostname, buttons: b, hero: {x: hero.x, y: hero.y, w: hero.width, h: hero.height}};`,
      args: []
    });
    console.log("  info  zoom page: " + JSON.stringify(zoom));
    check("the Zoom audio page gets one button at the top of its audio block", zoom.buttons.length === 1 && zoom.buttons[0].x >= zoom.hero.x - 5 && zoom.buttons[0].y >= zoom.hero.y - 50 && zoom.buttons[0].y <= zoom.hero.y + 5, zoom);

    await wd("POST", S + "/url", { url: "http://127.0.0.1:" + SITE_PORT + "/frame-overlay" });
    await sleep(2400);
    const overlay = await wd("POST", S + "/execute/sync", {
      script: "const host=document.querySelector('fetchjet-button'); if(!host) return null; const r=host.getBoundingClientRect(); return {x:r.x,y:r.y,w:r.width,h:r.height,top:r.top,frame:document.querySelector('iframe').getBoundingClientRect().top};",
      args: []
    });
    check("the iframe's button is drawn in the parent page above the frame", overlay && overlay.w > 0 && overlay.top < overlay.frame, overlay);
    if (overlay) {
      check("the iframe overlay rests as a compact icon", overlay.w <= 38 && overlay.h <= 38, overlay);
      const x=Math.round(overlay.x+12), y=Math.round(overlay.y+overlay.h/2);
      const measure=()=>wd("POST", S+"/execute/sync",{script:"const r=document.querySelector('fetchjet-button').getBoundingClientRect();return {w:r.width,right:r.right};",args:[]});
      await wd("POST", S+"/actions",{actions:[{type:"pointer",id:"mouse",parameters:{pointerType:"mouse"},actions:[{type:"pointerMove",duration:0,x,y}]}]});
      await sleep(350);
      const expanded=await measure();
      check("iframe hover expands without shifting the right anchor",expanded.w>=overlay.w+40&&Math.abs(expanded.right-overlay.x-overlay.w)<2,expanded);
      await wd("POST", S+"/actions",{actions:[{type:"pointer",id:"mouse",parameters:{pointerType:"mouse"},actions:[{type:"pointerMove",duration:0,x:10,y:10}]}]});
      await sleep(350);
      check("iframe hover leave returns to compact size",Math.abs((await measure()).w-overlay.w)<2);
      await wd("POST", S + "/actions", { actions: [{ type: "pointer", id: "mouse", parameters: { pointerType: "mouse" }, actions: [
        { type: "pointerMove", duration: 0, x, y },
        { type: "pointerDown", button: 0 }, { type: "pointerUp", button: 0 }
      ] }] });
      await sleep(900);
      const menuOnPage = await wd("POST", S + "/execute/sync", {
        script: "return document.elementFromPoint(90,140)?.localName === 'fetchjet-button';", args: []
      });
      check("the iframe's menu remains clickable outside the frame", menuOnPage);
    }
  } finally {
    try { if (session) await wd("DELETE", "/session/" + session); } catch (_) {}
    driver.kill();
    site.close();
  }
  console.log(failed ? failed + " failed" : "all passed");
  process.exit(failed ? 1 : 0);
}

main().catch((e) => { console.log("  FAIL  " + e.message); process.exit(2); });
