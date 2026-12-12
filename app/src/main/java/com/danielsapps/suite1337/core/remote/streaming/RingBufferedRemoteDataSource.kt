package com.danielsapps.suite1337.core.remote.streaming

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Manages active & recently-warmed [SlidingRingBuffer] streaming sessions keyed by `(mountId, path)`
 * so ExoPlayer header/tail/body re-opens share the same circular read-ahead buffer and EOF tail cache.
 */
class RemoteStreamSessionManager(
    private val sourceOpener: (ParsedRemoteStreamUri) -> RemoteRandomAccessSource,
    private val ringCapacityBytes: Int = SlidingRingBuffer.DEFAULT_CAPACITY_BYTES,
    private val idleKeepAliveMs: Long = DEFAULT_IDLE_KEEP_ALIVE_MS
) {
    private val lock = ReentrantLock()
    private val sessions = HashMap<String, ManagedSession>()
    private val reaperLazy = lazy {
        ScheduledThreadPoolExecutor(
            1,
            ThreadFactory { r -> Thread(r, "Suite1337-StreamReaper").apply { isDaemon = true } }
        ).apply {
            setKeepAliveTime(15L, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
            removeOnCancelPolicy = true
        }
    }
    private val reaper: ScheduledThreadPoolExecutor
        get() = reaperLazy.value

    internal class ManagedSession(
        val key: String,
        val mountId: String,
        val buffer: SlidingRingBuffer,
        var refCount: Int = 0,
        var idleCloseFuture: ScheduledFuture<*>? = null,
        var closed: Boolean = false
    )

    inner class SessionLease internal constructor(
        private val managed: ManagedSession
    ) : java.io.Closeable {
        private val released = AtomicBoolean(false)
        val buffer: SlidingRingBuffer get() = managed.buffer

        override fun close() {
            if (released.compareAndSet(false, true)) {
                releaseSession(managed)
            }
        }
    }

    fun acquire(
        parsed: ParsedRemoteStreamUri,
        initialOffsetBytes: Long = 0L
    ): SessionLease {
        val key = sessionKey(parsed.mountId, parsed.virtualPath)
        val session = lock.withLock {
            val existing = sessions[key]?.takeIf { !it.closed }
            if (existing != null) {
                existing.idleCloseFuture?.cancel(false)
                existing.idleCloseFuture = null
                existing.refCount++
                existing
            } else {
                val createdSource = sourceOpener(parsed)
                val buffer = try {
                    SlidingRingBuffer(
                        source = createdSource,
                        capacityBytes = ringCapacityBytes
                    )
                } catch (t: Throwable) {
                    runCatching { createdSource.close() }
                    throw t
                }
                ManagedSession(
                    key = key,
                    mountId = parsed.mountId,
                    buffer = buffer,
                    refCount = 1
                ).also { sessions[key] = it }
            }
        }
        session.buffer.preparePosition(initialOffsetBytes)
        return SessionLease(session)
    }

    fun activeSessionCount(): Int = lock.withLock { sessions.size }

    fun evictMount(mountId: String) {
        val toClose = lock.withLock {
            val matching = sessions.values.filter { it.mountId == mountId }
            matching.forEach {
                it.idleCloseFuture?.cancel(false)
                it.idleCloseFuture = null
                it.closed = true
                sessions.remove(it.key)
            }
            matching
        }
        toClose.forEach { runCatching { it.buffer.close() } }
    }

    fun evictAll() {
        val toClose = lock.withLock {
            val all = sessions.values.toList()
            all.forEach {
                it.idleCloseFuture?.cancel(false)
                it.idleCloseFuture = null
                it.closed = true
            }
            sessions.clear()
            all
        }
        toClose.forEach { runCatching { it.buffer.close() } }
    }

    private fun releaseSession(managed: ManagedSession) {
        lock.withLock {
            if (managed.closed) return
            managed.refCount = (managed.refCount - 1).coerceAtLeast(0)
            if (managed.refCount == 0) {
                if (idleKeepAliveMs <= 0L) {
                    managed.closed = true
                    sessions.remove(managed.key)
                    runCatching { managed.buffer.close() }
                } else {
                    managed.idleCloseFuture?.cancel(false)
                    managed.idleCloseFuture = reaper.schedule({
                        val shouldClose = lock.withLock {
                            if (!managed.closed && managed.refCount == 0) {
                                managed.closed = true
                                sessions.remove(managed.key)
                                true
                            } else {
                                false
                            }
                        }
                        if (shouldClose) {
                            runCatching { managed.buffer.close() }
                        }
                    }, idleKeepAliveMs, TimeUnit.MILLISECONDS)
                }
            }
        }
    }

    companion object {
        const val DEFAULT_IDLE_KEEP_ALIVE_MS = 15_000L

        fun sessionKey(mountId: String, virtualPath: String): String =
            "$mountId::$virtualPath"
    }
}

/**
 * Seekable Media3 [DataSource] backed by a sliding read-ahead [SlidingRingBuffer] for direct NAS
 * streaming over SMB2/SMB3, SFTP, FTPS, and WebDAV without full-file pre-downloads.
 */
@OptIn(UnstableApi::class)
class RingBufferedRemoteDataSource(
    private val sessionManager: RemoteStreamSessionManager
) : BaseDataSource(/* isNetwork = */ true) {

    private var openedUri: Uri? = null
    private var lease: RemoteStreamSessionManager.SessionLease? = null
    private var currentPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        val rawUri = dataSpec.uri.toString()
        val parsed = RemoteStreamUri.parse(rawUri)
            ?: throw IOException("Unsupported remote stream URI: $rawUri")

        openedUri = dataSpec.uri
        transferInitializing(dataSpec)

        val acquired = try {
            sessionManager.acquire(parsed, initialOffsetBytes = dataSpec.position)
        } catch (io: IOException) {
            throw io
        } catch (t: Throwable) {
            throw IOException(t.message ?: "Unable to open remote media stream", t)
        }

        val totalLength = acquired.buffer.totalLengthBytes
        if (totalLength >= 0L && dataSpec.position > totalLength) {
            runCatching { acquired.close() }
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }

        lease = acquired
        currentPosition = dataSpec.position.coerceAtLeast(0L)
        bytesRemaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            totalLength >= 0L -> (totalLength - currentPosition).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val activeLease = lease ?: return C.RESULT_END_OF_INPUT

        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesRemaining).toInt()
        }
        if (toRead <= 0) return C.RESULT_END_OF_INPUT

        val bytesRead = activeLease.buffer.readAt(currentPosition, buffer, offset, toRead)
        if (bytesRead < 0) {
            if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
                bytesRemaining = 0L
            }
            return C.RESULT_END_OF_INPUT
        }

        currentPosition += bytesRead
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining = (bytesRemaining - bytesRead).coerceAtLeast(0L)
        }
        bytesTransferred(bytesRead)
        return bytesRead
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        openedUri = null
        val toClose = lease
        lease = null
        try {
            runCatching { toClose?.close() }
        } finally {
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    class Factory(
        private val sessionManager: RemoteStreamSessionManager
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            RingBufferedRemoteDataSource(sessionManager)
    }
}

/**
 * Routing [DataSource.Factory] sending `smb://`, `sftp://`, `ftps://`, and `webdav://` URIs
 * through [RingBufferedRemoteDataSource] while delegating local `file://` / `content://` / HTTP
 * URIs to Media3's [DefaultDataSource].
 */
@OptIn(UnstableApi::class)
class RemoteStreamingDataSourceFactory(
    context: Context,
    private val sessionManager: RemoteStreamSessionManager,
    private val transferListener: TransferListener? = null
) : DataSource.Factory {

    private val defaultFactory = DefaultDataSource.Factory(context.applicationContext)
    private val remoteFactory = RingBufferedRemoteDataSource.Factory(sessionManager)

    override fun createDataSource(): DataSource {
        val delegateDefault = defaultFactory.createDataSource()
        val delegateRemote = remoteFactory.createDataSource()
        transferListener?.let {
            delegateDefault.addTransferListener(it)
            delegateRemote.addTransferListener(it)
        }
        return object : DataSource {
            private var active: DataSource? = null
            private val listeners = mutableListOf<TransferListener>()

            override fun addTransferListener(transferListener: TransferListener) {
                listeners += transferListener
                delegateDefault.addTransferListener(transferListener)
                delegateRemote.addTransferListener(transferListener)
            }

            override fun open(dataSpec: DataSpec): Long {
                val chosen = if (RemoteStreamUri.isRemoteUriString(dataSpec.uri.toString())) {
                    delegateRemote
                } else {
                    delegateDefault
                }
                active = chosen
                return chosen.open(dataSpec)
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

            override fun getUri(): Uri? = active?.uri

            override fun getResponseHeaders(): Map<String, List<String>> =
                active?.responseHeaders ?: emptyMap()

            override fun close() {
                try {
                    active?.close()
                } finally {
                    active = null
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
object RemoteStreamingMediaSourceFactory {
    fun build(
        context: Context,
        sessionManager: RemoteStreamSessionManager
    ): MediaSource.Factory {
        val dsFactory = RemoteStreamingDataSourceFactory(
            context = context.applicationContext,
            sessionManager = sessionManager
        )
        return DefaultMediaSourceFactory(dsFactory, DefaultExtractorsFactory())
    }
}

/**
 * Global runtime bridge registered by [com.danielsapps.suite1337.core.di.AppContainer] so
 * [com.danielsapps.suite1337.core.player.HybridMediaPlayer],
 * [com.danielsapps.suite1337.core.storage.ScopedMediaStorage], and
 * [com.danielsapps.suite1337.core.player.ChapterExtractor] stream and seek remote URIs seamlessly.
 */
object RemoteStreamResolverRegistry {

    interface StreamDelegate {
        val sessionManager: RemoteStreamSessionManager
        fun openDirectStream(parsed: ParsedRemoteStreamUri, offsetBytes: Long): InputStream
    }

    @Volatile
    private var delegate: StreamDelegate? = null

    private val mountOverrides = ConcurrentHashMap<String, StreamDelegate>()

    fun install(streamDelegate: StreamDelegate) {
        delegate = streamDelegate
    }

    fun registerMountDelegate(mountId: String, streamDelegate: StreamDelegate) {
        mountOverrides[mountId] = streamDelegate
    }

    fun unregisterMountDelegate(mountId: String) {
        mountOverrides.remove(mountId)
    }

    fun resolveSessionManager(mountId: String? = null): RemoteStreamSessionManager? =
        (mountId?.let { mountOverrides[it] } ?: delegate)?.sessionManager

    fun openDirectInputStream(
        rawUri: String,
        offsetBytes: Long = 0L
    ): InputStream? {
        val parsed = RemoteStreamUri.parse(rawUri) ?: return null
        val target = mountOverrides[parsed.mountId] ?: delegate ?: return null
        return target.openDirectStream(parsed, offsetBytes)
    }

    /**
     * Opens a seekable kernel [ParcelFileDescriptor] backed by [SlidingRingBuffer] for LibVLC
     * fallback playback when playing remote `smb://`, `sftp://`, `ftps://`, or `webdav://` files.
     */
    fun openSeekableProxyPfd(context: Context, uri: Uri): ParcelFileDescriptor? {
        val parsed = RemoteStreamUri.parse(uri.toString()) ?: return null
        val manager = resolveSessionManager(parsed.mountId) ?: return null
        val storageManager = context.applicationContext.getSystemService(StorageManager::class.java)
            ?: return null

        val lease = manager.acquire(parsed, initialOffsetBytes = 0L)
        val handlerThread = HandlerThread("Suite1337-VlcProxy-${parsed.mountId}").apply { start() }
        val handler = Handler(handlerThread.looper)

        return try {
            storageManager.openProxyFileDescriptor(
                ParcelFileDescriptor.MODE_READ_ONLY,
                object : ProxyFileDescriptorCallback() {
                    override fun onGetSize(): Long {
                        val size = lease.buffer.totalLengthBytes
                        return if (size >= 0L) size else throw ErrnoException("stat", OsConstants.ENOENT)
                    }

                    override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                        if (size <= 0) return 0
                        return try {
                            var totalRead = 0
                            while (totalRead < size) {
                                val read = lease.buffer.readAt(
                                    position = offset + totalRead,
                                    dest = data,
                                    destOffset = totalRead,
                                    maxLength = size - totalRead
                                )
                                if (read < 0) break
                                if (read == 0) break
                                totalRead += read
                                // Return promptly once bytes are buffered so LibVLC doesn't stall
                                if (totalRead > 0) break
                            }
                            totalRead
                        } catch (t: Throwable) {
                            throw ErrnoException("read", OsConstants.EIO, t)
                        }
                    }

                    override fun onRelease() {
                        runCatching { lease.close() }
                        runCatching { handlerThread.quitSafely() }
                    }
                },
                handler
            )
        } catch (t: Throwable) {
            runCatching { lease.close() }
            runCatching { handlerThread.quitSafely() }
            throw t
        }
    }
}
