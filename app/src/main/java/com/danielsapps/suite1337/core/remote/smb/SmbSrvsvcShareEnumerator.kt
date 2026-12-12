package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ImpersonationLevel
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.security.SecurityProvider
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.NamedPipe
import com.hierynomus.smbj.share.PipeShare
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.EnumSet
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SmbEnumeratedShare(
    val name: String,
    val type: Int,
    val remark: String = ""
) {
    /** True when the share is a standard filesystem disk tree (`STYPE_DISKTREE`). */
    val isDiskTree: Boolean
        get() = (type and STYPE_TYPE_MASK) == STYPE_DISKTREE

    /** True for `$` administrative/IPC shares or shares flagged `STYPE_SPECIAL` (`0x80000000`). */
    val isAdminOrHidden: Boolean
        get() = name.endsWith("$") || (type and STYPE_SPECIAL) != 0

    companion object {
        const val STYPE_DISKTREE = 0x00000000
        const val STYPE_PRINTQ = 0x00000001
        const val STYPE_DEVICE = 0x00000002
        const val STYPE_IPC = 0x00000003
        const val STYPE_SPECIAL = 0x80000000.toInt()
        const val STYPE_TYPE_MASK = 0x0FFFFFFF
    }
}

class SmbShareEnumerationRestrictedException(
    message: String = "Server ACLs restricted automatic SMB share listing. Enter a share name manually.",
    cause: Throwable? = null
) : IOException(message, cause)

interface SmbSrvsvcPipeTransactor {
    @Throws(IOException::class)
    fun exchange(
        host: String,
        port: Int,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        bindPdu: ByteArray,
        requestPdu: ByteArray
    ): List<ByteArray>
}

/**
 * Enumerates browsable disk shares on an SMB server root (`smb://host/`) using `IPC$` +
 * MS-SRVS `srvsvc` `NetrShareEnum` Level 1 over DCE/RPC (`opnum = 15`).
 */
class SmbSrvsvcShareEnumerator(
    private val transactor: SmbSrvsvcPipeTransactor
) {
    constructor(securityProvider: SecurityProvider = HybridHardwareAesSecurityProvider()) : this(
        SmbjSrvsvcPipeTransactor(securityProvider)
    )

    suspend fun enumerateDiskSharesAsync(
        host: String,
        port: Int,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        includeHidden: Boolean = false
    ): List<SmbEnumeratedShare> = withContext(Dispatchers.IO) {
        enumerateDiskShares(host, port, config, isLocalTier, includeHidden)
    }

    fun enumerateDiskShares(
        host: String,
        port: Int,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        includeHidden: Boolean = false
    ): List<SmbEnumeratedShare> {
        val bindPdu = SmbSrvsvcRpcCodec.buildBindPdu()
        val reqPdu = SmbSrvsvcRpcCodec.buildNetrShareEnumLevel1Request(serverName = host)
        val rawFragments = try {
            transactor.exchange(
                host = host,
                port = port,
                config = config,
                isLocalTier = isLocalTier,
                bindPdu = bindPdu,
                requestPdu = reqPdu
            )
        } catch (e: SmbShareEnumerationRestrictedException) {
            throw e
        } catch (e: SMBApiException) {
            if (e.statusCode == 0xC0000022L) {
                throw SmbShareEnumerationRestrictedException(cause = e)
            }
            throw IOException("SMB IPC$ share enumeration failed: ${e.status?.name ?: e.message}", e)
        }
        val parsed = SmbSrvsvcRpcCodec.parseNetrShareEnumLevel1Response(rawFragments)
        return SmbSrvsvcRpcCodec.filterBrowsableDiskShares(parsed, includeHidden = includeHidden)
    }
}

internal class SmbjSrvsvcPipeTransactor(
    private val securityProvider: SecurityProvider
) : SmbSrvsvcPipeTransactor {

    override fun exchange(
        host: String,
        port: Int,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        bindPdu: ByteArray,
        requestPdu: ByteArray
    ): List<ByteArray> {
        val smbConfig = SmbClientConfigFactory.buildSmbConfig(
            securityProvider = securityProvider,
            isLocalTier = isLocalTier,
            dfsEnabled = false
        )
        // Always use an isolated SMBClient for IPC$ enumeration so we never close a
        // Connection/Session borrowed from SmbSessionPool or cache PipeShare as DiskShare.
        val client = SMBClient(smbConfig)
        var connection: Connection? = null
        var session: Session? = null
        var pipeShare: PipeShare? = null
        var pipe: NamedPipe? = null
        try {
            val cleanHost = SmbUriAndHostResolver.extractCleanHost(host)
                .takeIf { it.isNotBlank() }
                ?: throw IOException("Missing SMB host for IPC$ share enumeration.")
            val connectHost = SmbNetBiosHostResolver.resolveConnectHost(cleanHost, listOf(config))
            connection = client.connect(connectHost, port)
            val auth = SmbClientConfigFactory.buildAuthenticationContext(config, shareName = "IPC$")
            session = connection.authenticate(auth)
            val share = session.connectShare("IPC$")
            pipeShare = share as? PipeShare
                ?: throw IOException("IPC$ did not open as a PipeShare.")
            pipe = pipeShare.open(
                "srvsvc",
                SMB2ImpersonationLevel.Impersonation,
                EnumSet.of(
                    AccessMask.GENERIC_READ,
                    AccessMask.GENERIC_WRITE,
                    AccessMask.FILE_READ_ATTRIBUTES
                ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                EnumSet.noneOf(SMB2CreateOptions::class.java)
            )

            val bindAck = pipe.transact(bindPdu)
            if (!SmbSrvsvcRpcCodec.verifyBindAck(bindAck)) {
                throw IOException("SMB srvsvc DCE/RPC bind was rejected.")
            }

            val fragments = ArrayList<ByteArray>(2)
            val firstResp = pipe.transact(requestPdu)
            if (firstResp.isNotEmpty()) {
                fragments += firstResp
            }
            val readBuf = ByteArray(16_384)
            var guard = 0
            while (fragments.isNotEmpty() && !SmbSrvsvcRpcCodec.isLastRpcFragment(fragments.last()) && guard < 64) {
                val n = pipe.read(readBuf)
                if (n <= 0) break
                fragments += readBuf.copyOf(n)
                guard++
            }
            return fragments
        } catch (e: SMBApiException) {
            if (e.statusCode == 0xC0000022L) {
                throw SmbShareEnumerationRestrictedException(cause = e)
            }
            throw e
        } finally {
            runCatching { pipe?.close() }
            runCatching { pipeShare?.close() }
            runCatching { session?.close() }
            runCatching { connection?.close() }
            runCatching { client.close() }
        }
    }
}

/**
 * Pure-Kotlin MS-RPCE / NDR32 wire codec for `srvsvc` `NetrShareEnum` Level 1 (`opnum = 15`).
 */
object SmbSrvsvcRpcCodec {
    private const val PTYPE_REQUEST: Byte = 0
    private const val PTYPE_RESPONSE: Byte = 2
    private const val PTYPE_FAULT: Byte = 3
    private const val PTYPE_BIND: Byte = 11
    private const val PTYPE_BIND_ACK: Byte = 12
    private const val PFC_FIRST_FRAG: Byte = 0x01
    private const val PFC_LAST_FRAG: Byte = 0x02
    private const val OPNUM_NETR_SHARE_ENUM: Short = 15
    private const val ERROR_SUCCESS = 0
    private const val ERROR_ACCESS_DENIED = 5
    private const val ERROR_MORE_DATA = 234
    private const val MAX_ENTRY_GUARD = 4096

    // srvsvc UUID: 4b324fc8-1670-01d3-1278-5a47bf6ee188 v3.0 (little-endian wire layout)
    private val SRVSVC_UUID_BYTES = byteArrayOf(
        0xC8.toByte(), 0x4F, 0x32, 0x4B,
        0x70, 0x16,
        0xD3.toByte(), 0x01,
        0x12, 0x78, 0x5A, 0x47, 0xBF.toByte(), 0x6E, 0xE1.toByte(), 0x88.toByte()
    )

    // NDR32 transfer syntax: 8a885d04-1ceb-11c9-9fe8-08002b104860 v2.0 (little-endian wire layout)
    private val NDR32_UUID_BYTES = byteArrayOf(
        0x04, 0x5D, 0x88.toByte(), 0x8A.toByte(),
        0xEB.toByte(), 0x1C,
        0xC9.toByte(), 0x11,
        0x9F.toByte(), 0xE8.toByte(), 0x08, 0x00, 0x2B, 0x10, 0x48, 0x60
    )

    fun buildBindPdu(callId: Int = 1): ByteArray {
        val buf = ByteBuffer.allocate(72).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(5) // rpc_vers
        buf.put(0) // rpc_vers_minor
        buf.put(PTYPE_BIND)
        buf.put((PFC_FIRST_FRAG.toInt() or PFC_LAST_FRAG.toInt()).toByte())
        buf.put(0x10); buf.put(0x00); buf.put(0x00); buf.put(0x00) // little-endian ASCII IEEE
        buf.putShort(72) // frag_length
        buf.putShort(0) // auth_length
        buf.putInt(callId)
        buf.putShort(4280) // max_xmit_frag
        buf.putShort(4280) // max_recv_frag
        buf.putInt(0) // assoc_group_id
        buf.put(1) // n_context_elem
        buf.put(0); buf.putShort(0) // reserved
        buf.putShort(0) // p_cont_id
        buf.put(1) // n_transfer_syn
        buf.put(0) // reserved
        buf.put(SRVSVC_UUID_BYTES)
        buf.putInt(3) // srvsvc v3.0
        buf.put(NDR32_UUID_BYTES)
        buf.putInt(2) // NDR32 v2.0
        return buf.array()
    }

    fun verifyBindAck(pdu: ByteArray): Boolean {
        if (pdu.size < 32) return false
        if (pdu[0].toInt() != 5 || pdu[2] != PTYPE_BIND_ACK) return false
        val buf = ByteBuffer.wrap(pdu).order(ByteOrder.LITTLE_ENDIAN)
        val secAddrLen = buf.getShort(24).toInt() and 0xFFFF
        var offset = 26 + secAddrLen
        val rem = offset % 4
        if (rem != 0) offset += (4 - rem)
        if (offset + 8 > pdu.size) return false
        val nResults = pdu[offset].toInt() and 0xFF
        if (nResults < 1) return false
        val resultCode = buf.getShort(offset + 4).toInt() and 0xFFFF
        return resultCode == 0 // acceptance
    }

    fun isLastRpcFragment(fragment: ByteArray): Boolean {
        if (fragment.size < 4) return true
        return (fragment[3].toInt() and PFC_LAST_FRAG.toInt()) != 0
    }

    fun buildNetrShareEnumLevel1Request(
        serverName: String,
        callId: Int = 2
    ): ByteArray {
        val cleanHost = SmbUriAndHostResolver.extractCleanHost(serverName)
            .ifBlank {
                SmbUriAndHostResolver.sanitizeNdrString(serverName)
                    .removePrefix("\\\\")
                    .trim('\\', '/')
            }
        val uncChars = "\\\\$cleanHost\u0000".toByteArray(StandardCharsets.UTF_16LE)
        val charCount = uncChars.size / 2

        val stubOut = ByteArrayOutputStream(128)
        // ServerName [unique] WCHAR*
        writeIntLE(stubOut, 0x00020000) // referent id
        writeIntLE(stubOut, charCount) // maxCount
        writeIntLE(stubOut, 0) // offset
        writeIntLE(stubOut, charCount) // actualCount
        stubOut.write(uncChars)
        padTo4(stubOut)

        // SHARE_ENUM_STRUCT (Level = 1)
        writeIntLE(stubOut, 1) // Level
        writeIntLE(stubOut, 1) // SwitchIs (union discriminant)
        writeIntLE(stubOut, 0x00020004) // referent id for SHARE_INFO_1_CONTAINER
        writeIntLE(stubOut, 0) // EntriesRead
        writeIntLE(stubOut, 0) // Buffer pointer (NULL)

        // PreferedMaximumLength (MAX_PREFERRED_LENGTH)
        writeIntLE(stubOut, -1)

        // ResumeHandle [unique] DWORD*
        writeIntLE(stubOut, 0x00020008) // referent id
        writeIntLE(stubOut, 0) // resumeHandle = 0

        val stubBytes = stubOut.toByteArray()
        val fragLength = 24 + stubBytes.size
        val pdu = ByteBuffer.allocate(fragLength).order(ByteOrder.LITTLE_ENDIAN)
        pdu.put(5)
        pdu.put(0)
        pdu.put(PTYPE_REQUEST)
        pdu.put((PFC_FIRST_FRAG.toInt() or PFC_LAST_FRAG.toInt()).toByte())
        pdu.put(0x10); pdu.put(0x00); pdu.put(0x00); pdu.put(0x00)
        pdu.putShort(fragLength.toShort())
        pdu.putShort(0) // auth_length
        pdu.putInt(callId)
        pdu.putInt(stubBytes.size) // alloc_hint
        pdu.putShort(0) // p_cont_id
        pdu.putShort(OPNUM_NETR_SHARE_ENUM)
        pdu.put(stubBytes)
        return pdu.array()
    }

    fun parseNetrShareEnumLevel1Response(fragments: List<ByteArray>): List<SmbEnumeratedShare> {
        if (fragments.isEmpty()) {
            throw IOException("Empty DCE/RPC response from SMB srvsvc.")
        }
        val stubStream = ByteArrayOutputStream()
        for (frag in fragments) {
            if (frag.size < 24) throw IOException("Truncated DCE/RPC response fragment (${frag.size} bytes).")
            val ptype = frag[2]
            if (ptype == PTYPE_FAULT) {
                throw SmbShareEnumerationRestrictedException("SMB srvsvc returned DCE/RPC fault.")
            }
            if (ptype != PTYPE_RESPONSE) {
                throw IOException("Unexpected DCE/RPC packet type: $ptype")
            }
            val header = ByteBuffer.wrap(frag).order(ByteOrder.LITTLE_ENDIAN)
            val fragLen = (header.getShort(8).toInt() and 0xFFFF).coerceAtMost(frag.size)
            val authLen = header.getShort(10).toInt() and 0xFFFF
            val stubEnd = (fragLen - authLen).coerceAtLeast(24)
            stubStream.write(frag, 24, stubEnd - 24)
        }
        val stub = stubStream.toByteArray()
        val buf = ByteBuffer.wrap(stub).order(ByteOrder.LITTLE_ENDIAN)
        if (buf.remaining() < 20) {
            throw IOException("Truncated NetrShareEnum stub (${stub.size} bytes).")
        }

        val level = buf.int
        val switchIs = buf.int
        if (level != 1 || switchIs != 1) {
            throw IOException("Unexpected NetrShareEnum level ($level/$switchIs).")
        }
        val containerPtr = buf.int
        if (containerPtr == 0) {
            val status = if (buf.remaining() >= 4) readTrailingStatus(buf) else ERROR_SUCCESS
            if (status == ERROR_ACCESS_DENIED) throw SmbShareEnumerationRestrictedException()
            return emptyList()
        }
        val entriesRead = buf.int
        val arrayPtr = buf.int
        if (entriesRead <= 0 || arrayPtr == 0) {
            val status = readTrailingStatus(buf)
            if (status == ERROR_ACCESS_DENIED) throw SmbShareEnumerationRestrictedException()
            return emptyList()
        }
        if (entriesRead > MAX_ENTRY_GUARD) {
            throw IOException("Refused abnormal SMB share count: $entriesRead")
        }

        val maxCount = buf.int
        if (maxCount < entriesRead || maxCount > MAX_ENTRY_GUARD) {
            throw IOException("Malformed SMB share array count ($maxCount / $entriesRead).")
        }
        if (buf.remaining() < maxCount * 12) {
            throw IOException("Truncated SMB SHARE_INFO_1 table.")
        }

        data class RawEntry(val namePtr: Int, val type: Int, val remarkPtr: Int)
        val rawEntries = ArrayList<RawEntry>(maxCount)
        repeat(maxCount) {
            rawEntries += RawEntry(buf.int, buf.int, buf.int)
        }

        val shares = ArrayList<SmbEnumeratedShare>(entriesRead)
        for (i in 0 until maxCount) {
            val raw = rawEntries[i]
            val name = if (raw.namePtr != 0) SmbUriAndHostResolver.sanitizeNdrString(readNdrUtf16String(buf)) else ""
            val remark = if (raw.remarkPtr != 0) SmbUriAndHostResolver.sanitizeNdrString(readNdrUtf16String(buf)) else ""
            if (i < entriesRead && name.isNotBlank()) {
                shares += SmbEnumeratedShare(name = name, type = raw.type, remark = remark)
            }
        }

        val status = readTrailingStatus(buf)
        if (status == ERROR_ACCESS_DENIED) {
            throw SmbShareEnumerationRestrictedException()
        }
        if (status != ERROR_SUCCESS && status != ERROR_MORE_DATA) {
            throw IOException("NetrShareEnum failed with Win32 status $status")
        }
        return shares
    }

    fun filterBrowsableDiskShares(
        shares: List<SmbEnumeratedShare>,
        includeHidden: Boolean
    ): List<SmbEnumeratedShare> = shares
        .filter { share ->
            share.name.isNotBlank() &&
                share.isDiskTree &&
                (includeHidden || !share.isAdminOrHidden)
        }
        .distinctBy { it.name.lowercase(Locale.US) }
        .sortedBy { it.name.lowercase(Locale.US) }

    private fun readNdrUtf16String(buf: ByteBuffer): String {
        alignReadTo4(buf)
        if (buf.remaining() < 12) throw IOException("Truncated NDR string header.")
        val maxCount = buf.int
        val offset = buf.int
        val actualCount = buf.int
        if (maxCount < 0 || offset < 0 || actualCount < 0 || actualCount > 4096) {
            throw IOException("Invalid NDR string bounds.")
        }
        val byteCount = actualCount * 2
        if (buf.remaining() < byteCount) {
            throw IOException("Truncated NDR string body ($byteCount bytes).")
        }
        val raw = ByteArray(byteCount)
        buf.get(raw)
        alignReadTo4(buf)
        val decoded = raw.toString(StandardCharsets.UTF_16LE)
        return SmbUriAndHostResolver.sanitizeNdrString(decoded)
    }

    private fun alignReadTo4(buf: ByteBuffer) {
        val rem = buf.position() % 4
        if (rem != 0) {
            val skip = (4 - rem).coerceAtMost(buf.remaining())
            buf.position(buf.position() + skip)
        }
    }

    private fun readTrailingStatus(buf: ByteBuffer): Int {
        alignReadTo4(buf)
        if (buf.remaining() >= 4) {
            // Skip TotalEntries if remaining allows TotalEntries + ResumeHandlePtr + Status
            if (buf.remaining() >= 12) {
                buf.int // TotalEntries
                val resumePtr = buf.int
                if (resumePtr != 0 && buf.remaining() >= 8) {
                    buf.int // ResumeHandle value
                }
            }
            if (buf.remaining() >= 4) {
                return buf.int
            }
        }
        return ERROR_SUCCESS
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun padTo4(out: ByteArrayOutputStream) {
        val rem = out.size() % 4
        if (rem != 0) {
            repeat(4 - rem) { out.write(0) }
        }
    }
}
