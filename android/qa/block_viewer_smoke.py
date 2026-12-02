"""Exercise the block viewer, SAF export and original-file preservation on API 29."""
import hashlib
import struct
import subprocess
import sys
import tempfile
import time
import zlib
from pathlib import Path
from xml.etree import ElementTree

from motion_smoke import PACKAGE, adb, bounds, shell


def png_chunk(kind, data):
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))


def select(*labels, tap=False, scroll=False, document_name=False, frontmost=False):
    seen = []
    for _ in range(14 if scroll else 5):
        try:
            shell("uiautomator", "dump", "/sdcard/block-viewer-window.xml")
            root = ElementTree.fromstring(shell("cat", "/sdcard/block-viewer-window.xml"))
        except (subprocess.CalledProcessError, ElementTree.ParseError):
            time.sleep(.4)
            continue
        seen = []
        nodes = list(root.iter("node"))
        # A DocumentsUI drawer overlays the current folder title with the same name.
        for node in reversed(nodes) if frontmost else nodes:
            x1, y1, x2, y2 = bounds(node)
            if x2 <= x1 or y2 <= y1:
                continue
            text = (node.get("text", "") + "\n" + node.get("content-desc", "")).strip()
            if not text:
                continue
            seen.append(text[:80])
            lines = text.casefold().splitlines()
            if document_name:
                # DocumentsUI includes the size and timestamp in a file tile's description.
                lines = [line.partition(", ")[0] for line in lines]
            if not any(label.casefold() in lines for label in labels):
                continue
            if tap:
                shell("input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
            return
        if scroll:
            shell("input", "swipe", "240", "680", "240", "340", "450")
        else:
            time.sleep(.3)
    raise AssertionError(f"Could not find {labels!r} on screen: {seen!r}")


def main(apk):
    if shell("getprop", "ro.kernel.qemu") != "1":
        raise RuntimeError("Run only on a disposable emulator.")
    shell("wm", "size", "480x854")
    shell("wm", "density", "200")
    shell("settings", "put", "global", "animator_duration_scale", "0")
    adb("install", "-r", apk)
    shell("pm", "grant", PACKAGE, "android.permission.READ_EXTERNAL_STORAGE")
    name = "MetaVault-block-test.png"
    source = "/sdcard/Pictures/" + name
    payload = bytes(range(256)) * 256 + b"END"
    header = struct.pack(">IIBBBBB", 1, 1, 8, 0, 0, 0, 0)
    content = (b"\x89PNG\r\n\x1a\n" + png_chunk(b"IHDR", header) + png_chunk(b"tEXt", b"Note\0Hello") +
               png_chunk(b"mvTe", payload) + png_chunk(b"IDAT", zlib.compress(b"\0\0")) + png_chunk(b"IEND", b""))
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / name
        path.write_bytes(content)
        shell("mkdir", "-p", "/sdcard/Pictures", "/sdcard/Download")
        adb("push", str(path), source)
    shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://" + source)
    shell("am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
    select("Browse", tap=True)
    select("File Browser")
    select("Grid view", tap=True)
    select("List view", tap=True)
    select("Sort files", tap=True)
    select("Size", tap=True)
    select("Sort files", tap=True)
    select("Ascending", tap=True)
    select("Images", tap=True)
    select("Search by filename or extension", tap=True)
    shell("input", "text", ".png")
    shell("input", "keyevent", "4")
    select("Actions for " + name, tap=True, scroll=True)
    select("Remove", tap=True)
    select("Remove Metadata")
    shell("input", "keyevent", "4")
    select("Actions for " + name, tap=True, scroll=True)
    select("Compress", tap=True)
    select("Resize & Compress")
    select("Close", tap=True)
    select("Actions for " + name, tap=True, scroll=True)
    select("Edit", tap=True)
    select("Edit Metadata")
    shell("input", "keyevent", "4")
    select(name, tap=True, scroll=True)
    select("View Metadata")
    select("View More Data", tap=True, scroll=True)
    select("Advanced Metadata Viewer")
    select("PNG text", tap=True)
    select("Hello")
    select("Copy block as HEX", tap=True, scroll=True)
    select("ASCII", tap=True)
    select("Copy block as ASCII", tap=True)
    shell("input", "keyevent", "4")
    select("Unknown Block", tap=True)
    select("Go to byte…", tap=True)
    select(f"Offset (0–{len(payload) - 1})", tap=True)
    shell("input", "text", "65536")
    select("Go", tap=True)
    select("Bytes 65536–65538")
    select("45 4E 44")
    shell("input", "keyevent", "4")
    select("Unknown Block", tap=True)
    select("Export block", tap=True)
    # DocumentsUI can open at internal storage or a remembered folder on API 29.
    select('Allow access to "Downloads"', "Select", "Use this folder", "Select folder", tap=True)
    try:
        select("Allow", tap=True)
    except AssertionError:
        pass  # Some DocumentsUI versions return immediately after folder selection.
    select(f"Exported {len(payload)} bytes.")
    exported = shell("find", "/sdcard/", "-name", "'metadata-*.bin'").splitlines()
    assert len(exported) == 1, exported
    for path, expected in ((source, content), (exported[0], payload)):
        assert shell("sha256sum", path).split()[0] == hashlib.sha256(expected).hexdigest(), path
    print("PASS browser search, grid/list, sort, filter, workflow actions and original hash", flush=True)
    print("PASS block detail, HEX/ASCII copy controls, last page and exact SAF export", flush=True)
    check_sources()


def check_sources():
    folder = "MetaVaultBrowserQA"
    directory = "/sdcard/Download/" + folder
    shell("mkdir", "-p", directory + "/Nested")
    with tempfile.TemporaryDirectory() as temporary:
        doc = Path(temporary) / "BrowserNote.txt"
        doc.write_text("MetaVault browser fixture")
        adb("push", str(doc), directory + "/Nested/BrowserNote.txt")
    shell("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
          "-d", "file://" + directory + "/Nested/BrowserNote.txt")
    shell("am", "force-stop", PACKAGE)
    shell("am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
    select("Browse", tap=True)
    select("Folder", tap=True)
    # The preceding export granted Downloads. Accept that root, then exercise MetaVault's own folder navigation.
    select('Allow access to "Downloads"', "Select", "Use this folder", "Select folder", tap=True)
    try:
        select("Allow", tap=True)
    except AssertionError:
        pass
    select(folder, tap=True, scroll=True)
    select("Nested", tap=True, scroll=True)
    select("BrowserNote.txt", scroll=True)
    shell("input", "keyevent", "4")
    select("Nested", scroll=True)
    select("Docs", tap=True)
    select("Choose document", tap=True)
    select("Show roots", tap=True)
    select("Downloads", tap=True, frontmost=True)
    select(folder, tap=True, document_name=True)
    select("Nested", tap=True, document_name=True)
    select("BrowserNote.txt", "BrowserNote", tap=True, document_name=True)
    select("BrowserNote.txt", tap=True, scroll=True)
    select("View Metadata")
    print("PASS SAF tree listing, child folder, back, document picker and selected file", flush=True)


if __name__ == "__main__":
    try:
        main(sys.argv[1])
    except Exception as error:
        print(f"::error::{error}", flush=True)
        raise
