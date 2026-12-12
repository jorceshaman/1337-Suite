# 1337 Media and File Suite (1337 Suite)

An offline-first, privacy-respecting Android media, studio, document, archive, and network file suite licensed under the **GNU General Public License v3.0 (GPLv3)**.

- **Package ID:** `com.danielsapps.suite1337`
- **Platform:** Android 12–17 (`minSdk 31`, `targetSdk 37`), `16 KB` ELF `PT_LOAD`-aligned ABI split APKs (`arm64-v8a`, `x86_64`)
- **Privacy:** Zero telemetry, zero ads, zero trackers, offline-first local gallery and AI pipelines, and 59 offline translated languages

---

## Highlights

- **Gallery & Media Viewer:** Fast local photo/video library with offline semantic search, `1.0x`–`8.0x` zoom, `TextureView` video zoom, Play-Services-free MapLibre offline maps (`Natural Earth` / `GeoNames`), and strict isolation between local and optional LAN folders.
- **Pro Media Studio:** Hardware-accelerated Media3 editing plus Full-GPL FFmpegKit software codecs (`x264`, `x265`, `vid.stab`), 16-bit linear sensor RAW decoding (`LibRaw`), live camera/audio tools, and unified export queues.
- **Hybrid Media Player & Music Surface:** ExoPlayer + LibVLC universal playback fallback, tracker/MIDI synthesis (`libopenmpt`, `TinySoundFont`, `libgme`), podcasts, audiobooks, Internet Radio (`RadioBrowser`), and optional lazy Google Cast with pure-Kotlin DLNA/UPnP fallback.
- **Root, SAF & Network File Explorer:** Dense two-line root explorer with tabs, Shizuku/Root optional elevation, SMB2/SMB3 (`smbj`), SFTP (`SSHJ` with hybrid PQC KEX), FTP/FTPS, WebDAV/Nextcloud, Cryptomator Vault Format 8, local mirrored `thumbs.1337db` thumbnail packs, and BSD `libarchive` archive support (`.zip`, `.7z`, `.tar.*`, `.rar` RAR4/RAR5, `.cbr`, `.cbz`, `.iso`, `.cab`).
- **Documents, Comics & Utilities:** Native PDF (`PDFium` / `PDFBox`), EPUB/MOBI/FB2/Office viewers, `.cbz`/`.cbr`/`.cb7`/`.cbt` comic reader, unified format converter, keyless ROM disk utilities, and guarded 3D printer tools.

---

## Install via Obtainium

Releases use clean SemVer GitHub Release tags (starting at `v1.0.0`, matching `versionName = "1.0.0"`) with monotonic build `versionCode`s for seamless in-place upgrades.

- **Repository URL:** `https://github.com/jorceshaman/1337-Suite`
- **One-Tap Obtainium Link:** `obtainium://add/https://github.com/jorceshaman/1337-Suite`

Select the APK matching your device ABI:
- `1337Suite-arm64-release.apk` / `app-arm64-v8a-release.apk` (most modern phones and tablets)
- `app-x86_64-release.apk` (x86_64 tablets/emulators)

---

## Optional On-Demand ONNX AI Models

Core app builds do not bloat APK size with extra AI weights. Optional, permissively licensed ONNX models (`Apache-2.0`, `MIT`, `BSD-3-Clause`) for background removal, upscaling, OCR, speech-to-text, audio stem separation, neural TTS, and semantic tagging can be downloaded strictly on demand from the in-app **ONNX Model Manager**:

- **Models Repository:** <https://github.com/jorceshaman/1337-Suite-Models>

---

## License & Third-Party Notices

- **Application License:** Verbatim GNU General Public License v3.0 — see [`LICENSE`](LICENSE).
- **Third-Party Notices & License Elections:** See [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) and the offline in-app screen (**Settings → System, Backup & About → Open-Source Licenses & GPLv3 Notice**).
