package com.danielsapps.suite1337.core.audiobook.readalong

import com.danielsapps.suite1337.core.audiobook.AudiobookBookTimeline
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.FolderCategoryType
import com.danielsapps.suite1337.core.gallery.FolderVisibilityRepository
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.data.local.AudiobookBookTimelineEntity
import com.danielsapps.suite1337.data.local.AudiobookCompanionLinkEntity
import com.danielsapps.suite1337.data.local.ReadAlongPersistenceStore
import java.io.File
import java.util.Locale
import kotlin.math.max

/**
 * Pure-JVM filename stem normalizer and similarity scorer stripping multi-part extensions
 * (`.fb2.zip`), track/disc/part/chapter numbering, narrator credits, and bitrate/format tags.
 */
object CompanionStemMatcher {

    const val AUTO_PAIR_SIMILARITY_FLOOR = 0.58f

    private val LEADING_TRACK_REGEX = Regex(
        """^\s*(?:cd\s*\d+|disc\s*\d+|disk\s*\d+|book\s*\d+|vol\.?\s*\d+|part\s*\d+|ch(?:apter)?\.?\s*\d+|track\s*\d+|\d{1,4})[\s._\-–—:]+""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_PART_REGEX = Regex(
        """[\s._\-–—]+(?:part\s*\d+(?:\s*of\s*\d+)?|cd\s*\d+|disc\s*\d+|disk\s*\d+|ch(?:apter)?\.?\s*\d+|track\s*\d+|\d{1,3}\s*of\s*\d{1,3}|\d{2,3})\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val NARRATOR_BRACKET_REGEX = Regex(
        """[\[(][^)\]]*\b(?:read|narrated|performed|voiced)\s+by\b[^)\]]*[\])]""",
        RegexOption.IGNORE_CASE
    )
    private val QUALITY_BRACKET_REGEX = Regex(
        """[\[(][^)\]]*\b(?:\d{2,4}\s*kbps|unabridged|abridged|mp3|m4b|flac|opus|aac|stereo|mono|vbr|cbr|full\s+cast)\b[^)\]]*[\])]""",
        RegexOption.IGNORE_CASE
    )
    private val TRAILING_BITRATE_REGEX = Regex(
        """[\s._\-–—]+(?:\d{2,4}\s*kbps|unabridged|abridged|mp3|m4b|flac|opus|aac|vbr|cbr|64k|96k|128k|192k|256k|320k)\b.*$""",
        RegexOption.IGNORE_CASE
    )
    private val INLINE_NARRATOR_REGEX = Regex(
        """[\s._\-–—]+\b(?:read|narrated)\s+by\b.*$""",
        RegexOption.IGNORE_CASE
    )

    fun normalizeStem(fileNameOrTitle: String): String {
        val base = fileNameOrTitle
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .substringBefore('?')
            .substringBefore('#')
        val withoutExt = when {
            base.lowercase(Locale.US).endsWith(".fb2.zip") -> base.dropLast(8)
            base.contains('.') -> base.substringBeforeLast('.')
            else -> base
        }
        var s = withoutExt.replace('_', ' ').replace('.', ' ')
        s = NARRATOR_BRACKET_REGEX.replace(s, " ")
        s = QUALITY_BRACKET_REGEX.replace(s, " ")
        s = INLINE_NARRATOR_REGEX.replace(s, " ")
        s = TRAILING_BITRATE_REGEX.replace(s, " ")
        repeat(3) {
            val next = LEADING_TRACK_REGEX.replace(s, "")
            if (next == s) return@repeat
            s = next
        }
        repeat(2) {
            val next = TRAILING_PART_REGEX.replace(s, "")
            if (next == s) return@repeat
            s = next
        }
        return s.lowercase(Locale.US)
            .replace(Regex("""[^\p{L}\p{N}\s]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun stemSimilarity(aRaw: String, bRaw: String): Float {
        val a = normalizeStem(aRaw)
        val b = normalizeStem(bRaw)
        if (a.isEmpty() || b.isEmpty()) return 0f
        if (a == b) return 1f
        if (a.contains(b) || b.contains(a)) {
            val ratio = minOf(a.length, b.length).toFloat() / maxOf(a.length, b.length).toFloat()
            return maxOf(0.80f, ratio)
        }
        val tokensA = a.split(' ').filter { it.length > 1 }.toSet()
        val tokensB = b.split(' ').filter { it.length > 1 }.toSet()
        val tokenScore = if (tokensA.isNotEmpty() && tokensB.isNotEmpty()) {
            val inter = tokensA.intersect(tokensB).size.toFloat()
            val union = tokensA.union(tokensB).size.toFloat()
            if (union > 0f) inter / union else 0f
        } else {
            0f
        }
        val editDist = levenshtein(a, b)
        val editScore = 1f - (editDist.toFloat() / max(a.length, b.length).toFloat())
        return maxOf(tokenScore, editScore * 0.92f).coerceIn(0f, 1f)
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(
                    cur[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost
                )
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        return prev[b.length]
    }
}

/**
 * Provider-agnostic companion scanner over [ExplorerFileSystem] (`MountRegistry`: Local,
 * `.nomedia`, SD/OTG, SMB, WebDAV/Nextcloud, SFTP, unlocked Cryptomator vaults) plus pinned
 * Audiobookshelf and OPDS cache directories, honoring [FolderVisibilityRepository] and
 * `showHiddenFolders` / privacy unlock state.
 */
class ReadAlongCompanionScanner(
    private val mountRegistry: MountRegistry? = null,
    private val persistenceStore: ReadAlongPersistenceStore,
    private val folderVisibilityRepository: FolderVisibilityRepository? = null,
    private val isHiddenAccessAllowed: () -> Boolean = { false },
    private val isEligibleOnlyBooksDocs: () -> Boolean = { false },
    private val additionalPinnedFoldersProvider: () -> List<Pair<String, String>> = { emptyList() },
    private val savedTimelinesProvider: suspend () -> List<AudiobookBookTimelineEntity> = { emptyList() }
) {

    /**
     * Resolves the best companion book/transcript for an audiobook (`bookKey`) by checking:
     * 1. Saved manual override in [ReadAlongPersistenceStore] (`AudiobookCompanionLinkEntity`).
     * 2. Same-folder stem similarity match across all eligible extensions.
     * 3. Single-book-in-folder fallback when the folder holds one companion book/transcript.
     */
    suspend fun resolveCompanionForAudiobook(
        bookKey: String,
        displayTitle: String,
        primaryAudioUriOrPath: String,
        mountIdHint: String = "",
        audioFolderPathHint: String = ""
    ): CompanionDescriptor? {
        val manual = persistenceStore.getCompanionLink(bookKey)
        if (manual != null) {
            return CompanionDescriptor(
                companionId = manual.companionUriOrPath,
                bookKey = manual.bookKey,
                displayName = manual.companionDisplayName.ifBlank {
                    manual.companionUriOrPath.substringAfterLast('/').substringAfterLast('\\')
                },
                formatExtension = manual.companionFormat.ifBlank {
                    ReadAlongFormats.extractExtension(manual.companionDisplayName.ifBlank { manual.companionUriOrPath })
                },
                uriOrPath = manual.companionUriOrPath,
                mountId = manual.companionMountId,
                path = manual.companionPath,
                isPreTimed = manual.isPreTimed || ReadAlongFormats.isPreTimedExtension(manual.companionFormat),
                isManualOverride = manual.isManualOverride,
                matchScore = 1f,
                matchReason = CompanionDescriptor.MatchReason.MANUAL_LINK
            )
        }

        val candidates = listCompanionsInAudiobookFolder(
            bookKey = bookKey,
            displayTitle = displayTitle,
            primaryAudioUriOrPath = primaryAudioUriOrPath,
            mountIdHint = mountIdHint,
            audioFolderPathHint = audioFolderPathHint
        )
        return candidates.firstOrNull()
    }

    /**
     * Lists all eligible companion books and timed transcripts in the audiobook's folder
     * (plus pinned Audiobookshelf / OPDS folders when available), ranked best-first.
     */
    suspend fun listCompanionsInAudiobookFolder(
        bookKey: String,
        displayTitle: String,
        primaryAudioUriOrPath: String,
        mountIdHint: String = "",
        audioFolderPathHint: String = ""
    ): List<CompanionDescriptor> {
        val allowHidden = isHiddenAccessAllowed()
        val eligibleOnly = isEligibleOnlyBooksDocs()
        val discovered = ArrayList<CompanionDescriptor>()
        val targetTargets = resolveTargetFolders(primaryAudioUriOrPath, mountIdHint, audioFolderPathHint)

        for ((targetMountId, folderPath) in targetTargets) {
            if (!isFolderAllowed(folderPath, allowHidden, eligibleOnly)) continue
            val entries = listNodesSafe(targetMountId, folderPath, includeHidden = allowHidden)
            if (entries.isEmpty()) continue
            val audioFiles = entries.filter { !it.isDirectory && ReadAlongFormats.isAudioFileName(it.name) }
            val companionFiles = entries.filter { !it.isDirectory && ReadAlongFormats.isCompanionFileName(it.name) }
            val matched = pairCandidates(
                bookKey = bookKey,
                audiobookTitle = displayTitle.ifBlank {
                    audioFiles.firstOrNull()?.name ?: primaryAudioUriOrPath.substringAfterLast('/')
                },
                companionFiles = companionFiles,
                singleFolderFallbackAllowed = companionFiles.size == 1 && audioFiles.size <= 12
            )
            discovered += matched
        }

        return discovered
            .distinctBy { it.uriOrPath }
            .sortedWith(
                compareByDescending<CompanionDescriptor> { it.isManualOverride }
                    .thenByDescending { it.isPreTimed }
                    .thenByDescending { it.matchScore }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.displayName }
            )
    }

    /**
     * Reverse lookup powering the **"Play Matching Audiobook"** chip when opening a paired
     * e-book or transcript while audio playback is idle.
     */
    suspend fun findMatchingAudiobookForBook(
        companionUriOrPath: String,
        mountId: String = "",
        path: String = "",
        displayName: String = ""
    ): IdleReaderAudiobookMatch? {
        val manual = persistenceStore.findLinkByCompanionUri(companionUriOrPath)
            ?: if (mountId.isNotBlank() && path.isNotBlank()) {
                persistenceStore.findLinkByMountAndPath(mountId, path)
            } else {
                null
            }
        if (manual != null) {
            val timelines = savedTimelinesProvider()
            val saved = timelines.firstOrNull { it.bookKey == manual.bookKey }
            if (saved != null) {
                val tl = AudiobookBookTimeline.fromEntity(saved)
                if (tl.tracks.isNotEmpty()) {
                    return IdleReaderAudiobookMatch(
                        bookKey = saved.bookKey,
                        displayTitle = saved.displayTitle,
                        trackUris = tl.tracks.map { it.uri },
                        trackNames = tl.tracks.map { it.title },
                        trackDurationsMs = tl.tracks.map { it.durationMs },
                        bucketId = saved.bucketId,
                        folderName = saved.authorOrFolder,
                        resumeGlobalMs = saved.globalPositionMs,
                        isManualLink = true
                    )
                }
            }
            if (manual.audioFolderOrUri.isNotBlank() && ReadAlongFormats.isAudioFileName(manual.audioFolderOrUri)) {
                val name = manual.audioFolderOrUri.substringAfterLast('/').substringAfterLast('\\')
                return IdleReaderAudiobookMatch(
                    bookKey = manual.bookKey,
                    displayTitle = name.substringBeforeLast('.'),
                    trackUris = listOf(manual.audioFolderOrUri),
                    trackNames = listOf(name),
                    trackDurationsMs = listOf(0L),
                    isManualLink = true
                )
            }
        }

        // Check sibling audio files in the same folder via ExplorerFileSystem / local FS.
        val allowHidden = isHiddenAccessAllowed()
        val targetTargets = resolveTargetFolders(companionUriOrPath, mountId, path.substringBeforeLast('/', ""))
        val bookTitle = displayName.ifBlank { companionUriOrPath.substringAfterLast('/').substringAfterLast('\\') }
        for ((targetMountId, folderPath) in targetTargets) {
            if (!isFolderAllowed(folderPath, allowHidden, eligibleOnly = false)) continue
            val entries = listNodesSafe(targetMountId, folderPath, includeHidden = allowHidden)
            val audioNodes = entries.filter { !it.isDirectory && ReadAlongFormats.isAudioFileName(it.name) }
            if (audioNodes.isEmpty()) continue
            val sortedAudio = audioNodes.sortedWith { a, b -> AudiobookBookTimeline.naturalCompare(a.name, b.name) }
            val bestScore = sortedAudio.maxOf { CompanionStemMatcher.stemSimilarity(bookTitle, it.name) }
            val folderScore = CompanionStemMatcher.stemSimilarity(bookTitle, folderPath.substringAfterLast('/'))
            val companionCount = entries.count { !it.isDirectory && ReadAlongFormats.isCompanionFileName(it.name) }
            val singleMatchFallback = companionCount == 1
            if (bestScore >= CompanionStemMatcher.AUTO_PAIR_SIMILARITY_FLOOR ||
                folderScore >= CompanionStemMatcher.AUTO_PAIR_SIMILARITY_FLOOR ||
                singleMatchFallback
            ) {
                val matchingGroup = if (bestScore >= 0.85f && sortedAudio.size > 1 && folderScore < 0.58f) {
                    sortedAudio.filter { CompanionStemMatcher.stemSimilarity(bookTitle, it.name) >= 0.72f }
                        .ifEmpty { sortedAudio }
                } else {
                    sortedAudio
                }
                val folderName = folderPath.trimEnd('/').substringAfterLast('/').ifBlank { "Audiobook" }
                val key = AudiobookBookTimeline.bookKeyForTrackList(
                    bucketId = "$targetMountId:$folderPath",
                    trackUris = matchingGroup.map { it.uriString }
                )
                return IdleReaderAudiobookMatch(
                    bookKey = key,
                    displayTitle = if (matchingGroup.size == 1) matchingGroup.first().name.substringBeforeLast('.') else folderName,
                    trackUris = matchingGroup.map { it.uriString },
                    trackNames = matchingGroup.map { it.name },
                    trackDurationsMs = matchingGroup.map { 0L },
                    mountId = targetMountId,
                    bucketId = "$targetMountId:$folderPath",
                    folderName = folderName,
                    isManualLink = false
                )
            }
        }
        return null
    }

    suspend fun saveManualCompanionLink(
        bookKey: String,
        audioFolderOrUri: String,
        companion: CompanionDescriptor
    ) {
        persistenceStore.upsertCompanionLink(
            AudiobookCompanionLinkEntity(
                bookKey = bookKey,
                audioFolderOrUri = audioFolderOrUri,
                companionUriOrPath = companion.uriOrPath,
                companionMountId = companion.mountId,
                companionPath = companion.path,
                companionDisplayName = companion.displayName,
                companionFormat = companion.formatExtension,
                isPreTimed = companion.isPreTimed,
                isManualOverride = true,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun clearManualCompanionLink(bookKey: String) {
        persistenceStore.deleteCompanionLink(bookKey)
    }

    private fun resolveTargetFolders(
        uriOrPath: String,
        mountIdHint: String,
        folderPathHint: String
    ): List<Pair<String, String>> {
        val out = LinkedHashSet<Pair<String, String>>()
        if (mountIdHint.isNotBlank() && folderPathHint.isNotBlank()) {
            out += mountIdHint to ExplorerPathUtils.normalizePath(folderPathHint)
        }
        if (uriOrPath.startsWith("file://", ignoreCase = true)) {
            val rawPath = uriOrPath.removePrefix("file://").substringBefore('?').substringBefore('#')
            val parent = rawPath.substringBeforeLast('/', "")
            if (parent.isNotBlank()) {
                val mountId = findLocalMountIdForPath(parent) ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID
                out += mountId to parent
            }
        } else if (uriOrPath.startsWith("/") || (uriOrPath.length > 2 && uriOrPath[1] == ':')) {
            val norm = uriOrPath.replace('\\', '/')
            val parent = norm.substringBeforeLast('/', "")
            if (parent.isNotBlank()) {
                out += (mountIdHint.ifBlank { MountRegistry.PRIMARY_LOCAL_MOUNT_ID }) to parent
            }
        }
        additionalPinnedFoldersProvider().forEach { (mId, dirPath) ->
            if (dirPath.isNotBlank()) {
                out += mId to dirPath
            }
        }
        return out.toList()
    }

    private fun findLocalMountIdForPath(path: String): String? {
        val mounts = mountRegistry?.mounts?.value.orEmpty()
        return mounts.firstOrNull { m ->
            m.providerType.isLocal && path.startsWith(m.rootPath.trimEnd('/'))
        }?.mountId
    }

    private fun isFolderAllowed(
        folderPath: String,
        allowHidden: Boolean,
        eligibleOnly: Boolean
    ): Boolean {
        val isHidden = folderPath.split('/', '\\').any { it.startsWith('.') && it.length > 1 }
        if (isHidden && !allowHidden) return false
        val localFile = File(folderPath)
        if (!allowHidden && localFile.isDirectory && File(localFile, ".nomedia").exists()) {
            return false
        }
        val repo = folderVisibilityRepository ?: return true
        return repo.isFolderVisibleInScope(
            folderKey = folderPath,
            scope = FolderVisibilityScope.BOOKS_DOCS,
            autoCategory = FolderCategoryType.BOOKS_DOCS,
            eligibleFoldersOnly = eligibleOnly
        )
    }

    private suspend fun listNodesSafe(
        mountId: String,
        folderPath: String,
        includeHidden: Boolean
    ): List<ExplorerNode> {
        val fs: ExplorerFileSystem? = mountRegistry?.getFileSystem(mountId)
        if (fs != null) {
            return runCatching { fs.listDirectory(folderPath, includeHidden = includeHidden) }
                .getOrDefault(emptyList())
        }
        // Pure-JVM / direct local file fallback when MountRegistry is null or uninitialized.
        val dir = File(folderPath)
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles().orEmpty()
            .filter { includeHidden || !it.name.startsWith('.') }
            .map { f ->
                ExplorerNode.createListed(
                    parentUri = "file://${dir.absolutePath.replace('\\', '/').trimEnd('/')}",
                    parentPath = dir.absolutePath.replace('\\', '/'),
                    mountId = mountId.ifBlank { MountRegistry.PRIMARY_LOCAL_MOUNT_ID },
                    providerType = com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType.LOCAL_DIRECT,
                    name = f.name,
                    sizeBytes = f.length(),
                    modifiedMs = f.lastModified(),
                    isDirectory = f.isDirectory,
                    isHidden = f.name.startsWith('.')
                )
            }
    }

    companion object {
        /**
         * Pure-JVM helper scoring candidate companion files in one folder against an audiobook
         * title using normalized stem similarity with single-book-in-folder fallback.
         */
        fun pairCandidates(
            bookKey: String,
            audiobookTitle: String,
            companionFiles: List<ExplorerNode>,
            singleFolderFallbackAllowed: Boolean
        ): List<CompanionDescriptor> {
            if (companionFiles.isEmpty()) return emptyList()
            val scored = companionFiles.mapNotNull { node ->
                val ext = ReadAlongFormats.extractExtension(node.name)
                if (ext.isEmpty()) return@mapNotNull null
                val sim = CompanionStemMatcher.stemSimilarity(audiobookTitle, node.name)
                val reason = when {
                    sim >= CompanionStemMatcher.AUTO_PAIR_SIMILARITY_FLOOR ->
                        CompanionDescriptor.MatchReason.STEM_SIMILARITY
                    singleFolderFallbackAllowed && companionFiles.size == 1 ->
                        CompanionDescriptor.MatchReason.SINGLE_BOOK_IN_FOLDER
                    else -> return@mapNotNull null
                }
                CompanionDescriptor(
                    companionId = node.uriString,
                    bookKey = bookKey,
                    displayName = node.name,
                    formatExtension = ext,
                    uriOrPath = node.uriString,
                    mountId = node.mountId,
                    path = node.path,
                    isPreTimed = ReadAlongFormats.isPreTimedExtension(ext),
                    isManualOverride = false,
                    matchScore = if (reason == CompanionDescriptor.MatchReason.SINGLE_BOOK_IN_FOLDER) {
                        maxOf(sim, 0.50f)
                    } else sim,
                    matchReason = reason
                )
            }
            return scored.sortedWith(
                compareByDescending<CompanionDescriptor> { it.isPreTimed }
                    .thenByDescending { it.matchScore }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.displayName }
            )
        }
    }
}
