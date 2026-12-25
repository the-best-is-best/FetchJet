"""Check the source Android backup/transfer security contract."""
import argparse
import re
import subprocess
from pathlib import Path
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent
APP = ROOT / "androidApp" / "src" / "main"
REQUIRED = {
    "settings/tasks_cache.json", "settings/tasks_cache.json.bak",
    "settings/tasks_cache.json.tmp", "settings/tasks_cache.json.corrupt",
    "settings/bridge.json", "settings/bridge.json.tmp", "settings/devices.json",
    "settings/devices.json.tmp", "settings/torrent.json", "settings/torrent.json.tmp",
    "settings/network.json", "settings/network.json.tmp",
    "settings/hidden.json", "settings/hidden.json.bak", "settings/hidden.json.tmp",
    "settings/hidden.json.bad", "settings/hidden_files/", "logs/",
    "settings/task_protection_warning",
}
ANDROID = "{http://schemas.android.com/apk/res/android}"


def check_rules(name, root):
    excluded = {item.attrib["path"] for item in root.findall("exclude")
                if item.get("domain") == "file"}
    missing = REQUIRED - excluded
    assert not missing, f"{name} missing: {sorted(missing)}"
    print(f"{name}: {len(REQUIRED)} required exclusions verified")


def check_apk(apk, aapt2):
    def xmltree(name):
        return subprocess.check_output([str(aapt2), "dump", "xmltree", "--file", name, str(apk)], text=True)
    manifest = xmltree("AndroidManifest.xml")
    assert "android:fullBackupContent" in manifest and "android:dataExtractionRules" in manifest
    for filename, initial in (("backup_rules.xml", "legacy"), ("data_extraction_rules.xml", "")):
        categories = {}
        current = initial
        file_domain = False
        for line in xmltree("res/xml/" + filename).splitlines():
            group = re.search(r"^\s*E: (cloud-backup|device-transfer)\b", line)
            if group:
                current = group[1]
            if re.search(r"^\s*E: exclude\b", line):
                file_domain = False
            if 'A: domain="file"' in line:
                file_domain = True
            match = re.search(r'A: path="([^"]+)"', line)
            if match and file_domain:
                categories.setdefault(current, set()).add(match[1])
        expected = {"legacy"} if initial else {"cloud-backup", "device-transfer"}
        assert set(categories) == expected, categories.keys()
        for category, paths in categories.items():
            assert REQUIRED <= paths, f"Compiled {category} missing: {sorted(REQUIRED - paths)}"
            print(f"{apk.name}: {category}, {len(REQUIRED)} compiled exclusions verified")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--aapt2", type=Path)
    args = parser.parse_args()
    assert bool(args.apk) == bool(args.aapt2), "Supply APK and aapt2 together"
    app = ET.parse(APP / "AndroidManifest.xml").getroot().find("application")
    assert app is not None
    assert app.get(ANDROID + "fullBackupContent") == "@xml/backup_rules"
    assert app.get(ANDROID + "dataExtractionRules") == "@xml/data_extraction_rules"
    xml = APP / "res" / "xml"
    check_rules("Android 6-11 backup", ET.parse(xml / "backup_rules.xml").getroot())
    rules = ET.parse(xml / "data_extraction_rules.xml").getroot()
    for category in ("cloud-backup", "device-transfer"):
        group = rules.find(category)
        assert group is not None, category
        check_rules(category, group)
    if args.apk:
        check_apk(args.apk.resolve(strict=True), args.aapt2.resolve(strict=True))


if __name__ == "__main__":
    main()
