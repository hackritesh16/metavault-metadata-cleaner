<h1 align="center">
  <img src="docs/readme/metavault.svg" width="100%" alt="MetaVault — on-device metadata cleaner">
</h1>

<p align="center"><strong>Clean • Protect • Stay Private</strong></p>

<p align="center">
  <a href="android/app/build.gradle.kts"><img alt="Requires Android 8.0 or newer" src="https://img.shields.io/badge/Android-8.0%2B-136858?logo=android&amp;logoColor=white"></a>
  <a href="android/build.gradle.kts"><img alt="Kotlin 2.0.21" src="https://img.shields.io/badge/Kotlin-2.0.21-184e59?logo=kotlin&amp;logoColor=white"></a>
  <a href="android/app/build.gradle.kts"><img alt="Jetpack Compose with Material 3" src="https://img.shields.io/badge/Jetpack_Compose-Material_3-146377?logo=jetpackcompose&amp;logoColor=white"></a>
  <a href="https://github.com/hackritesh16/metavault-metadata-cleaner/actions/workflows/android.yml?query=branch%3Amain"><img alt="Android APK Build status on main" src="https://github.com/hackritesh16/metavault-metadata-cleaner/actions/workflows/android.yml/badge.svg?branch=main"></a>
</p>

A photo can carry the coordinates where it was taken. A document can carry the name of the person who last edited it. MetaVault lets you inspect those details on Android, clear supported metadata, and save a copy before sharing.

## Download APK

[![Download the Android APK from GitHub Actions](https://img.shields.io/badge/Download_APK-Android-106457?style=for-the-badge&logo=android&logoColor=white&labelColor=102b30)](https://github.com/hackritesh16/metavault-metadata-cleaner/actions/workflows/android.yml?query=branch%3Amain+is%3Asuccess)

Open the newest successful build on `main`. Under **Artifacts**, download **MetaVault-debug-apk**, extract the ZIP, and open `app-debug.apk` on a device running Android 8.0 or newer. GitHub requires sign-in for artifact downloads. Each debug APK is available for 14 days. [Build and artifact for commit `07b35cc`](https://github.com/hackritesh16/metavault-metadata-cleaner/actions/runs/46236995453)

**Looking for Resize & Compress?** The development build pictured below includes batch tools and comes in smaller, processor-specific APKs. Most current phones use **MetaVault-debug-arm64-v8a**. [Development builds and downloads](https://github.com/hackritesh16/metavault-metadata-cleaner/actions/workflows/android.yml?query=branch%3Afeature%2Fsmaller-apks+is%3Asuccess)

## Features

| On Android `main` | What you can do |
| --- | --- |
| 🔎 **Inspect a file** | Read camera, date, software, author and embedded GPS details where present. Review sensitive fields before choosing what to share. |
| 🖼️ **Clean or edit a photo** | Strip supported metadata from JPEG, PNG and WebP while preserving encoded image data on the normal cleaning path. Edit supported EXIF fields, or explicitly convert to JPG, PNG or WebP by re-encoding. |
| 🎵 **Clean MP3 tags** | Remove ID3v1 and ID3v2 tags. For other audio and video, view the media details Android can read. |
| 📄 **Clean Office properties** | Clear selected properties in DOCX, XLSX and PPTX, including author, last editor and company. Document content, revision history and embedded media can still carry personal details. |
| 💾 **Export and recover** | Save a new copy, review this session’s exports, or restore an original from a local backup after a confirmed overwrite. |

<details>
<summary><strong>What can remain after cleaning?</strong></summary>

JPEG orientation and data appended after the image can be retained. For unusual image structures, the app reports when it could only clear known EXIF tags. People, addresses and watermarks visible in the pixels remain in the picture. The Android cleaner on `main` does not sanitize PDFs or remove video metadata.

</details>

## Screenshots

Home, the selected image, and the export settings in the **Resize & Compress development build**. These Android emulator captures use a generated sample image. Tap any screen to see it at full size. [Capture run](https://github.com/hackritesh16/metavault-metadata-cleaner/actions/runs/46235259815)

<p align="center">
  <a href="docs/readme/home-resize.png"><img src="docs/readme/home-resize.png" width="205" alt="Home with Inspect a file, Batch clean files and Resize &amp; Compress"></a>
  <a href="docs/readme/resize-preview.png"><img src="docs/readme/resize-preview.png" width="205" alt="A selected PNG showing its preview, dimensions, file size and chosen JPG output"></a>
  <a href="docs/readme/resize-output.png"><img src="docs/readme/resize-output.png" width="205" alt="Compression quality, target size in KB and output format above the fixed action button"></a>
</p>

## Privacy & Security

- **Processing stays on the device.** The Android manifest declares no Internet permission. The system file picker lets you select an individual file. Broader library access is optional. [Android manifest](android/app/src/main/AndroidManifest.xml)
- **Location means the location stored in a photo.** Android may hide GPS tags until you grant access to the original media. The inspector flags IP-like text for review when it appears in metadata. [Sensitive-field scanner](android/app/src/main/java/com/metavault/cleaner/SensitiveScan.kt)
- **You choose what gets written.** Saving a new copy preserves the source. Overwriting asks for confirmation and creates an app-private backup first. History lets you restore or delete that backup. [Save and restore implementation](android/app/src/main/java/com/metavault/cleaner/MainActivity.kt)

## Installation

For an installable debug build, follow [Download APK](#download-apk). If Android asks, allow the app opening the APK to install it.

<details>
<summary><strong>Build the Android app from source</strong></summary>

Open the <a href="android/">android</a> directory in Android Studio, use JDK 17, and install Android SDK Platform 35. Select the <code>app</code> configuration and run it on a phone or emulator. With Gradle 8.9 installed, you can also run the same build and tests as CI from the repository root.

```sh
gradle -p android assembleDebug testDebugUnitTest
```

The debug APK on `main` is written to `android/app/build/outputs/apk/debug/app-debug.apk`.

</details>

<details>
<summary><strong>Try the browser image cleaner</strong></summary>

Open <a href="index.html">index.html</a> from a local checkout. The web app reads image metadata with the bundled exifr library and writes a new image through the browser canvas. Dimensions are preserved, while re-encoding can change pixels and file size.

</details>

## Tech Stack

| Layer | Tools |
| --- | --- |
| Android interface | Kotlin, Jetpack Compose, Material 3 |
| Metadata | AndroidX ExifInterface, JPEG segment and PNG/WebP chunk parsers, Android media APIs |
| File access | Storage Access Framework and MediaStore |
| Build and tests | Gradle, JDK 17, JUnit and GitHub Actions |
| Browser companion | HTML, CSS, JavaScript, exifr and Canvas |

## Project Structure

- [Android application](android/app/src/main/java/com/metavault/cleaner/) — Compose screens, file access and format-specific metadata processing.
- [Android tests](android/app/src/test/) — fixtures and assertions for file formats and metadata handling.
- [Browser entry point](index.html) · [Web logic](app.js) · [Styles](style.css) — the standalone browser image workflow.
- [Android build workflow](.github/workflows/android.yml) — APK packaging and unit tests.
- [Product and engineering brief](docs/METAVAULT_MASTER_PROMPT.md) — product goals, privacy constraints and development priorities.

## Roadmap

| Status | Work |
| --- | --- |
| Available on `main` | Photo inspection, editing and cleaning, MP3 tag removal, Office property cleaning and local backup restoration. |
| Available in development builds | Batch cleaning, Resize & Compress and smaller per-architecture APKs. [File tools](https://github.com/hackritesh16/metavault-metadata-cleaner/pull/27) · [APK packaging](https://github.com/hackritesh16/metavault-metadata-cleaner/pull/29) |
| Planned | Format-aware video metadata removal and PDF metadata sanitization with output verification. [Engineering brief](docs/METAVAULT_MASTER_PROMPT.md) |

## Contributing

For a bug report, include your Android version, file format and steps to reproduce. A synthetic example helps others reproduce a metadata issue without exposing your photos or location. [Open an issue](https://github.com/hackritesh16/metavault-metadata-cleaner/issues)

For code changes, start from the relevant feature branch, keep the change focused, and include format-specific tests when processing behavior changes. [Contributor instructions](AGENTS.md)

## Credits

MetaVault is maintained by [hackritesh16](https://github.com/hackritesh16). The browser companion uses Mike Kovarik’s exifr and the bundled Bricolage Grotesque typeface. [exifr license](vendor/exifr.LICENSE.txt) · [Font notices](fonts/LICENSES.txt)

The README layout takes inspiration from [Velune](https://github.com/nikhilvishwakarma00/Velune). The Aurora header was created for MetaVault. The repository currently publishes third-party notices but no project-wide license.
