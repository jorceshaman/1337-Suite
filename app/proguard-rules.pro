# R8 Full-Mode & ProGuard Rules for 1337 Media and File Suite (com.danielsapps.suite1337)
# Keep app/proguard-rules.pro and app/src/main/keepRules/rules.keep synchronized.

# 1. General attributes, stack traces, annotations, and JNI native methods
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,RuntimeVisibleTypeAnnotations
-keepclasseswithmembers,includedescriptorclasses class * {
    native <methods>;
}

# 2. Full-GPL FFmpegKit & SmartException (JNI native callbacks + exception stack metadata)
-keep class com.arthenica.ffmpegkit.** { *; }
-dontwarn com.arthenica.ffmpegkit.**
-keep class com.arthenica.smartexception.** { *; }
-dontwarn com.arthenica.smartexception.**

# 3. LibVLC (VideoLAN root BuildConfig + native JNI bindings & FactoryManager reflection)
-keep class org.videolan.libvlc.** { *; }
-dontwarn org.videolan.**

# 4. Coil 3 ServiceLoader decoder/fetcher discovery
-keep class * implements coil3.util.DecoderServiceLoaderTarget { public <init>(); }
-keep class * implements coil3.util.FetcherServiceLoaderTarget { public <init>(); }
-keep class * implements coil3.decode.Decoder$Factory { public <init>(); *; }

# 5. Wide-format open-source image decoders (ImageToolboxLibs, JXL Coder, TIFF Factory; native methods kept by #1)
-keep class com.t8rin.** { <init>(...); }
-dontwarn com.t8rin.**
-keep class ru.tech.imageresizershrinker.** { <init>(...); }
-dontwarn ru.tech.imageresizershrinker.**
-keep class com.awxkee.jxlcoder.** { <init>(...); *; }
-dontwarn com.awxkee.jxlcoder.**
-keep class org.beyka.tiffbitmapfactory.** { <init>(...); *; }
-dontwarn org.beyka.tiffbitmapfactory.**

# 6. ZXing Core (offline QR code generation & scanning)
-dontwarn com.google.zxing.**

# 7. Microsoft ONNX Runtime (JNI bindings & EP reflection; telemetry stripped)
-keep class ai.onnxruntime.* { *; }
-keep class ai.onnxruntime.platform.** { *; }
-keep class ai.onnxruntime.providers.** { *; }
-dontwarn ai.onnxruntime.telemetry.**
-dontwarn ai.onnxruntime.TelemetryInitializer

# 8. Archive engines (7-Zip-JBinding, libarchive, Apache Commons Compress, XZ, Zstd-JNI, Zip4j) & Charset Detector
-keep class net.sf.sevenzipjbinding.** { *; }
-dontwarn net.sf.sevenzipjbinding.**
-keep class me.zhanghai.android.libarchive.** { *; }
-dontwarn me.zhanghai.android.libarchive.**
-keep class org.apache.commons.compress.** { <init>(...); *; }
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-keep class com.github.luben.zstd.** { *; }
-dontwarn com.github.luben.**
-keep class net.lingala.zip4j.** { <init>(...); *; }
-dontwarn net.lingala.zip4j.**
-dontwarn org.mozilla.universalchardet.**
-dontwarn java.beans.**
-dontwarn org.brotli.dec.**
-dontwarn org.slf4j.**

# 8b. PdfiumAndroid & PDFBox-Android
-keep class io.legere.pdfiumandroid.** { *; }
-dontwarn io.legere.pdfiumandroid.**
-keep class com.tom_roush.** { <init>(...); *; }
-dontwarn com.tom_roush.**

# 9. Shizuku AIDL Binder IPC & Privileged UserService (explicit R8 full-mode constructors)
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-keep class moe.shizuku.** { *; }
-dontwarn moe.shizuku.**
-keep class rikka.sui.** { *; }
-dontwarn rikka.sui.**
-keep class com.danielsapps.suite1337.core.explorer.privileged.IShizukuFileService { *; }
-keep class com.danielsapps.suite1337.core.explorer.privileged.IShizukuFileService$** { *; }
-keep class com.danielsapps.suite1337.core.explorer.privileged.ShizukuFileUserService {
    public <init>();
    public <init>(android.content.Context);
    *;
}

# 10. BouncyCastle 1.87 JCA Provider, Hybrid PQ (ML-KEM-768, sntrup761, X25519), Argon2id & X.509/PKCS
-keep class org.bouncycastle.** { *; }
-keep interface org.bouncycastle.** { *; }
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }
-keep class org.bouncycastle.jce.provider.** { <init>(...); *; }
-keep class org.bouncycastle.jcajce.provider.** { <init>(...); *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.MLKEM* { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.mlkem.** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.edec.** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.ec.** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.ARGON2* { *; }
-keep class org.bouncycastle.pqc.jcajce.provider.BouncyCastlePQCProvider { *; }
-keep class org.bouncycastle.pqc.jcajce.provider.** { *; }
-keepnames class org.bouncycastle.asn1.**
-keep class org.bouncycastle.cert.** { <init>(...); *; }
-keep class org.bouncycastle.operator.** { <init>(...); *; }
-keepnames class org.bouncycastle.crypto.**
-keep class org.bouncycastle.crypto.kems.** { *; }
-keep class org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator { *; }
-keep class org.bouncycastle.crypto.generators.Argon2BytesGenerator* { *; }
-keep class org.bouncycastle.crypto.generators.X25519KeyPairGenerator { *; }
-keep class org.bouncycastle.crypto.agreement.X25519Agreement { *; }
-keep class org.bouncycastle.crypto.SecretWithEncapsulation { *; }
-keep class org.bouncycastle.crypto.params.MLKEM* { *; }
-keep class org.bouncycastle.crypto.params.Argon2Parameters* { *; }
-keep class org.bouncycastle.crypto.params.X25519* { *; }
-keep class org.bouncycastle.crypto.generators.SCrypt { <init>(...); *; }
-keep class org.bouncycastle.crypto.engines.AESWrapEngine { <init>(...); *; }
-keep class org.bouncycastle.crypto.engines.AESEngine { <init>(...); *; }
-keep class org.bouncycastle.crypto.macs.CMac { <init>(...); *; }
-keep class org.bouncycastle.pqc.crypto.ntruprime.** { *; }
-keep class org.bouncycastle.pkcs.** { <init>(...); *; }
-keep class org.bouncycastle.openssl.** { <init>(...); *; }
-dontwarn org.bouncycastle.**

# 11. Network Storage Protocols (SMBJ, Rapid7 DCERPC, MBassador, SSHJ 0.50.0, Apache Commons Net)
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class com.hierynomus.** { *; }
-dontwarn com.hierynomus.**
-keep class com.rapid7.** { *; }
-dontwarn com.rapid7.**
-keep class net.engio.mbassy.** { *; }
-keepclassmembers class * {
    @net.engio.mbassy.listener.Handler <methods>;
}
-keepclassmembers enum * implements com.hierynomus.protocol.commons.EnumWithValue {
    *;
}
-dontwarn net.engio.mbassy.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.security.auth.**
-dontwarn javax.naming.**

-keep class net.schmizz.sshj.** { *; }
-keep class com.hierynomus.sshj.** { *; }
-keep class com.hierynomus.asn1.** { *; }
-dontwarn net.schmizz.sshj.**
-dontwarn com.hierynomus.sshj.**
-dontwarn com.sun.jna.**
-dontwarn org.newsclub.net.**
-dontwarn javax.crypto.**

-keep class org.apache.commons.net.ftp.parser.** { public <init>(); *; }
-keep class org.apache.commons.net.** { <init>(...); *; }
-dontwarn org.apache.commons.net.**

# 12. Room Database, WorkManager Workers & Kotlinx Serialization / Navigation
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }
-keep class * extends androidx.room.RoomDatabase { <init>(); *; }
-keepclassmembers class * extends androidx.room.RoomDatabase {
    public <init>();
}
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep @kotlinx.serialization.Serializable class * { *; }
-keepclassmembers class * {
    @kotlinx.serialization.Serializer *;
    public static ** serializer(...);
}
-keepclassmembers class **$$serializer {
    static ** INSTANCE;
}
-keep,includedescriptorclasses class * implements kotlinx.serialization.KSerializer { *; }
-dontwarn kotlinx.serialization.**

# 13. Square OkHttp 5.x (HTTPS ONNX model pack downloader with 302 redirect handling)
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# 14. Jetpack Glance Widgets, MediaLibraryService, SuiteDocumentsProvider & Quick Settings TileServices
-keep class * extends androidx.glance.appwidget.GlanceAppWidget { public <init>(); *; }
-keep class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver { public <init>(); *; }
-keep class * implements androidx.glance.appwidget.action.ActionCallback { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.player.BackgroundAudioPlaybackService { public <init>(); *; }
-keep class * extends androidx.media3.session.MediaLibraryService { public <init>(); *; }
-keep class androidx.media3.session.MediaButtonReceiver { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.music.auto.AutoArtworkContentProvider { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.explorer.provider.SuiteDocumentsProvider { public <init>(); *; }
-keep class * extends android.service.quicksettings.TileService { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.media.booster.VolumeBoosterService { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.media.booster.VolumeBoosterTileService { public <init>(); *; }
-keep class com.danielsapps.suite1337.ui.music.booster.MediaLevelerTileService { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.automation.ExternalAutomationReceiver { public <init>(); *; }

# 15. Protocol DTOs, Cryptomator Vault Models & Audio Taggers
-keep class com.danielsapps.suite1337.core.remote.navidrome.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.remote.nextcloud.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.remote.jellyfin.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.remote.audiobookshelf.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.remote.localsend.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.remote.documents.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.music.stats.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.ai.remote.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.explorer.crypto.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.music.tags.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.music.library.** { <init>(...); *; }

# 16. Native LibRaw 0.21.4, libopenmpt/TinySoundFont/libgme Synth, Media3 RTSP & MapLibre Native Android
-keep class com.danielsapps.suite1337.core.studio.raw.LibRawNativeBridge { *; }
-keep class com.danielsapps.suite1337.core.studio.raw.LibRawNativeBridge$** { *; }
-keep class com.danielsapps.suite1337.core.music.synth.SuiteSynthNativeBridge { *; }
-keep class com.danielsapps.suite1337.core.music.synth.SuiteSynthNativeBridge$** { *; }
-keep class androidx.media3.exoplayer.rtsp.RtspMediaSource$Factory { *; }
-dontwarn androidx.media3.exoplayer.rtsp.**
-keep class org.maplibre.android.** { *; }
-keep class org.maplibre.geojson.** { *; }
-dontwarn org.maplibre.**
-dontwarn com.jakewharton.timber.**

# 17. Jetpack Media3 Cast, Lazy SuiteCastOptionsProvider & Radio Alarm/Schedule Components
-keep class com.danielsapps.suite1337.core.cast.SuiteCastOptionsProvider {
    public <init>();
    *;
}
-keep class * implements com.google.android.gms.cast.framework.OptionsProvider {
    public <init>();
    *;
}
-keep class com.danielsapps.suite1337.core.radio.** { <init>(...); *; }
-dontwarn com.google.android.gms.cast.**
-dontwarn com.google.android.gms.common.**
-dontwarn com.google.android.gms.tasks.**
-dontwarn androidx.mediarouter.**

# 18. Smart Open With Translucent Activity, Aliases & Models
-keep class com.danielsapps.suite1337.ui.system.openwith.SmartOpenWithActivity { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.system.openwith.** { <init>(...); *; }

# 19. KeePass .kdbx Vault, Opt-In AutofillService & .1337enc Post-Quantum File Crypto
-keep class com.danielsapps.suite1337.core.security.keepass.autofill.SuiteKeePassAutofillService { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.security.keepass.autofill.KeePassAutofillAuthActivity { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.security.keepass.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.security.filecrypto.** { <init>(...); *; }

# 20. Notepad++ Text & Code Editor Workspace, Hot Exit & Saved Macro Models
-keep @com.danielsapps.suite1337.core.explorer.texteditor.Serializable class * { *; }
-keep class com.danielsapps.suite1337.core.explorer.texteditor.** { <init>(...); *; }

# 21. Milestone v1.2.0 Telephony ROLE_SMS, App Manager, Permission Pilot, System Maid,
#     VT100 SSH/Macros, Mutual-TLS P2P Sync, LAN Web-Drop, Visual Diff & Watch-Folders
-keep class com.danielsapps.suite1337.core.backup.telephony.role.TemporarySmsRoleActivity { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.backup.telephony.role.SmsDeliverReceiver { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.backup.telephony.role.WapPushMmsReceiver { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.backup.telephony.role.HeadlessSmsSendService { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.system.appbackup.PackageUpdateEventReceiver { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.explorer.apk.SelfUpdateReplacedReceiver { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.explorer.apk.ApkInstallStatusReceiver { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.explorer.FileTransferCancelReceiver { public <init>(); *; }
-keep class com.danielsapps.suite1337.core.backup.telephony.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.system.appmanager.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.system.appbackup.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.system.permissions.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.system.maid.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.remote.ssh.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.sync.p2p.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.explorer.host.webdrop.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.explorer.diff.** { <init>(...); *; }
-keep class com.danielsapps.suite1337.core.explorer.watch.** { <init>(...); *; }
