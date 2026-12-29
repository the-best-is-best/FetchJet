"""Opt-in live metadata check. No model files are requested."""
import os
from corehost import Core


def run():
    if os.environ.get("FJ_HF1_PUBLIC_METADATA") != "1":
        raise SystemExit("Set FJ_HF1_PUBLIC_METADATA=1 for the public metadata check")
    core = Core("hf1")
    try:
        core.action("ShowAddDialog", show=True)
        core.pump(0.4)
        model = "google-bert/bert-base-uncased"
        for text in (model, "https://huggingface.co/" + model):
            core.action("SetUrl", text=text)
            core.pump(1)
            add = core.snapshot("add")
            assert add["testLinkShown"] and "Hugging Face" in add["primaryLabel"], add["primaryLabel"]
            assert not add.get("testLinkText") and not add.get("testLinkBusy")
            core.action("StartDownload")
            core.wait_for("model metadata", lambda: core.snapshot("add").get("testLinkText"), 23)
            add = core.snapshot("add")
            message = add["testLinkText"]
            print(message)
            assert add.get("testLinkOk") and model in message and "config.json" in message
            assert not core.tasks()
        core.action("SetUrl", text=model)
        core.action("TestLink")
        core.action("SetUrl", text="http://127.0.0.1:18200/file/1MB.bin")
        core.pump(1)
        add = core.snapshot("add")
        assert not add.get("testLinkText") and "Hugging Face" not in add["primaryLabel"]
        assert not core.tasks()
        print("PASS: model ID, canonical URL, input replacement, no downloads")
    finally:
        core.shutdown()


if __name__ == "__main__":
    run()
