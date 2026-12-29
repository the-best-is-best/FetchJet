"""Exercise the native actions used by AddSource and the original file callbacks."""
from pathlib import Path
from corehost import Core


def run():
    picked = {"path": ""}
    c = Core("source-choice", host_services={"pickFile": lambda args: picked["path"]})
    try:
        c.pump(.6)
        assert not c.call("browser.bytes.v1")
        assert not c.call("browser.verify.v1", str(Path(c.home, "FetchJetBrowser.exe")))
        notices = set()
        for lang in "en ar de es fa fr hi id it ja ko pt ru tr zh".split():
            c.action("SetLanguage", choice=lang)
            c.pump(.55)
            s = c.strings()
            assert all(s[k] for k in ("addDialogTitle", "addLinkLabel", "browserTitle",
                                     "homeSettings", "sectionMedia", "playlistNotAvailable", "cancel"))
            c.action("SettingClick", id="browserToolStatus")
            c.pump(.55)
            nav = c.snapshot("settingsNav")
            assert nav.get("pageOpen") and nav["title"] == s["sectionMedia"], nav
            row, = [r for r in c.rows("settingsRows") if r.get("id") == "browserToolStatus"]
            assert row["title"] == s["browserTitle"] and row["status"] == s["playlistNotAvailable"]
            assert not row.get("buttons") and not row.get("clickable")
            assert not c.snapshot("add").get("visible") and not c.tasks()
            notices.add(row["subtitle"])
            print(lang, s["addLinkLabel"], row["title"], row["status"], row["subtitle"])
            c.action("SetFilter", filter=0)
            c.pump(.35)
            assert not c.snapshot("chrome").get("settingsOpen")
        assert len(notices) == 15
        assert not any(f.is_file() for f in (Path(c.home) / "tools").rglob("*"))
        assert not list(Path(c.downloads).iterdir())
        print("PASS 15 locales, direct navigation and back, no queued tasks or installed tools")
        c.action("ShowAddDialog", show=True)
        c.pump(.45)
        a = c.snapshot("add")
        assert a["visible"] and a["canImportTxt"]
        print("Torrent picker available:", a.get("canOpenTorrent", False))
        c.action("ImportLinksFile")
        c.pump(.4)
        assert not c.snapshot("add").get("url")
        f = Path(c.home, "links.txt")
        url = "http://127.0.0.1:18231/file/1KB.bin"
        f.write_text(url)
        picked["path"] = str(f)
        c.action("ImportLinksFile")
        c.wait_for("local import", lambda: c.snapshot("add").get("url") == url, 8)
        assert sum(k == "pickFile" for k, _ in c.host_calls) == 2
        c.action("ShowAddDialog", show=False)
        c.pump(.4)
        assert not c.tasks()
        print("PASS controlled picker cancellation and real .txt read into Add without transfer")
        for name in ("first", "retry"):
            selected = f"https://127.0.0.1:18231/{name}.bin"
            c.action("ShowAddDialog", show=True)
            c.action("SetUrl", text=selected)
            c.wait_for("review only", lambda: c.snapshot("add").get("visible")
                       and c.snapshot("add").get("url") == selected, 8)
            assert not c.tasks()
            c.action("ShowAddDialog", show=False)
            c.wait_for("clear cancelled URL", lambda: not c.snapshot("add").get("visible")
                       and not c.snapshot("add").get("url"), 8)
            assert not c.tasks()
        print("PASS URL-only review and retry")
    finally:
        c.shutdown()


if __name__ == "__main__":
    run()
