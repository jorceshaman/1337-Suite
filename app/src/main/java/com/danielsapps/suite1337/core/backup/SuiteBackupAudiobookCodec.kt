package com.danielsapps.suite1337.core.backup

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.data.local.AudiobookBookTimelineEntity
import com.danielsapps.suite1337.data.local.AudiobookCharacterNoteEntity
import com.danielsapps.suite1337.data.local.AudiobookCompanionLinkEntity

internal object SuiteBackupAudiobookCodec {

    fun encodeTimelines(list: List<AudiobookBookTimelineEntity>): ImmichJsonArray =
        ImmichJson.arr(list.map(::encodeTimeline))

    fun decodeTimelines(arr: ImmichJsonArray?): List<AudiobookBookTimelineEntity> =
        arr?.objects()?.mapNotNull(::decodeTimeline).orEmpty()

    fun encodeCharacterNotes(list: List<AudiobookCharacterNoteEntity>): ImmichJsonArray =
        ImmichJson.arr(list.map(::encodeCharacterNote))

    fun decodeCharacterNotes(arr: ImmichJsonArray?): List<AudiobookCharacterNoteEntity> =
        arr?.objects()?.mapNotNull(::decodeCharacterNote).orEmpty()

    fun encodeCompanionLinks(list: List<AudiobookCompanionLinkEntity>): ImmichJsonArray =
        ImmichJson.arr(list.map(::encodeCompanionLink))

    fun decodeCompanionLinks(arr: ImmichJsonArray?): List<AudiobookCompanionLinkEntity> =
        arr?.objects()?.mapNotNull(::decodeCompanionLink).orEmpty()

    private fun encodeTimeline(t: AudiobookBookTimelineEntity): ImmichJsonObject = ImmichJson.obj(
        "bookKey" to t.bookKey,
        "displayTitle" to t.displayTitle,
        "bucketId" to t.bucketId,
        "authorOrFolder" to t.authorOrFolder,
        "trackUrisJson" to t.trackUrisJson,
        "trackDurationsMsJson" to t.trackDurationsMsJson,
        "totalDurationMs" to t.totalDurationMs,
        "currentTrackIndex" to t.currentTrackIndex,
        "globalPositionMs" to t.globalPositionMs,
        "statusOverride" to t.statusOverride,
        "coverUri" to t.coverUri,
        "updatedAtMs" to t.updatedAtMs
    )

    private fun decodeTimeline(o: ImmichJsonObject): AudiobookBookTimelineEntity? {
        val key = o.nonBlankString("bookKey") ?: return null
        val title = o.string("displayTitle").orEmpty().ifBlank { key }
        return AudiobookBookTimelineEntity(
            bookKey = key,
            displayTitle = title,
            bucketId = o.string("bucketId").orEmpty(),
            authorOrFolder = o.string("authorOrFolder").orEmpty(),
            trackUrisJson = o.nonBlankString("trackUrisJson") ?: "[]",
            trackDurationsMsJson = o.nonBlankString("trackDurationsMsJson") ?: "[]",
            totalDurationMs = (o.long("totalDurationMs") ?: 0L).coerceAtLeast(0L),
            currentTrackIndex = (o.int("currentTrackIndex") ?: 0).coerceAtLeast(0),
            globalPositionMs = (o.long("globalPositionMs") ?: 0L).coerceAtLeast(0L),
            statusOverride = o.nonBlankString("statusOverride"),
            coverUri = o.nonBlankString("coverUri"),
            updatedAtMs = o.long("updatedAtMs") ?: 0L
        )
    }

    private fun encodeCharacterNote(n: AudiobookCharacterNoteEntity): ImmichJsonObject = ImmichJson.obj(
        "id" to n.id,
        "bookKey" to n.bookKey,
        "characterName" to n.characterName,
        "roleOrNotes" to n.roleOrNotes,
        "firstTimestampMs" to n.firstTimestampMs,
        "createdAtMs" to n.createdAtMs,
        "updatedAtMs" to n.updatedAtMs
    )

    private fun decodeCharacterNote(o: ImmichJsonObject): AudiobookCharacterNoteEntity? {
        val bookKey = o.nonBlankString("bookKey") ?: return null
        val name = o.nonBlankString("characterName") ?: return null
        return AudiobookCharacterNoteEntity(
            id = o.long("id") ?: 0L,
            bookKey = bookKey,
            characterName = name,
            roleOrNotes = o.string("roleOrNotes").orEmpty(),
            firstTimestampMs = (o.long("firstTimestampMs") ?: 0L).coerceAtLeast(0L),
            createdAtMs = o.long("createdAtMs") ?: 0L,
            updatedAtMs = o.long("updatedAtMs") ?: 0L
        )
    }

    private fun encodeCompanionLink(l: AudiobookCompanionLinkEntity): ImmichJsonObject = ImmichJson.obj(
        "bookKey" to l.bookKey,
        "audioFolderOrUri" to l.audioFolderOrUri,
        "companionUriOrPath" to l.companionUriOrPath,
        "companionMountId" to l.companionMountId,
        "companionPath" to l.companionPath,
        "companionDisplayName" to l.companionDisplayName,
        "companionFormat" to l.companionFormat,
        "isPreTimed" to l.isPreTimed,
        "isManualOverride" to l.isManualOverride,
        "updatedAtMs" to l.updatedAtMs
    )

    private fun decodeCompanionLink(o: ImmichJsonObject): AudiobookCompanionLinkEntity? {
        val bookKey = o.nonBlankString("bookKey") ?: return null
        val uriOrPath = o.nonBlankString("companionUriOrPath") ?: return null
        return AudiobookCompanionLinkEntity(
            bookKey = bookKey,
            audioFolderOrUri = o.string("audioFolderOrUri").orEmpty(),
            companionUriOrPath = uriOrPath,
            companionMountId = o.string("companionMountId").orEmpty(),
            companionPath = o.string("companionPath").orEmpty(),
            companionDisplayName = o.string("companionDisplayName").orEmpty(),
            companionFormat = o.string("companionFormat").orEmpty(),
            isPreTimed = o.boolean("isPreTimed") ?: false,
            isManualOverride = o.boolean("isManualOverride") ?: true,
            updatedAtMs = o.long("updatedAtMs") ?: 0L
        )
    }
}
