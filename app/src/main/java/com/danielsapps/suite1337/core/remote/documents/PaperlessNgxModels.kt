package com.danielsapps.suite1337.core.remote.documents

import java.io.File
import java.io.IOException

class PaperlessNotConfiguredException(
    message: String = "Paperless-ngx is not configured."
) : IOException(message)

class PaperlessUnreachableException(
    message: String = "Paperless-ngx is unreachable.",
    cause: Throwable? = null
) : IOException(message, cause)

class PaperlessHttpException(
    val statusCode: Int,
    message: String = "Paperless-ngx returned HTTP $statusCode"
) : IOException(message)

data class PaperlessTag(
    val id: Int,
    val name: String,
    val colorHex: String? = null,
    val documentCount: Int = 0
)

data class PaperlessCorrespondent(
    val id: Int,
    val name: String,
    val documentCount: Int = 0
)

data class PaperlessDocumentType(
    val id: Int,
    val name: String,
    val documentCount: Int = 0
)

data class PaperlessDocument(
    val id: Int,
    val title: String,
    val originalFileName: String,
    val created: String,
    val added: String,
    val correspondentId: Int?,
    val documentTypeId: Int?,
    val tagIds: List<Int>,
    val archiveSerialNumber: Int?,
    val pageCount: Int?,
    val contentSnippet: String
)

data class PaperlessPage<T>(
    val count: Int,
    val hasNext: Boolean,
    val nextPage: Int?,
    val results: List<T>
)

data class PaperlessMetadataCatalogs(
    val tags: List<PaperlessTag> = emptyList(),
    val correspondents: List<PaperlessCorrespondent> = emptyList(),
    val documentTypes: List<PaperlessDocumentType> = emptyList()
)

data class PaperlessUploadRequest(
    val file: File,
    val displayFileName: String,
    val mimeType: String = "application/pdf",
    val title: String = "",
    val correspondentId: Int? = null,
    val documentTypeId: Int? = null,
    val tagIds: List<Int> = emptyList()
)

data class PaperlessTaskStatus(
    val taskId: String,
    val status: String,
    val result: String = "",
    val relatedDocumentId: Int? = null
) {
    val isPending: Boolean
        get() = status.equals("PENDING", ignoreCase = true) ||
            status.equals("STARTED", ignoreCase = true) ||
            status.equals("RECEIVED", ignoreCase = true)

    val isSuccess: Boolean
        get() = status.equals("SUCCESS", ignoreCase = true)

    val isFailure: Boolean
        get() = status.equals("FAILURE", ignoreCase = true) ||
            status.equals("REVOKED", ignoreCase = true)
}

/**
 * Pure-Kotlin JSON parser for Paperless-ngx REST API payloads.
 */
object PaperlessNgxParser {

    fun parseDocumentsPage(json: String, currentPage: Int): PaperlessPage<PaperlessDocument> {
        val root = MinimalJsonReader.parseObject(json)
            ?: return PaperlessPage(count = 0, hasNext = false, nextPage = null, results = emptyList())
        val count = MinimalJsonReader.asInt(root["count"]) ?: 0
        val nextUrl = MinimalJsonReader.asString(root["next"])
        val nextPage = nextUrl?.let { extractPageParam(it) ?: (currentPage + 1) }
        val results = MinimalJsonReader.asArray(root["results"]).mapNotNull { item ->
            val obj = MinimalJsonReader.asObject(item) ?: return@mapNotNull null
            val id = MinimalJsonReader.asInt(obj["id"]) ?: return@mapNotNull null
            val title = MinimalJsonReader.asString(obj["title"]).orEmpty().ifBlank { "Document #$id" }
            val originalName = MinimalJsonReader.asString(obj["original_file_name"]).orEmpty()
                .ifBlank { "$title.pdf" }
            val created = MinimalJsonReader.asString(obj["created_date"])
                ?: MinimalJsonReader.asString(obj["created"]).orEmpty()
            val added = MinimalJsonReader.asString(obj["added"]).orEmpty()
            val tagIds = MinimalJsonReader.asArray(obj["tags"]).mapNotNull { MinimalJsonReader.asInt(it) }
            val rawContent = MinimalJsonReader.asString(obj["content"]).orEmpty()
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(220)
            PaperlessDocument(
                id = id,
                title = title,
                originalFileName = originalName,
                created = created,
                added = added,
                correspondentId = MinimalJsonReader.asInt(obj["correspondent"]),
                documentTypeId = MinimalJsonReader.asInt(obj["document_type"]),
                tagIds = tagIds,
                archiveSerialNumber = MinimalJsonReader.asInt(obj["archive_serial_number"]),
                pageCount = MinimalJsonReader.asInt(obj["page_count"]),
                contentSnippet = rawContent
            )
        }
        return PaperlessPage(
            count = count,
            hasNext = !nextUrl.isNullOrBlank(),
            nextPage = if (!nextUrl.isNullOrBlank()) nextPage else null,
            results = results
        )
    }

    fun parseTags(json: String): List<PaperlessTag> {
        val root = MinimalJsonReader.parseObject(json) ?: return emptyList()
        return MinimalJsonReader.asArray(root["results"]).mapNotNull { item ->
            val obj = MinimalJsonReader.asObject(item) ?: return@mapNotNull null
            val id = MinimalJsonReader.asInt(obj["id"]) ?: return@mapNotNull null
            val name = MinimalJsonReader.asString(obj["name"])?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            PaperlessTag(
                id = id,
                name = name,
                colorHex = MinimalJsonReader.asString(obj["color"])?.takeIf { it.isNotBlank() },
                documentCount = MinimalJsonReader.asInt(obj["document_count"]) ?: 0
            )
        }
    }

    fun parseCorrespondents(json: String): List<PaperlessCorrespondent> {
        val root = MinimalJsonReader.parseObject(json) ?: return emptyList()
        return MinimalJsonReader.asArray(root["results"]).mapNotNull { item ->
            val obj = MinimalJsonReader.asObject(item) ?: return@mapNotNull null
            val id = MinimalJsonReader.asInt(obj["id"]) ?: return@mapNotNull null
            val name = MinimalJsonReader.asString(obj["name"])?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            PaperlessCorrespondent(
                id = id,
                name = name,
                documentCount = MinimalJsonReader.asInt(obj["document_count"]) ?: 0
            )
        }
    }

    fun parseDocumentTypes(json: String): List<PaperlessDocumentType> {
        val root = MinimalJsonReader.parseObject(json) ?: return emptyList()
        return MinimalJsonReader.asArray(root["results"]).mapNotNull { item ->
            val obj = MinimalJsonReader.asObject(item) ?: return@mapNotNull null
            val id = MinimalJsonReader.asInt(obj["id"]) ?: return@mapNotNull null
            val name = MinimalJsonReader.asString(obj["name"])?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            PaperlessDocumentType(
                id = id,
                name = name,
                documentCount = MinimalJsonReader.asInt(obj["document_count"]) ?: 0
            )
        }
    }

    fun parsePostDocumentTaskId(rawResponse: String): String {
        val trimmed = rawResponse.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith('"')) {
            return (MinimalJsonReader.parse(trimmed) as? String).orEmpty().trim()
        }
        if (trimmed.startsWith('{')) {
            val obj = MinimalJsonReader.parseObject(trimmed)
            val candidate = MinimalJsonReader.asString(obj?.get("task_id"))
                ?: MinimalJsonReader.asString(obj?.get("id"))
            return candidate.orEmpty().trim()
        }
        return trimmed.trim('"')
    }

    fun parseTaskStatus(json: String, fallbackTaskId: String): PaperlessTaskStatus? {
        val parsed = MinimalJsonReader.parse(json) ?: return null
        val obj = when (parsed) {
            is List<*> -> MinimalJsonReader.asObject(parsed.firstOrNull())
            is Map<*, *> -> @Suppress("UNCHECKED_CAST") (parsed as Map<String, Any?>)
            else -> null
        } ?: return null
        val taskId = MinimalJsonReader.asString(obj["task_id"]).orEmpty().ifBlank { fallbackTaskId }
        val status = MinimalJsonReader.asString(obj["status"]).orEmpty().ifBlank { "PENDING" }
        val result = MinimalJsonReader.asString(obj["result"]).orEmpty()
        val relatedDocId = MinimalJsonReader.asInt(obj["related_document"])
            ?: MinimalJsonReader.asString(obj["related_document"])?.trim()?.toIntOrNull()
        return PaperlessTaskStatus(
            taskId = taskId,
            status = status,
            result = result,
            relatedDocumentId = relatedDocId
        )
    }

    private fun extractPageParam(url: String): Int? {
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return null
        return query.split('&')
            .firstOrNull { it.startsWith("page=") }
            ?.removePrefix("page=")
            ?.toIntOrNull()
    }
}
