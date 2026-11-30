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

function load(stored) {
  const chrome = deep();
  chrome.storage = { local: { get: async () => ({ settings: stored || {} }), set: async () => {} }, onChanged: { addListener() {} } };
  const kept = {};
  chrome.storage.session = { get: async (k) => ({ [k]: kept[k] }), set: async (o) => { Object.assign(kept, o); }, remove: async () => {} };
  chrome.permissions = { contains: async () => true };
  chrome.runtime = { getManifest: () => ({ version: "9.9.9" }), onMessage: { addListener() {} }, onInstalled: { addListener() {} }, onStartup: { addListener() {} }, lastError: null, getURL: (p) => p };
  const sandbox = { chrome, console, URL, Promise, setTimeout, clearTimeout, Date, Set, Map, JSON, Math, fetch: async () => ({ ok: false }), self: {}, navigator: { userAgent: "x" }, AbortController, TextEncoder, TextDecoder };
  sandbox.globalThis = sandbox;
  vm.createContext(sandbox);
  const root = __dirname + "/..";
  for (const f of ["i18n/i18n.js", "i18n/en.js", "yt-core.js"]) {
    try { vm.runInContext(fs.readFileSync(root + "/" + f, "utf8"), sandbox, { filename: f }); } catch (_) {}
  }
  vm.runInContext(fs.readFileSync(process.env.BG_PATH || root + "/background.js", "utf8") + "\n;this.__shouldTake = shouldTake;this.__noteKey = typeof noteKey === 'function' ? noteKey : async () => {};", sandbox, { filename: "background.js" });
  const take = sandbox.__shouldTake;
  take.press = (which) => sandbox.__noteKey(which);
  take.build = (request) => vm.runInContext("buildRequest", sandbox)(request);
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
  await small.press("force"); await small.press("hold");
  await check("the skip key pressed after the force key wins", await small(item("data.zip")), false);
  await open.press("hold"); await open.press("force");
  await check("the force key pressed after the skip key wins", await open(item("data.zip")), true);
  const from = "https://site.example/get/7", to = "https://cdn.example/f.zip?t=1";
  await check("a redirected download tells where it came from", (await open.build({ url: to, sourceUrl: from })).sourceUrl, from);
  await check("no redirect: nothing extra is sent", "sourceUrl" in (await open.build({ url: to, sourceUrl: to })), false);
  await check("a link click sends nothing extra", "sourceUrl" in (await open.build({ url: to })), false);
  await check("a blob: source is not sent", "sourceUrl" in (await open.build({ url: to, sourceUrl: "blob:https://site.example/1" })), false);
  console.log(failures ? failures + " failed" : "all passed");
  process.exit(failures ? 1 : 0);
})();
