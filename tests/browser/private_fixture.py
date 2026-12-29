import json
import os
from pathlib import Path
from playwright.sync_api import sync_playwright

root = Path(os.environ["FJ_PRIVATE_DIR"])
root.mkdir(exist_ok=True, parents=True)
origin = "https://files.example.invalid"
source = origin + "/private?q=private"
file = origin + "/public/report.pdf"
state = """async value => {
    const db = await new Promise((ok, fail) => {
        const req = indexedDB.open("fixture", 1);
        req.onupgradeneeded = () => req.result.createObjectStore("records");
        req.onsuccess = () => ok(req.result);
        req.onerror = () => fail(req.error);
    });
    const cache = await caches.open("fixture");
    if (value) {
        document.cookie = 'js=' + value + '; Path=/; Secure; SameSite=Strict';
        localStorage.setItem('key', value);
        sessionStorage.setItem('key', value);
        await cache.put('/cached', new Response(value));
        await new Promise((ok, fail) => {
            const tx = db.transaction("records", "readwrite");
            tx.objectStore("records").put(value, "key");
            tx.oncomplete = ok;
            tx.onerror = fail;
        });
    }
    const record = await new Promise((ok, fail) => {
        const req = db.transaction("records").objectStore("records").get("key");
        req.onsuccess = () => ok(req.result);
        req.onerror = fail;
    });
    db.close();
    const cached = await cache.match('/cached');
    return [document.cookie, localStorage.key(0) && localStorage.getItem('key'),
            sessionStorage.getItem('key'), record || null, cached ? await cached.text() : null];
}"""


def run(browser, name):
    requests = []

    def respond(route):
        request = route.request
        if not request.url.startswith(origin + "/"):
            return route.abort()
        if request.url == file:
            requests.append((request.url, request.method, request.all_headers()))
            if name == "webkit":
                return route.fulfill(status=204)
            return route.fulfill(status=200, headers={"Content-Disposition": "attachment; filename=report.pdf"},
                                 content_type="application/pdf", body=b"%PDF-1.4")
        route.fulfill(content_type="text/html", body='<a href="/public/report.pdf">File</a>')

    def new():
        context = browser.new_context(accept_downloads=False)
        context.route("**/*", respond)
        tab = context.new_page()
        tab.goto(origin + "/start")
        assert tab.evaluate(state, None) == ["", None, None, None, None]
        assert context.cookies() == []
        return context, tab

    def seed(context, tab, value):
        context.add_cookies([dict(name="session", url=origin, value=value, httpOnly=True, secure=True)])
        expected = ["js=" + value] + [value] * 4
        assert tab.evaluate(state, value) == expected
        return expected

    normal, plain = new()
    baseline = plain.evaluate("history.length")
    original = seed(normal, plain, "normal")
    private, page = new()
    saved = seed(private, page, "private")
    page.goto(source)
    after = page.evaluate(state, None)
    assert after == saved or (name == "webkit" and after == saved[:4] + [None])
    print(name, "Cache API entry survived private navigation:", after[-1] == "private")
    page.evaluate("document.querySelector('a').onclick=()=>window.tapped=navigator.userActivation.isActive")
    if name == "chromium":
        with page.expect_download() as transfer:
            page.locator("a").click()
        transfer.value.cancel()
    else:
        with page.expect_request(file):
            page.locator("a").click()
    assert page.url == source and page.evaluate("window.tapped") is True
    target, method, headers = requests[0]
    assert method == "GET" and headers["referer"] == source
    assert {c["name"]: c["value"] for c in private.cookies()} == {"session": "private", "js": "private"}
    assert "normal" not in headers.get("cookie", "")
    if name == "chromium":
        assert "session=private" in headers["cookie"]
    (root / (name + ".json")).write_text(json.dumps(dict(source=source, target=target, method=method)))
    assert plain.evaluate(state, None) == original
    private.close()
    fresh, clean = new()
    assert clean.evaluate("history.length") == baseline
    clean.go_back()
    assert clean.url in (origin + "/start", "about:blank")
    assert plain.evaluate(state, None) == original
    assert {c["value"] for c in normal.cookies()} == {"normal"}
    fresh.close()
    normal.close()
    print(name, browser.version, "PASS isolated cookies, DOM storage, IndexedDB, Cache API, fresh history, tapped GET")


with sync_playwright() as pw:
    for engine in (pw.chromium, pw.webkit):
        options = {}
        if engine.name == "chromium" and os.getenv("CHROMIUM_BIN"):
            options["executable_path"] = os.environ["CHROMIUM_BIN"]
        instance = engine.launch(**options)
        try:
            run(instance, engine.name)
        finally:
            instance.close()
