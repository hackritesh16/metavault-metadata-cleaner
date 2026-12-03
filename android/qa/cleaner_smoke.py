"""Exercise the Cleaner entry points in the installed debug APK on a disposable emulator."""
from block_viewer_smoke import select
from motion_smoke import PACKAGE, shell
from xml.etree import ElementTree
from pathlib import Path
import subprocess


def run():
    assert shell("getprop", "ro.kernel.qemu") == "1"
    shell("wm", "size", "480x854")
    shell("wm", "density", "200")
    shell("settings", "put", "global", "animator_duration_scale", "0")
    shell("am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
    select("Cleaner", tap=True)
    select("Metadata Cleaner & Editor")
    report = Path("metadata-report")
    report.mkdir(exist_ok=True)
    (report / "cleaner-dashboard.png").write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))
    select("Photo / Video", tap=True)
    select("Edit Metadata", tap=True, scroll=True)
    select("File Browser")
    select("Photo / Video")
    select("Images")
    shell("input", "keyevent", "4")
    select("Metadata Cleaner & Editor")
    select("View Metadata", tap=True, scroll=True)
    select("Show roots")
    shell("input", "keyevent", "4")
    select("PDF / Audio / Documents", tap=True)
    select("Edit Metadata", tap=True, scroll=True)
    # Cleaner Edit now intentionally opens MetaVault's in-app browser, not DocumentsUI.
    select("File Browser")
    select("PDF / Audio / Documents")
    select("Audio")
    select("Cleaner", tap=True)
    select("Remove Metadata", tap=True, scroll=True)
    select("Show roots")
    shell("input", "keyevent", "4")
    select("Open converter", tap=True, scroll=True)
    select("Resize & Compress")
    select("Choose file", scroll=True)
    select("Close", tap=True)
    select("Choose batch files", tap=True, scroll=True)
    select("Batch cleaner")
    shell("mkdir", "-p", "/sdcard/Download")
    shell("touch", "/sdcard/Download/cleaner-unsupported.txt")
    select("Choose files", tap=True)
    select("Show roots", tap=True)
    select("Downloads", tap=True, frontmost=True)
    select("cleaner-unsupported.txt", "cleaner-unsupported", tap=True, document_name=True)
    select("None of these files support batch metadata cleaning. Change the selection to continue.")
    select("Choose output folder")
    shell("uiautomator", "dump", "/sdcard/cleaner-window.xml")
    root = ElementTree.fromstring(shell("cat", "/sdcard/cleaner-window.xml"))
    parents = {child: parent for parent in root.iter() for child in parent}
    node = next(n for n in root.iter("node") if n.get("text") == "Choose output folder")
    while node is not None and node.get("enabled") != "false":
        node = parents.get(node)
    assert node is not None, "Unsupported-only selection enabled the folder picker"
    select("Close", tap=True)
    select("Show format capabilities", tap=True, scroll=True)
    select("M4A / FLAC / OGG", scroll=True)
    print("PASS Cleaner metadata pickers, converter, batch picker and format capabilities")


if __name__ == "__main__":
    run()
