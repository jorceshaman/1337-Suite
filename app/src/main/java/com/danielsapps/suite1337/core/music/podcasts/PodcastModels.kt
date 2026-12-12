package com.danielsapps.suite1337.core.music.podcasts

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import java.io.IOException
import java.security.MessageDigest

class PodcastFeedParseException(
    message: String = "Could not parse podcast RSS or Atom feed."
) : IOException(message)

class GpodderSyncException(
    message: String = "Podcast sync server request failed."
) : IOException(message)

data class PodcastChapter(
    val title: String,
    val startMs: Long,
    val endMs: Long = 0L,
    val url: String = "",
    val imgUrl: String = ""
)

data class PodcastTranscriptRef(
    val url: String,
    val type: String = "text/plain",
    val language: String = ""
)

data class PodcastTranscriptCue(
    val startMs: Long,
    val endMs: Long,
    val speaker: String = "",
    val text: String
)

data class ParsedPodcastFeed(
    val feedUrl: String,
    val title: String,
    val author: String = "",
    val description: String = "",
    val artworkUrl: String = "",
    val websiteUrl: String = "",
    val podcastGuid: String = "",
    val episodes: List<ParsedPodcastEpisode> = emptyList()
)

data class ParsedPodcastEpisode(
    val episodeId: String,
    val feedUrl: String,
    val guid: String,
    val title: String,
    val author: String = "",
    val pubDateMs: Long = 0L,
    val durationMs: Long = 0L,
    val enclosureUrl: String,
    val enclosureMimeType: String = "audio/mpeg",
    val enclosureBytes: Long = 0L,
    val artworkUrl: String = "",
    val showNotesText: String = "",
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val chaptersUrl: String = "",
    val chaptersType: String = "",
    val inlineChapters: List<PodcastChapter> = emptyList(),
    val transcripts: List<PodcastTranscriptRef> = emptyList()
)

data class OpmlSubscription(
    val title: String,
    val feedUrl: String,
    val htmlUrl: String = "",
    val category: String = ""
)

data class PodcastDirectoryResult(
    val title: String,
    val author: String,
    val feedUrl: String,
    val artworkUrl: String,
    val genre: String = "",
    val episodeCount: Int = 0
)

data class GpodderSyncReport(
    val addedSubscriptions: Int = 0,
    val removedSubscriptions: Int = 0,
    val updatedEpisodes: Int = 0
)

object PodcastIdSupport {
    fun episodeIdFor(feedUrl: String, guidOrEnclosure: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$feedUrl|$guidOrEnclosure".toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    fun shortUrlHash(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        return digest.take(14).joinToString("") { "%02x".format(it) }
    }

    fun serializeChapters(chapters: List<PodcastChapter>): String =
        ImmichJson.stringify(
            ImmichJson.arr(
                chapters.map { ch ->
                    ImmichJson.obj(
                        "title" to ch.title,
                        "startTime" to (ch.startMs / 1000.0),
                        "endTime" to (ch.endMs / 1000.0),
                        "url" to ch.url,
                        "img" to ch.imgUrl
                    )
                }
            )
        )

    fun deserializeChapters(json: String): List<PodcastChapter> {
        val arr = ImmichJson.parseArrayOrNull(json) ?: return emptyList()
        return arr.objects().mapNotNull { obj ->
            val startMs = ((obj.double("startTime") ?: return@mapNotNull null) * 1000.0).toLong().coerceAtLeast(0L)
            val endMs = ((obj.double("endTime") ?: 0.0) * 1000.0).toLong().coerceAtLeast(startMs)
            PodcastChapter(
                title = obj.nonBlankString("title") ?: "Chapter",
                startMs = startMs,
                endMs = endMs,
                url = obj.string("url").orEmpty(),
                imgUrl = obj.string("img").orEmpty()
            )
        }
    }

    fun serializeTranscripts(refs: List<PodcastTranscriptRef>): String =
        ImmichJson.stringify(
            ImmichJson.arr(
                refs.map { r ->
                    ImmichJson.obj(
                        "url" to r.url,
                        "type" to r.type,
                        "language" to r.language
                    )
                }
            )
        )

    fun deserializeTranscripts(json: String): List<PodcastTranscriptRef> {
        val arr = ImmichJson.parseArrayOrNull(json) ?: return emptyList()
        return arr.objects().mapNotNull { obj ->
            val url = obj.nonBlankString("url") ?: return@mapNotNull null
            PodcastTranscriptRef(
                url = url,
                type = obj.nonBlankString("type") ?: "text/plain",
                language = obj.string("language").orEmpty()
            )
        }
    }
}
