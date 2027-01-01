package com.danielsapps.suite1337.core.backup.telephony

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SyncTechXmlStreamingCodecTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `smses round trip keeps parts before addrs, group addresses, emojis, entities, and large streaming base64`() {
        val largeAttachment = ByteArray(160 * 1024).also { Random(1337L).nextBytes(it) }
        val sms = SmsMessageRecord(
            protocol = 0,
            address = "+15550199",
            dateMs = 1_735_000_000_123L,
            type = 1,
            subject = "Hi & <Welcome>",
            body = "Quote \"test\" & 'apos' <tag>\nLine2 \uD83D\uDE00 \uD83D\uDE80",
            toa = "145",
            scToa = "145",
            serviceCenter = "+15550000",
            read = 1,
            status = -1,
            locked = 0,
            dateSentMs = 1_735_000_000_000L,
            subId = 2,
            contactName = "Kestrel Contact"
        )
        val mms = MmsMessageRecord(
            dateMs = 1_735_000_123_000L,
            dateSentMs = 1_735_000_122_000L,
            msgBox = 1,
            mId = "mid-42",
            trId = "proto:rcs_msg_alpha_001",
            subject = "Group pic",
            ctT = "application/vnd.wap.multipart.related",
            textOnly = 0,
            subId = 2,
            restricted = "1",
            contactName = "Group Chat",
            address = "+15550101~+15550102",
            parts = listOf(
                MmsPartRecord(seq = 0, contentType = "text/plain", text = "Check this photo \uD83D\uDE00"),
                MmsPartRecord(
                    seq = 1,
                    contentType = "image/jpeg",
                    name = "sunset.jpg",
                    contentLocation = "sunset.jpg",
                    binarySource = MmsBinarySource.InlineBytes(largeAttachment)
                )
            ),
            addrs = listOf(
                MmsAddressRecord("+15550101", MmsAddressRecord.TYPE_FROM, 106),
                MmsAddressRecord("+15550102", MmsAddressRecord.TYPE_TO, 106)
            )
        )

        val xmlBytes = ByteArrayOutputStream().use { bos ->
            SyncTechXmlStreamWriter.writeSmses(
                output = bos,
                count = 2,
                backupSetUuid = "set-uuid-1",
                backupDateMs = 1_735_000_500_000L,
                type = TelephonyBackupType.FULL,
                smsSequence = sequenceOf(sms),
                mmsSequence = sequenceOf(mms),
                includeMmsMedia = true
            )
            bos.toByteArray()
        }
        val xmlStr = xmlBytes.toString(StandardCharsets.UTF_8)

        // Strict SyncTech ordering: <parts> must appear before <addrs>
        val partsIdx = xmlStr.indexOf("<parts>")
        val addrsIdx = xmlStr.indexOf("<addrs>")
        assertTrue("<parts> must exist", partsIdx > 0)
        assertTrue("<addrs> must exist", addrsIdx > 0)
        assertTrue("<parts> must strictly precede <addrs>", partsIdx < addrsIdx)
        assertTrue("Supplementary emoji should be numeric XML entity", xmlStr.contains("&#128512;"))
        assertTrue("Restricted attribute must be preserved", xmlStr.contains("restricted=\"1\""))

        val partTempDir = tempFolder.newFolder("decoded_parts")
        val readSms = mutableListOf<SmsMessageRecord>()
        val readMms = mutableListOf<MmsMessageRecord>()
        var header: TelephonyXmlHeader? = null
        SyncTechXmlStreamReader.readSmses(
            input = ByteArrayInputStream(xmlBytes),
            partTempDir = partTempDir,
            onHeader = { header = it },
            onSms = { readSms += it },
            onMms = { readMms += it }
        )

        assertEquals(2, header?.count)
        assertEquals(TelephonyBackupType.FULL, header?.type)
        assertEquals(1, readSms.size)
        assertEquals(sms.body, readSms[0].body)
        assertEquals(sms.subject, readSms[0].subject)
        assertEquals(sms.address, readSms[0].address)
        assertEquals(sms.dateMs, readSms[0].dateMs)
        assertEquals(sms.subId, readSms[0].subId)

        assertEquals(1, readMms.size)
        val parsedMms = readMms[0]
        assertEquals("+15550101~+15550102", parsedMms.address)
        assertEquals("1", parsedMms.restricted)
        assertEquals("proto:rcs_msg_alpha_001", parsedMms.trId)
        assertEquals(2, parsedMms.parts.size)
        assertEquals("Check this photo \uD83D\uDE00", parsedMms.parts[0].text)
        val binFile = (parsedMms.parts[1].binarySource as MmsBinarySource.TempFile).file
        assertArrayEquals(largeAttachment, binFile.readBytes())
    }

    @Test
    fun `legacy surrogate pair entities and missing mms address synthesize cleanly`() {
        val legacyXml = """
            <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
            <smses count="2" backup_set="legacy-1" backup_date="1735000000000" type="full">
              <sms protocol="0" address="+15550111" date="1735000000000" type="1" subject="null" body="Legacy grin &#55357;&#56832;!" read="1" status="-1" locked="0" date_sent="0" sub_id="-1" readable_date="Dec 23, 2024" contact_name="Test" />
              <mms date="1735000005000" date_sent="1735000004000" msg_box="1" tr_id="smsbr-rcs_xyz" restricted="0" ct_t="application/vnd.wap.multipart.related">
                <parts>
                  <part seq="0" ct="text/plain" text="Older RCS export without address attr" />
                </parts>
                <addrs>
                  <addr address="insert-address-token" type="151" charset="106" />
                  <addr address="+15550122" type="137" charset="106" />
                  <addr address="+15550133" type="151" charset="106" />
                </addrs>
              </mms>
            </smses>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val smsList = mutableListOf<SmsMessageRecord>()
        val mmsList = mutableListOf<MmsMessageRecord>()
        SyncTechXmlStreamReader.readSmses(
            input = ByteArrayInputStream(legacyXml),
            partTempDir = null,
            onSms = { smsList += it },
            onMms = { mmsList += it }
        )

        assertEquals("Legacy grin \uD83D\uDE00!", smsList.single().body)
        assertEquals("+15550122~+15550133", mmsList.single().address)
        assertEquals("0", mmsList.single().restricted)
    }

    @Test
    fun `rcs proto prefix rewrites to smsbr and deduplicates across both prefixes`() {
        assertEquals("smsbr-abc123", TelephonyBackupRules.rewriteProtoTrIdForRestore("proto:abc123"))
        assertEquals("smsbr-abc123", TelephonyBackupRules.rewriteProtoTrIdForRestore("smsbr-abc123"))
        assertEquals("legacy_tr_9", TelephonyBackupRules.rewriteProtoTrIdForRestore("legacy_tr_9"))

        val mmsProto = MmsMessageRecord(dateMs = 1_735_000_000_000L, trId = "proto:shared-id-77", address = "+15550144")
        val mmsSmsbr = MmsMessageRecord(dateMs = 1_735_000_000_000L, trId = "smsbr-shared-id-77", address = "+15550144")
        assertEquals(
            TelephonyBackupRules.canonicalTrId(mmsProto.trId),
            TelephonyBackupRules.canonicalTrId(mmsSmsbr.trId)
        )
        assertEquals(
            TelephonyBackupRules.dedupKeyForMms(mmsProto),
            TelephonyBackupRules.dedupKeyForMms(mmsSmsbr)
        )

        val idx = TelephonyDedupIndex()
        idx.addMms(mmsProto)
        assertTrue(idx.containsMms(mmsSmsbr))
        assertFalse(idx.containsMms(MmsMessageRecord(dateMs = 1_735_000_000_000L, trId = "proto:other-id", address = "+15550144")))
    }

    @Test
    fun `calls xml round trip preserves all SyncTech call attributes`() {
        val calls = listOf(
            CallLogRecord(
                number = "+15550155",
                durationSec = 247L,
                dateMs = 1_735_000_999_000L,
                type = 2,
                presentation = 1,
                subscriptionId = "1",
                subscriptionComponentName = "com.android.phone/TelephonyConnectionService",
                postDialDigits = ";123#",
                contactName = "Kestrel Dispatch"
            )
        )
        val xmlBytes = ByteArrayOutputStream().use { bos ->
            SyncTechXmlStreamWriter.writeCalls(
                output = bos,
                count = calls.size,
                backupSetUuid = "calls-uuid-1",
                backupDateMs = 1_735_001_000_000L,
                callsSequence = calls.asSequence()
            )
            bos.toByteArray()
        }
        val parsed = mutableListOf<CallLogRecord>()
        var header: TelephonyXmlHeader? = null
        SyncTechXmlStreamReader.readCalls(
            input = ByteArrayInputStream(xmlBytes),
            onHeader = { header = it },
            onCall = { parsed += it }
        )
        assertEquals(1, header?.count)
        assertEquals(1, parsed.size)
        assertEquals(calls[0].number, parsed[0].number)
        assertEquals(calls[0].durationSec, parsed[0].durationSec)
        assertEquals(calls[0].dateMs, parsed[0].dateMs)
        assertEquals(calls[0].type, parsed[0].type)
        assertEquals(calls[0].subscriptionId, parsed[0].subscriptionId)
        assertEquals(calls[0].subscriptionComponentName, parsed[0].subscriptionComponentName)
        assertEquals(calls[0].postDialDigits, parsed[0].postDialDigits)
        assertEquals(calls[0].contactName, parsed[0].contactName)
    }
}
