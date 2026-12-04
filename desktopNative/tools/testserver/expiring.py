import argparse
import html
import secrets
import threading
import time

from server import Handler, make_server


class ExpiringHandler(Handler):
    def dispatch(self):
        if self.route != "/" or self.command != "GET":
            return super().dispatch()
        token = secrets.token_urlsafe(18)
        with self.server.links_lock:
            now = time.monotonic()
            self.server.links = {
                key: expiry for key, expiry in self.server.links.items() if expiry is None or expiry > now
            }
            self.server.links[token] = None
        url = f"http://127.0.0.1:{self.server.server_port}/file/5MB.bin?token={token}"
        direct = "" if self.server.button_only else f"""<p><input aria-label="رابط التنزيل" dir="ltr"
size="76" readonly value="{html.escape(url)}" onfocus="this.select()"></p>"""
        body = f"""<!doctype html>
<html lang="ar" dir="rtl"><meta charset="utf-8"><title>اختبار FetchJet 2.3.0</title>
<h1>رابط اختبار FetchJet 2.3.0</h1>
<p>الملف ٥ ميجابايت. صلاحية الرابط ٦٠ ثانية من أول طلب، والتحميل بطيء عشان تلحق توقفه.</p>
<p><a href="{html.escape(url)}" download="5MB.bin">تحميل الملف</a></p>
{direct}
<p><a href="/">طلّع رابط جديد لنفس الملف</a></p></html>"""
        self.simple(200, body, headers=[("Cache-Control", "no-store")], content_type="text/html; charset=utf-8")

    def file(self, route):
        if route != "/file/5MB.bin":
            return self.simple(404, "Not found")
        token = self.q("token")
        with self.server.links_lock:
            known = token in self.server.links
            expiry = self.server.links.get(token)
            now = time.monotonic()
            if known and expiry is None:
                expiry = now + 60
                self.server.links[token] = expiry
        if not known or expiry <= now:
            return self.simple(403, "Download link expired or invalid", headers=[("Cache-Control", "no-store")])
        self.link_expiry = expiry
        super().file(route)

    def response_expired(self):
        return self.server.cut_on_expiry and self.route == "/file/5MB.bin" and time.monotonic() >= self.link_expiry


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=18271)
    parser.add_argument("--button-only", action="store_true")
    parser.add_argument("--cut-on-expiry", action="store_true")
    args = parser.parse_args()
    with make_server(args.port, throttle=16) as server:
        server.RequestHandlerClass = ExpiringHandler
        server.button_only = args.button_only
        server.cut_on_expiry = args.cut_on_expiry
        server.links = {}
        server.links_lock = threading.Lock()
        print(f"http://127.0.0.1:{server.server_port}/", flush=True)
        server.serve_forever()
