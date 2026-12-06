#!/usr/bin/env python3
"""Verify that Gradle actually executed (and passed) each required JVM test group.

This is intentionally NOT an emulator/UI test. It consumes the single Gradle
JUnit report produced by 'testDebugUnitTest', avoiding three extra Gradle builds.
The navigation gate also guards the #294 Inspector -> Edit rescan contract.
"""
from __future__ import annotations

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
import os

REQUIRED = {
    "metadata": (
        "MetadataEngineTest",
        "MetadataBlockGroupsTest",
        "MetadataWorkflowLogicTest",
        "JpegSegmentStripperTest",
        "PngChunkStripperTest",
        "WebpChunkStripperTest",
        "Mp3MetadataTest",
        "OfficeMetadataEditorTest",
    ),
    "navigation": ("PageTransitionTest", "SwipeNavigationTest"),
    "advanced-save": ("ExportOptionsTest", "MetadataWorkflowLogicTest"),
}


def navigation_contracts() -> None:
    app = (Path(__file__).resolve().parents[1] /
           "app/src/main/java/com/metavault/cleaner/MainActivity.kt").read_text(encoding="utf-8")
    # Protect the working Build #294 Inspector -> Edit behavior against recurrence
    # of the #295 regression without running an emulator on every push.
    checks = {
        "Inspector Edit action": r"Button\(onClick\s*=\s*\{\s*enter\(Page\.EDIT\)",
        "Inspector forces a fresh scan": r"if\s*\(page\s*==\s*Page\.VIEW\)\s*metadataReloadTick\+\+",
        "Scan observes refresh token": r"LaunchedEffect\(selectedUri,\s*fileName,\s*mime,\s*hasLocationAccess,\s*metadataReloadTick\)",
        "Browse action opens Edit": r"BrowserAction\.Edit\s*->\s*Page\.EDIT",
        "Edit page uses MetadataEditor": r"MetadataEditor\(kind,\s*editAvailable,\s*fields,\s*editValues,\s*busy\)",
        "Cleaner opens MetaVault Browse": r"Page\.CLEANER\s*->\s*CleanerDashboard\(",
        "Cleaner uses pending action route": r"pendingPage\s*=\s*when\s*\(action\)",
        "Cleaner routes via in-app browser": r"Page\.CLEANER\s*->\s*CleanerDashboard\((?s:.*?)browseForMetadata\s*=\s*true(?s:.*?)page\s*=\s*Page\.BROWSE",
    }
    failures = [description for description, pattern in checks.items()
                if re.search(pattern, app) is None]
    if failures:
        raise AssertionError("Navigation source contracts missing: " + ", ".join(failures))
    print(f"PASS #294 Inspector/Edit source contracts: {len(checks)}", flush=True)


def large_mp4_contracts() -> None:
    base = Path(__file__).resolve().parents[1] / "app/src/main/java/com/metavault/cleaner"
    main = (base / "MainActivity.kt").read_text(encoding="utf-8")
    processor = (base / "Mp4Metadata.kt").read_text(encoding="utf-8")
    exported = (base / "BatchDocuments.kt").read_text(encoding="utf-8")
    checks = {
        "Large MP4 uses file-backed remux": "Mp4Metadata.cleanFile(context, input)" in main,
        "Video overwrite requires confirmation and verified backup": "confirmOverwrite = false; startOverwrite()" in main and "backupOriginal(context, uri, fileName" in main and "replaceVideo(context, uri, video, backup, expectedOriginal)" in main,
        "Large MP4 limit is bounded": "LARGE_FILE_LIMIT = 512L * 1024 * 1024" in processor,
        "Remux copies encoded streams": '"-map", "0", "-c", "copy"' in processor,
        "File-backed save is used": "saveCopyFromFile(context, destination, file" in main,
        "Save reads back and verifies SHA-256": "verifySavedFile(source, openReader)" in exported,
        "Folder picker cannot delete prepared video": "DisposableEffect(readyFile)" not in main and "fun releasePreparedVideo()" in main,
        "Explicit cleanup after successful save": "releasePreparedVideo()" in main and "Saved and verified" in main,
    }
    missing = [name for name, ok in checks.items() if not ok]
    if missing:
        raise AssertionError("Large MP4 safe-copy contracts missing: " + ", ".join(missing))
    print(f"PASS large MP4 source contracts: {len(checks)}", flush=True)


def verify(category: str, folder: Path) -> None:
    required = REQUIRED[category]
    reports = sorted(folder.rglob("TEST-*.xml"))
    if not reports:
        raise AssertionError(f"No Gradle JUnit XML reports in {folder}; tests may not have run")
    suites: dict[str, tuple[int, int, int]] = {}
    for report in reports:
        root = ET.parse(report).getroot()
        candidates = [root] if root.tag == "testsuite" else root.findall(".//testsuite")
        for suite in candidates:
            short = suite.get("name", "").rsplit(".", 1)[-1]
            cases = suite.findall("testcase")
            failed = sum(1 for case in cases if any(
                child.tag in {"failure", "error"} for child in case))
            skipped = sum(1 for case in cases if any(
                child.tag == "skipped" for child in case))
            prior = suites.get(short, (0, 0, 0))
            suites[short] = (prior[0] + len(cases), prior[1] + failed, prior[2] + skipped)
    missing = [name for name in required if name not in suites or suites[name][0] == 0]
    if missing:
        raise AssertionError("Required tests were missing or empty: " + ", ".join(missing))
    failures = {name: suites[name] for name in required if suites[name][1] or suites[name][2]}
    if failures:
        raise AssertionError(f"Failed/skipped required tests: {failures}")
    if category == "navigation":
        navigation_contracts()
    if category == "metadata":
        large_mp4_contracts()
    total = sum(suites[name][0] for name in required)
    message = f"PASS {category}: {total} JVM tests in {len(required)} required classes"
    print(message, flush=True)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as handle:
            handle.write(f"### {category.replace('-', ' ').title()}\n\n{message}\n\n")


if __name__ == "__main__":
    if len(sys.argv) != 3 or sys.argv[1] not in REQUIRED:
        sys.exit("Usage: verify_unit_category.py metadata|navigation|advanced-save RESULTS_DIR")
    try:
        verify(sys.argv[1], Path(sys.argv[2]))
    except (AssertionError, ET.ParseError, OSError) as exc:
        print(f"::error::{exc}", file=sys.stderr, flush=True)
        sys.exit(1)
