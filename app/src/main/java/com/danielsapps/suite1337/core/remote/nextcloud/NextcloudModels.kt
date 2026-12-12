package com.danielsapps.suite1337.core.remote.nextcloud

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonElement
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure-Kotlin marker annotation matching `@Serializable` semantics with zero extra Gradle deps.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class Serializable

@Serializable
data class OcsMeta(
    val status: String,
    val statuscode: Int,
    val message: String = ""
) : java.io.Serializable {
    val isOk: Boolean get() = status.equals("ok", ignoreCase = true) || statuscode in 100..299
}

@Serializable
data class OcsEnvelope<T>(
    val meta: OcsMeta,
    val data: T? = null
) : java.io.Serializable

@Serializable
data class OcsResponse<T>(
    val ocs: OcsEnvelope<T>
) : java.io.Serializable

class NextcloudNotConfiguredException(
    message: String = "Nextcloud is not configured."
) : IOException(message)

class NextcloudOcsException(
    val httpStatusCode: Int,
    val ocsStatusCode: Int? = null,
    override val message: String
) : IOException(message)

class NextcloudQuotaExceededException(
    message: String = "Nextcloud storage quota exceeded (HTTP 507)."
) : IOException(message)

class NextcloudEtagConflictException(
    val remoteEtag: String? = null,
    message: String = "Nextcloud resource changed on server (HTTP 412)."
) : IOException(message)

class NextcloudLockedException(
    message: String = "Nextcloud file is locked (HTTP 423)."
) : IOException(message)

class NextcloudLoginExpiredException(
    message: String = "Nextcloud Login Flow v2 session expired."
) : IOException(message)

object NextcloudSharePermissionBitmask {
    const val READ = 1
    const val UPDATE = 2
    const val CREATE = 4
    const val DELETE = 8
    const val SHARE = 16
    const val ALL = READ or UPDATE or CREATE or DELETE or SHARE // 31
    const val FILE_DROP_UPLOAD_ONLY = CREATE // 4

    fun isFileDrop(permissions: Int): Boolean =
        permissions == FILE_DROP_UPLOAD_ONLY

    fun has(permissions: Int, flag: Int): Boolean =
        (permissions and flag) == flag

    fun toggle(permissions: Int, flag: Int, enabled: Boolean): Int =
        if (enabled) (permissions or flag) else (permissions and flag.inv())
}

enum class NextcloudShareType(val code: Int) {
    USER(0),
    GROUP(1),
    PUBLIC_LINK(3),
    EMAIL(4),
    FEDERATED(6),
    CIRCLE(7),
    TALK(10);

    companion object {
        fun fromCode(code: Int): NextcloudShareType =
            entries.firstOrNull { it.code == code } ?: PUBLIC_LINK
    }
}

@Serializable
data class NextcloudLoginFlowSession(
    val serverRootUrl: String,
    val loginUrl: String,
    val pollEndpoint: String,
    val pollToken: String
) : java.io.Serializable

@Serializable
data class NextcloudLoginFlowCredentials(
    val serverRootUrl: String,
    val loginName: String,
    val appPassword: String
) : java.io.Serializable

@Serializable
data class NextcloudCapabilities(
    val serverVersion: String = "",
    val productName: String = "Nextcloud",
    val davChunkingVersion: String = "1.0",
    val filesSharingEnabled: Boolean = true,
    val publicLinksEnabled: Boolean = true,
    val fileDropUploadOnlyEnabled: Boolean = true,
    val federatedSharingEnabled: Boolean = true,
    val talkSharingEnabled: Boolean = false,
    val trashbinEnabled: Boolean = true,
    val versionsEnabled: Boolean = true,
    val previewsEnabled: Boolean = true,
    val activityEnabled: Boolean = true,
    val notesEnabled: Boolean = true,
    val musicSubsonicEnabled: Boolean = false,
    val taskProcessingEnabled: Boolean = false,
    val maxPreviewWidth: Int = 2048,
    val maxPreviewHeight: Int = 2048,
    val fetchedAtMs: Long = 0L
) : java.io.Serializable {
    val supportsChunkingV2: Boolean
        get() = davChunkingVersion.isNotBlank() && davChunkingVersion != "0"
}

@Serializable
data class NextcloudUserQuota(
    val userId: String = "",
    val displayName: String = "",
    val email: String = "",
    val usedBytes: Long = 0L,
    val freeBytes: Long? = null,
    val totalBytes: Long? = null,
    val isUnlimited: Boolean = false
) : java.io.Serializable

@Serializable
data class NextcloudShare(
    val id: String,
    val shareType: NextcloudShareType,
    val path: String = "",
    val url: String = "",
    val token: String = "",
    val shareWith: String = "",
    val shareWithDisplayName: String = "",
    val permissions: Int = NextcloudSharePermissionBitmask.READ,
    val passwordProtected: Boolean = false,
    val expiration: String = "",
    val hideDownload: Boolean = false,
    val label: String = "",
    val note: String = "",
    val stimeEpochSec: Long = 0L
) : java.io.Serializable {
    val isFileDrop: Boolean
        get() = shareType == NextcloudShareType.PUBLIC_LINK &&
            NextcloudSharePermissionBitmask.isFileDrop(permissions)
}

@Serializable
data class NextcloudCreateShareRequest(
    val path: String,
    val shareType: NextcloudShareType,
    val shareWith: String? = null,
    val permissions: Int = NextcloudSharePermissionBitmask.READ,
    val password: String? = null,
    val expireDate: String? = null,
    val hideDownload: Boolean? = null,
    val publicUpload: Boolean? = null,
    val label: String? = null,
    val note: String? = null
) : java.io.Serializable

@Serializable
data class NextcloudUpdateShareRequest(
    val shareId: String,
    val permissions: Int? = null,
    val password: String? = null,
    val expireDate: String? = null,
    val hideDownload: Boolean? = null,
    val label: String? = null,
    val note: String? = null
) : java.io.Serializable

@Serializable
data class NextcloudSharee(
    val label: String,
    val shareWith: String,
    val shareType: NextcloudShareType,
    val shareWithAdditionalInfo: String = ""
) : java.io.Serializable

@Serializable
data class NextcloudActivityItem(
    val activityId: Long,
    val app: String = "",
    val type: String = "",
    val subject: String = "",
    val message: String = "",
    val objectName: String = "",
    val datetimeIso: String = "",
    val link: String = ""
) : java.io.Serializable

@Serializable
data class NextcloudTrashItem(
    val trashFileName: String,
    val originalFileName: String,
    val originalLocation: String,
    val deletionEpochSec: Long,
    val sizeBytes: Long,
    val isDirectory: Boolean,
    val contentType: String? = null,
    val remoteFileId: String? = null,
    val hrefPath: String
) : java.io.Serializable

@Serializable
data class NextcloudFileVersion(
    val fileId: String,
    val versionId: String,
    val hrefPath: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val contentType: String? = null
) : java.io.Serializable

@Serializable
data class NextcloudNote(
    val id: Long,
    val title: String,
    val content: String,
    val category: String = "",
    val favorite: Boolean = false,
    val modifiedEpochSec: Long = 0L,
    val etag: String = "",
    val readonly: Boolean = false,
    val hasPendingOfflineSave: Boolean = false
) : java.io.Serializable

@Serializable
data class NextcloudTaskTypeSpec(
    val id: String,
    val name: String,
    val description: String = "",
    val inputShapeKeys: List<String> = emptyList()
) : java.io.Serializable

@Serializable
data class NextcloudScheduledTask(
    val id: Long,
    val taskType: String,
    val status: String,
    val outputSummary: String = ""
) : java.io.Serializable

object NextcloudUrlUtils {
    const val NOTES_MOUNT_ID = "nextcloud_notes"
    const val PHOTOS_VIRTUAL_ROOT = "/Photos"

    private val KNOWN_SUFFIX_MARKERS = listOf(
        "/remote.php/",
        "/index.php/",
        "/ocs/",
        "/status.php"
    )

    fun normalizeServerRoot(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val norm = SmartEndpointNormalizer.normalize(
            serviceId = com.danielsapps.suite1337.core.remote.auth.RemoteServiceId.NEXTCLOUD,
            rawInput = trimmed,
            tier = 1
        )
        if (norm.isValid) {
            return norm.normalizedUrl
        }
        val schemeFixed = when {
            trimmed.startsWith("davs://", ignoreCase = true) -> "https://" + trimmed.substring(7)
            trimmed.startsWith("dav://", ignoreCase = true) -> "http://" + trimmed.substring(6)
            "://" !in trimmed -> "https://$trimmed"
            else -> trimmed
        }
        val uri = runCatching { URI(schemeFixed) }.getOrNull() ?: return schemeFixed.trimEnd('/')
        val path = uri.rawPath.orEmpty()
        var cleanPath = path.trimEnd('/')
        for (marker in KNOWN_SUFFIX_MARKERS) {
            val idx = cleanPath.indexOf(marker, ignoreCase = true)
            if (idx >= 0) {
                cleanPath = cleanPath.substring(0, idx).trimEnd('/')
                break
            }
        }
        val host = uri.host ?: return schemeFixed.trimEnd('/')
        val hostPart = if (':' in host && !host.startsWith("[")) "[$host]" else host
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty().ifBlank { "https" }
        val port = uri.port
        val defaultPort = if (scheme == "https") 443 else 80
        val portPart = if (port in 1..65535 && port != defaultPort) ":$port" else ""
        return "$scheme://$hostPart$portPart$cleanPath"
    }

    fun encodeSegment(segment: String): String =
        URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun encodeQuery(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    fun encodeDavPath(path: String): String {
        val cleaned = path.trim().trim('/')
        if (cleaned.isEmpty()) return ""
        return cleaned.split('/')
            .filter { it.isNotBlank() && it != "." }
            .joinToString("/") { encodeSegment(it) }
    }

    fun loginFlowInitUrl(rootUrl: String): String =
        "${normalizeServerRoot(rootUrl)}/index.php/login/v2"

    fun capabilitiesUrl(rootUrl: String): String =
        "${normalizeServerRoot(rootUrl)}/ocs/v2.php/cloud/capabilities?format=json"

    fun userInfoUrl(rootUrl: String): String =
        "${normalizeServerRoot(rootUrl)}/ocs/v2.php/cloud/user?format=json"

    fun deleteAppPasswordUrl(rootUrl: String): String =
        "${normalizeServerRoot(rootUrl)}/ocs/v2.php/core/apppassword?format=json"

    fun davFilesBaseUrl(rootUrl: String, userId: String): String =
        "${normalizeServerRoot(rootUrl)}/remote.php/dav/files/${encodeSegment(userId)}"

    fun davPhotosBaseUrl(rootUrl: String, userId: String): String =
        "${normalizeServerRoot(rootUrl)}/remote.php/dav/photos/${encodeSegment(userId)}"

    fun davUploadsBaseUrl(rootUrl: String, userId: String): String =
        "${normalizeServerRoot(rootUrl)}/remote.php/dav/uploads/${encodeSegment(userId)}"

    fun davTrashbinUrl(rootUrl: String, userId: String): String =
        "${normalizeServerRoot(rootUrl)}/remote.php/dav/trashbin/${encodeSegment(userId)}/trash/"

    fun davTrashbinRestoreUrl(rootUrl: String, userId: String, trashFileName: String): String =
        "${normalizeServerRoot(rootUrl)}/remote.php/dav/trashbin/${encodeSegment(userId)}/restore/${encodeSegment(trashFileName)}"

    fun davVersionsCollectionUrl(rootUrl: String, userId: String, fileId: String): String =
        "${normalizeServerRoot(rootUrl)}/remote.php/dav/versions/${encodeSegment(userId)}/versions/${encodeSegment(fileId)}/"

    fun davVersionsRestoreUrl(rootUrl: String, userId: String): String =
        "${normalizeServerRoot(rootUrl)}/remote.php/dav/versions/${encodeSegment(userId)}/restore/target"

    fun davSearchRootUrl(rootUrl: String): String =
        "${normalizeServerRoot(rootUrl)}/remote.php/dav/"

    fun previewUrl(
        rootUrl: String,
        fileId: String,
        width: Int = 256,
        height: Int = 256,
        aspectMaintain: Boolean = true
    ): String {
        val aFlag = if (aspectMaintain) 1 else 0
        return "${normalizeServerRoot(rootUrl)}/index.php/core/preview" +
            "?fileId=${encodeQuery(fileId)}&x=$width&y=$height&a=$aFlag"
    }

    fun sharesUrl(rootUrl: String, path: String? = null, reshares: Boolean = true): String {
        val base = "${normalizeServerRoot(rootUrl)}/ocs/v2.php/apps/files_sharing/api/v1/shares?format=json"
        return buildString {
            append(base)
            append("&reshares=").append(if (reshares) "true" else "false")
            if (!path.isNullOrBlank()) {
                append("&path=").append(encodeQuery(path))
            }
        }
    }

    fun shareByIdUrl(rootUrl: String, shareId: String): String =
        "${normalizeServerRoot(rootUrl)}/ocs/v2.php/apps/files_sharing/api/v1/shares/${encodeSegment(shareId)}?format=json"

    fun shareesUrl(
        rootUrl: String,
        search: String,
        itemType: String = "file",
        perPage: Int = 25
    ): String =
        "${normalizeServerRoot(rootUrl)}/ocs/v2.php/apps/files_sharing/api/v1/sharees" +
            "?format=json&search=${encodeQuery(search)}&itemType=${encodeQuery(itemType)}&perPage=$perPage"

    fun activityUrl(rootUrl: String, objectId: String? = null, limit: Int = 40): String {
        val base = "${normalizeServerRoot(rootUrl)}/ocs/v2.php/apps/activity/api/v2/activity"
        return if (!objectId.isNullOrBlank()) {
            "$base/filter?format=json&object_type=files&object_id=${encodeQuery(objectId)}&limit=$limit"
        } else {
            "$base?format=json&limit=$limit"
        }
    }

    fun notesBaseUrl(rootUrl: String): String =
        "${normalizeServerRoot(rootUrl)}/index.php/apps/notes/api/v1/notes"

    fun subsonicMusicEndpoint(rootUrl: String): String =
        "${normalizeServerRoot(rootUrl)}/index.php/apps/music/subsonic"

    fun taskProcessingTypesUrl(rootUrl: String): String =
        "${normalizeServerRoot(rootUrl)}/ocs/v2.php/taskprocessing/tasktypes?format=json"

    fun taskProcessingScheduleUrl(rootUrl: String): String =
        "${normalizeServerRoot(rootUrl)}/ocs/v2.php/taskprocessing/schedule?format=json"

    fun taskProcessingTaskUrl(rootUrl: String, taskId: Long): String =
        "${normalizeServerRoot(rootUrl)}/ocs/v2.php/taskprocessing/task/$taskId?format=json"
}

/**
 * Pure-Kotlin JSON parser for Nextcloud OCS v2, Login Flow v2, Shares, Activity, Notes & TaskProcessing.
 */
object NextcloudJsonCodec {

    fun <T> parseOcsResponse(rawJson: String, dataParser: (ImmichJsonElement?) -> T?): OcsResponse<T> {
        val root = ImmichJson.parseObjectOrNull(rawJson)
            ?: throw NextcloudOcsException(500, null, "Malformed OCS JSON response.")
        val ocsObj = root.obj("ocs")
            ?: throw NextcloudOcsException(500, null, "Missing 'ocs' envelope in Nextcloud response.")
        val metaObj = ocsObj.obj("meta")
        val meta = OcsMeta(
            status = metaObj?.string("status").orEmpty().ifBlank { "failure" },
            statuscode = metaObj?.int("statuscode") ?: 500,
            message = metaObj?.string("message").orEmpty()
        )
        val parsedData = if (meta.isOk) dataParser(ocsObj["data"]) else null
        return OcsResponse(ocs = OcsEnvelope(meta = meta, data = parsedData))
    }

    fun parseLoginFlowInit(serverRootUrl: String, rawJson: String): NextcloudLoginFlowSession? {
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        val loginUrl = root.nonBlankString("login") ?: return null
        val poll = root.obj("poll") ?: return null
        val endpoint = poll.nonBlankString("endpoint") ?: return null
        val token = poll.nonBlankString("token") ?: return null
        return NextcloudLoginFlowSession(
            serverRootUrl = NextcloudUrlUtils.normalizeServerRoot(serverRootUrl),
            loginUrl = loginUrl,
            pollEndpoint = endpoint,
            pollToken = token
        )
    }

    fun parseLoginFlowPoll(rawJson: String): NextcloudLoginFlowCredentials? {
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        val server = root.nonBlankString("server") ?: return null
        val loginName = root.nonBlankString("loginName") ?: return null
        val appPassword = root.nonBlankString("appPassword") ?: return null
        return NextcloudLoginFlowCredentials(
            serverRootUrl = NextcloudUrlUtils.normalizeServerRoot(server),
            loginName = loginName,
            appPassword = appPassword
        )
    }

    fun parseCapabilitiesResponse(rawJson: String, nowMs: Long = System.currentTimeMillis()): OcsResponse<NextcloudCapabilities> {
        return parseOcsResponse(rawJson) { el ->
            val data = el as? ImmichJsonObject ?: return@parseOcsResponse null
            val versionObj = data.obj("version")
            val versionStr = versionObj?.nonBlankString("string")
                ?: listOfNotNull(versionObj?.int("major"), versionObj?.int("minor"), versionObj?.int("micro")).joinToString(".")
            val caps = data.obj("capabilities") ?: ImmichJsonObject(emptyMap())
            val theming = caps.obj("theming")
            val dav = caps.obj("dav")
            val files = caps.obj("files")
            val sharing = caps.obj("files_sharing")
            val publicLink = sharing?.obj("public")
            val uploadOnly = publicLink?.obj("upload_only") ?: publicLink
            val fed = sharing?.obj("federation")
            val core = caps.obj("core")
            val activity = caps.obj("activity")
            val notes = caps.obj("notes")
            val music = caps.obj("music")
            val assistant = caps.obj("assistant")
            val taskProc = caps.obj("taskprocessing")

            val chunkingVersion = dav?.nonBlankString("chunking")
                ?: files?.nonBlankString("chunked_upload")
                ?: "1.0"
            val trashbinEnabled = caps["files_trashbin"] != null ||
                files?.boolean("undelete") == true ||
                dav?.boolean("trashbin") == true
            val versionsEnabled = caps["files_versions"] != null ||
                files?.boolean("versioning") == true ||
                dav?.boolean("versions") == true
            val previewsEnabled = core?.obj("reference-api")?.boolean("enabled") != false &&
                (core?.obj("previews")?.boolean("enabled") ?: files?.boolean("bigfilechunking") ?: true)
            val musicSubsonic = music != null &&
                (music.string("api_version") != null || music.boolean("subsonic") != false)
            val taskProcessingEnabled = taskProc != null || assistant?.boolean("enabled") == true

            NextcloudCapabilities(
                serverVersion = versionStr,
                productName = theming?.nonBlankString("productName")
                    ?: theming?.nonBlankString("name")
                    ?: "Nextcloud",
                davChunkingVersion = chunkingVersion,
                filesSharingEnabled = sharing?.boolean("api_enabled") ?: true,
                publicLinksEnabled = publicLink?.boolean("enabled") ?: true,
                fileDropUploadOnlyEnabled = uploadOnly?.boolean("enabled") ?: true,
                federatedSharingEnabled = fed?.boolean("outgoing") ?: true,
                talkSharingEnabled = caps["spreed"] != null || sharing?.boolean("talk") == true,
                trashbinEnabled = trashbinEnabled,
                versionsEnabled = versionsEnabled,
                previewsEnabled = previewsEnabled,
                activityEnabled = activity != null,
                notesEnabled = notes != null,
                musicSubsonicEnabled = musicSubsonic,
                taskProcessingEnabled = taskProcessingEnabled,
                maxPreviewWidth = core?.obj("previews")?.int("max_x") ?: 2048,
                maxPreviewHeight = core?.obj("previews")?.int("max_y") ?: 2048,
                fetchedAtMs = nowMs
            )
        }
    }

    fun parseUserQuotaResponse(rawJson: String): OcsResponse<NextcloudUserQuota> {
        return parseOcsResponse(rawJson) { el ->
            val data = el as? ImmichJsonObject ?: return@parseOcsResponse null
            val quotaObj = data.obj("quota")
            val used = quotaObj?.long("used")?.coerceAtLeast(0L) ?: 0L
            val rawFree = quotaObj?.long("free")
            val rawTotal = quotaObj?.long("total")
            val rawQuota = quotaObj?.long("quota")
            // Nextcloud uses -3 for unlimited and -2 for unknown
            val isUnlimited = rawQuota == -3L || rawFree == -3L || rawTotal == -3L
            val freeBytes = if (isUnlimited) null else rawFree?.takeIf { it >= 0L }
            val totalBytes = if (isUnlimited) {
                null
            } else {
                rawTotal?.takeIf { it > 0L }
                    ?: rawQuota?.takeIf { it > 0L }
                    ?: if (freeBytes != null) used + freeBytes else null
            }
            NextcloudUserQuota(
                userId = data.nonBlankString("id").orEmpty(),
                displayName = data.nonBlankString("display-name") ?: data.nonBlankString("displayname").orEmpty(),
                email = data.nonBlankString("email").orEmpty(),
                usedBytes = used,
                freeBytes = freeBytes,
                totalBytes = totalBytes,
                isUnlimited = isUnlimited
            )
        }
    }

    fun parseShareObject(obj: ImmichJsonObject): NextcloudShare? {
        val id = obj.nonBlankString("id") ?: obj.long("id")?.toString() ?: return null
        val typeCode = obj.int("share_type") ?: NextcloudShareType.PUBLIC_LINK.code
        val passwordVal = obj.string("password")
        val hasPassword = !passwordVal.isNullOrBlank() || obj.boolean("is_password_protected") == true
        return NextcloudShare(
            id = id,
            shareType = NextcloudShareType.fromCode(typeCode),
            path = obj.string("path").orEmpty(),
            url = obj.string("url").orEmpty(),
            token = obj.string("token").orEmpty(),
            shareWith = obj.string("share_with").orEmpty(),
            shareWithDisplayName = obj.string("share_with_displayname").orEmpty(),
            permissions = obj.int("permissions") ?: NextcloudSharePermissionBitmask.READ,
            passwordProtected = hasPassword,
            expiration = obj.string("expiration").orEmpty(),
            hideDownload = obj.int("hide_download") == 1 || obj.boolean("hide_download") == true,
            label = obj.string("label").orEmpty(),
            note = obj.string("note").orEmpty(),
            stimeEpochSec = obj.long("stime") ?: 0L
        )
    }

    fun parseSharesListResponse(rawJson: String): OcsResponse<List<NextcloudShare>> =
        parseOcsResponse(rawJson) { el ->
            when (el) {
                is ImmichJsonArray -> el.objects().mapNotNull(::parseShareObject)
                is ImmichJsonObject -> listOfNotNull(parseShareObject(el))
                else -> emptyList()
            }
        }

    fun parseSingleShareResponse(rawJson: String): OcsResponse<NextcloudShare> =
        parseOcsResponse(rawJson) { el ->
            (el as? ImmichJsonObject)?.let(::parseShareObject)
        }

    fun parseShareesResponse(rawJson: String): OcsResponse<List<NextcloudSharee>> =
        parseOcsResponse(rawJson) { el ->
            val data = el as? ImmichJsonObject ?: return@parseOcsResponse emptyList()
            val out = ArrayList<NextcloudSharee>()
            fun collectFrom(obj: ImmichJsonObject?) {
                if (obj == null) return
                for (bucket in listOf("users", "groups", "remotes", "emails", "circles", "rooms")) {
                    val arr = obj.array(bucket)?.objects().orEmpty()
                    for (item in arr) {
                        val valueObj = item.obj("value") ?: continue
                        val shareWith = valueObj.nonBlankString("shareWith") ?: continue
                        val typeCode = valueObj.int("shareType") ?: when (bucket) {
                            "users" -> NextcloudShareType.USER.code
                            "groups" -> NextcloudShareType.GROUP.code
                            "remotes" -> NextcloudShareType.FEDERATED.code
                            "emails" -> NextcloudShareType.EMAIL.code
                            "circles" -> NextcloudShareType.CIRCLE.code
                            "rooms" -> NextcloudShareType.TALK.code
                            else -> NextcloudShareType.USER.code
                        }
                        out += NextcloudSharee(
                            label = item.nonBlankString("label") ?: shareWith,
                            shareWith = shareWith,
                            shareType = NextcloudShareType.fromCode(typeCode),
                            shareWithAdditionalInfo = valueObj.string("shareWithAdditionalInfo").orEmpty()
                        )
                    }
                }
            }
            collectFrom(data.obj("exact"))
            collectFrom(data)
            out.distinctBy { "${it.shareType.code}:${it.shareWith}" }
        }

    fun parseActivityListResponse(rawJson: String): OcsResponse<List<NextcloudActivityItem>> =
        parseOcsResponse(rawJson) { el ->
            val arr = el as? ImmichJsonArray ?: return@parseOcsResponse emptyList()
            arr.objects().mapNotNull { obj ->
                val id = obj.long("activity_id") ?: return@mapNotNull null
                NextcloudActivityItem(
                    activityId = id,
                    app = obj.string("app").orEmpty(),
                    type = obj.string("type").orEmpty(),
                    subject = obj.string("subject").orEmpty(),
                    message = obj.string("message").orEmpty(),
                    objectName = obj.string("object_name").orEmpty(),
                    datetimeIso = obj.string("datetime").orEmpty(),
                    link = obj.string("link").orEmpty()
                )
            }
        }

    fun parseNoteObject(obj: ImmichJsonObject): NextcloudNote? {
        val id = obj.long("id") ?: return null
        return NextcloudNote(
            id = id,
            title = obj.string("title").orEmpty(),
            content = obj.string("content").orEmpty(),
            category = obj.string("category").orEmpty(),
            favorite = obj.boolean("favorite") ?: false,
            modifiedEpochSec = obj.long("modified") ?: 0L,
            etag = obj.string("etag").orEmpty().trim('"'),
            readonly = obj.boolean("readonly") ?: false
        )
    }

    fun parseNotesList(rawJson: String): List<NextcloudNote> =
        ImmichJson.parseArrayOrNull(rawJson)?.objects()?.mapNotNull(::parseNoteObject).orEmpty()

    fun parseTaskTypesResponse(rawJson: String): OcsResponse<List<NextcloudTaskTypeSpec>> =
        parseOcsResponse(rawJson) { el ->
            val data = el as? ImmichJsonObject ?: return@parseOcsResponse emptyList()
            val types = data.obj("types") ?: data
            val out = ArrayList<NextcloudTaskTypeSpec>()
            for ((key, value) in types.fields) {
                val obj = value as? ImmichJsonObject ?: continue
                val id = obj.nonBlankString("id") ?: key
                val name = obj.nonBlankString("name") ?: id
                val desc = obj.string("description").orEmpty()
                val inputShape = obj.obj("inputShape")?.fields?.keys?.toList().orEmpty()
                out += NextcloudTaskTypeSpec(
                    id = id,
                    name = name,
                    description = desc,
                    inputShapeKeys = inputShape
                )
            }
            out.sortedBy { it.name.lowercase(Locale.US) }
        }

    fun parseScheduledTaskResponse(rawJson: String): OcsResponse<NextcloudScheduledTask> =
        parseOcsResponse(rawJson) { el ->
            val data = el as? ImmichJsonObject ?: return@parseOcsResponse null
            val task = data.obj("task") ?: data
            val id = task.long("id") ?: return@parseOcsResponse null
            val outputObj = task.obj("output")
            val outputText = outputObj?.fields?.values?.joinToString("\n") { v ->
                ImmichJson.stringify(v).trim('"')
            }.orEmpty()
            NextcloudScheduledTask(
                id = id,
                taskType = task.string("type").orEmpty(),
                status = task.string("status").orEmpty().ifBlank { "STATUS_UNKNOWN" },
                outputSummary = outputText
            )
        }

    fun buildCreateShareFormBody(req: NextcloudCreateShareRequest): String {
        val params = ArrayList<Pair<String, String>>()
        params += "path" to req.path
        params += "shareType" to req.shareType.code.toString()
        if (!req.shareWith.isNullOrBlank()) {
            params += "shareWith" to req.shareWith
        }
        params += "permissions" to req.permissions.toString()
        if (!req.password.isNullOrBlank()) {
            params += "password" to req.password
        }
        if (!req.expireDate.isNullOrBlank()) {
            params += "expireDate" to req.expireDate
        }
        if (req.hideDownload != null) {
            params += "hideDownload" to (if (req.hideDownload) "true" else "false")
        }
        if (req.publicUpload != null) {
            params += "publicUpload" to (if (req.publicUpload) "true" else "false")
        }
        if (!req.label.isNullOrBlank()) {
            params += "label" to req.label
        }
        if (!req.note.isNullOrBlank()) {
            params += "note" to req.note
        }
        return params.joinToString("&") { (k, v) ->
            "${NextcloudUrlUtils.encodeQuery(k)}=${NextcloudUrlUtils.encodeQuery(v)}"
        }
    }

    fun buildUpdateShareFormBody(req: NextcloudUpdateShareRequest): String {
        val params = ArrayList<Pair<String, String>>()
        req.permissions?.let { params += "permissions" to it.toString() }
        req.password?.let { params += "password" to it }
        req.expireDate?.let { params += "expireDate" to it }
        req.hideDownload?.let { params += "hideDownload" to (if (it) "true" else "false") }
        req.label?.let { params += "label" to it }
        req.note?.let { params += "note" to it }
        return params.joinToString("&") { (k, v) ->
            "${NextcloudUrlUtils.encodeQuery(k)}=${NextcloudUrlUtils.encodeQuery(v)}"
        }
    }
}
