"""Opt-in public metadata only. Stop if the official listing has changed."""
import os
from corehost import Core

REPO = "hf-internal-testing/tiny-random-bert"
REV = "f171d7baecaf37b5da5a3616d8833b9969753535"
SIZES = {"config.json": 548, "tokenizer.json": 12930, "model.safetensors": 520212}


def run():
    if os.environ.get("FJ_HF2_PUBLIC_METADATA") != "1":
        raise SystemExit("Set FJ_HF2_PUBLIC_METADATA=1 for the public listing test")
    c = Core("hf2")
    try:
        def snap():
            assert not c.tasks()
            return c.snapshot("add")

        def choose(key, scope=REPO + "@" + REV):
            c.action("ModelChoice", scope=scope, key=key)
            c.pump(.35)
            s = snap()
            print(key, s["modelSummary"], s["primaryLabel"])
            return s

        for lang in ("en", "ar"):
            c.action("SetLanguage", choice=lang)
            c.pump(.5)
            c.action("ShowAddDialog", show=True)
            c.pump(.4)
            c.action("SetUrl", text=REPO)
            c.pump(.6)
            c.action("StartDownload")
            c.wait_for("public metadata", lambda: snap().get("testLinkText"), 22)
            a = snap()
            print(lang, a.get("modelRepo"), a.get("modelRevision"), a["testLinkText"][:90])
            assert a.get("modelRevision") == REV and a["modelRepo"] == REPO
            assert not a.get("primaryEnabled")
            rows = {r["key"]: r for r in a["modelRows"]}
            assert len(rows) == 10
            assert all(rows[k]["size"] for k in SIZES)
            assert not choose("config.json", REPO + "@" + "b" * 40).get("primaryEnabled")
            assert choose("config.json")["primaryEnabled"]
            assert not choose("config.json").get("primaryEnabled")
            total = 0
            for name, size in SIZES.items():
                total += size
                assert f"· {total} " in choose(name)["modelSummary"]
            r = choose(":review")
            assert r["modelReview"] and {x["key"] for x in r["modelRows"]} == set(SIZES)
            assert r["modelRepo"] == REPO and r["modelRevision"] == REV
            assert not choose(":edit").get("modelReview")
            choose(":review")
            assert not choose(":confirm").get("primaryEnabled")
            assert not choose(":edit").get("modelReview")
            c.action("ShowAddDialog", show=False)
            c.pump(.5)
            assert not snap().get("modelScope")
            c.action("ShowAddDialog", show=True)
            c.pump(.4)
            assert not snap().get("modelScope")
            c.action("ShowAddDialog", show=False)
            c.pump(.3)
            print("PASS", lang, "533690 bytes, review, edit, confirm, cancel, no queue")
    finally:
        c.shutdown()


if __name__ == "__main__":
    run()
