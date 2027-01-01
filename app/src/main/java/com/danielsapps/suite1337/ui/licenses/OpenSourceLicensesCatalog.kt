package com.danielsapps.suite1337.ui.licenses

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText

internal data class LibraryLicenseEntry(
    val name: String,
    val licenseBadge: String,
    val summary: UiText,
    val noticeText: String
)

internal data class ModelLicenseAttribution(
    val modelId: String,
    val name: String,
    val licenseBadge: String,
    val files: String,
    val copyrightNotice: String,
    val releaseTag: String = "models-v1"
) {
    fun toLibraryLicenseEntry(): LibraryLicenseEntry = LibraryLicenseEntry(
        name = name,
        licenseBadge = licenseBadge,
        summary = UiText.StringResource(R.string.licenses_model_summary, modelId, files),
        noticeText = """
            Model: $name ($modelId)
            License: $licenseBadge
            $copyrightNotice
            Files: $files

            Redistributed under permissive open-source terms ($licenseBadge) from the verified 1337-Suite-Models GitHub Release ($releaseTag).
        """.trimIndent()
    )
}

internal val bundledLicenses = listOf(
    LibraryLicenseEntry(
        name = "FFmpeg & FFmpegKit (Full GPL)",
        licenseBadge = "GNU GPL v3.0",
        summary = UiText.StringResource(R.string.licenses_lib_ffmpeg_summary),
        noticeText = """
            FFmpeg (https://ffmpeg.org) and FFmpegKit Maintained (dev.ffmpegkit-maintained:ffmpeg-kit-full-gpl)
            Licensed under the GNU General Public License, Version 3 (GPLv3).

            This binary build includes GPL-licensed components such as x264, x265, and vid.stab.
            In accordance with GPLv3 Section 6, the corresponding complete source code for this application and its build configuration is made available under the GNU General Public License v3.0.

            FFmpeg is a trademark of Fabrice Bellard, originator of the FFmpeg project.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "LibVLC (VideoLAN)",
        licenseBadge = "GNU LGPL v2.1+ / GPLv3 Compatible",
        summary = UiText.StringResource(R.string.licenses_lib_vlc_summary),
        noticeText = """
            LibVLC for Android (org.videolan.android:libvlc-all)
            Copyright (C) VideoLAN and VLC authors.
            Licensed under the GNU Lesser General Public License, Version 2.1 or later (LGPLv2.1+), distributed in compliance with GNU GPL v3.0.

            VideoLAN and VLC are trademarks of the VideoLAN non-profit organization.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Jetpack Media3 (ExoPlayer, RTSP, Transformer, Effect, UI Compose)",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_media3_summary),
        noticeText = """
            AndroidX Jetpack Media3 1.11.2 (media3-common, media3-exoplayer, media3-exoplayer-hls, media3-exoplayer-rtsp, media3-session, media3-ui, media3-ui-compose, media3-transformer, media3-effect, media3-muxer)
            Copyright (C) The Android Open Source Project.
            Licensed under the Apache License, Version 2.0 (the "License");
            you may not use this file except in compliance with the License.

            Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Jetpack Media3 Cast (Optional Google Cast Extension)",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_media3_cast_summary),
        noticeText = """
            AndroidX Jetpack Media3 Cast 1.11.2 (androidx.media3:media3-cast)
            Copyright (C) The Android Open Source Project.
            Licensed under the Apache License, Version 2.0.
            Initialized strictly lazily only when the user opens the Cast sheet on devices with Google Play Services present; degrades cleanly to pure-Kotlin DLNA/UPnP and System Output Switcher when absent.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "RadioBrowser Community API",
        licenseBadge = "Public Domain (Unlicense / CC0)",
        summary = UiText.StringResource(R.string.licenses_lib_radiobrowser_summary),
        noticeText = """
            RadioBrowser API (https://www.radio-browser.info)
            Community-maintained public-domain database of 50,000+ Internet Radio stations.
            Queried directly over HTTPS (all.api.radio-browser.info with automatic mirror failover) with zero third-party SDKs.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "LibRaw 0.21.4 (16-Bit Linear Sensor RAW Decoder)",
        licenseBadge = "GNU LGPL v2.1 / CDDL v1.0",
        summary = UiText.StringResource(R.string.licenses_lib_libraw_summary),
        noticeText = """
            LibRaw 0.21.4 (https://www.libraw.org)
            Copyright (C) 2008-2025 LibRaw LLC (info@libraw.org).
            Dual-licensed under GNU Lesser General Public License v2.1 (LGPLv2.1) and Common Development and Distribution License v1.0 (CDDLv1.0).
            Compiled as 16 KB page-aligned native library (arm64-v8a / x86_64) for true linear 14/16-bit sensor demosaicing.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "libopenmpt 0.7.13 (Tracker Module Synthesis)",
        licenseBadge = "BSD-3-Clause",
        summary = UiText.StringResource(R.string.licenses_lib_openmpt_summary),
        noticeText = """
            libopenmpt 0.7.13 (https://lib.openmpt.org)
            Copyright (c) 2004-2025 OpenMPT Project Developers and Contributors.
            Licensed under the BSD 3-Clause License.
            Includes minimp3 (CC0) and stb_vorbis (Public Domain / MIT).
            Compiled as 16 KB page-aligned native library (arm64-v8a / x86_64).
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "TinySoundFont & TinyMidiLoader (tsf.h / tml.h)",
        licenseBadge = "MIT License",
        summary = UiText.StringResource(R.string.licenses_lib_tinysoundfont_summary),
        noticeText = """
            TinySoundFont & TinyMidiLoader (https://github.com/schellingb/TinySoundFont)
            Copyright (C) 2017-2025 Bernhard Schelling.
            Licensed under the MIT License.
            Uses stb_vorbis (Sean Barrett, Public Domain / MIT) for .sf3 SoundFont decompression.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Game Music Emu (libgme 0.6.4)",
        licenseBadge = "GNU LGPL v2.1+",
        summary = UiText.StringResource(R.string.licenses_lib_gme_summary),
        noticeText = """
            Game Music Emu (libgme 0.6.4, https://github.com/libgme/game-music-emu)
            Copyright (C) Shay Green (blargg) and libgme contributors.
            Includes Nuked OPN2 YM2612 emulator (LGPLv2.1+) and emu2413 (MIT).
            Licensed under GNU Lesser General Public License v2.1 or later (GPLv3 compatible).
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Bauer Stereophonic-to-Binaural DSP (bs2b)",
        licenseBadge = "MIT License",
        summary = UiText.StringResource(R.string.licenses_lib_bs2b_summary),
        noticeText = """
            Bauer stereophonic-to-binaural DSP (bs2b) filter equations
            Copyright (c) 2005 Boris Mikhaylov.
            Implemented directly in Kotlin inside ParametricEqAndBs2bAudioProcessor under MIT-compatible terms.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "MapLibre Native Android & PMTiles v3",
        licenseBadge = "BSD-2-Clause / BSD-3-Clause",
        summary = UiText.StringResource(R.string.licenses_lib_maplibre_summary),
        noticeText = """
            MapLibre Native Android 13.8.1 (org.maplibre.gl:android-sdk)
            Copyright (c) MapLibre contributors. Licensed under the BSD 2-Clause License.
            PMTiles v3 archive specification (https://protomaps.com/docs/pmtiles) — BSD-3-Clause.
            100% Play-Services-free offline vector rendering with 16 KB page-aligned native binaries (arm64-v8a / x86_64).
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Natural Earth & GeoNames (cities15000)",
        licenseBadge = "Public Domain (CC0) / CC-BY 4.0",
        summary = UiText.StringResource(R.string.licenses_lib_mapdata_summary),
        noticeText = """
            Natural Earth 1:110m Admin 0 Countries (https://www.naturalearthdata.com) — Public Domain (CC0).
            GeoNames cities15000 dataset (https://www.geonames.org) — Creative Commons Attribution 4.0 License (CC-BY 4.0).
            Bundled as compact offline assets for Play-Services-free maps and city reverse-geocoding.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Coil 3 (Offline Compose Image Loading)",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_coil_summary),
        noticeText = """
            Coil 3 (io.coil-kt.coil3:coil-compose, coil-svg, coil-gif, coil-video)
            Copyright (C) Coil Contributors.
            Licensed under the Apache License, Version 2.0.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "ImageToolboxLibs & jxl-coder-coil",
        licenseBadge = "Apache License 2.0 / BSD-3-Clause",
        summary = UiText.StringResource(R.string.licenses_lib_imagetoolbox_summary),
        noticeText = """
            T8RIN ImageToolboxLibs (com.github.T8RIN.ImageToolboxLibs: tiff-coder, psd, qoi-coder, raw-coder)
            jxl-coder-coil (io.github.awxkee:jxl-coder-coil)
            Copyright (C) T8RIN, Radzivon Bartoshyk (awxkee), and libjxl / LibRaw / libtiff contributors.
            Licensed under Apache License 2.0 and BSD-3-Clause (GPLv3 compatible).
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "ONNX Runtime (Microsoft)",
        licenseBadge = "MIT License",
        summary = UiText.StringResource(R.string.licenses_lib_onnx_summary),
        noticeText = """
            ONNX Runtime for Android (com.microsoft.onnxruntime:onnxruntime-android)
            Copyright (c) Microsoft Corporation.
            Licensed under the MIT License.

            Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, subject to the MIT License notice.

            Bundled base model: U2NetP (Apache-2.0, Qin et al.). Optional user-downloaded models retain their respective permissive open-source licenses (Apache-2.0, MIT, BSD-3-Clause) listed below and in the ONNX Model Manager.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "OkHttp (Square)",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_okhttp_summary),
        noticeText = """
            OkHttp (com.squareup.okhttp3:okhttp)
            Copyright (C) Square, Inc.
            Licensed under the Apache License, Version 2.0.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "LocalSend Protocol v2.1",
        licenseBadge = "MIT License",
        summary = UiText.StringResource(R.string.licenses_lib_localsend_summary),
        noticeText = """
            LocalSend Protocol v2.1 Specification (https://github.com/localsend/protocol)
            Copyright (c) Tienisto and LocalSend contributors.
            Licensed under the MIT License.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "OPDS v1.2 / v2.0 & Paperless-ngx API Specs",
        licenseBadge = "Open Specifications (BSD / GPLv3)",
        summary = UiText.StringResource(R.string.licenses_lib_opds_paperless_summary),
        noticeText = """
            Open Publication Distribution System (OPDS) v1.2 & v2.0 specifications (https://opds.io)
            Paperless-ngx REST API integration (https://docs.paperless-ngx.com)
            Implemented directly over OkHttp/HttpURLConnection and Android XmlPullParser with zero bundled third-party reader SDKs.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Cryptomator Vault Format 8 Specification",
        licenseBadge = "Open Spec / GPLv3 Compatible",
        summary = UiText.StringResource(R.string.licenses_lib_cryptomator_format8_summary),
        noticeText = """
            Cryptomator Vault Format 8 Security Architecture (https://docs.cryptomator.org/security/architecture/)
            Implemented independently in pure Kotlin over BouncyCastle (scrypt, RFC 3394 AES-Wrap, CMAC / RFC 5297 AES-SIV) and Android JCA (AES-256-GCM, HMAC-SHA256) with zero Cryptomator binary dependencies.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "ZXing Core (Zebra Crossing)",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_zxing_summary),
        noticeText = """
            ZXing ("Zebra Crossing") Core (com.google.zxing:core)
            Copyright (C) ZXing authors.
            Licensed under the Apache License, Version 2.0 (the "License");
            you may not use this file except in compliance with the License.

            Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "AndroidX Jetpack Libraries",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_androidx_summary),
        noticeText = """
            AndroidX Jetpack & Kotlinx Coroutines
            Copyright (C) The Android Open Source Project / JetBrains s.r.o.
            Licensed under the Apache License, Version 2.0.

            Includes:
            • androidx.compose.* (Material 3 UI)
            • androidx.work:work-runtime-ktx (Background ForegroundService batch queue)
            • androidx.room:room-runtime & room-ktx (Offline SQLite persistence)
            • androidx.navigation:navigation-compose
            • androidx.datastore:datastore-preferences
            • androidx.biometric:biometric (Opt-in privacy lock authentication)
            • androidx.lifecycle:lifecycle-process (Auto-lock hidden folders on ON_STOP)
            • androidx.media3:media3-session (MediaLibraryService background playback)
            • androidx.exifinterface:exifinterface (Offline EXIF inspection & privacy stripping)
            • androidx.heifwriter:heifwriter (Native Android HEIC image encoding)
            • com.arthenica:smart-exception-java (MIT / BSD compatible)
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Apache Commons Compress, XZ for Java & Zstd-JNI",
        licenseBadge = "Apache 2.0 / 0BSD / BSD-2-Clause",
        summary = UiText.StringResource(R.string.licenses_lib_compress_summary),
        noticeText = """
            Apache Commons Compress (org.apache.commons:commons-compress)
            Copyright (C) The Apache Software Foundation — Apache License 2.0.

            XZ for Java (org.tukaani:xz)
            Public Domain / BSD Zero Clause License (0BSD) — Lasse Collin.

            Zstd-JNI (com.github.luben:zstd-jni)
            Copyright (C) Luben Karavelov & Meta Zstandard authors — BSD-2-Clause License.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Zip4j",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_zip4j_summary),
        noticeText = """
            Zip4j (net.lingala.zip4j:zip4j)
            Copyright (C) Srikanth Reddy Lingala.
            Licensed under the Apache License, Version 2.0.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "7-Zip & 7-Zip-JBinding-4Android",
        licenseBadge = "GNU LGPL v2.1+ / BSD-3-Clause",
        summary = UiText.StringResource(R.string.licenses_lib_sevenzip_summary),
        noticeText = """
            7-Zip-JBinding-4Android (com.github.omicronapps:7-Zip-JBinding-4Android)
            Copyright (C) Igor Pavlov (7-Zip / p7zip), Boris Brodski, and OmicronApps contributors.
            Licensed under GNU LGPL v2.1+ with BSD-3-Clause portions for multi-threaded 7z LZMA2/BCJ2, ISO9660/UDF, and CAB archives (RAR4/RAR5/CBR archives are handled exclusively by BSD-2-Clause libarchive).
            16 KB page-aligned native libraries (arm64-v8a / x86_64).
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "libarchive & libarchive-android",
        licenseBadge = "BSD-2-Clause / Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_libarchive_summary),
        noticeText = """
            libarchive-android (me.zhanghai.android.libarchive:library)
            Copyright (C) Hai Zhang and libarchive contributors (Tim Kientzle et al.).
            Native BSD libarchive licensed under BSD-2-Clause; Android JNI wrapper licensed under Apache License 2.0.
            Handles all RAR4, RAR5, multi-volume RAR, and CBR comic archive browsing, page streaming, and Zip-Slip-guarded extraction alongside 7z, Zstd, ISO9660, and CAB containers.
            16 KB page-aligned native libraries (arm64-v8a / x86_64).
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "PdfiumAndroidKt & PDFium",
        licenseBadge = "Apache License 2.0 / BSD-3-Clause",
        summary = UiText.StringResource(R.string.licenses_lib_pdfium_summary),
        noticeText = """
            PdfiumAndroidKt (io.legere:pdfiumandroid) & Google PDFium
            Copyright (C) John Gray (PdfiumAndroidKt) and The PDFium Authors.
            PdfiumAndroidKt licensed under Apache License 2.0; PDFium licensed under BSD-3-Clause / Apache 2.0.
            16 KB page-aligned native libraries (arm64-v8a / x86_64).
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "PDFBox-Android (Apache PDFBox)",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_pdfbox_summary),
        noticeText = """
            PDFBox-Android (com.tom-roush:pdfbox-android)
            Copyright (C) The Apache Software Foundation and Tom Roush.
            Licensed under the Apache License, Version 2.0.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "juniversalchardet",
        licenseBadge = "MPL 1.1 / GPL 2.0+ / LGPL 2.1+",
        summary = UiText.StringResource(R.string.licenses_lib_chardet_summary),
        noticeText = """
            juniversalchardet (com.github.albfernandez:juniversalchardet)
            Mozilla Universal Charset Detector Java port.
            Tri-licensed under MPL 1.1 / GPL 2.0 or later / LGPL 2.1 or later (compatible with GNU GPL v3.0).
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Shizuku API & Provider",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_shizuku_summary),
        noticeText = """
            Shizuku API & Provider (dev.rikka.shizuku:api, dev.rikka.shizuku:provider)
            Copyright (C) RikkaApps / Shizuku contributors.
            Licensed under the Apache License, Version 2.0.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Bouncy Castle Cryptography (bcprov / bcpkix)",
        licenseBadge = "MIT License",
        summary = UiText.StringResource(R.string.licenses_lib_bouncycastle_summary),
        noticeText = """
            Legion of the Bouncy Castle Java Cryptography APIs (org.bouncycastle:bcprov-jdk18on, org.bouncycastle:bcpkix-jdk18on)
            Copyright (c) 2000 - 2026 The Legion of the Bouncy Castle Inc.
            Licensed under the MIT License.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "SMBJ (Hierynomus SMB2/SMB3 Client)",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_smbj_summary),
        noticeText = """
            SMBJ (com.hierynomus:smbj)
            Copyright (C) Jeroen van Erp and SMBJ contributors.
            Licensed under the Apache License, Version 2.0.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "SSHJ (Hierynomus SSH2 / SFTP Client)",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_sshj_summary),
        noticeText = """
            SSHJ (com.hierynomus:sshj)
            Copyright (C) Shikhar Bhushan, Jeroen van Erp and SSHJ contributors.
            Licensed under the Apache License, Version 2.0.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Apache Commons Net (FTP / FTPS Client)",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_commons_net_summary),
        noticeText = """
            Apache Commons Net (commons-net:commons-net)
            Copyright (C) The Apache Software Foundation.
            Licensed under the Apache License, Version 2.0.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Jetpack Glance AppWidget & Material 3",
        licenseBadge = "Apache License 2.0",
        summary = UiText.StringResource(R.string.licenses_lib_glance_summary),
        noticeText = """
            AndroidX Jetpack Glance (androidx.glance:glance-appwidget, glance-material3)
            Copyright (C) The Android Open Source Project.
            Licensed under the Apache License, Version 2.0.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "LRCLIB & MusicBrainz / Cover Art Archive (Opt-In APIs)",
        licenseBadge = "MIT / CC0 Public Domain Data",
        summary = UiText.StringResource(R.string.licenses_lib_music_metadata_apis_summary),
        noticeText = """
            LRCLIB (https://lrclib.net) — opt-in synced lyrics lookup (MIT).
            MusicBrainz (https://musicbrainz.org) & Cover Art Archive (https://coverartarchive.org) — opt-in album metadata and cover art lookup (CC0 core metadata).
            No automatic background network requests are made.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "Audiobookshelf, Podcasting 2.0, gPodder & ListenBrainz / Maloja",
        licenseBadge = "GPLv3 / MIT / Open Specs",
        summary = UiText.StringResource(R.string.licenses_lib_audio_open_protocols_summary),
        noticeText = """
            Audiobookshelf REST API (https://www.audiobookshelf.org) — self-hosted audiobooks, chapters, bookmarks, and session sync (GPLv3).
            Podcasting 2.0 Namespace (https://podcastindex.org) & gPodder REST v2 / Nextcloud gPodder Sync — open RSS, chapters, transcripts, and sync specs.
            ListenBrainz API (https://listenbrainz.org) & Maloja (https://github.com/krateng/maloja) — opt-in open listening history submission APIs.
            No external requests run unless you explicitly configure and enable an account or subscribe to a feed.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "OpenSubsonic / Navidrome, Nextcloud OCS, Jellyfin, Immich & Self-Hosted AI Open APIs",
        licenseBadge = "Apache 2.0 / AGPLv3 / GPLv3 / MIT Server Specs",
        summary = UiText.StringResource(R.string.licenses_lib_selfhosted_open_apis_summary),
        noticeText = """
            OpenSubsonic & Navidrome API (https://opensubsonic.netlify.app) — opt-in music streaming & sync protocol (no third-party SDK bundled).
            Nextcloud OCS & Chunked Upload v2 / RFC 4918 WebDAV (https://docs.nextcloud.com) — implemented directly over OkHttp/HttpURLConnection with zero Nextcloud SDK dependency.
            Jellyfin REST API (https://jellyfin.org) & Immich API (https://immich.app) — opt-in self-hosted media server integrations.
            Self-hosted AI REST APIs: IOPaint, ComfyUI / SD WebUI Forge, Ollama (OpenAI-compatible), and faster-whisper — opt-in LAN/self-hosted integrations with zero telemetry.
            No connections are made unless explicitly configured and enabled by the user.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "KeePass KDBX v3.1/v4, OpenPGP & SyncTech XML Formats",
        licenseBadge = "Open Format Specifications (GPLv3 / RFC 4880)",
        summary = UiText.StringResource(R.string.licenses_lib_keepass_summary),
        noticeText = """
            KeePass KDBX v3.1/v4 binary container format — clean-room Kotlin implementation using Argon2id, AES-256-CBC, ChaCha20, and HMAC-SHA256 via Bouncy Castle.
            OpenPGP / RFC 4880 & detached signature verification concepts for portable `.1337enc`/`.sig` file crypto (hybrid X25519 + ML-KEM-768).
            SyncTech SMS Backup & Restore XML schema compatibility — opt-in on-device backup/restore via temporary ROLE_SMS handoff.
        """.trimIndent()
    ),
    LibraryLicenseEntry(
        name = "ECMA-48 / VT100 / xterm-256color & AMD Magic Packet WoL",
        licenseBadge = "Open Protocol Specifications",
        summary = UiText.StringResource(R.string.licenses_lib_vt100_wol_summary),
        noticeText = """
            ECMA-48 / ISO/IEC 6429, DEC VT100, and xterm-256color ANSI escape sequence specifications for the interactive SSH & local terminal emulator.
            AMD Magic Packet Wake-on-LAN (102-byte 6x0xFF + 16xMAC UDP frame) and mutual-TLS X.509 certificate pinning over standard Java/Android TLS APIs.
        """.trimIndent()
    )
)

internal val permissiveOnDemandModelLicenses = listOf(
    ModelLicenseAttribution(
        modelId = "u2netp",
        name = "U2NetP (Bundled Starter)",
        licenseBadge = "Apache-2.0",
        files = "assets/models/u2netp.onnx",
        copyrightNotice = "Copyright (c) 2020 Xuebin Qin et al. (U-2-Net)"
    ),
    ModelLicenseAttribution(
        modelId = "isnet-general-use",
        name = "IS-Net General",
        licenseBadge = "Apache-2.0",
        files = "isnet_general_use_fp16.onnx",
        copyrightNotice = "Copyright (c) 2022 Xuebin Qin et al. (DIS / IS-Net)"
    ),
    ModelLicenseAttribution(
        modelId = "birefnet-lite",
        name = "BiRefNet-Lite",
        licenseBadge = "MIT",
        files = "birefnet_lite_fp16.onnx",
        copyrightNotice = "Copyright (c) 2024 Zheng Peng et al. (BiRefNet)"
    ),
    ModelLicenseAttribution(
        modelId = "mobilesam",
        name = "MobileSAM",
        licenseBadge = "Apache-2.0",
        files = "mobile_sam_encoder_fp16.onnx, mobile_sam_decoder.onnx",
        copyrightNotice = "Copyright (c) 2023 Chaoning Zhang et al. (MobileSAM) & Meta Platforms, Inc."
    ),
    ModelLicenseAttribution(
        modelId = "migan",
        name = "MI-GAN",
        licenseBadge = "MIT",
        files = "migan_inpaint_512.onnx",
        copyrightNotice = "Copyright (c) 2023-2024 Picsart AI Research (PAIR)"
    ),
    ModelLicenseAttribution(
        modelId = "lama-dilated",
        name = "LaMa-Dilated",
        licenseBadge = "Apache-2.0",
        files = "lama_dilated_512_fp16.onnx",
        copyrightNotice = "Copyright (c) 2022 Roman Suvorov et al. (LaMa / Samsung AI Center)"
    ),
    ModelLicenseAttribution(
        modelId = "span-4x",
        name = "SPAN-4x",
        licenseBadge = "MIT",
        files = "span_4x_fp16.onnx",
        copyrightNotice = "Copyright (c) 2024 Swift Parameter-free Attention Network / Fast 4x Authors"
    ),
    ModelLicenseAttribution(
        modelId = "realesrgan-x4plus",
        name = "Real-ESRGAN-x4plus",
        licenseBadge = "BSD-3-Clause",
        files = "realesrgan_x4plus_fp16.onnx",
        copyrightNotice = "Copyright (c) 2021 Xintao Wang (Real-ESRGAN / Tencent ARC)"
    ),
    ModelLicenseAttribution(
        modelId = "gfpgan-v1.4",
        name = "GFPGAN v1.4",
        licenseBadge = "Apache-2.0",
        files = "gfpgan_v1_4_fp16.onnx",
        copyrightNotice = "Copyright (c) 2021 Xintao Wang, Tencent ARC (GFPGAN)"
    ),
    ModelLicenseAttribution(
        modelId = "ddcolor-tiny",
        name = "DDColor (B&W Photo Colorizer)",
        licenseBadge = "Apache-2.0",
        files = "ddcolor_tiny_fp16.onnx",
        copyrightNotice = "Copyright (c) 2023 Xiaoyang Kang et al. (DDColor / Alibaba DAMO Academy)"
    ),
    ModelLicenseAttribution(
        modelId = "paddleocr-mobile",
        name = "PaddleOCR Mobile",
        licenseBadge = "Apache-2.0",
        files = "paddleocr_det.onnx, paddleocr_rec_en.onnx, paddleocr_rec_en_dict.txt",
        copyrightNotice = "Copyright (c) 2020-2026 PaddlePaddle Authors (PaddleOCR)"
    ),
    ModelLicenseAttribution(
        modelId = "ppocr-v5-latin",
        name = "PP-OCRv5 Multilingual Latin",
        licenseBadge = "Apache-2.0",
        files = "paddleocr_det.onnx, ppocr_v5_rec_latin.onnx, ppocr_v5_latin_dict.txt",
        copyrightNotice = "Copyright (c) 2020-2026 PaddlePaddle Authors (PaddleOCR)",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "ppocr-v5-cjk",
        name = "PP-OCRv5 CJK (Chinese & Japanese)",
        licenseBadge = "Apache-2.0",
        files = "paddleocr_det.onnx, ppocr_v5_rec_cjk.onnx, ppocr_v5_cjk_dict.txt",
        copyrightNotice = "Copyright (c) 2020-2026 PaddlePaddle Authors (PaddleOCR)",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "ppocr-v4-cyrillic",
        name = "PP-OCRv4 Cyrillic",
        licenseBadge = "Apache-2.0",
        files = "paddleocr_det.onnx, ppocr_v4_rec_cyrillic.onnx, ppocr_v4_cyrillic_dict.txt",
        copyrightNotice = "Copyright (c) 2020-2026 PaddlePaddle Authors (PaddleOCR)",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "ppocr-v4-arabic",
        name = "PP-OCRv4 Arabic (RTL)",
        licenseBadge = "Apache-2.0",
        files = "paddleocr_det.onnx, ppocr_v4_rec_arabic.onnx, ppocr_v4_arabic_dict.txt",
        copyrightNotice = "Copyright (c) 2020-2026 PaddlePaddle Authors (PaddleOCR)",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "ppocr-v4-devanagari",
        name = "PP-OCRv4 Devanagari",
        licenseBadge = "Apache-2.0",
        files = "paddleocr_det.onnx, ppocr_v4_rec_devanagari.onnx, ppocr_v4_devanagari_dict.txt",
        copyrightNotice = "Copyright (c) 2020-2026 PaddlePaddle Authors (PaddleOCR)",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "ppocr-v4-korean",
        name = "PP-OCRv4 Korean",
        licenseBadge = "Apache-2.0",
        files = "paddleocr_det.onnx, ppocr_v4_rec_korean.onnx, ppocr_v4_korean_dict.txt",
        copyrightNotice = "Copyright (c) 2020-2026 PaddlePaddle Authors (PaddleOCR)",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "slanet-table-ocr",
        name = "PP-Structure SLANet Table OCR",
        licenseBadge = "Apache-2.0",
        files = "slanet_table_structure.onnx, slanet_table_dict.txt",
        copyrightNotice = "Copyright (c) 2020-2026 PaddlePaddle Authors (PP-Structure SLANet)",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "clip-vit-b32",
        name = "OpenAI CLIP ViT-B/32",
        licenseBadge = "MIT",
        files = "clip_vit_b32_vision_fp16.onnx, clip_vit_b32_tag_embeddings.bin, clip_vit_b32_tags.txt",
        copyrightNotice = "Copyright (c) 2021 OpenAI (CLIP)"
    ),
    ModelLicenseAttribution(
        modelId = "wd-vit-tagger-v3",
        name = "WD-ViT-Tagger-v3",
        licenseBadge = "Apache-2.0",
        files = "wd_vit_tagger_v3_fp16.onnx, wd_vit_tagger_v3_selected_tags.csv",
        copyrightNotice = "Copyright (c) 2024 SmilingWolf (WD Tagger v3)"
    ),
    ModelLicenseAttribution(
        modelId = "moonshine-base",
        name = "Moonshine-Base (Fast English ASR)",
        licenseBadge = "MIT",
        files = "moonshine_base_encoder_quant.onnx, moonshine_base_decoder_merged_quant.onnx, moonshine_base_tokenizer.json",
        copyrightNotice = "Copyright (c) 2024 Useful Sensors, Inc. (Moonshine ASR)"
    ),
    ModelLicenseAttribution(
        modelId = "whisper-small",
        name = "Whisper-Small (Multilingual Subtitles & Lyrics)",
        licenseBadge = "MIT",
        files = "whisper_small_encoder_quant.onnx, whisper_small_decoder_merged_quant.onnx, whisper_small_tokenizer.json",
        copyrightNotice = "Copyright (c) 2022 OpenAI (Whisper)"
    ),
    ModelLicenseAttribution(
        modelId = "uvr-mdx-vocals",
        name = "UVR MDX-Net (2-Stem Karaoke & Dialogue)",
        licenseBadge = "MIT",
        files = "uvr_mdx_net_fp16.onnx",
        copyrightNotice = "Copyright (c) Anjok07 & aufr33 (Ultimate Vocal Remover MDX-Net)"
    ),
    ModelLicenseAttribution(
        modelId = "htdemucs-v4-4stem",
        name = "HTDemucs v4 (Full 4-Stem Separator)",
        licenseBadge = "MIT",
        files = "htdemucs_v4_4stem_fp16.onnx",
        copyrightNotice = "Copyright (c) Meta Platforms, Inc. (Demucs) & StemSplit ONNX Export"
    ),
    ModelLicenseAttribution(
        modelId = "kokoro-82m-v1",
        name = "Kokoro-82M v1.0 Neural TTS",
        licenseBadge = "Apache-2.0",
        files = "kokoro_82m_v1_q8.onnx, kokoro_82m_v1_tokenizer.json, kokoro_v1_voices_6pack.bin, kokoro_v1_voices.txt",
        copyrightNotice = "Copyright (c) 2025 hexgrad & ONNX Community",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "piper-en-us-lessac",
        name = "Piper TTS (Lessac Medium)",
        licenseBadge = "MIT",
        files = "piper_en_US_lessac_medium.onnx, piper_en_US_lessac_medium.onnx.json",
        copyrightNotice = "Copyright (c) 2023 Michael Hansen / Rhasspy",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "realesrgan-anime-6b",
        name = "Real-ESRGAN x4plus Anime & Line-Art 6B",
        licenseBadge = "BSD-3-Clause",
        files = "realesrgan_anime_6b.onnx",
        copyrightNotice = "Copyright (c) 2021 Xintao Wang (Real-ESRGAN)",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "modnet-portrait-matting",
        name = "MODNet Portrait Hair & Alpha Matting (FP16)",
        licenseBadge = "Apache-2.0",
        files = "modnet_portrait_matting_fp16.onnx",
        copyrightNotice = "Copyright (c) 2022 Zhanghan Ke et al. (MODNet)",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "depth-anything-v2-small",
        name = "Depth Anything V2 Small (INT8)",
        licenseBadge = "Apache-2.0",
        files = "depth_anything_v2_small_int8.onnx",
        copyrightNotice = "Copyright (c) 2024 Lihe Yang et al.",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "yunet-face-landmarks",
        name = "YuNet Face & 5-Point Landmarks",
        licenseBadge = "MIT",
        files = "face_detection_yunet.onnx",
        copyrightNotice = "Copyright (c) Shiqi Yu & OpenCV Zoo",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "clip-vit-b32-text",
        name = "OpenAI CLIP ViT-B/32 Text Encoder (Semantic Search)",
        licenseBadge = "MIT",
        files = "clip_vit_b32_text_quant.onnx, clip_vit_b32_tokenizer.json",
        copyrightNotice = "Copyright (c) 2021 OpenAI & Xenova",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "silero-vad-v6",
        name = "Silero VAD v6.2 (16 kHz Speech Detector)",
        licenseBadge = "MIT",
        files = "silero_vad_v6.onnx",
        copyrightNotice = "Copyright (c) 2020-2026 Silero Team",
        releaseTag = "models-v2"
    ),
    ModelLicenseAttribution(
        modelId = "gtcrn-speech-denoiser",
        name = "GTCRN Ultra-Light Speech Denoiser (16 kHz)",
        licenseBadge = "MIT",
        files = "gtcrn_speech_denoiser.onnx",
        copyrightNotice = "Copyright (c) 2024 Xiaobin Rong (GTCRN)",
        releaseTag = "models-v2"
    )
)
