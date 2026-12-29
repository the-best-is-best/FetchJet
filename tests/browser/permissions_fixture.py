import json
import os
import shutil
from pathlib import Path

from playwright.sync_api import sync_playwright

root = Path(os.environ["FJ_SITE_DIR"])
root.mkdir(exist_ok=True, parents=True)
origin = "https://camera.example.invalid"
alternate = origin + ":8443"
child = "https://sub.camera.example.invalid"
page_html = """
<meta charset=utf-8>
<button id="start">Start</button><pre id="result"></pre>
<script>
start.onclick = async () => {
    const report = {source: location.href, origin: location.origin};
    for (const type of ['video', 'audio']) {
        try {
            const stream = await navigator.mediaDevices.getUserMedia({[type]: true});
            report[type] = stream.getTracks().some(t => t.kind === type && t.readyState === 'live');
            stream.getTracks().forEach(t => t.stop());
        } catch (e) {
            if (e.name !== 'NotAllowedError') throw e;
            report[type] = false;
        }
    }
    report.geo = await new Promise(resolve => navigator.geolocation.getCurrentPosition(
        () => resolve(true), e => resolve(e.code === 1 ? false : null), {timeout: 3000}));
    result.textContent = JSON.stringify(report);
};
</script>
"""


def visit(context, site, allowed):
    page = context.new_page()
    page.goto(site + "/check")
    page.click("#start")
    page.wait_for_function("result.textContent.length > 0", timeout=10000)
    report = json.loads(page.inner_text("#result"))
    assert report["origin"] == site
    assert [report[k] for k in ("video", "audio", "geo")] == allowed, report
    page.close()
    return report


with sync_playwright() as pw:
    browser = pw.chromium.launch(
        executable_path=os.getenv("CHROMIUM_BIN") or shutil.which("chromium"),
        args=["--use-fake-device-for-media-stream", "--disable-background-networking"],
    )

    def isolated():
        context = browser.new_context(geolocation={"latitude": 0, "longitude": 0}, service_workers="block")
        context.route("**/*", lambda route: route.fulfill(content_type="text/html", body=page_html)
                      if route.request.url in {site + "/check" for site in (origin, alternate, child)}
                      else route.abort())
        context.grant_permissions([])
        return context

    normal = isolated()
    blocked = [False] * 3
    trace = [visit(normal, origin, blocked)]
    normal.grant_permissions(["camera"], origin=origin)
    trace.append(visit(normal, origin, [True, False, False]))
    normal.grant_permissions(["camera", "microphone", "geolocation"], origin=origin)
    trace.append(visit(normal, origin, [True] * 3))
    trace.extend(visit(normal, site, blocked) for site in (alternate, child))
    separate = isolated()
    trace.append(visit(separate, origin, blocked))
    separate.close()
    trace.append(visit(normal, origin, [True] * 3))
    normal.clear_permissions()
    normal.grant_permissions([])
    trace.append(visit(normal, origin, blocked))
    normal.close()
    (root / "permissions.json").write_text(json.dumps(trace), encoding="utf-8")
    print("Chromium", browser.version, "PASS", len(trace), "camera, microphone and location checks")
    browser.close()
