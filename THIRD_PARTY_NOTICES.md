# Third-Party Notices

**1337 Media and File Suite** (`1337 Suite`, `com.danielsapps.suite1337`) is free software licensed under the **GNU General Public License v3.0 (GPLv3)** (see [`LICENSE`](LICENSE)).

---

## 1. Full Offline Library & ONNX Model Credits

Complete per-library copyright statements, license badges, and permissive on-demand ONNX model attributions (`Apache-2.0`, `MIT`, `BSD-3-Clause` from <https://github.com/jorceshaman/1337-Suite-Models>) are bundled offline in the app source and viewable without internet access at **Settings → System, Backup & About → Open-Source Licenses & GPLv3 Notice**:

- [`app/src/main/java/com/danielsapps/suite1337/ui/licenses/OpenSourceLicensesScreen.kt`](app/src/main/java/com/danielsapps/suite1337/ui/licenses/OpenSourceLicensesScreen.kt)
- [`app/src/main/java/com/danielsapps/suite1337/ui/licenses/OpenSourceLicensesCatalog.kt`](app/src/main/java/com/danielsapps/suite1337/ui/licenses/OpenSourceLicensesCatalog.kt)

All `.rar`, `.rar5`, multi-volume RAR, and `.cbr` comic archive listing, single-entry streaming, and extraction are powered exclusively by `16 KB` page-aligned **BSD-2-Clause `libarchive`** (`me.zhanghai.android.libarchive:library`, Apache License 2.0 JNI wrapper).

---

## 2. LibRaw License Election (LGPL-2.1)

`LibRaw 0.21.4` (<https://www.libraw.org/>, Copyright © 2008–2025 LibRaw LLC) is dual-licensed under the GNU Lesser General Public License v2.1 (`LGPL-2.1`) and the Common Development and Distribution License v1.0 (`CDDL-1.0`).

**1337 Media and File Suite elects the `LGPL-2.1` license option for `LibRaw`**, which permits conversion/compatibility with **GNU GPL v3.0** under **LGPL-2.1 Section 3**.

---

## 3. Geographic & Metadata Datasets

- **GeoNames (`cities15000`):** <https://www.geonames.org/> — licensed under the **Creative Commons Attribution 4.0 International License (`CC-BY 4.0`)** (<https://creativecommons.org/licenses/by/4.0/>). Used in compact offline binary form for Play-Services-free city reverse-geocoding; no endorsement by GeoNames is implied.
- **Natural Earth (`1:110m Admin 0 Countries`):** <https://www.naturalearthdata.com/> — dedicated to the **Public Domain (`CC0 1.0`)**.
- **MusicBrainz & Cover Art Archive:** <https://musicbrainz.org/> and <https://coverartarchive.org/> — opt-in metadata lookups; core MusicBrainz metadata is dedicated to the **Public Domain (`CC0 1.0`)**.

---

## 4. GPLv3 Section 7 Additional Permission — Optional Google Cast

This repository declares the optional dependency `androidx.media3:media3-cast`, which transitively references `com.google.android.gms:play-services-cast-framework` (initialized strictly lazily only when the user opens the Cast sheet on devices where Google Play Services is installed, degrading cleanly to pure-Kotlin DLNA/UPnP and the system output switcher when absent).

Pursuant to **Section 7 of the GNU General Public License, version 3**, the copyright holders of the original code in **1337 Media and File Suite** (`com.danielsapps.suite1337`) grant the following additional permission, solely with respect to their own original code in this Program:

> You are permitted to link or combine this Program's original source code with `com.google.android.gms:play-services-cast-framework` (solely via `androidx.media3:media3-cast` for optional user-initiated Google Cast output) and to convey the resulting work under the terms of the GNU General Public License v3.0, without claiming any additional rights over Google's proprietary library itself.

This additional permission does **not** alter the license terms of any third-party GPLv3, LGPL, Apache-2.0, BSD, MIT, or CC-licensed component. If you modify or redistribute this Program without `androidx.media3:media3-cast` / `play-services-cast-framework`, you may remove this Section 7 exception from your copy pursuant to GPLv3 Section 7.
