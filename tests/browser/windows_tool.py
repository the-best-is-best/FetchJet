"""Check production wiring and unapproved defaults without running a native app."""
from pathlib import Path
import re
import sys

root = Path(__file__).resolve().parents[2]
desktop = root / "desktopNative"
ui = desktop / "ui"
win = desktop / "host/win/browser"
native = desktop / "core/src/nativeDesktopMain/kotlin/com/michelle/raouf/fetch_jet/nativeapp"
update = root / "sharedLogic/src/nativeDesktopMain/kotlin/com/michelle/raouf/fetch_jet/core/update"


def read(path):
    return path.read_text(encoding="utf-8")


entry = read(ui / "layout/components/AddSource.slint")
settings = "\n".join(read(ui / path) for path in (
    "pages/Settings/components/Fields.slint",
    "pages/Settings/components/RowView.slint",
))
browser = read(ui / "pages/Browser/Page.slint")
host = read(win / "host.cpp")
pin = read(update / "BrowserPackage.kt")
assert 'if BrowserUi.enabled { BrowserUi.show(); }' in entry
assert 'Act.settingClick("browserToolStatus")' in entry and "Act.showAddDialog(true)" in entry
assert 'if (id == "browserToolStatus") return openSettingsSection(SettingsSection.MEDIA)' in read(native / "presenter/SettingsActions.kt")
assert 'id = "browserToolStatus", status = s.playlistNotAvailable' in read(native / "presenter/SettingsRows.kt")
assert settings.count('"browserToolStatus"') >= 3 and "BrowserUi.enable(value)" in settings
assert "BrowserUi.show()" in settings and "BrowserUi.visit(address.text)" in browser
assert 'private val windowsX64: BrowserRelease? = null' in pin
assert 'verifyUpdateSignature(path, release.signature)' in pin and 'fileChecksumHex(path, "sha256")' in pin
assert 'it.host == APP_VERSION' in pin and 'it.abi == 1' in pin
for name in ["browser.bytes.v1", "browser.verify.v1"]:
    assert name in host and name in read(native / "NativeApp.kt")
for term in ["WinVerifyTrust", "FILE_ATTRIBUTE_REPARSE_POINT", "GetFinalPathNameByHandleW",
             "PROC_THREAD_ATTRIBUTE_HANDLE_LIST", "JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE", "CREATE_SUSPENDED"]:
    assert term in host
assert host.index("!package.verify()") < host.index("CreateProcessW(") < host.index("AssignProcessToJobObject") < host.index("ResumeThread")
assert host.count("->spawn(") == 1 and host.index("panel().on_visit(") < host.index("->spawn(")
assert host.index("review.take(") < host.index("invoke_showAddDialog(true)") < host.index("invoke_setUrl(")
for term in ["LoadLibrary", "ShellExecute", "GetEnvironmentVariable", "INFINITE", "invoke_startDownload", "WebView2.h"]:
    assert term not in host
assert "WebView2" not in read(desktop / "CMakeLists.txt")
assert read(desktop / "host/app.cpp").count("browser_tool::close();") >= 4
tr = read(ui / "generated/tr.slint")
for name in set(re.findall(r"Tr\.(\w+)", browser)) | set(re.findall(r"tr\(\).get_(\w+)\(", host)):
    assert f" {name}:" in tr, name
for action in ["setUrl", "showAddDialog", "settingClick"]:
    assert f"callback {action}(" in read(ui / "generated/actions.slint")
print("PASS source wiring, localized keys, unapproved fallback, trust and launch ordering")
if len(sys.argv) == 2:
    tool = Path(sys.argv[1]) / "browser/windows"
    assert (win / "contract.h").read_bytes() == (tool / "contract.h").read_bytes()
    cpp = read(tool / "main.cpp")
    for term in ["WS_CHILD", "put_IsInPrivateModeEnabled(TRUE)", "put_IsScriptEnabled(FALSE)",
                 "COREWEBVIEW2_SERVER_CERTIFICATE_ERROR_ACTION_CANCEL", "put_Handled(TRUE)",
                 "put_Cancel(TRUE)", "COREWEBVIEW2_RELEASE_CHANNELS_STABLE", "controller->Close()"]:
        assert term in cpp
    assert "WebView2LoaderStatic.lib" in read(tool / "CMakeLists.txt")
    assert "FetchContent" not in read(tool / "CMakeLists.txt")
    print("PASS identical channel header and separate WebView2 build source checks")
