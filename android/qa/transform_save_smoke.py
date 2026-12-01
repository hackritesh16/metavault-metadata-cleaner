"""Drive Home, the pinned resize action, file picker, foreground transform, review and export on API 29."""
import hashlib
import struct
import tempfile
import subprocess
from xml.etree import ElementTree
import zlib
from pathlib import Path

from block_viewer_smoke import png_chunk, select
from motion_smoke import PACKAGE, REPORT, adb, bounds, shell


def action_bounds():
    shell("uiautomator", "dump", "/sdcard/resize-window.xml")
    root = ElementTree.fromstring(shell("cat", "/sdcard/resize-window.xml"))
    for node in root.iter("node"):
        if node.get("text") == "Resize / Compress":
            return bounds(node)
    raise AssertionError("Resize action is outside the visible screen")


def screenshot(name):
    REPORT.mkdir(exist_ok=True)
    (REPORT / name).write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))


def run():
    if shell("getprop", "ro.kernel.qemu") != "1":
        raise RuntimeError("Use a disposable emulator.")
    shell("wm", "size", "480x854")
    shell("wm", "density", "200")
    shell("mkdir", "-p", "/sdcard/Download")
    name = "resize-sample.png"
    source = "/sdcard/Download/" + name
    header = struct.pack(">IIBBBBB", 80, 60, 8, 2, 0, 0, 0)
    fixture = (b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", header)
               + png_chunk(b"IDAT", zlib.compress((b"\0" + bytes([40, 160, 210]) * 80) * 60))
               + png_chunk(b"IEND", b""))
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory) / name
        path.write_bytes(fixture)
        adb("push", str(path), source)
        shell("am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")
        select("Privacy Dashboard")
        screenshot("home-dashboard.png")
        select("Quick Clean", tap=True, scroll=True)
        select("Batch cleaner")
        select("Close", tap=True)
        select("View All", tap=True, scroll=True)
        select("Nothing here yet")
        select("Home", tap=True)
        # Home remembers its position; scroll back up to the tools.
        for _ in range(4):
            shell("input", "swipe", "240", "320", "240", "660", "250")
        select("Compress Files", scroll=True)
        screenshot("home-resize.png")
        select("Compress Files", tap=True)
        select("Choose photo")
        select("Advanced", tap=True)
        select("Choose file", tap=True)
        select("Show roots", tap=True)
        select("Downloads", tap=True)
        select(name, "resize-sample", tap=True, document_name=True)
        select("80 × 60 px")
        select(name)
        select(f"PNG · {len(fixture)} B")
        select("Original preview")
        select("Output · 80 × 60 px · JPG")
        screenshot("resize-preview.png")
        initial = action_bounds()
        select("Resize · Percentage ▾", tap=True, scroll=True)
        select("Resolution", tap=True)
        select("Short edge · 720p ▾", tap=True, scroll=True)
        select("480p", tap=True)
        select("Image output · JPG ▾", scroll=True)
        select("Selected image")
        assert initial == action_bounds(), "Primary action moved as settings scrolled"
        screenshot("resize-output.png")
        select("Resize / Compress", tap=True)
        select("Save options")
        select("Original")
        select("Final")
        select("640 × 480 px", scroll=True)
        select("Compare image quality", tap=True, scroll=True)
        select("Comparison divider", scroll=True)
        select("Save as new in folder (1)", tap=True, scroll=True)
        select('Allow access to "Downloads"', "Select", "Use this folder", "Select folder", tap=True)
        try:
            select("Allow", tap=True)
        except AssertionError:
            pass
        select("1 saved · 0 errors")
        dest = Path(directory) / "result.jpg"
        exported = "/sdcard/Download/resize-sample_export.jpg"
        adb("pull", exported, str(dest))
        assert dest.read_bytes().startswith(b"\xff\xd8\xff"), "Expected a real JPEG"
        assert shell("sha256sum", source).split()[0] == hashlib.sha256(fixture).hexdigest()
        shell("am", "force-stop", PACKAGE)
        # Leave the shared Downloads picker clean for the next emulator scenario.
        shell("rm", source, exported)
    print("PASS Home entry, input preview, resize settings, pinned action, SAF selection, foreground processing, review, JPEG export and original hash")


if __name__ == "__main__":
    try:
        run()
    except Exception as error:
        print(f"::error::{error}", flush=True)
        raise
