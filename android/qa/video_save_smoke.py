"""Exercise MP4 removal, overwrite confirmation and verified Pictures export on Android."""
from pathlib import Path
import subprocess
import time
from xml.etree import ElementTree

from block_viewer_smoke import select
from motion_smoke import PACKAGE, adb, shell


def run():
    assert shell("getprop", "ro.kernel.qemu") == "1"
    shell("wm", "size", "480x854")
    shell("wm", "density", "200")
    shell("settings", "put", "global", "animator_duration_scale", "0")
    shell("pm", "grant", PACKAGE, "android.permission.READ_EXTERNAL_STORAGE")
    name = "MetaVault-save-test.mp4"
    source = "/sdcard/Movies/" + name
    output = "/sdcard/Pictures/MetaVault/MetaVault-save-test-clean.mp4"
    shell("mkdir", "-p", "/sdcard/Movies", "/sdcard/Pictures")
    adb("push", "android/app/src/androidTest/assets/video/metadata-sample.mp4", source)
    original = shell("sha256sum", source)
    shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://" + source)
    shell("am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
    select("Browse", tap=True)
    select("Videos", tap=True)
    select("Actions for " + name, tap=True, scroll=True)
    select("Remove", tap=True)
    # A page title also reads Remove Metadata. Choose the button by scrolling to the bottom.
    select("Remove Metadata", scroll=True)
    shell("input", "swipe", "240", "680", "240", "260", "240")
    select("Remove Metadata", tap=True, scroll=True, frontmost=True)
    select("Copy ready", scroll=True)
    select("Save as new file in folder", scroll=True)
    select("Save to Pictures/MetaVault", scroll=True)
    select("Overwrite original", tap=True, scroll=True)
    select("Overwrite original?")
    select("Cancel", tap=True)
    assert shell("sha256sum", source) == original
    Path("metadata-report").mkdir(exist_ok=True)
    Path("metadata-report/video-advanced-save.png").write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))
    select("Save to Pictures/MetaVault", tap=True)
    select('Allow access to "Pictures"', "Use this folder", "Allow access to Pictures", "Select", tap=True)
    select("Allow", tap=True)
    # Capture the app/provider response while a short-lived save message is still visible.
    shell("uiautomator", "dump", "/sdcard/video-save-return.xml")
    tree = ElementTree.fromstring(shell("cat", "/sdcard/video-save-return.xml"))
    print("After folder consent:", [n.get("text") for n in tree.iter("node") if n.get("text")], flush=True)
    for _ in range(30):
        if shell("sh", "-c", "'test -s " + output + " && echo ready || true'") == "ready":
            break
        time.sleep(.5)
    else:
        print("Pictures output:", shell("ls", "-laR", "/sdcard/Pictures"), flush=True)
        print("Provider messages:", shell("logcat", "-d", "-t", "160", "-s", "DocumentsUI", "DocumentsProvider", "MediaProvider"), flush=True)
        raise AssertionError("The verified copy was not found in Pictures/MetaVault after folder consent")
    target = Path("metadata-report/cleaned-fixture.mp4")
    adb("pull", output, str(target))
    content = target.read_bytes()
    assert b"ftyp" in content[:16] and b"PrivateTest" not in content and b"mdat" in content
    assert shell("sha256sum", source) == original
    print("PASS video remove, Advanced Save, overwrite cancellation, Pictures export and original preservation")


if __name__ == "__main__":
    run()
