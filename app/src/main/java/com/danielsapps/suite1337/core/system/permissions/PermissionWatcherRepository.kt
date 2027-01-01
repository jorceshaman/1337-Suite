package com.danielsapps.suite1337.core.system.permissions

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.data.local.PackagePermissionSnapshotEntity
import com.danielsapps.suite1337.data.local.PermissionWatcherDao
import com.danielsapps.suite1337.data.local.PermissionWatcherEventEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class PermissionWatcherEventType(@param:StringRes @get:StringRes val labelRes: Int) {
    INSTALLED(R.string.perm_pilot_event_installed),
    UPDATED(R.string.perm_pilot_event_updated),
    PERMISSION_CHANGED(R.string.perm_pilot_event_perm_changed),
    REMOVED(R.string.perm_pilot_event_removed);

    companion object {
        fun fromStored(raw: String?): PermissionWatcherEventType =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: PERMISSION_CHANGED
    }
}

interface PermissionWatcherStore {
    suspend fun getAllSnapshots(): List<PackagePermissionSnapshotEntity>
    suspend fun getSnapshot(profileKey: String): PackagePermissionSnapshotEntity?
    suspend fun upsertSnapshot(snapshot: PackagePermissionSnapshotEntity)
    suspend fun upsertSnapshots(snapshots: List<PackagePermissionSnapshotEntity>)
    suspend fun deleteSnapshot(profileKey: String)
    suspend fun deleteSnapshotsChunked(profileKeys: List<String>)
    fun observeEvents(limit: Int = 500): Flow<List<PermissionWatcherEventEntity>>
    suspend fun getRecentEvents(limit: Int = 500): List<PermissionWatcherEventEntity>
    suspend fun insertEvent(event: PermissionWatcherEventEntity)
    suspend fun insertEvents(events: List<PermissionWatcherEventEntity>)
    suspend fun clearEvents()
    suspend fun pruneEventsBefore(beforeMs: Long): Int
}

class RoomPermissionWatcherStore(private val dao: PermissionWatcherDao) : PermissionWatcherStore {
    override suspend fun getAllSnapshots(): List<PackagePermissionSnapshotEntity> = dao.getAllSnapshots()
    override suspend fun getSnapshot(profileKey: String): PackagePermissionSnapshotEntity? = dao.getSnapshot(profileKey)
    override suspend fun upsertSnapshot(snapshot: PackagePermissionSnapshotEntity) = dao.upsertSnapshot(snapshot)
    override suspend fun upsertSnapshots(snapshots: List<PackagePermissionSnapshotEntity>) = dao.upsertSnapshots(snapshots)
    override suspend fun deleteSnapshot(profileKey: String) = dao.deleteSnapshot(profileKey)
    override suspend fun deleteSnapshotsChunked(profileKeys: List<String>) = dao.deleteSnapshotsChunked(profileKeys)
    override fun observeEvents(limit: Int): Flow<List<PermissionWatcherEventEntity>> = dao.observeEvents(limit)
    override suspend fun getRecentEvents(limit: Int): List<PermissionWatcherEventEntity> = dao.getRecentEvents(limit)
    override suspend fun insertEvent(event: PermissionWatcherEventEntity) { dao.insertEvent(event) }
    override suspend fun insertEvents(events: List<PermissionWatcherEventEntity>) = dao.insertEvents(events)
    override suspend fun clearEvents() = dao.clearEvents()
    override suspend fun pruneEventsBefore(beforeMs: Long): Int = dao.pruneEventsBefore(beforeMs)
}

/**
 * Pure-JVM snapshot codec and diff engine backing [PermissionWatcherRepository].
 */
object PermissionSnapshotDiffEngine {

    fun toSnapshot(record: AppPermissionRecord, nowMs: Long): PackagePermissionSnapshotEntity {
        val requested = record.requestedPermissions.map { it.name }.distinct().sorted()
        val granted = record.requestedPermissions.filter { it.isGranted }.map { it.name }.distinct().sorted()
        val special = record.specialAccesses
            .filter { it.state == SpecialAccessGrantState.GRANTED }
            .map { it.kind.name }
            .distinct()
            .sorted()
        return PackagePermissionSnapshotEntity(
            profileKey = record.profileKey,
            packageName = record.packageName,
            profileUserId = record.profileUserId,
            appLabel = record.appLabel,
            versionName = record.versionName,
            versionCode = record.versionCode,
            isSystemApp = record.isSystemApp,
            requestedPermsCsv = encodeSet(requested),
            grantedPermsCsv = encodeSet(granted),
            specialGrantedCsv = encodeSet(special),
            updatedAtMs = nowMs
        )
    }

    fun diffSnapshotPair(
        previous: PackagePermissionSnapshotEntity?,
        current: PackagePermissionSnapshotEntity,
        nowMs: Long
    ): PermissionWatcherEventEntity? {
        if (previous == null) {
            val req = decodeSet(current.requestedPermsCsv)
            val granted = decodeSet(current.grantedPermsCsv)
            val dangerousCount = req.count { PermissionClassifier.isDangerousRuntimePermission(it) }
            return PermissionWatcherEventEntity(
                profileKey = current.profileKey,
                packageName = current.packageName,
                appLabel = current.appLabel,
                eventType = PermissionWatcherEventType.INSTALLED.name,
                oldVersionName = null,
                newVersionName = current.versionName,
                oldVersionCode = null,
                newVersionCode = current.versionCode,
                addedPermsCsv = encodeSet(req.sorted()),
                removedPermsCsv = "",
                grantedPermsCsv = encodeSet(granted.sorted()),
                revokedPermsCsv = "",
                addedDangerousCount = dangerousCount,
                occurredAtMs = nowMs
            )
        }

        val prevReq = decodeSet(previous.requestedPermsCsv)
        val currReq = decodeSet(current.requestedPermsCsv)
        val prevGranted = decodeSet(previous.grantedPermsCsv)
        val currGranted = decodeSet(current.grantedPermsCsv)
        val prevSpecial = decodeSet(previous.specialGrantedCsv)
        val currSpecial = decodeSet(current.specialGrantedCsv)

        val addedReq = (currReq - prevReq).sorted()
        val removedReq = (prevReq - currReq).sorted()
        val newlyGranted = ((currGranted - prevGranted) + (currSpecial - prevSpecial).map { "SPECIAL:$it" }).sorted()
        val newlyRevoked = ((prevGranted - currGranted) + (prevSpecial - currSpecial).map { "SPECIAL:$it" }).sorted()

        val versionChanged = previous.versionCode != current.versionCode || previous.versionName != current.versionName
        val permChanged = addedReq.isNotEmpty() || removedReq.isNotEmpty() || newlyGranted.isNotEmpty() || newlyRevoked.isNotEmpty()
        if (!versionChanged && !permChanged) return null

        val eventType = if (versionChanged) {
            PermissionWatcherEventType.UPDATED
        } else {
            PermissionWatcherEventType.PERMISSION_CHANGED
        }
        val addedDangerous = addedReq.count { PermissionClassifier.isDangerousRuntimePermission(it) }

        return PermissionWatcherEventEntity(
            profileKey = current.profileKey,
            packageName = current.packageName,
            appLabel = current.appLabel,
            eventType = eventType.name,
            oldVersionName = previous.versionName,
            newVersionName = current.versionName,
            oldVersionCode = previous.versionCode,
            newVersionCode = current.versionCode,
            addedPermsCsv = encodeSet(addedReq),
            removedPermsCsv = encodeSet(removedReq),
            grantedPermsCsv = encodeSet(newlyGranted),
            revokedPermsCsv = encodeSet(newlyRevoked),
            addedDangerousCount = addedDangerous,
            occurredAtMs = nowMs
        )
    }

    fun buildRemovedEvent(
        previous: PackagePermissionSnapshotEntity,
        nowMs: Long
    ): PermissionWatcherEventEntity {
        val prevReq = decodeSet(previous.requestedPermsCsv)
        val prevGranted = decodeSet(previous.grantedPermsCsv)
        return PermissionWatcherEventEntity(
            profileKey = previous.profileKey,
            packageName = previous.packageName,
            appLabel = previous.appLabel,
            eventType = PermissionWatcherEventType.REMOVED.name,
            oldVersionName = previous.versionName,
            newVersionName = null,
            oldVersionCode = previous.versionCode,
            newVersionCode = null,
            addedPermsCsv = "",
            removedPermsCsv = encodeSet(prevReq.sorted()),
            grantedPermsCsv = "",
            revokedPermsCsv = encodeSet(prevGranted.sorted()),
            addedDangerousCount = 0,
            occurredAtMs = nowMs
        )
    }

    fun encodeSet(items: Collection<String>): String =
        items.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted().joinToString("\n")

    fun decodeSet(encoded: String): Set<String> {
        if (encoded.isBlank()) return emptySet()
        return encoded.split('\n', ',')
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toCollection(LinkedHashSet())
    }
}

class PermissionWatcherRepository(
    private val store: PermissionWatcherStore,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()

    fun observeEvents(limit: Int = 500): Flow<List<PermissionWatcherEventEntity>> = store.observeEvents(limit)

    suspend fun getRecentEvents(limit: Int = 500): List<PermissionWatcherEventEntity> = withContext(Dispatchers.IO) {
        store.getRecentEvents(limit)
    }

    suspend fun clearEvents() = withContext(Dispatchers.IO) {
        mutex.withLock { store.clearEvents() }
    }

    /**
     * Compares [currentApps] against stored baseline snapshots.
     * On the very first scan (empty snapshot table), seeds baseline silently with zero spurious events.
     */
    suspend fun syncFullScan(
        currentApps: List<AppPermissionRecord>,
        nowMs: Long = clockMs()
    ): List<PermissionWatcherEventEntity> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val previousList = store.getAllSnapshots()
            val newSnapshots = currentApps.map { PermissionSnapshotDiffEngine.toSnapshot(it, nowMs) }
            if (previousList.isEmpty()) {
                if (newSnapshots.isNotEmpty()) {
                    store.upsertSnapshots(newSnapshots)
                }
                return@withLock emptyList()
            }

            val previousByKey = previousList.associateBy { it.profileKey }
            val currentKeys = newSnapshots.mapTo(HashSet()) { it.profileKey }
            val events = mutableListOf<PermissionWatcherEventEntity>()
            val toUpsert = mutableListOf<PackagePermissionSnapshotEntity>()

            for (snap in newSnapshots) {
                val prev = previousByKey[snap.profileKey]
                val evt = PermissionSnapshotDiffEngine.diffSnapshotPair(prev, snap, nowMs)
                if (evt != null) {
                    events += evt
                    toUpsert += snap
                } else if (prev == null || prev.appLabel != snap.appLabel) {
                    toUpsert += snap
                }
            }

            val removedSnapshots = previousList.filter { it.profileKey !in currentKeys }
            for (removed in removedSnapshots) {
                events += PermissionSnapshotDiffEngine.buildRemovedEvent(removed, nowMs)
            }

            if (toUpsert.isNotEmpty()) store.upsertSnapshots(toUpsert)
            if (removedSnapshots.isNotEmpty()) store.deleteSnapshotsChunked(removedSnapshots.map { it.profileKey })
            if (events.isNotEmpty()) store.insertEvents(events)
            store.pruneEventsBefore(nowMs - RETENTION_MAX_AGE_MS)
            events
        }
    }

    suspend fun recordBroadcastChange(
        action: String,
        packageName: String,
        isReplacing: Boolean,
        currentRecord: AppPermissionRecord?,
        profileUserId: Int = 0,
        nowMs: Long = clockMs()
    ): PermissionWatcherEventEntity? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val key = "${profileUserId}:$packageName"
            val previous = store.getSnapshot(key)
            when (action) {
                ACTION_PACKAGE_REMOVED -> {
                    if (isReplacing) return@withLock null
                    if (previous == null) return@withLock null
                    val evt = PermissionSnapshotDiffEngine.buildRemovedEvent(previous, nowMs)
                    store.deleteSnapshot(key)
                    store.insertEvent(evt)
                    evt
                }
                ACTION_PACKAGE_ADDED, ACTION_PACKAGE_REPLACED -> {
                    val rec = currentRecord ?: return@withLock null
                    val snap = PermissionSnapshotDiffEngine.toSnapshot(rec, nowMs)
                    val evt = PermissionSnapshotDiffEngine.diffSnapshotPair(previous, snap, nowMs)
                    store.upsertSnapshot(snap)
                    if (evt != null) store.insertEvent(evt)
                    evt
                }
                else -> null
            }
        }
    }

    suspend fun recordManualPermissionChange(
        updatedRecord: AppPermissionRecord,
        nowMs: Long = clockMs()
    ): PermissionWatcherEventEntity? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val previous = store.getSnapshot(updatedRecord.profileKey)
            val snap = PermissionSnapshotDiffEngine.toSnapshot(updatedRecord, nowMs)
            val evt = if (previous != null) {
                PermissionSnapshotDiffEngine.diffSnapshotPair(previous, snap, nowMs)
            } else {
                null
            }
            store.upsertSnapshot(snap)
            if (evt != null) store.insertEvent(evt)
            evt
        }
    }

    companion object {
        const val ACTION_PACKAGE_ADDED = "android.intent.action.PACKAGE_ADDED"
        const val ACTION_PACKAGE_REPLACED = "android.intent.action.PACKAGE_REPLACED"
        const val ACTION_PACKAGE_REMOVED = "android.intent.action.PACKAGE_REMOVED"
        const val RETENTION_MAX_AGE_MS = 180L * 86_400_000L
    }
}

/**
 * Posts a single-slot silent low-priority notification (`tag = null`) when an app update adds
 * new dangerous permissions and the user opted into silent Watcher alerts.
 */
object PermissionWatcherSilentAlertNotifier {
    const val CHANNEL_ID = "permission_watcher_alerts"
    const val NOTIFICATION_ID = 0x1337B1

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.perm_pilot_watcher_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.perm_pilot_watcher_channel_desc)
                setSound(null, null)
                enableVibration(false)
            }
        )
    }

    @SuppressLint("MissingPermission")
    fun postDangerousPermissionsAdded(context: Context, event: PermissionWatcherEventEntity) {
        if (event.addedDangerousCount <= 0) return
        val nmCompat = NotificationManagerCompat.from(context)
        if (!nmCompat.areNotificationsEnabled()) return
        ensureChannel(context)
        val launchIntent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val body = context.resources.getQuantityString(
            R.plurals.perm_pilot_watcher_alert_body,
            event.addedDangerousCount,
            event.newVersionName.orEmpty(),
            event.addedDangerousCount
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_qs_sync_now)
            .setContentTitle(context.getString(R.string.perm_pilot_watcher_alert_title, event.appLabel))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nmCompat.notify(null, NOTIFICATION_ID, notif) }
    }
}
