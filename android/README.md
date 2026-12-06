# MetaVault Android

Existing native Kotlin and Jetpack Compose app, package `com.metavault.cleaner`.

## Build

Open `android/` in Android Studio, install SDK Platform 35 and use JDK 17.
With Gradle 8.9 installed, run from the repository root:

```sh
gradle -p android assembleDebug testDebugUnitTest lintDebug
```

MetaVault supports Android 8.0 (API 26) and later and targets API 35.
Each APK contains all features and the native codecs for one processor architecture.
Download one artifact from the Android APK Build workflow and extract the APK to install it.

| Device | GitHub Actions artifact |
| --- | --- |
| Most current Android phones | `MetaVault-debug-arm64-v8a` |
| 32-bit ARM phones | `MetaVault-debug-armeabi-v7a` |
| 64-bit Intel/AMD devices and x86_64 emulators | `MetaVault-debug-x86_64` |
| 32-bit Intel devices and x86 emulators | `MetaVault-debug-x86` |

For a connected device, `adb shell getprop ro.product.cpu.abi` prints the architecture to choose.
Local builds write `android/app/build/outputs/apk/debug/app-<abi>-debug.apk`.

## GitHub Actions quality gates

On every Android push to `main` (and pull requests targeting `main`), the
`Android APK Build` workflow builds all four ABI APKs and runs the entire
`testDebugUnitTest` suite **once**. Three required checks read that test run's
JUnit XML rather than repeating the Gradle build:

- **Metadata engine tests** — image/EXIF blocks, container formats and edit logic.
- **Navigation regression tests** — tab transitions and the working #294
  Metadata Inspector → Edit rescan contract (source-level check).
- **Advanced Save tests** — rename, collision, overwrite/backup recovery and edit deltas.

A missing, failed or skipped required unit-test class fails its check. A successful
CI run establishes passing builds and JVM checks, **not** verified phone UI behavior.

Android emulator/device tests are **manual only**: open GitHub Actions →
**Android APK Build** → **Run workflow** on `main`, then select
`motion_smoke`, `viewer_smoke`, `transform_tests` and/or
`metadata_roundtrip`. The last option checks metadata edit/verify round-trips
and selected format tests on an API 29 emulator; no emulator starts automatically
on routine pushes.

## Large MP4 metadata removal

Single-file **Remove Metadata** supports MP4 inputs up to **512 MiB** when the
content provider reports the file size, supported video/audio tracks can be
stream-copied, and temporary storage has enough room for input plus output.
Files up to 64 MiB continue using the original in-memory editor/cleaner.
Larger videos are streamed through private temporary files and remuxed with
FFmpeg (`-c copy`, no video/audio re-encoding). The output's streams,
duration and removable container tags are checked before it is offered to
Advanced Save. Use **Save as new file in folder**; original overwrite is
disabled for large MP4s and the source file is never modified.

For large MP4s, file save and read-back verification use streaming SHA-256
instead of loading the video into RAM. This only cleans supported container
metadata; stream-level, timed and embedded metadata may remain. Files
containing unsupported streams, invalid MP4s or insufficient temporary
storage fail safely without producing a cleaned copy. Batch MP4 cleaning
remains limited by the existing 64 MiB memory budget.

## Target-size image exports

In Resize & Compress, choose an image format and a per-file KB or MB target. The app measures each encoding and keeps the highest tested quality that fits the chosen dimensions. For PNG, encoding is lossless at those dimensions. Enable **Allow smaller image dimensions to meet target** to let the app reduce pixel count if necessary. The review shows the actual dimensions and byte size, including results above target. AVIF export requires Android 14 or newer and a compatible device encoder.

The target-size workflow was informed by ImageToolbox's Apache-2.0-licensed compressor and scaler. MetaVault implements it with its existing offline Android codecs. [ImageToolbox reference revision](https://github.com/T8RIN/ImageToolbox/tree/ec434476a3787b9c33162470560f2351f5f14d49)

## Current features

- Home, Browse, Cleaner, History and Settings tabs, plus category screens.
- Neutral transparent glass, eight themes, saved custom photo background and sliding navigation.
- On-device metadata inspection and supported cleaning; no file upload endpoint.
- Safe new-copy exports; optional original overwrite requires confirmation, write consent where Android requires it, and a private backup.
- Local persisted export history (clearable in History; stores only file name, action summary and time) and persistent original backups with restore/delete controls.

| Format | Current support | Limits |
| --- | --- | --- |
| JPEG | Inspect, edit selected EXIF, strip metadata blocks | Keeps orientation and trailing data; no invisible watermark removal |
| PNG/WebP | Inspect, edit supported EXIF, strip supported container metadata | Keeps encoded pixels; trailing data is reported/retained |
| Image conversion | JPG/PNG/WebP re-encoding | Pixels/quality can change |
| MP3 | Inspect, edit ID3v2.3 text/comment fields; strip ID3v1/v2 | APE and other tags are outside this cleaner |
| MP4 | Inspect, edit container tags (up to 64 MB), remove container metadata by stream copy (up to 512 MB single-file) | Compatible H.264/HEVC/MPEG4/AV1 + AAC/MP3/ALAC only; stream-level/timed metadata may remain |
| DOCX/XLSX/PPTX | Inspect, edit core properties, and clear selected core/application properties | Unsigned packages only; not complete document sanitization (dates, revisions, custom properties and embedded content may remain) |
| PDF | Inspect, edit document Info, and clear document Info + catalog XMP | Unsigned/unencrypted only; page/object metadata, attachments and hidden content are not sanitized |
| Other video/audio | Inspect fields exposed by Android | Metadata editing and cleaning unsupported |

## Aurora Glass design system

`AuroraTheme.kt` defines the Material 3 palette, type scale, spacing and width limits. `AuroraComponents.kt` provides shared glass cards, buttons, status chips, icon containers and the safe-area content frame. `AuroraBackground.kt` draws the selected background with cached radial gradients or a user-selected photo.

Android bundles Space Grotesk Bold, Manrope Regular/Medium/SemiBold and JetBrains Mono Medium. The first two families use local variable fonts, with explicit weight axes on Android 8 and newer. The APK includes the SIL Open Font License for each family in `assets/licenses/`. [Google Fonts source for Space Grotesk and Manrope](https://github.com/google/fonts/tree/06bfe0d62a98375cb09c942fa18e68bd32cff057/ofl)

## Batch cleaner

Open **Batch clean files** from Home or Cleaner. Review the output name for each selected file or use **Rename all · add _clean** once. File extensions stay intact. **Save as new files** uses a folder you choose. **Overwrite originals** lists the files for confirmation and backs up each original before writing. **Stop after this file** finishes the active export. **Review unfinished files** lets you retry supported files that were skipped, failed or still in the queue.

The single-file result screen also offers a manual name, **Add _clean**, a folder destination, and a Pictures/MetaVault shortcut on Android 10+. Both folder flows offer **Overwrite**, **Rename** or **Skip** on a name collision. Select a new name for a folder, ambiguous destination or protected input. Android controls which files the gallery shortcut can access. Use the folder picker for files owned by another app.

MetaVault reopens each saved file to verify its bytes. Replacements require a verified private backup in History. If a write fails after opening the target, MetaVault tries to restore and verify its previous contents.

Batch supports JPEG, PNG, WebP, MP3 with recognizable Layer III frame headers, and DOCX/XLSX/PPTX. The single-file format limits above also apply. Unusual images that need EXIF-only fallback are refused in batch. The existing 64 MiB input limit applies per file. Selection and progress survive screen rotation within the running app. The queue is held in memory.

## Permission and navigation flow

Launching the app does not request library or location permissions. Open a media
category and tap **Allow access** to see an explanation, then continue to Android's
permission dialog. Android 13+ requests only the selected category. Android 14+
selected visual access is labelled, with **Manage access** to select more files.
Android 8–12 use the platform's shared storage read permission.

**File picker** remains available even when library access is denied or only some
files are allowed. Permanent denials can be changed through **App permission settings**.
The app reloads accessible media on return to the foreground. Counts describe
accessible files, not a scan of inaccessible storage (queries cap each category at 5000).

PDF/Office selection through SAF needs no broad storage permission. Optional
all-files access on Android 11+ can populate those categories. Android 10 uses SAF;
Android 9 and below can list documents if legacy read access was already granted.

Location metadata access is a separate explicit action in the photo metadata
screen. It reads location stored in the image, not the device's live location.
After granting it, metadata reloads. Denial does not block picking or cleaning.

Android Back returns from a category to Browse, from About to Settings and from
other tabs to Home. During file operations it keeps the operation screen active.

## Verification and remaining work

Unit tests cover supported container behavior, malformed input, bounded reads and
permission policies for legacy, granular, denied and selected-only access. Build
and lint do not replace physical-device tests of permission dialogs, partial
selection, revoked access, background persistence, exports or backup restoration.

No universal metadata removal or Metadata2Go feature parity is claimed. Full document
sanitization, non-MP4/non-MP3 video/audio cleaning, conversion memory/orientation checks and release signing remain work.
