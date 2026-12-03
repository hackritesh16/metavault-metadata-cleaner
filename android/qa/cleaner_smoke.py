"""Exercise the Cleaner entry points in the installed debug APK on a disposable emulator."""
from block_viewer_smoke import select
from motion_smoke import PACKAGE, shell


def run():
    assert shell("getprop", "ro.kernel.qemu") == "1"
    shell("wm", "size", "480x854")
    shell("wm", "density", "200")
    shell("settings", "put", "global", "animator_duration_scale", "0")
    shell("am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
    select("Cleaner", tap=True)
    select("Metadata Cleaner & Editor")
    select("Photo / Video", tap=True)
    select("View Metadata", tap=True)
    select("Show roots")
    shell("input", "keyevent", "4")
    select("PDF / Audio / Documents", tap=True)
    select("Edit Metadata", tap=True)
    # Cleaner Edit now intentionally opens MetaVault's in-app browser, not DocumentsUI.
    select("File Browser")
    select("Cleaner", tap=True)
    select("Remove Metadata", tap=True)
    select("Show roots")
    shell("input", "keyevent", "4")
    select("Open converter", tap=True, scroll=True)
    select("Resize & Compress")
    select("Choose file", scroll=True)
    select("Close", tap=True)
    select("Choose batch files", tap=True, scroll=True)
    select("Batch cleaner")
    select("Choose files", tap=True)
    select("Show roots")
    shell("input", "keyevent", "4")
    select("Close", tap=True)
    select("Show format capabilities", tap=True, scroll=True)
    select("M4A / FLAC / OGG", scroll=True)
    print("PASS Cleaner metadata pickers, converter, batch picker and format capabilities")


if __name__ == "__main__":
    run()
