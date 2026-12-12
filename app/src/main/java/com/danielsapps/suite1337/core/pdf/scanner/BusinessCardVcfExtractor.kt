package com.danielsapps.suite1337.core.pdf.scanner

import android.content.Intent
import android.provider.ContactsContract
import com.danielsapps.suite1337.core.ai.local.OcrTextRegion
import java.util.Locale

/**
 * Editable contact fields parsed from a scanned business card via `PP-OCR`.
 */
data class BusinessCardContact(
    val fullName: String = "",
    val givenName: String = "",
    val familyName: String = "",
    val jobTitle: String = "",
    val company: String = "",
    val phones: List<String> = emptyList(),
    val emails: List<String> = emptyList(),
    val urls: List<String> = emptyList(),
    val address: String = "",
    val notes: String = ""
)

/**
 * Pure-JVM business card OCR parser -> vCard 3.0 / 4.0 (`.vcf`) serializer + Android Contacts
 * insert-intent builder.
 */
object BusinessCardVcfExtractor {

    private val EMAIL_REGEX = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val URL_REGEX = Regex("""(?:https?://|www\.)[^\s,;<>]+|\b[A-Za-z0-9\-]+\.(?:com|org|net|io|co|ai|edu|gov|biz|dev|app|info|us|uk|de|fr|jp|ca|au)(?:/[^\s,;<>]*)?""", RegexOption.IGNORE_CASE)
    private val PHONE_REGEX = Regex("""(?:\+?\d[\d\s\-().]{6,}\d)""")
    private val PHONE_LABEL_PREFIX = Regex("""^(?:t|tel|p|ph|phone|m|mob|mobile|c|cell|f|fax|o|office|dir|direct)[:.\s]+""", RegexOption.IGNORE_CASE)
    private val TITLE_KEYWORDS = setOf(
        "ceo", "cto", "cfo", "coo", "cio", "vp", "president", "director", "manager",
        "engineer", "developer", "architect", "designer", "analyst", "consultant",
        "founder", "partner", "owner", "associate", "lead", "head", "specialist",
        "coordinator", "attorney", "counsel", "doctor", "dr.", "professor", "advisor",
        "accountant", "realtor", "broker", "sales", "marketing", "operations", "product",
        "executive", "officer", "scientist", "researcher", "supervisor", "principal"
    )
    private val COMPANY_SUFFIX_KEYWORDS = setOf(
        "inc", "inc.", "llc", "ltd", "ltd.", "corp", "corp.", "corporation", "co.",
        "company", "group", "holdings", "partners", "studios", "studio", "labs", "lab",
        "technologies", "technology", "tech", "systems", "solutions", "services",
        "gmbh", "sarl", "plc", "ag", "ventures", "media", "consulting", "agency", "clinic"
    )
    private val ADDRESS_KEYWORDS = Regex(
        """\b(?:st|street|ave|avenue|blvd|boulevard|rd|road|dr|drive|ln|lane|way|suite|ste|apt|floor|fl|po box|p\.o\. box|parkway|pkwy|plaza|square|highway|hwy)\b|\b\d{5}(?:-\d{4})?\b""",
        RegexOption.IGNORE_CASE
    )

    fun extractContactFromOcr(
        fullText: String,
        regions: List<OcrTextRegion> = emptyList()
    ): BusinessCardContact {
        val rawLines = if (regions.isNotEmpty()) {
            regions.sortedWith(compareBy<OcrTextRegion> { it.topNorm }.thenBy { it.leftNorm })
                .map { it.text.trim() }
        } else {
            fullText.split(Regex("""\r?\n""")).map { it.trim() }
        }.filter { it.isNotEmpty() }

        val emails = LinkedHashSet<String>()
        val urls = LinkedHashSet<String>()
        val phones = LinkedHashSet<String>()
        val addressLines = ArrayList<String>()
        val remaining = ArrayList<String>()

        for (line in rawLines) {
            var leftover = line

            EMAIL_REGEX.findAll(line).forEach { m ->
                emails += m.value.trim().lowercase(Locale.US)
                leftover = leftover.replace(m.value, " ")
            }

            URL_REGEX.findAll(leftover).forEach { m ->
                val rawUrl = m.value.trim().trimEnd('.', ',')
                if (!rawUrl.contains('@')) {
                    val normalized = if (rawUrl.startsWith("http://", true) || rawUrl.startsWith("https://", true)) {
                        rawUrl
                    } else {
                        "https://$rawUrl"
                    }
                    urls += normalized
                    leftover = leftover.replace(m.value, " ")
                }
            }

            PHONE_REGEX.findAll(leftover).forEach { m ->
                val digits = m.value.filter(Char::isDigit)
                if (digits.length in 7..15) {
                    val formatted = m.value.trim().replace(Regex("""\s+"""), " ")
                    // Skip bare zip codes or street numbers that happened to match 7 digits
                    val isAddressLine = ADDRESS_KEYWORDS.containsMatchIn(line) && digits.length <= 9
                    if (!isAddressLine) {
                        phones += formatted
                        leftover = leftover.replace(m.value, " ")
                    }
                }
            }

            val cleaned = leftover.replace(PHONE_LABEL_PREFIX, "")
                .replace(Regex("""^(?:e|email|mail|w|web|website|url|a|addr|address)[:.\s]+""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""[|•·]+"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
                .trimEnd(',', ';', '-')

            if (cleaned.isEmpty()) continue
            if (ADDRESS_KEYWORDS.containsMatchIn(cleaned) && (cleaned.any(Char::isDigit) || cleaned.contains(','))) {
                addressLines += cleaned
            } else {
                remaining += cleaned
            }
        }

        var jobTitle = ""
        var company = ""
        var fullName = ""

        val unclassified = ArrayList<String>()
        for (line in remaining) {
            val lower = line.lowercase(Locale.US)
            val words = lower.split(Regex("""[\s,/&]+""")).filter { it.isNotEmpty() }
            when {
                jobTitle.isEmpty() && words.any { it in TITLE_KEYWORDS } -> jobTitle = line
                company.isEmpty() && words.any { it in COMPANY_SUFFIX_KEYWORDS } -> company = line
                else -> unclassified += line
            }
        }

        // First human-looking 2-4 word alphabetic line becomes Full Name
        val nameIdx = unclassified.indexOfFirst { cand ->
            val parts = cand.split(Regex("""\s+""")).filter { it.isNotEmpty() }
            parts.size in 2..4 && cand.none(Char::isDigit) && parts.all { p -> p.any(Char::isLetter) }
        }.takeIf { it >= 0 } ?: unclassified.indexOfFirst { cand ->
            cand.none(Char::isDigit) && cand.length in 3..42
        }

        if (nameIdx >= 0) {
            fullName = unclassified.removeAt(nameIdx)
        }
        if (company.isEmpty() && unclassified.isNotEmpty()) {
            company = unclassified.removeAt(0)
        }
        if (addressLines.isEmpty() && unclassified.any { it.any(Char::isDigit) && it.contains(',') }) {
            addressLines += unclassified.first { it.any(Char::isDigit) && it.contains(',') }
        }
        val extraNotes = unclassified.filterNot { it in addressLines }.joinToString("\n")

        val (given, family) = splitName(fullName)
        return BusinessCardContact(
            fullName = fullName,
            givenName = given,
            familyName = family,
            jobTitle = jobTitle,
            company = company,
            phones = phones.toList(),
            emails = emails.toList(),
            urls = urls.toList(),
            address = addressLines.joinToString(", "),
            notes = extraNotes
        )
    }

    private fun splitName(fullName: String): Pair<String, String> {
        val parts = fullName.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        return when {
            parts.isEmpty() -> "" to ""
            parts.size == 1 -> parts[0] to ""
            else -> parts.dropLast(1).joinToString(" ") to parts.last()
        }
    }

    /**
     * Serializes [contact] into standards-compliant vCard 4.0 (default) or vCard 3.0 `.vcf` text.
     */
    fun toVcardString(contact: BusinessCardContact, version4: Boolean = true): String {
        val fn = contact.fullName.trim()
        val given = contact.givenName.ifBlank { splitName(fn).first }
        val family = contact.familyName.ifBlank { splitName(fn).second }
        return buildString {
            append("BEGIN:VCARD\r\n")
            append(if (version4) "VERSION:4.0\r\n" else "VERSION:3.0\r\n")
            if (fn.isNotEmpty()) {
                append("FN:").append(escVcard(fn)).append("\r\n")
            }
            if (family.isNotEmpty() || given.isNotEmpty()) {
                append("N:").append(escVcard(family)).append(';').append(escVcard(given)).append(";;;\r\n")
            }
            if (contact.company.isNotBlank()) {
                append("ORG:").append(escVcard(contact.company.trim())).append("\r\n")
            }
            if (contact.jobTitle.isNotBlank()) {
                append("TITLE:").append(escVcard(contact.jobTitle.trim())).append("\r\n")
            }
            contact.phones.filter { it.isNotBlank() }.forEachIndexed { idx, phone ->
                val telVal = phone.trim()
                if (version4) {
                    val type = if (idx == 0) "work,voice" else "cell,voice"
                    append("TEL;TYPE=$type;VALUE=uri:tel:").append(telVal.replace(Regex("""[^\d+]"""), "")).append("\r\n")
                } else {
                    val type = if (idx == 0) "WORK,VOICE" else "CELL,VOICE"
                    append("TEL;TYPE=$type:").append(escVcard(telVal)).append("\r\n")
                }
            }
            contact.emails.filter { it.isNotBlank() }.forEach { email ->
                append(if (version4) "EMAIL;TYPE=work:" else "EMAIL;TYPE=INTERNET,WORK:")
                    .append(escVcard(email.trim())).append("\r\n")
            }
            contact.urls.filter { it.isNotBlank() }.forEach { url ->
                append("URL:").append(escVcard(url.trim())).append("\r\n")
            }
            if (contact.address.isNotBlank()) {
                append("ADR;TYPE=work:;;").append(escVcard(contact.address.trim())).append(";;;;\r\n")
            }
            if (contact.notes.isNotBlank()) {
                append("NOTE:").append(escVcard(contact.notes.trim())).append("\r\n")
            }
            append("END:VCARD\r\n")
        }
    }

    fun buildContactsInsertIntent(contact: BusinessCardContact): Intent =
        Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI).apply {
            if (contact.fullName.isNotBlank()) putExtra(ContactsContract.Intents.Insert.NAME, contact.fullName)
            if (contact.company.isNotBlank()) putExtra(ContactsContract.Intents.Insert.COMPANY, contact.company)
            if (contact.jobTitle.isNotBlank()) putExtra(ContactsContract.Intents.Insert.JOB_TITLE, contact.jobTitle)
            contact.phones.firstOrNull()?.let { putExtra(ContactsContract.Intents.Insert.PHONE, it) }
            contact.phones.getOrNull(1)?.let { putExtra(ContactsContract.Intents.Insert.SECONDARY_PHONE, it) }
            contact.emails.firstOrNull()?.let { putExtra(ContactsContract.Intents.Insert.EMAIL, it) }
            contact.emails.getOrNull(1)?.let { putExtra(ContactsContract.Intents.Insert.SECONDARY_EMAIL, it) }
            if (contact.address.isNotBlank()) putExtra(ContactsContract.Intents.Insert.POSTAL, contact.address)
            val noteParts = buildList {
                contact.urls.forEach { add(it) }
                if (contact.notes.isNotBlank()) add(contact.notes)
            }
            if (noteParts.isNotEmpty()) putExtra(ContactsContract.Intents.Insert.NOTES, noteParts.joinToString("\n"))
        }

    private fun escVcard(raw: String): String =
        raw.replace("\\", "\\\\")
            .replace("\r\n", "\\n")
            .replace("\n", "\\n")
            .replace(";", "\\;")
            .replace(",", "\\,")
}
