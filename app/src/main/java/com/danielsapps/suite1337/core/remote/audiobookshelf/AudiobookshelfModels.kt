package com.danielsapps.suite1337.core.remote.audiobookshelf

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object AudiobookshelfProtocol {
    const val DEFAULT_SERVER_ID = "abs_primary"
    const val DEFAULT_USER_AGENT = "Suite1337-Audiobookshelf/1.0"
    const val IMAGE_SCHEME = "absimg"
    const val AUDIO_SCHEME = "abs"

    fun normalizeBaseRoot(rawUrl: String): String =
        rawUrl.trim().trimEnd('/').removeSuffix("/api")

    fun urlEncode(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun urlDecode(raw: String): String =
        runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }.getOrDefault(raw)
}

sealed interface ParsedAbsImageUri {
    val serverId: String

    data class ItemCover(
        override val serverId: String,
        val itemId: String,
        val width: Int = 400
    ) : ParsedAbsImageUri

    data class AuthorImage(
        override val serverId: String,
        val authorId: String,
        val width: Int = 256
    ) : ParsedAbsImageUri
}

data class ParsedAbsAudioUri(
    val serverId: String,
    val itemId: String,
    val trackIndex: Int,
    val fileIno: String
)

/**
 * Pure-Kotlin URI codec for Audiobookshelf cover art & streams.
 * Never embeds host URLs, API keys, or bearer tokens inside Coil keys or playback URIs.
 */
object AudiobookshelfUriCodec {

    fun buildItemCoverUri(
        itemId: String,
        serverId: String = AudiobookshelfProtocol.DEFAULT_SERVER_ID,
        width: Int = 400
    ): String =
        "${AudiobookshelfProtocol.IMAGE_SCHEME}://${serverId}/item/${AudiobookshelfProtocol.urlEncode(itemId)}?w=${width.coerceIn(64, 1200)}"

    fun buildAuthorImageUri(
        authorId: String,
        serverId: String = AudiobookshelfProtocol.DEFAULT_SERVER_ID,
        width: Int = 256
    ): String =
        "${AudiobookshelfProtocol.IMAGE_SCHEME}://${serverId}/author/${AudiobookshelfProtocol.urlEncode(authorId)}?w=${width.coerceIn(64, 800)}"

    fun parseImageUri(raw: String?): ParsedAbsImageUri? {
        val text = raw?.trim().orEmpty()
        val prefix = "${AudiobookshelfProtocol.IMAGE_SCHEME}://"
        if (!text.startsWith(prefix, ignoreCase = true)) return null
        val rest = text.substring(prefix.length)
        val withoutQuery = rest.substringBefore('?')
        val query = rest.substringAfter('?', "")
        val width = query.split('&')
            .firstOrNull { it.startsWith("w=") }
            ?.removePrefix("w=")
            ?.toIntOrNull()
            ?.coerceIn(64, 1200) ?: 400
        val parts = withoutQuery.split('/')
        if (parts.size < 3) return null
        val serverId = parts[0].ifBlank { AudiobookshelfProtocol.DEFAULT_SERVER_ID }
        val kind = parts[1].lowercase()
        val id = AudiobookshelfProtocol.urlDecode(parts.drop(2).joinToString("/"))
        if (id.isBlank()) return null
        return when (kind) {
            "item" -> ParsedAbsImageUri.ItemCover(serverId, id, width)
            "author" -> ParsedAbsImageUri.AuthorImage(serverId, id, width)
            else -> null
        }
    }

    fun buildAudioUri(
        itemId: String,
        trackIndex: Int = 0,
        fileIno: String = "",
        serverId: String = AudiobookshelfProtocol.DEFAULT_SERVER_ID
    ): String {
        val encItem = AudiobookshelfProtocol.urlEncode(itemId)
        val encIno = AudiobookshelfProtocol.urlEncode(fileIno)
        return "${AudiobookshelfProtocol.AUDIO_SCHEME}://$serverId/$encItem/$trackIndex?ino=$encIno"
    }

    fun parseAudioUri(raw: String?): ParsedAbsAudioUri? {
        val text = raw?.trim().orEmpty()
        val prefix = "${AudiobookshelfProtocol.AUDIO_SCHEME}://"
        if (!text.startsWith(prefix, ignoreCase = true)) return null
        val rest = text.substring(prefix.length)
        val withoutQuery = rest.substringBefore('?')
        val query = rest.substringAfter('?', "")
        val fileIno = query.split('&')
            .firstOrNull { it.startsWith("ino=") }
            ?.removePrefix("ino=")
            ?.let(AudiobookshelfProtocol::urlDecode)
            .orEmpty()
        val parts = withoutQuery.split('/')
        if (parts.size < 3) return null
        val serverId = parts[0].ifBlank { AudiobookshelfProtocol.DEFAULT_SERVER_ID }
        val itemId = AudiobookshelfProtocol.urlDecode(parts[1])
        val trackIndex = parts[2].toIntOrNull()?.coerceAtLeast(0) ?: 0
        if (itemId.isBlank()) return null
        return ParsedAbsAudioUri(serverId, itemId, trackIndex, fileIno)
    }

    fun isAudiobookshelfAudioUri(raw: String?): Boolean =
        raw?.startsWith("${AudiobookshelfProtocol.AUDIO_SCHEME}://", ignoreCase = true) == true
}

data class AudiobookshelfAuthSession(
    val token: String,
    val userId: String,
    val username: String,
    val defaultLibraryId: String = ""
)

data class AudiobookshelfLibrary(
    val id: String,
    val name: String,
    val mediaType: String = "book"
)

data class AudiobookshelfChapter(
    val id: Int,
    val title: String,
    val startMs: Long,
    val endMs: Long
)

data class AudiobookshelfAudioTrack(
    val index: Int,
    val fileIno: String,
    val title: String,
    val startOffsetMs: Long,
    val durationMs: Long,
    val sizeBytes: Long = 0L,
    val mimeType: String = "audio/mp4",
    val ext: String = "m4b",
    val contentUrl: String = ""
)

data class AudiobookshelfServerBookmark(
    val libraryItemId: String,
    val timeSec: Double,
    val title: String,
    val createdAtMs: Long = 0L
) {
    val timeMs: Long get() = (timeSec * 1000.0).toLong().coerceAtLeast(0L)
}

data class AudiobookshelfMediaProgress(
    val libraryItemId: String,
    val currentTimeMs: Long,
    val durationMs: Long,
    val progressFraction: Float,
    val isFinished: Boolean,
    val lastUpdateMs: Long
)

data class AudiobookshelfBookItem(
    val id: String,
    val libraryId: String = "",
    val title: String,
    val subtitle: String = "",
    val authorName: String = "",
    val narratorName: String = "",
    val seriesName: String = "",
    val seriesSequence: String = "",
    val description: String = "",
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val numAudioFiles: Int = 1,
    val addedAtMs: Long = 0L,
    val progress: AudiobookshelfMediaProgress? = null,
    val chapters: List<AudiobookshelfChapter> = emptyList(),
    val tracks: List<AudiobookshelfAudioTrack> = emptyList(),
    val bookmarks: List<AudiobookshelfServerBookmark> = emptyList()
) {
    val effectiveDurationMs: Long
        get() = durationMs.takeIf { it > 0L }
            ?: tracks.sumOf { it.durationMs.coerceAtLeast(0L) }

    val progressFraction: Float
        get() = progress?.progressFraction ?: if (effectiveDurationMs > 0L && (progress?.currentTimeMs ?: 0L) > 0L) {
            ((progress?.currentTimeMs ?: 0L).toFloat() / effectiveDurationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f
}

data class AudiobookshelfSeriesSummary(
    val id: String,
    val name: String,
    val bookCount: Int,
    val books: List<AudiobookshelfBookItem> = emptyList()
)

data class AudiobookshelfAuthorSummary(
    val id: String,
    val name: String,
    val numBooks: Int,
    val description: String = ""
)

data class AudiobookshelfMeSnapshot(
    val userId: String,
    val username: String,
    val progressByItemId: Map<String, AudiobookshelfMediaProgress>,
    val bookmarksByItemId: Map<String, List<AudiobookshelfServerBookmark>>
)

data class AudiobookshelfPlaybackSession(
    val sessionId: String,
    val libraryItemId: String,
    val currentTimeMs: Long,
    val durationMs: Long,
    val chapters: List<AudiobookshelfChapter> = emptyList(),
    val tracks: List<AudiobookshelfAudioTrack> = emptyList()
)

class AudiobookshelfNotConfiguredException(
    message: String = "Audiobookshelf server is not configured."
) : IOException(message)

class AudiobookshelfUnreachableException(
    message: String = "Could not reach Audiobookshelf server."
) : IOException(message)

class AudiobookshelfHttpException(
    val statusCode: Int,
    message: String
) : IOException(message)

class AudiobookshelfCacheCapExceededException(
    val usedFormatted: String,
    val capFormatted: String
) : IOException("Audiobookshelf offline cache limit reached ($usedFormatted / $capFormatted).")

object AudiobookshelfJsonCodec {

    fun parseLoginSession(json: String): AudiobookshelfAuthSession? {
        val root = ImmichJson.parseObjectOrNull(json) ?: return null
        val user = root.obj("user") ?: return null
        val token = user.nonBlankString("token") ?: root.nonBlankString("token") ?: return null
        val userId = user.nonBlankString("id").orEmpty()
        val username = user.nonBlankString("username").orEmpty()
        val defaultLib = root.nonBlankString("userDefaultLibraryId").orEmpty()
        return AudiobookshelfAuthSession(
            token = token,
            userId = userId,
            username = username,
            defaultLibraryId = defaultLib
        )
    }

    fun parseMeSnapshot(json: String): AudiobookshelfMeSnapshot? {
        val root = ImmichJson.parseObjectOrNull(json) ?: return null
        val userId = root.nonBlankString("id").orEmpty()
        val username = root.nonBlankString("username").orEmpty()
        val progressMap = LinkedHashMap<String, AudiobookshelfMediaProgress>()
        root.array("mediaProgress")?.objects()?.forEach { p ->
            parseProgressObject(p)?.let { progressMap[it.libraryItemId] = it }
        }
        val bookmarksMap = LinkedHashMap<String, MutableList<AudiobookshelfServerBookmark>>()
        root.array("bookmarks")?.objects()?.forEach { b ->
            parseBookmarkObject(b)?.let { bm ->
                bookmarksMap.getOrPut(bm.libraryItemId) { mutableListOf() }.add(bm)
            }
        }
        return AudiobookshelfMeSnapshot(
            userId = userId,
            username = username,
            progressByItemId = progressMap,
            bookmarksByItemId = bookmarksMap
        )
    }

    fun parseLibraries(json: String): List<AudiobookshelfLibrary> {
        val root = ImmichJson.parseObjectOrNull(json) ?: return emptyList()
        val arr = root.array("libraries") ?: return emptyList()
        return arr.objects().mapNotNull { obj ->
            val id = obj.nonBlankString("id") ?: return@mapNotNull null
            val name = obj.nonBlankString("name") ?: id
            val mediaType = obj.nonBlankString("mediaType") ?: "book"
            AudiobookshelfLibrary(id = id, name = name, mediaType = mediaType)
        }
    }

    fun parseLibraryItems(json: String): List<AudiobookshelfBookItem> {
        val root = ImmichJson.parseObjectOrNull(json) ?: return emptyList()
        val arr = root.array("results") ?: root.array("libraryItems") ?: return emptyList()
        return arr.objects().mapNotNull(::parseBookItemObject)
    }

    fun parseItemsInProgress(json: String): List<AudiobookshelfBookItem> {
        val root = ImmichJson.parseObjectOrNull(json) ?: return emptyList()
        val arr = root.array("libraryItems") ?: root.array("results") ?: return emptyList()
        return arr.objects().mapNotNull(::parseBookItemObject)
    }

    fun parseSearchBooks(json: String): List<AudiobookshelfBookItem> {
        val root = ImmichJson.parseObjectOrNull(json) ?: return emptyList()
        val bookArr = root.array("book") ?: return emptyList()
        return bookArr.objects().mapNotNull { entry ->
            val itemObj = entry.obj("libraryItem") ?: entry
            parseBookItemObject(itemObj)
        }
    }

    fun parseSeriesList(json: String): List<AudiobookshelfSeriesSummary> {
        val root = ImmichJson.parseObjectOrNull(json) ?: return emptyList()
        val arr = root.array("results") ?: return emptyList()
        return arr.objects().mapNotNull { obj ->
            val id = obj.nonBlankString("id") ?: return@mapNotNull null
            val name = obj.nonBlankString("name") ?: id
            val books = obj.array("books")?.objects()?.mapNotNull(::parseBookItemObject).orEmpty()
            val count = obj.int("total") ?: books.size
            AudiobookshelfSeriesSummary(id = id, name = name, bookCount = count, books = books)
        }
    }

    fun parseAuthorsList(json: String): List<AudiobookshelfAuthorSummary> {
        val root = ImmichJson.parseObjectOrNull(json) ?: return emptyList()
        val arr = root.array("authors") ?: root.array("results") ?: return emptyList()
        return arr.objects().mapNotNull { obj ->
            val id = obj.nonBlankString("id") ?: return@mapNotNull null
            val name = obj.nonBlankString("name") ?: id
            val numBooks = obj.int("numBooks") ?: 0
            val description = obj.string("description").orEmpty()
            AudiobookshelfAuthorSummary(id = id, name = name, numBooks = numBooks, description = description)
        }
    }

    fun parseSingleBookItem(json: String): AudiobookshelfBookItem? {
        val root = ImmichJson.parseObjectOrNull(json) ?: return null
        return parseBookItemObject(root)
    }

    fun parsePlaybackSession(json: String): AudiobookshelfPlaybackSession? {
        val root = ImmichJson.parseObjectOrNull(json) ?: return null
        val sessionId = root.nonBlankString("id") ?: return null
        val itemId = root.nonBlankString("libraryItemId") ?: return null
        val currentMs = secToMs(root.double("currentTime") ?: 0.0)
        val durationMs = secToMs(root.double("duration") ?: 0.0)
        val chapters = parseChaptersArray(root.array("chapters"))
        val tracks = parseAudioTracksArray(root.array("audioTracks"), itemId)
        return AudiobookshelfPlaybackSession(
            sessionId = sessionId,
            libraryItemId = itemId,
            currentTimeMs = currentMs,
            durationMs = durationMs,
            chapters = chapters,
            tracks = tracks
        )
    }

    fun parseBookItemObject(obj: ImmichJsonObject): AudiobookshelfBookItem? {
        val id = obj.nonBlankString("id") ?: return null
        val libId = obj.nonBlankString("libraryId").orEmpty()
        val media = obj.obj("media")
        val metadata = media?.obj("metadata")

        val title = metadata?.nonBlankString("title") ?: obj.nonBlankString("title") ?: id
        val subtitle = metadata?.nonBlankString("subtitle").orEmpty()
        val description = metadata?.nonBlankString("description").orEmpty()
        val authorName = metadata?.nonBlankString("authorName")
            ?: metadata?.array("authors")?.objects()?.mapNotNull { it.nonBlankString("name") }
                ?.joinToString(", ")
            ?: ""
        val narratorName = metadata?.nonBlankString("narratorName")
            ?: metadata?.array("narrators")?.strings()?.filter { it.isNotBlank() }?.joinToString(", ")
            ?: ""

        var seriesName = metadata?.nonBlankString("seriesName").orEmpty()
        var seriesSeq = ""
        val seriesObj = metadata?.obj("series")
        val seriesArr = metadata?.array("series")?.objects()
        if (seriesObj != null) {
            if (seriesName.isBlank()) seriesName = seriesObj.nonBlankString("name").orEmpty()
            seriesSeq = seriesObj.nonBlankString("sequence").orEmpty()
        } else if (!seriesArr.isNullOrEmpty()) {
            val firstSeries = seriesArr.first()
            if (seriesName.isBlank()) seriesName = firstSeries.nonBlankString("name").orEmpty()
            seriesSeq = firstSeries.nonBlankString("sequence").orEmpty()
        } else if (seriesName.contains(" #")) {
            seriesSeq = seriesName.substringAfterLast(" #").trim()
            seriesName = seriesName.substringBeforeLast(" #").trim()
        }

        val durationMs = secToMs(
            media?.double("duration")
                ?: obj.double("duration")
                ?: 0.0
        )
        val sizeBytes = media?.long("size") ?: obj.long("size") ?: 0L
        val numAudioFiles = media?.int("numAudioFiles")
            ?: media?.array("audioFiles")?.size
            ?: obj.int("numAudioFiles")
            ?: 1
        val chapters = parseChaptersArray(media?.array("chapters"))
        val tracks = parseAudioTracksArray(
            arr = media?.array("tracks") ?: media?.array("audioFiles"),
            itemId = id
        )
        val progress = obj.obj("userMediaProgress")?.let(::parseProgressObject)
            ?: obj.obj("mediaProgress")?.let(::parseProgressObject)
            ?: obj.double("progressLastUpdate")?.let {
                AudiobookshelfMediaProgress(
                    libraryItemId = id,
                    currentTimeMs = secToMs(obj.double("currentTime") ?: 0.0),
                    durationMs = durationMs,
                    progressFraction = (obj.double("progress") ?: 0.0).toFloat().coerceIn(0f, 1f),
                    isFinished = obj.boolean("isFinished") ?: false,
                    lastUpdateMs = it.toLong()
                )
            }
        val bookmarks = obj.array("bookmarks")?.objects()?.mapNotNull(::parseBookmarkObject).orEmpty()

        return AudiobookshelfBookItem(
            id = id,
            libraryId = libId,
            title = title,
            subtitle = subtitle,
            authorName = authorName,
            narratorName = narratorName,
            seriesName = seriesName,
            seriesSequence = seriesSeq,
            description = description,
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            numAudioFiles = maxOf(numAudioFiles, tracks.size.coerceAtLeast(1)),
            addedAtMs = obj.long("addedAt") ?: 0L,
            progress = progress,
            chapters = chapters,
            tracks = tracks,
            bookmarks = bookmarks
        )
    }

    fun parseProgressObject(obj: ImmichJsonObject): AudiobookshelfMediaProgress? {
        val itemId = obj.nonBlankString("libraryItemId") ?: obj.nonBlankString("id") ?: return null
        val currentMs = secToMs(obj.double("currentTime") ?: 0.0)
        val durationMs = secToMs(obj.double("duration") ?: 0.0)
        val fraction = (obj.double("progress") ?: if (durationMs > 0L) currentMs.toDouble() / durationMs else 0.0)
            .toFloat()
            .coerceIn(0f, 1f)
        val isFinished = obj.boolean("isFinished") ?: false
        val lastUpdate = obj.long("lastUpdate") ?: 0L
        return AudiobookshelfMediaProgress(
            libraryItemId = itemId,
            currentTimeMs = currentMs,
            durationMs = durationMs,
            progressFraction = fraction,
            isFinished = isFinished,
            lastUpdateMs = lastUpdate
        )
    }

    fun parseBookmarkObject(obj: ImmichJsonObject): AudiobookshelfServerBookmark? {
        val itemId = obj.nonBlankString("libraryItemId").orEmpty()
        val timeSec = obj.double("time") ?: return null
        val title = obj.string("title").orEmpty()
        val createdAt = obj.long("createdAt") ?: 0L
        return AudiobookshelfServerBookmark(
            libraryItemId = itemId,
            timeSec = timeSec.coerceAtLeast(0.0),
            title = title,
            createdAtMs = createdAt
        )
    }

    fun parseChaptersArray(arr: ImmichJsonArray?): List<AudiobookshelfChapter> {
        if (arr == null) return emptyList()
        return arr.objects().mapIndexedNotNull { idx, obj ->
            val startMs = secToMs(obj.double("start") ?: return@mapIndexedNotNull null)
            val endMs = secToMs(obj.double("end") ?: 0.0).coerceAtLeast(startMs)
            AudiobookshelfChapter(
                id = obj.int("id") ?: idx,
                title = obj.nonBlankString("title") ?: "Chapter ${idx + 1}",
                startMs = startMs,
                endMs = endMs
            )
        }
    }

    fun parseAudioTracksArray(arr: ImmichJsonArray?, itemId: String): List<AudiobookshelfAudioTrack> {
        if (arr == null) return emptyList()
        var runningOffsetMs = 0L
        return arr.objects().mapIndexed { idx, obj ->
            val meta = obj.obj("metadata")
            val ino = obj.nonBlankString("ino") ?: obj.nonBlankString("metadata")?.let { "" } ?: idx.toString()
            val fileName = meta?.nonBlankString("filename")
                ?: obj.nonBlankString("title")
                ?: "Part ${idx + 1}"
            val ext = meta?.nonBlankString("ext")?.trimStart('.')?.lowercase()
                ?: fileName.substringAfterLast('.', "m4b").lowercase()
            val durMs = secToMs(obj.double("duration") ?: 0.0)
            val offsetMs = obj.double("startOffset")?.let(::secToMs) ?: runningOffsetMs
            runningOffsetMs = offsetMs + durMs
            val sizeBytes = meta?.long("size") ?: obj.long("size") ?: 0L
            val contentUrl = obj.nonBlankString("contentUrl")
                ?: "/api/items/${AudiobookshelfProtocol.urlEncode(itemId)}/file/${AudiobookshelfProtocol.urlEncode(ino)}"
            val mimeType = obj.nonBlankString("mimeType") ?: when (ext) {
                "mp3" -> "audio/mpeg"
                "m4b", "m4a", "mp4" -> "audio/mp4"
                "opus" -> "audio/opus"
                "ogg", "oga" -> "audio/ogg"
                "flac" -> "audio/flac"
                else -> "audio/mp4"
            }
            AudiobookshelfAudioTrack(
                index = obj.int("index") ?: idx,
                fileIno = ino,
                title = fileName,
                startOffsetMs = offsetMs,
                durationMs = durMs,
                sizeBytes = sizeBytes,
                mimeType = mimeType,
                ext = ext,
                contentUrl = contentUrl
            )
        }
    }

    fun serializeChapters(chapters: List<AudiobookshelfChapter>): String =
        ImmichJson.stringify(
            ImmichJson.arr(
                chapters.map { ch ->
                    ImmichJson.obj(
                        "id" to ch.id,
                        "title" to ch.title,
                        "start" to (ch.startMs / 1000.0),
                        "end" to (ch.endMs / 1000.0)
                    )
                }
            )
        )

    fun deserializeChapters(json: String): List<AudiobookshelfChapter> =
        parseChaptersArray(ImmichJson.parseArrayOrNull(json))

    fun serializeTracks(tracks: List<AudiobookshelfAudioTrack>): String =
        ImmichJson.stringify(
            ImmichJson.arr(
                tracks.map { t ->
                    ImmichJson.obj(
                        "index" to t.index,
                        "ino" to t.fileIno,
                        "title" to t.title,
                        "startOffset" to (t.startOffsetMs / 1000.0),
                        "duration" to (t.durationMs / 1000.0),
                        "size" to t.sizeBytes,
                        "mimeType" to t.mimeType,
                        "contentUrl" to t.contentUrl
                    )
                }
            )
        )

    fun deserializeTracks(json: String, itemId: String): List<AudiobookshelfAudioTrack> =
        parseAudioTracksArray(ImmichJson.parseArrayOrNull(json), itemId)

    private fun secToMs(sec: Double): Long = (sec * 1000.0).toLong().coerceAtLeast(0L)
}
