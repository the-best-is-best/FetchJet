const api = typeof browser !== "undefined" ? browser : chrome;
const $ = (id) => document.getElementById(id);
const send = (msg) => api.runtime.sendMessage(msg);

const BOOLS = ["enabled", "captureDownloads", "limitToListed", "captureLinks", "captureMedia", "imageDiscovery", "sendCookies", "notifications", "autoLaunch", "openDirectly", "autoResolve", "pagePanel"];

function parseList(text, lower = true) {
  return text.split(/[\s,;]+/).map(s => s.trim().replace(/^\./, "")).filter(Boolean).map(s => lower ? s.toLowerCase() : s);
}

function hide(id) { const el = $(id); if (el) el.style.display = "none"; }

function fitToBrowser() {
  const p = FJ_PLATFORM;
  fjApplyTexts(document);
  p.hidden.forEach(hide);
  if (p.hidden.includes("cardShortcuts")) $("masterHint").textContent = fjT("optMasterSwitch");
  if (p.shortcutsText) $("shortcutsHelp").textContent = fjT(p.shortcutsText);
  else if (p.shortcutsPage) {
    const [before, after] = fjT("optShortcutsChange").split("{page}");
    $("shortcutsHelp").replaceChildren(before || "", Object.assign(document.createElement("code"), { textContent: p.shortcutsPage }), after || "");
  }
  if (p.cookiesNote) $("cookiesNote").textContent = fjT(p.cookiesNote);
}

let hiddenSites = [];
function renderHidden() {
  $("hiddenEmpty").style.display = hiddenSites.length ? "none" : "";
  $("hiddenSites").replaceChildren(...hiddenSites.map((host) => {
    const row = document.createElement("div"); row.className = "row";
    const name = document.createElement("label"); name.dir = "ltr"; name.textContent = host;
    const remove = document.createElement("button"); remove.className = "ghost"; remove.textContent = fjT("optRemove");
    remove.addEventListener("click", async () => {
      remove.disabled = true;
      try {
        const next = hiddenSites.filter(h => h !== host);
        const r = await send({ action: "saveSettings", settings: { hiddenSites: next } });
        if (r && r.ok !== false && !r.reason) {
          hiddenSites = r.hiddenSites || next;
          renderHidden();
        } else {
          $("saved").textContent = (r && r.reason) || fjT("errCantGet");
        }
      } catch (_) {
        $("saved").textContent = fjT("errCantGet");
      } finally {
        remove.disabled = false;
      }
    });
    row.append(name, remove);
    return row;
  }));
}

function keepKeysApart() {
  const hold = $("holdKey").value;
  const force = $("forceKey");
  for (const option of force.options) option.disabled = option.value !== "none" && option.value === hold;
  if (force.value !== "none" && force.value === hold) force.value = "none";
}

async function load() {
  const s = await send({ action: "getSettings" });
  hiddenSites = s.hiddenSites || [];
  renderHidden();
  for (const k of BOOLS) $(k).checked = !!s[k];
  $("holdKey").value = s.holdKey || "alt";
  $("forceKey").value = s.forceKey || "none";
  keepKeysApart();
  $("minSizeKB").value = s.minSizeKB || 0;
  $("extensions").value = (s.extensions || []).join(", ");
  $("excludedHosts").value = (s.excludedHosts || []).join("\n");

  lastStatus = await send({ action: "checkStatus" });
  if (lastStatus && lastStatus.config && lastStatus.config.language) fjUseLanguage(lastStatus.config.language);
  renderStatus();

  if (api.permissions && api.permissions.contains) {
    try {
      const ok = await api.permissions.contains({ origins: ["<all_urls>"] });
      $("permRow").style.display = ok ? "none" : "flex";
    } catch (_) {}
  }
}

async function save() {
  const settings = {};
  for (const k of BOOLS) settings[k] = $(k).checked;
  settings.holdKey = $("holdKey").value;
  settings.forceKey = $("forceKey").value;
  settings.minSizeKB = Math.max(0, parseInt($("minSizeKB").value, 10) || 0);
  settings.extensions = parseList($("extensions").value);
  settings.excludedHosts = parseList($("excludedHosts").value);
  try {
    const r = await send({ action: "saveSettings", settings });
    if (!r || r.ok === false || r.reason) {
      $("saved").textContent = (r && r.reason) || fjT("errCantGet");
      return;
    }
    $("saved").textContent = fjT("optSaved");
    setTimeout(() => { $("saved").textContent = ""; }, 2000);
  } catch (_) {
    $("saved").textContent = fjT("errCantGet");
  }
}

function showExtVersion() {
  $("extVersion").textContent = fjT("extVersion", { version: api.runtime.getManifest().version });
}

let lastStatus = null;
function renderStatus() {
  const r = lastStatus;
  if (FJ_PLATFORM.status) {
    setStatus(fjT(FJ_PLATFORM.status), "");
  } else if (r && r.online) {
    const c = r.config || {};
    setStatus(fjT("optConnectedTo"), fjT("optConnectedDetail", { version: c.version ? "v" + c.version : "" }) +
      (c.mediaExtractor === false ? fjT("optNoExtractor") : ""));
  } else if (r) {
    setStatus(fjT("optNotRunningBold"), fjT("optNotRunningDetail"));
  }
}

document.addEventListener("DOMContentLoaded", () => {
  fjOnLanguage(() => { fitToBrowser(); renderStatus(); renderHidden(); showExtVersion(); });
  api.storage.onChanged.addListener((changes, area) => {
    if (area === "local" && changes.settings && changes.settings.newValue) { hiddenSites = changes.settings.newValue.hiddenSites || []; renderHidden(); }
  });
  fitToBrowser();
  showExtVersion();
  load();
  $("save").addEventListener("click", save);
  $("holdKey").addEventListener("change", keepKeysApart);
  $("resetExt").addEventListener("click", async () => { $("extensions").value = (await send({ action: "getDefaultExtensions" })).join(", "); });
  $("grantBtn").addEventListener("click", async () => {
    try {
      const granted = await api.permissions.request({ origins: ["<all_urls>"] });
      if (granted) $("permRow").style.display = "none";
    } catch (_) {}
  });
});

// Bold label + plain text, built without innerHTML.
function setStatus(bold, rest) {
  const el = $("connStatus");
  el.textContent = "";
  const b = document.createElement("b");
  b.textContent = bold;
  el.append(b, document.createTextNode(rest));
}
