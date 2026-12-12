import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Properties
import java.util.zip.ZipFile
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

val keystorePropertiesCandidates = listOf(
    rootProject.file("keystore.properties"),
    File(System.getProperty("user.home"), ".android/1337suite-signing/keystore.properties")
)
val keystoreProperties = Properties()
val releaseStoreFile: File? = keystorePropertiesCandidates.firstNotNullOfOrNull { candidate ->
    if (!candidate.isFile) return@firstNotNullOfOrNull null
    val loaded = Properties().apply { candidate.inputStream().use { load(it) } }
    val rawPath = loaded.getProperty("storeFile")?.trim()?.takeIf { it.isNotEmpty() }
        ?: return@firstNotNullOfOrNull null
    val resolvedStore = File(rawPath).let { f ->
        if (f.isAbsolute) f else candidate.parentFile.resolve(rawPath)
    }
    val hasAllFields = resolvedStore.isFile &&
        !loaded.getProperty("storePassword").isNullOrBlank() &&
        !loaded.getProperty("keyAlias").isNullOrBlank() &&
        !loaded.getProperty("keyPassword").isNullOrBlank()
    if (hasAllFields) {
        keystoreProperties.putAll(loaded)
        resolvedStore
    } else {
        null
    }
}
val hasValidReleaseSigning = releaseStoreFile != null
val isBundleTask = gradle.startParameter.taskNames.any { it.contains("bundle", ignoreCase = true) }

/** Wall-clock source evaluated on every invocation so release builds never reuse a cached stamp. */
abstract class ReleaseBuildEpochMsValueSource : org.gradle.api.provider.ValueSource<Long, org.gradle.api.provider.ValueSourceParameters.None> {
    override fun obtain(): Long = System.currentTimeMillis()
}

// Debug / unit-test / lint passes keep the fixed `versionCode = 1` (incremental + configuration-cache friendly).
// Only invocations that explicitly request a release task consult the minute-level clock.
val isReleaseBuildRequested = gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }
val releaseBuildEpochMs: Long =
    if (isReleaseBuildRequested) providers.of(ReleaseBuildEpochMsValueSource::class) {}.get() else 0L
// Monotonic minute counter (~29,975,xxx in Dec 2026): always > 1 and far below Int.MAX_VALUE.
val releaseVersionCode: Int = (releaseBuildEpochMs / 60_000L).toInt()
val utcBuildStamp: String = if (isReleaseBuildRequested) {
    DateTimeFormatter.ofPattern("yyyy.MM.dd-HHmm")
        .withZone(ZoneOffset.UTC)
        .format(Instant.ofEpochMilli(releaseBuildEpochMs))
} else {
    DateTimeFormatter.ofPattern("yyyy.MM.dd-0000")
        .withZone(ZoneOffset.UTC)
        .format(LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant())
}

android {
    namespace = "com.danielsapps.suite1337"
    ndkVersion = "28.2.13676358"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.danielsapps.suite1337"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("String", "BUILD_STAMP_UTC", "\"${utcBuildStamp}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20", "-fexceptions", "-frtti", "-O2")
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    if (hasValidReleaseSigning) {
        signingConfigs.maybeCreate("release").apply {
            storeFile = releaseStoreFile
            storePassword = keystoreProperties.getProperty("storePassword")
            keyAlias = keystoreProperties.getProperty("keyAlias")
            keyPassword = keystoreProperties.getProperty("keyPassword")
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        named("debug") {
            isPseudoLocalesEnabled = true
        }
        named("release") {
            if (hasValidReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            optimization {
                enable = true
                keepRules {
                    includeDefault = false
                    ignoreFrom("com.microsoft.onnxruntime:onnxruntime-android")
                }
            }
        }
    }
    if (isBundleTask) {
        defaultConfig {
            ndk {
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
    }
    splits {
        abi {
            isEnable = !isBundleTask
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }
    bundle {
        abi {
            enableSplit = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
    androidResources {
        noCompress += setOf("onnx", "bin", "sf2", "sf3", "pmtiles")
    }
    packaging {
        jniLibs {
            useLegacyPackaging = false
            pickFirsts += setOf(
                "lib/**/libc++_shared.so"
            )
        }
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/LICENSE.md",
                "META-INF/LICENSE-notice.md",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/NOTICE.md",
                "META-INF/INDEX.LIST",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/versions/*/OSGI-INF/MANIFEST.MF",
                "META-INF/*.SF",
                "META-INF/*.DSA",
                "META-INF/*.RSA"
            )
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

// Unit tests are JUnit 4 (no Jupiter), so concurrency comes from forked JVM workers rather than
// `junit.jupiter.execution.parallel.*`. Test classes use per-test temp dirs and port-0 sockets and
// never touch Dispatchers.setMain, so they are safe to run in parallel forks. Sized for an 8-core
// / 16-thread workstation (Ryzen 7 9800X3D): one fork per physical core, bounded heap per fork.
tasks.withType<Test>().configureEach {
    // Override with -PtestForks=N (e.g. 1 to benchmark serial execution).
    maxParallelForks = providers.gradleProperty("testForks").orNull?.toIntOrNull()?.coerceAtLeast(1)
        ?: (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(4)
    maxHeapSize = "1536m"
    jvmArgs("-XX:+UseSerialGC", "--enable-native-access=ALL-UNNAMED")
    systemProperty("file.encoding", "UTF-8")
    systemProperty("kotlinx.coroutines.debug", "off")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

androidComponents {
    beforeVariants(selector().withBuildType("release")) { variantBuilder ->
        variantBuilder.hostTests[com.android.build.api.variant.HostTestBuilder.UNIT_TEST_TYPE]?.enable = true
    }
    // Release outputs get a monotonic versionCode so Android always treats a freshly built APK
    // as an upgrade, while versionName stays clean SemVer ("1.0.0") for Obtainium tag matching.
    onVariants(selector().withBuildType("release")) { variant ->
        if (isReleaseBuildRequested) {
            variant.outputs.forEach { output ->
                output.versionCode.set(releaseVersionCode)
            }
        }
    }
}

configurations.configureEach {
    exclude(group = "org.bouncycastle", module = "bcprov-jdk15")
    exclude(group = "org.bouncycastle", module = "bcprov-jdk15on")
    exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
    exclude(group = "org.bouncycastle", module = "bcprov-ext-jdk15on")
    exclude(group = "org.bouncycastle", module = "bcprov-ext-jdk15to18")
    exclude(group = "org.bouncycastle", module = "bcpkix-jdk15on")
    exclude(group = "org.bouncycastle", module = "bcpkix-jdk15to18")
    exclude(group = "org.bouncycastle", module = "bcutil-jdk15on")
    exclude(group = "org.bouncycastle", module = "bcutil-jdk15to18")
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.documentfile)

    // Jetpack Media3
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.exoplayer.rtsp)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.ui.compose)
    implementation(libs.androidx.media3.muxer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.cast)

    // Play-Services-free MapLibre Native Android offline vector maps
    implementation(libs.maplibre.android.sdk)

    // Jetpack Glance Material 3 home-screen widgets
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)

    // Offline Coil 3 & wide-format image decoders (JXL, TIFF, RAW/DNG, PSD, QOI)
    implementation(libs.coil.compose)
    implementation(libs.coil.svg)
    implementation(libs.coil.gif)
    implementation(libs.coil.video)
    implementation(libs.toolbox.tiff.coder)
    implementation(libs.toolbox.psd)
    implementation(libs.toolbox.qoi.coder)
    implementation(libs.jxl.coder.coil)
    implementation(libs.toolbox.raw.coder) {
        exclude(group = "io.github.awxkee", module = "jxl-coder-libjxl")
    }
    implementation(libs.androidx.heifwriter)
    implementation(libs.zxing.core)

    // Offline background processing & local storage
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Full-GPL FFmpegKit & LibVLC universal fallback player (GPLv3)
    implementation(libs.ffmpeg.kit.full.gpl)
    implementation(libs.smart.exception.java)
    implementation(libs.libvlc.all)

    // On-device ONNX Runtime AI inference (MIT) & HTTPS model pack downloader
    implementation(libs.onnxruntime.android)
    implementation(libs.squareup.okhttp)

    // Offline archive engines & text charset detection
    implementation(libs.commons.compress)
    implementation(libs.zip4j)
    implementation(libs.tukaani.xz)
    implementation(libs.sevenzip.jbinding.android)
    implementation(libs.libarchive.android)
    implementation(libs.juniversalchardet)
    implementation("com.github.luben:zstd-jni:${libs.versions.zstdJni.get()}@aar")

    // Pro PDF engines (16 KB aligned PdfiumAndroidKt + lazy PDFBox-Android)
    implementation(libs.pdfium.android)
    implementation(libs.pdfbox.android) {
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15on")
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
        exclude(group = "org.bouncycastle", module = "bcpkix-jdk15on")
        exclude(group = "org.bouncycastle", module = "bcpkix-jdk15to18")
        exclude(group = "org.bouncycastle", module = "bcutil-jdk15on")
        exclude(group = "org.bouncycastle", module = "bcutil-jdk15to18")
    }

    // Opt-in Shizuku Binder IPC & Self-Signed X.509 FTPS TLS Certificate Generation
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.bouncycastle.prov)
    implementation(libs.bouncycastle.pkix)

    // Network Storage Protocols (SMB2/SMB3, SFTP, FTP/FTPS)
    implementation(libs.hierynomus.smbj) {
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15on")
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
        exclude(group = "org.bouncycastle", module = "bcpkix-jdk15on")
        exclude(group = "org.bouncycastle", module = "bcpkix-jdk15to18")
        exclude(group = "org.bouncycastle", module = "bcutil-jdk15on")
        exclude(group = "org.bouncycastle", module = "bcutil-jdk15to18")
    }
    implementation(libs.hierynomus.sshj) {
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15on")
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
        exclude(group = "org.bouncycastle", module = "bcpkix-jdk15on")
        exclude(group = "org.bouncycastle", module = "bcpkix-jdk15to18")
        exclude(group = "org.bouncycastle", module = "bcutil-jdk15on")
        exclude(group = "org.bouncycastle", module = "bcutil-jdk15to18")
    }
    implementation(libs.commons.net)

    testImplementation(libs.junit)
    testImplementation(libs.zstd.jni)
    testImplementation(libs.sevenzip.jbinding.host)
    testImplementation(libs.sshd.core)
    testImplementation(libs.sshd.sftp)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

val releaseStagingDirs: List<String> = listOfNotNull(
    keystoreProperties.getProperty("releaseOutputDir")?.trim()?.takeIf { it.isNotEmpty() },
    keystoreProperties.getProperty("releaseOutputFallbackDir")?.trim()?.takeIf { it.isNotEmpty() }
).distinct()

val stageReleaseApk = tasks.register("stageReleaseApk") {
    group = "distribution"
    description = "Copies the signed release APK to the configured external release directory."
    val candidateDirs = ArrayList(releaseStagingDirs)
    val releaseApkDir = layout.buildDirectory.dir("outputs/apk/release")
    val signingConfigured = hasValidReleaseSigning
    outputs.upToDateWhen { false }

    doLast {
        if (candidateDirs.isEmpty()) {
            logger.info("stageReleaseApk: no releaseOutputDir configured; skipping APK staging.")
            return@doLast
        }
        if (!signingConfigured) {
            logger.warn("stageReleaseApk: release signing is not configured; skipping APK staging.")
            return@doLast
        }

        val apkDirFile = releaseApkDir.get().asFile
        val preferredApk = File(apkDirFile, "app-arm64-v8a-release.apk")
        val sourceApk = when {
            preferredApk.isFile -> preferredApk
            apkDirFile.isDirectory -> apkDirFile.listFiles()
                ?.filter { file ->
                    file.isFile &&
                        file.name.endsWith("-release.apk", ignoreCase = true) &&
                        !file.name.contains("unsigned", ignoreCase = true)
                }
                ?.sortedWith(
                    compareByDescending<File> { it.name.contains("arm64", ignoreCase = true) }
                        .thenBy { it.name }
                )
                ?.firstOrNull()
            else -> null
        }

        if (sourceApk == null) {
            logger.warn("stageReleaseApk: no signed *-release.apk found in ${apkDirFile.absolutePath}; skipping.")
            return@doLast
        }

        val skippedReasons = mutableListOf<String>()
        var stagedPath: java.nio.file.Path? = null
        var stagedBytes = 0L

        for (rawDir in candidateDirs) {
            val targetDir = try {
                File(rawDir).toPath()
            } catch (e: Exception) {
                skippedReasons += "$rawDir (invalid path: ${e.message})"
                continue
            }
            val rootPath = targetDir.root
            if (rootPath == null || !Files.isDirectory(rootPath)) {
                skippedReasons += "$rawDir (root '${rootPath ?: rawDir}' unreachable)"
                continue
            }
            try {
                Files.createDirectories(targetDir)
                val targetApk = targetDir.resolve("1337Suite-arm64-release.apk")
                Files.copy(sourceApk.toPath(), targetApk, StandardCopyOption.REPLACE_EXISTING)
                stagedBytes = Files.size(targetApk)
                stagedPath = targetApk
                break
            } catch (e: Exception) {
                skippedReasons += "$rawDir (${e.javaClass.simpleName}: ${e.message})"
            }
        }

        if (stagedPath != null) {
            val sizeMb = String.format(Locale.US, "%.2f", stagedBytes / (1024.0 * 1024.0))
            logger.quiet("Staged signed release APK to $stagedPath ($stagedBytes bytes / $sizeMb MiB)")
        } else {
            logger.warn(
                "stageReleaseApk: no configured release output directory is reachable; skipping APK staging (${
                    skippedReasons.joinToString("; ")
                })."
            )
        }
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    outputs.upToDateWhen { false }
    doLast {}
    finalizedBy(stageReleaseApk)
}

@DisableCachingByDefault(because = "Manages incremental Python translation queue across res/values-* directories")
abstract class TranslatePendingStringsTask : DefaultTask() {
    @get:Inject
    abstract val execOperations: ExecOperations

    @get:Internal
    abstract val resDir: DirectoryProperty

    @get:Internal
    abstract val lockFile: RegularFileProperty

    @get:Internal
    abstract val pendingFile: RegularFileProperty

    @get:Internal
    abstract val scriptFile: RegularFileProperty

    @get:Input
    abstract val strictMode: Property<Boolean>

    @get:Input
    abstract val pythonExecutable: Property<String>

    @TaskAction
    fun runQueue() {
        val resDirFile = resDir.get().asFile
        val valuesDir = File(resDirFile, "values")
        val lock = lockFile.get().asFile
        val pending = pendingFile.get().asFile

        if (isQueueCleanFastPath(resDirFile, valuesDir, lock, pending)) {
            logger.info("translatePendingStrings: queue empty and all 60 locale folders present; fast-exit.")
            return
        }

        val modeArg = if (strictMode.get()) "strict" else "debug"
        execOperations.exec {
            commandLine(
                pythonExecutable.get(),
                scriptFile.get().asFile.absolutePath,
                "--mode",
                modeArg
            )
        }
    }

    private fun isQueueCleanFastPath(
        resDirFile: File,
        valuesDir: File,
        lock: File,
        pending: File
    ): Boolean {
        if (!pending.isFile || !valuesDir.isDirectory) return false

        val xmlFiles = valuesDir.listFiles { file ->
            file.isFile && file.name.startsWith("strings") && file.name.endsWith(".xml")
        }?.sortedBy { it.name }.orEmpty()
        if (xmlFiles.isEmpty()) return false

        for (folder in REQUIRED_LOCALE_FOLDERS) {
            if (!File(resDirFile, folder).isDirectory) return false
        }

        val pendingText = pending.readText(Charsets.UTF_8).trim()
        if (pendingText == "{}") {
            if (!lock.isFile) return false
            return hashesMatchBlock(lock.readText(Charsets.UTF_8), "source_files_sha256", xmlFiles)
        }

        if (!strictMode.get()) {
            return hashesMatchBlock(pendingText, "debug_fallback_synced_sha256", xmlFiles)
        }
        return false
    }

    private fun hashesMatchBlock(jsonText: String, key: String, xmlFiles: List<File>): Boolean {
        val expectedBlock = Regex("\"$key\"\\s*:\\s*\\{([^}]*)\\}").find(jsonText)
            ?: return false
        val pairRegex = Regex("\"([^\"]+)\"\\s*:\\s*\"([0-9a-f]{64})\"")
        val lockedHashes = pairRegex.findAll(expectedBlock.groupValues[1])
            .associate { it.groupValues[1] to it.groupValues[2] }
        if (lockedHashes.size != xmlFiles.size) return false

        for (file in xmlFiles) {
            val expectedHash = lockedHashes[file.name] ?: return false
            if (sha256Hex(file) != expectedHash) return false
        }
        return true
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private val REQUIRED_LOCALE_FOLDERS = listOf(
            "values-af", "values-ar", "values-be", "values-bg", "values-bn",
            "values-ca", "values-cs", "values-cy", "values-da", "values-de",
            "values-el", "values-eo", "values-es", "values-et", "values-fa",
            "values-fi", "values-fr", "values-ga", "values-gl", "values-gu",
            "values-hi", "values-hr", "values-ht", "values-hu", "values-in",
            "values-is", "values-it", "values-iw", "values-ja", "values-ka",
            "values-kn", "values-ko", "values-lt", "values-lv", "values-mk",
            "values-mr", "values-ms", "values-mt", "values-nb", "values-nl",
            "values-pl", "values-pt", "values-ro", "values-ru", "values-sk",
            "values-sl", "values-sq", "values-sv", "values-sw", "values-ta",
            "values-te", "values-th", "values-tl", "values-b+fil", "values-tr",
            "values-uk", "values-ur", "values-vi", "values-zh-rCN", "values-zh-rTW"
        )
    }
}

val requestedTaskNamesLower = gradle.startParameter.taskNames.map { it.lowercase(Locale.ROOT) }
val strictI18nMode = providers.gradleProperty("i18nStrict").orNull == "true" ||
    requestedTaskNamesLower.any {
        it.contains("release") || it.contains("lint") || it.contains("bundle")
    }

val translatePendingStrings = tasks.register<TranslatePendingStringsTask>("translatePendingStrings") {
    group = "localization"
    description = "Drains tools/i18n/pending_translations.json across all 59 ML Kit languages (60 res/values-* folders)."
    resDir.set(layout.projectDirectory.dir("src/main/res"))
    lockFile.set(rootProject.layout.projectDirectory.file("tools/i18n/master_strings_lock.json"))
    pendingFile.set(rootProject.layout.projectDirectory.file("tools/i18n/pending_translations.json"))
    scriptFile.set(rootProject.layout.projectDirectory.file("tools/i18n/translate_pending.py"))
    strictMode.set(strictI18nMode)
    pythonExecutable.set(providers.gradleProperty("i18nPython").orElse("python"))
    outputs.upToDateWhen { false }
}

tasks.matching {
    it.name in setOf("mergeDebugResources", "mergeReleaseResources", "lintDebug")
}.configureEach {
    dependsOn(translatePendingStrings)
}

tasks.matching {
    it.name in setOf(
        "parseDebugLocalResources",
        "parseReleaseLocalResources",
        "packageDebugResources",
        "packageReleaseResources",
        "mapDebugSourceSetPaths",
        "mapReleaseSourceSetPaths",
        "lintAnalyzeDebug",
        "lintVitalAnalyzeRelease"
    )
}.configureEach {
    mustRunAfter(translatePendingStrings)
}

@DisableCachingByDefault(because = "Unpacks tiny PDFBox font metrics for host JVM unit tests")
abstract class ExtractPdfBoxTestResourcesTask : DefaultTask() {
    @get:org.gradle.api.tasks.InputFiles
    abstract val aarFiles: org.gradle.api.file.ConfigurableFileCollection

    @get:org.gradle.api.tasks.OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun extract() {
        val outRoot = outputDir.get().asFile
        outRoot.deleteRecursively()
        outRoot.mkdirs()
        for (aar in aarFiles.files) {
            if (!aar.isFile) continue
            ZipFile(aar).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.isDirectory && entry.name.startsWith("assets/com/tom_roush/")) {
                        val rel = entry.name.removePrefix("assets/")
                        val dest = File(outRoot, rel)
                        dest.parentFile?.mkdirs()
                        zip.getInputStream(entry).use { inp ->
                            dest.outputStream().use { out -> inp.copyTo(out) }
                        }
                    }
                }
            }
        }
    }
}

val pdfboxAarForTest = configurations.create("pdfboxAarForTest") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

dependencies {
    add(pdfboxAarForTest.name, libs.pdfbox.android)
}

val extractPdfBoxTestResources = tasks.register<ExtractPdfBoxTestResourcesTask>("extractPdfBoxTestResources") {
    aarFiles.from(pdfboxAarForTest)
    outputDir.set(layout.buildDirectory.dir("generated/testResources/pdfbox"))
}

androidComponents {
    onVariants { variant ->
        variant.hostTests[com.android.build.api.variant.HostTestBuilder.UNIT_TEST_TYPE]
            ?.sources
            ?.resources
            ?.addGeneratedSourceDirectory(
                extractPdfBoxTestResources,
                ExtractPdfBoxTestResourcesTask::outputDir
            )
    }
}
