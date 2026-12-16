<div align="center">

<img src=".github/assets/metavault-icon.webp" alt="MetaVault Aurora vault and shield icon" width="112" />

<img src=".github/assets/metavault-banner.svg" alt="MetaVault — Clean, Protect, Stay Private" width="100%" />

### Take control of the data hidden inside your files.

**An on-device metadata inspector and cleaner for Android, with an experimental browser prototype.**

[![Android CI](https://img.shields.io/github/actions/workflow/status/hackritesh16/metavault-metadata-cleaner/android.yml?branch=main&style=for-the-badge&logo=githubactions&logoColor=white&label=Android%20Build&labelColor=10212A&color=25C7A3)](https://github.com/hackritesh16/metavault-metadata-cleaner/actions/workflows/android.yml)
[![Stars](https://img.shields.io/github/stars/hackritesh16/metavault-metadata-cleaner?style=for-the-badge&logo=github&labelColor=10212A&color=66BDF5)](https://github.com/hackritesh16/metavault-metadata-cleaner/stargazers)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-27BDA0?style=for-the-badge&logo=android&logoColor=white&labelColor=10212A)

![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white)
![Material 3](https://img.shields.io/badge/Material%203-0F9D8A?style=flat-square&logo=materialdesign&logoColor=white)
![Local processing](https://img.shields.io/badge/Processing-On--device-18B99D?style=flat-square&logo=shield&logoColor=white)

**[⬇️ Get an Android APK](#-download--install)** &nbsp;·&nbsp; **[✨ Explore features](#-why-metavault)** &nbsp;·&nbsp; **[🛠️ Build from source](#-build-it-yourself)**

</div>

---

## ✦ Why MetaVault?

Every photo, song, or document can contain details you didn't intend to share. MetaVault helps you **inspect what's there, remove supported metadata, and keep control of the resulting file**.

| 🔎 **Inspect first** | 🛡️ **Clean locally** | 🎨 **Designed for clarity** |
|:---|:---|:---|
| Explore known metadata fields, including potentially sensitive information. | Process supported formats on your device—no upload service is required. | Browse, inspect, edit and clean with a native Compose interface. |

> [!IMPORTANT]
> **Format support is specific.** MetaVault removes *supported metadata*, not every possible trace of information. Some embedded properties, history, or invisible watermarks may remain. Review the [support matrix](#-format-support) before sharing a cleaned file.

## ⚡ What it can do

### 📷 Images — look deeper, share smarter

- **JPG / JPEG:** inspect and strip supported EXIF (including GPS), XMP, IPTC, comments, C2PA and other recognized metadata segments.
- **PNG:** inspect and remove recognized text chunks, EXIF, XMP, C2PA and selected timestamps.
- **WebP:** inspect and strip recognized EXIF, XMP and C2PA chunks.
- **Edit selected image tags:** adjust supported fields on a copy.
- **Choose another image format:** convert between JPG, PNG and WebP when requested.

The native Android image stripping path normally operates on metadata segments **without re-encoding image pixels**. A fallback path or an explicit format conversion may behave differently.

### 🎵 Audio, 🎬 video & 📄 documents

> [!NOTE]
> The editing and cleaning described below is in `main`. Check CI and test on a device before relying on a build.

- **MP3:** view ID3 tags, edit supported ID3v2.3 text/comment fields, and remove ID3v1/ID3v2 headers without re-encoding audio. APE and non-ID3 metadata are not removed.
- **MP4 video:** view detected container tags; edit selected tags or remove container-level metadata using FFmpeg stream copy on compatible MP4 files (up to 64 MB in memory; metadata-only cleaning of larger MP4s, up to 512 MiB, uses a disk-backed path). Other video formats remain view-only; codec/stream details and embedded or timed metadata are not scrubbed.
- **DOCX / XLSX / PPTX:** view/edit supported Office core properties in unsigned OOXML packages; clean supported core and application properties. Body content, custom properties, revision history and embedded files may retain metadata.
- **PDF:** view/edit document Info fields; clean Info and catalog XMP and verify a separate output. Signed/encrypted PDFs cannot be edited or cleaned.
- **Other audio and video:** inspect metadata exposed by Android; editing and cleaning are unavailable.

### 🧩 Android experience

- Glass-inspired dark UI with a native **Kotlin + Jetpack Compose** interface.
- Browse categories for Photos, Videos, Audio, PDF and Documents.
- Inspect metadata and sensitive-field indicators before cleaning.
- Select files with Android's **Storage Access Framework**.
- Save a cleaned file as a new copy; optional original-file replacement requires an explicit action and backup handling.

**PDF scope:** Document-level Info and catalog XMP only. Saving can change file structure; embedded attachments, object-level metadata, comments, hidden content and older revisions may still contain sensitive data. Signed PDFs cannot be safely rewritten, and encrypted PDFs are not supported. This is not a document-redaction tool.

## 📋 Format support

| File type | View | Edit | Remove | Limitations |
|:---|:---:|:---:|:---:|:---|
| JPG / JPEG | ✅ | ✅ | ✅ | Supported EXIF and embedded blocks |
| PNG / WebP | ✅ | ✅ | ✅ | Selected EXIF edits; known ancillary metadata |
| MP3 | ✅ | ◐ | ◐ | ID3v2.3 editor; ID3v1/v2 removal, not APE |
| MP4 video | ✅ | ◐ | ◐ | Restricted MP4 codec/stream-copy remux only |
| PDF | ✅ | ◐ | ◐ | Info edits, Info + catalog XMP removal; unsigned/unencrypted only |
| DOCX / XLSX / PPTX | ✅ | ◐ | ◐ | Core property edits; core and app property removal |
| Other audio / video | ◐ | ❌ | ❌ | Android platform-exposed fields only |

**Legend:** ✅ Supported Android implementation · ◐ Partial/format-dependent implementation · ❌ Not implemented. **The development-branch additions above require CI and device verification.**

<details>
<summary><b>Important accuracy & privacy notes</b></summary>

- Office documents may retain creation/modification dates, custom fields, revision history, and other information outside the properties MetaVault clears.
- MP4 remuxing does not strip stream-level or timed metadata; audio/video codecs are copied, not re-encoded, but the container structure may change.
- Editing a PDF Info value does not synchronize its existing catalog XMP; older values may remain there.
- Image metadata removal does not remove an invisible pixel watermark.
- Conversion or fallback processing can alter image bytes, visual quality, transparency or output size.
- Results depend on the file's actual structure; always verify important outputs before sharing.
- The Android engine applies a **64 MB input-file limit**; metadata-only MP4 cleaning accepts up to **512 MiB**.
- MetaVault's browser app (`index.html`, `metadata-engine.js`, `app.js`) performs local binary inspection for JPEG, PNG, WebP, MP3, MP4/MOV, PDF and Office files, and lossless metadata removal for JPEG, PNG, WebP and MP3. Optional format conversion uses canvas re-encoding, which can change pixels or file size.

</details>

---

## 📥 Download & install

<div align="center">

**Current distribution: GitHub Actions debug APK**

[![Open Android builds](https://img.shields.io/badge/GET%20DEBUG%20APK-GitHub%20Actions-30D5AC?style=for-the-badge&logo=githubactions&logoColor=white&labelColor=10212A)](https://github.com/hackritesh16/metavault-metadata-cleaner/actions/workflows/android.yml)

</div>

This repository currently has **no published GitHub Release**. The Android workflow builds four debug APKs (arm64-v8a, armeabi-v7a, x86 and x86_64), uploads them as Actions artifacts, then runs unit tests. Artifacts are configured to expire after **14 days**.

1. Open **[Android APK Build](https://github.com/hackritesh16/metavault-metadata-cleaner/actions/workflows/android.yml)**.
2. Open a workflow run with a completed APK upload (sign in to GitHub if necessary).
3. In **Artifacts**, download the build matching your device (`MetaVault-debug-arm64-v8a` for most modern phones; `armeabi-v7a` for older 32-bit ARM devices; `x86`/`x86_64` for corresponding emulators).
4. Extract the ZIP and install the included debug APK on your device.

> [!NOTE]
> This feature branch produces **four ABI-specific debug APKs**. Debug builds are for testing, not signed production releases. Only install APKs from a source you trust.

---

## 🛠️ Build it yourself

| Requirement | Version / notes |
|---|---|
| Android Studio | Recent version with Kotlin/Compose support |
| Java | **JDK 17** |
| Android SDK | **Compile SDK 35** |
| Android device | **Android 8.0 (API 26)** or newer |
| Gradle | CI uses **Gradle 8.9** |

```bash
git clone https://github.com/hackritesh16/metavault-metadata-cleaner.git
cd metavault-metadata-cleaner
```

Open the **`android/`** folder in Android Studio, sync Gradle, then run the **`app`** configuration on a device or emulator.

Alternatively, with Gradle 8.9 installed:

```bash
gradle -p android assembleDebug
gradle -p android testDebugUnitTest
```

The APK is generated in `android/app/build/outputs/apk/debug/` after a successful build.

**Browser app:** source files `index.html`, `metadata-engine.js`, `app.js`, `style.css`, and `fonts/` are included at the repository root and run 100% locally with zero external dependencies.

## 🧱 Tech stack

| Area | Technology |
|---|---|
| Android language | Kotlin |
| Android UI | Jetpack Compose, Material 3 |
| Image metadata | AndroidX ExifInterface + native metadata-segment utilities |
| Device files | Storage Access Framework, Android media APIs |
| Build | Gradle Kotlin DSL, Java 17 |
| Automated checks | GitHub Actions, JUnit |
| Browser app | Pure client-side JavaScript (`metadata-engine.js`, `app.js`) |

<details>
<summary><b>📂 View project structure</b></summary>

```text
metavault-metadata-cleaner/
├── .github/
│   ├── assets/                  # Repository branding
│   └── workflows/android.yml    # Debug APK + unit tests
├── android/
│   ├── app/src/main/
│   │   ├── java/com/metavault/cleaner/
│   │   │   ├── MainActivity.kt
│   │   │   ├── MetadataEngine.kt
│   │   │   └── *Stripper.kt
│   │   └── res/
│   └── README.md
├── app.js                       # Browser prototype source
├── docs/METAVAULT_MASTER_PROMPT.md
├── AGENTS.md
├── fonts/
└── vendor/
```

</details>

---

## 🗺️ Roadmap

- [x] PDF document Info + catalog XMP inspection and removal with verification
- [ ] Deeper PDF metadata coverage (pages, embedded objects) and device testing
- [ ] More video and audio cleaning formats
- [ ] Broader Office-document metadata coverage
- [ ] Automated before/after metadata verification and safety tests
- [ ] Public, versioned release APKs and verified screenshot gallery
- [x] Complete the browser inspector & lossless image/MP3 cleaner (`metadata-engine.js`)

*The roadmap is aspirational; unchecked items are not shipping features.*

## 🤝 Contributing & feedback

Found a bug or want to request a feature? **[Open a GitHub issue](https://github.com/hackritesh16/metavault-metadata-cleaner/issues)**.

For code changes, start with [`AGENTS.md`](AGENTS.md), use the relevant [engineering brief](docs/METAVAULT_MASTER_PROMPT.md), and keep processing local and privacy-first. Please include reproduction steps or tests where appropriate.

## 💚 Credits & notices

MetaVault uses AndroidX libraries, FFmpegKit, and PDFBox-Android. See [font notices](fonts/LICENSES.txt) and `android/app/src/main/assets/licenses/` for included third-party notices.

**Repository note:** No top-level `LICENSE` file is currently present. Do not assume a project-wide open-source license without one being published.

<div align="center">

---

**Your files. Your choice. Your privacy.**

Made for people who want to know what they're sharing.

[⭐ Star MetaVault](https://github.com/hackritesh16/metavault-metadata-cleaner) · [🐛 Report a bug](https://github.com/hackritesh16/metavault-metadata-cleaner/issues) · [⬆ Back to top](#)

</div>
