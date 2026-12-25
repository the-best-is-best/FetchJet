const fs = require("fs");
const vm = require("vm");

function deep() {
  const fn = function () {};
  return new Proxy(fn, {
    get(_, key) {
      if (key === "then") return undefined;
      if (Object.prototype.hasOwnProperty.call(_, key)) return _[key];
      if (key === Symbol.toPrimitive) return () => "";
      return deep();
    },
    apply() { return Promise.resolve(undefined); },
  });
}

function load(stored, overrides = {}) {
  const chrome = deep();
  chrome.storage = { local: { get: async () => ({ settings: stored || {}, appToken: overrides.token }), set: async () => {} }, onChanged: { addListener() {} } };
  const kept = {};
  chrome.storage.session = { get: async (k) => ({ [k]: kept[k] }), set: async (o) => { Object.assign(kept, o); }, remove: async () => {} };
  chrome.permissions = { contains: async () => true };
  chrome.runtime = { getManifest: () => ({ version: "9.9.9" }), onMessage: { addListener() {} }, onInstalled: { addListener() {} }, onStartup: { addListener() {} }, lastError: null, getURL: (p) => p };
  const sandbox = { chrome, console, URL, Promise, setTimeout, clearTimeout, Date, Set, Map, JSON, Math, fetch: overrides.fetch || (async () => ({ ok: false })), crypto: require("node:crypto").webcrypto, self: {}, navigator: { userAgent: "x" }, AbortController, TextEncoder, TextDecoder };
  Object.assign(chrome, overrides.chrome);
  if (overrides.createTab) chrome.tabs = Object.assign(deep(), { create: overrides.createTab });
  sandbox.setTimeout = overrides.setTimeout || setTimeout;
  sandbox.globalThis = sandbox;
  vm.createContext(sandbox);
  const root = __dirname + "/..";
  for (const f of ["i18n/i18n.js", "i18n/en.js", "yt-core.js"]) {
    try { vm.runInContext(fs.readFileSync(root + "/" + f, "utf8"), sandbox, { filename: f }); } catch (_) {}
  }
  let source = fs.readFileSync(process.env.BG_PATH || root + "/background.js", "utf8");
  if (overrides.requiredVersion) source = source.replace('const REQUIRED_APP_VERSION = "";', `const REQUIRED_APP_VERSION = ${JSON.stringify(overrides.requiredVersion)};`);
  vm.runInContext(source + "\n;this.__shouldTake = shouldTake;this.__noteKey = typeof noteKey === 'function' ? noteKey : async () => {};", sandbox, { filename: "background.js" });
  const take = sandbox.__shouldTake;
  take.press = (which) => sandbox.__noteKey(which);
  take.build = (request) => vm.runInContext("buildRequest", sandbox)(request);
  take.handoff = (item, send) => {
    sandbox.sendToFetchJet = send;
    return vm.runInContext("takeOver", sandbox)(item);
  };
  take.sendDownload = (item) => vm.runInContext("sendToFetchJet", sandbox)({ url: item.url, from: item }, "download");
  return take;
}

let failures = 0;
async function check(name, got, want) {
  const ok = got === want;
  if (!ok) failures++;
  console.log((ok ? "  ok    " : "  FAIL  ") + name + (ok ? "" : " (got " + got + ")"));
}

(async () => {
  const item = (name, url) => ({ id: 1, url: url || "https://example.com/dl/" + name, finalUrl: url || "https://example.com/dl/" + name, filename: "/home/x/Downloads/" + name, startTime: new Date().toISOString(), totalBytes: 5000000 });
  const open = load({ autoLaunch: true });
  await check("zip is taken", await open(item("data.zip")), true);
  await check("zip with a query string and a server name", await open(item("backup.zip", "https://example.com/get?id=7")), true);
  await check("tgz is taken", await open(item("src.tgz")), true);
  await check("docx is taken (not in the old list)", await open(item("report.docx")), true);
  await check("an unlisted type is taken when the list is not enforced", await open(item("model.stl")), true);
  await check("a file with no extension is taken", await open(item("download")), true);
  await check("a blob: link stays in the browser", await open(item("a.zip", "blob:https://example.com/abc")), false);
  await check("SwissTransfer browser-only stream /sw/2 is not taken", await open(item("transfer.zip", "https://www.swisstransfer.com/sw/2")), false);
  await check("SwissTransfer browser-only stream /sw/4 is not taken", await open(item("file.zip", "https://www.swisstransfer.com/sw/4")), false);
  await check("a real direct SwissTransfer file route remains eligible", await open(item("file.zip", "https://dl.swisstransfer.com/api/download/synthetic")), true);
  await check("unrelated domains with /sw/ remain eligible", await open(item("file.zip", "https://example.com/sw/2")), true);

  const strict = load({ autoLaunch: true, limitToListed: true });
  await check("strict: zip is taken", await strict(item("data.zip")), true);
  await check("strict: docx is taken (now in the list)", await strict(item("report.docx")), true);
  await check("strict: an unlisted type stays in the browser", await strict(item("model.stl")), false);

  const off = load({ enabled: false });
  await check("master switch off: nothing is taken", await off(item("data.zip")), false);
  const small = load({ minSizeKB: 99999 });
  await check("minimum size still applies", await small(item("data.zip")), false);
  const forced = async (take, it) => { await take.press("force"); return take(it); };
  await check("force: a file under the minimum size is taken", await forced(small, item("data.zip")), true);
  await check("force: only the next download", await small(item("data.zip")), false);
  await check("force: an unlisted type is taken in strict mode", await forced(strict, item("model.stl")), true);
  const excluded = load({ autoLaunch: true, excludedHosts: ["example.com"] });
  await check("an excluded site stays in the browser", await excluded(item("data.zip")), false);
  await check("force: an excluded site is taken", await forced(excluded, item("data.zip")), true);
  const noCapture = load({ autoLaunch: true, captureDownloads: false });
  await check("capture off stays in the browser", await noCapture(item("data.zip")), false);
  await check("force: taken with capture off", await forced(noCapture, item("data.zip")), true);
  await check("force: nothing with the master switch off", await forced(off, item("data.zip")), false);
  await check("force: a blob: link stays in the browser", await forced(open, item("a.zip", "blob:https://example.com/abc")), false);
  await check("force does not take SwissTransfer browser-only streams", await forced(open, item("transfer.zip", "https://www.swisstransfer.com/sw/2")), false);
  await small.press("force"); await small.press("hold");
  await check("the skip key pressed after the force key wins", await small(item("data.zip")), false);
  await open.press("hold"); await open.press("force");
  await check("the force key pressed after the skip key wins", await open(item("data.zip")), true);
  const from = "https://site.example/get/7", to = "https://cdn.example/f.zip?t=1";
  await check("a redirected download tells where it came from", (await open.build({ url: to, sourceUrl: from })).sourceUrl, from);
  await check("no redirect: nothing extra is sent", "sourceUrl" in (await open.build({ url: to, sourceUrl: to })), false);
  await check("a link click sends nothing extra", "sourceUrl" in (await open.build({ url: to })), false);
  await check("a blob: source is not sent", "sourceUrl" in (await open.build({ url: to, sourceUrl: "blob:https://site.example/1" })), false);
  for (const paused of [false, true]) {
    const download = { ...item("transfer.zip", "https://www.swisstransfer.com/sw/2"), state: "in_progress", paused };
    const events = [];
    const extension = load({}, { chrome: { downloads: {
      onCreated: { addListener() {} },
      search: async () => [download],
      pause: async () => events.push("pause"),
      resume: async () => events.push("resume"),
      cancel: async () => events.push("cancel"),
      erase: async () => events.push("erase"),
    } } });
    await check("browser-only handoff stays in browser", await extension.handoff(download, async () => { events.push("send"); return { ok: true }; }), false);
    await check("browser-only handoff never pauses, cancels or sends", events.join(","), paused ? "resume" : "");
  }
  for (const state of ["accepted", "declined", "unknown"]) {
    const download = { ...item("handoff.zip"), state: "in_progress", paused: false };
    const events = [];
    const timers = [];
    let finish;
    const reply = new Promise(resolve => { finish = resolve; });
    const extension = load({ notifications: false }, {
      setTimeout: (fn, ms) => { timers.push({ fn, ms }); },
      chrome: {
        downloads: {
          onCreated: { addListener() {} },
          search: async () => [download],
          pause: async () => { download.paused = true; events.push("paused"); },
          resume: async () => { download.paused = false; events.push("resumed"); },
          cancel: async () => { events.push("cancelled"); },
          erase: async () => { events.push("erased"); },
        },
      },
    });
    const handoff = extension.handoff(download, () => reply);
    await new Promise(setImmediate);
    for (const timer of timers.filter(timer => timer.ms <= 20000)) timer.fn();
    await new Promise(setImmediate);
    await check("still paused after 20 seconds with no decision", events.join(","), "paused");
    finish({ ok: state === "accepted", unknown: state === "unknown" });
    await check("late " + state + " decision is used", await handoff, state === "accepted");
    const expected = { accepted: "paused,cancelled,erased", declined: "paused,resumed", unknown: "paused" };
    await check("browser download follows the " + state + " decision", events.join(","), expected[state]);
  }
  for (const state of ["accepted", "declined", "unknown"]) {
    const calls = [];
    const extension = load({}, {
      fetch: async (url, options) => {
        const path = new URL(url).pathname;
        if (path === "/config") return { ok: true, json: async () => ({ handoffInstance: "bridge" }) };
        if (path !== "/handoff") throw new Error("Unexpected path " + path);
        const body = JSON.parse(options.body);
        calls.push(body);
        if (body.action === "submit") throw new Error("Response lost");
        return { ok: true, json: async () => ({ state }) };
      },
    });
    const download = item("lost-response.zip");
    const result = await extension.sendDownload(download);
    await check("lost response resolves as " + state, result.ok ? "accepted" : result.unknown ? "unknown" : "declined", state);
    await extension.sendDownload(download);
    await check("repeated event only resolves the existing ticket", calls.map(call => call.action).join(","), "submit,resolve,resolve");
    await check("all requests use the same ID", new Set(calls.map(call => call.id)).size, 1);
  }
  const legacyPaths = [];
  const legacy = load({}, {
    fetch: async (url) => {
      const path = new URL(url).pathname;
      legacyPaths.push(path);
      return { ok: true, json: async () => ({}) };
    },
  });
  await check("older apps still accept downloads through /add", (await legacy.sendDownload(item("legacy.zip"))).ok, true);
  await check("older apps are never sent a handoff request", legacyPaths.includes("/handoff"), false);
  const startupPaths = [];
  let launchUrl;
  const cold = load({ autoLaunch: true, notifications: false }, {
    createTab: async ({ url }) => { launchUrl = url; },
    fetch: async (url) => {
      const path = new URL(url).pathname;
      startupPaths.push(path);
      if (!launchUrl) return { ok: false };
      return { ok: true, json: async () => ({ handoffInstance: "started", state: "accepted" }) };
    },
  });
  await check("cold start hands off after the app opens", (await cold.sendDownload(item("cold.zip"))).ok, true);
  await check("cold start opens the app without also giving it the file", launchUrl, "fetchjet://download?url=");
  await check("cold start only sends the download through the handoff", startupPaths.filter(path => path === "/add" || path === "/handoff").join(","), "/handoff");
  const recaptureCalls = [];
  const refresh = load({ captureDownloads: false, openDirectly: true }, {
    token: "paired",
    fetch: async (url, options) => {
      if (new URL(url).pathname === "/config") return { ok: true, json: async () => ({
        handoffInstance: "bridge",
        recapture: { id: "refresh", page: "https://example.com/source", resource: "https://example.com/dl/data.zip" }
      }) };
      recaptureCalls.push({ path: new URL(url).pathname, body: JSON.parse(options.body) });
      return { ok: true, json: async () => ({ state: "declined" }) };
    },
  });
  const renewed = { ...item("data.zip", "https://example.com/dl/data.zip?fresh=1"), referrer: "https://example.com/source" };
  await check("explicit refresh captures even when automatic capture is off", await refresh(renewed), true);
  await check("refresh rejection returns to the browser", (await refresh.sendDownload(renewed)).ok, false);
  await check("refresh never retries as a new app download", recaptureCalls.map(call => call.path).join(","), "/handoff");
  await check("handoff is bound to the refresh session", recaptureCalls[0]?.body.recapture, "refresh");
  await check("a different page and resource stays in the browser", await refresh(item("other.zip", "https://other.example/other.zip")), false);
  for (const version of ["2.2.0", "2.3.0"]) {
    const paths = [];
    let launches = 0;
    const testBuild = load({ openDirectly: true, autoLaunch: true }, {
      requiredVersion: "2.3.0",
      createTab: async () => { launches++; },
      fetch: async url => {
        const path = new URL(url).pathname;
        paths.push(path);
        return { ok: true, json: async () => ({ version, handoffInstance: "bridge", state: "accepted" }) };
      },
    });
    const compatible = version === "2.3.0";
    await check("isolated extension accepts only its app version: " + version, (await testBuild.sendDownload(item("version.zip"))).ok, compatible);
    await check("isolated extension never opens the registered app", launches, 0);
    await check("isolated extension only sends handoff to the right version", paths.includes("/handoff"), compatible);
  }
  console.log(failures ? failures + " failed" : "all passed");
  process.exit(failures ? 1 : 0);
})();
