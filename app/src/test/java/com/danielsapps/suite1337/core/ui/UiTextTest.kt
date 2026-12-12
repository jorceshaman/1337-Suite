package com.danielsapps.suite1337.core.ui

import android.content.ContextWrapper
import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import java.io.File
import java.lang.reflect.Modifier
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

internal data class ParsedXmlStringEntry(
    val fileName: String,
    val name: String,
    val value: String,
    val translatable: Boolean
)

internal data class ParsedXmlPluralEntry(
    val fileName: String,
    val name: String,
    val quantities: Map<String, String>
)

internal class XmlResourcesTestContext private constructor(
    val stringEntries: List<ParsedXmlStringEntry>,
    val pluralEntries: List<ParsedXmlPluralEntry>,
    private val stringsById: Map<Int, String>,
    private val pluralsById: Map<Int, Map<String, String>>
) : ContextWrapper(null) {

    @Suppress("DEPRECATION")
    private val fakeResources: Resources = object : Resources(null, null, null) {
        override fun getString(id: Int): String =
            stringsById[id] ?: error("Unknown @StringRes id $id in test XML fixture")

        override fun getString(id: Int, vararg formatArgs: Any?): String {
            val template = getString(id)
            return if (formatArgs.isEmpty()) {
                template
            } else {
                String.format(Locale.US, template, *formatArgs)
            }
        }

        override fun getQuantityString(id: Int, quantity: Int): String {
            val forms = pluralsById[id] ?: error("Unknown @PluralsRes id $id in test XML fixture")
            val key = if (quantity == 1) "one" else "other"
            return forms[key]
                ?: forms["other"]
                ?: error("Missing plural form '$key' for @PluralsRes id $id")
        }

        override fun getQuantityString(id: Int, quantity: Int, vararg formatArgs: Any?): String {
            val template = getQuantityString(id, quantity)
            return if (formatArgs.isEmpty()) {
                template
            } else {
                String.format(Locale.US, template, *formatArgs)
            }
        }
    }

    override fun getResources(): Resources = fakeResources

    companion object {
        private val RESOURCE_FILES = listOf(
            "strings.xml",
            "strings_ai.xml",
            "strings_common.xml",
            "strings_explorer_remote.xml",
            "strings_gallery_music.xml",
            "strings_nav_settings.xml",
            "strings_studio_docs.xml"
        )

        fun create(): XmlResourcesTestContext {
            val valuesDir = File("src/main/res/values").takeIf { it.isDirectory }
                ?: File("app/src/main/res/values")
            require(valuesDir.isDirectory) {
                "Could not locate values directory from ${File(".").absolutePath}"
            }

            val parsedStrings = mutableListOf<ParsedXmlStringEntry>()
            val parsedPlurals = mutableListOf<ParsedXmlPluralEntry>()
            val stringValuesByName = LinkedHashMap<String, String>()
            val pluralValuesByName = LinkedHashMap<String, Map<String, String>>()

            val docBuilder = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
            }.newDocumentBuilder()

            for (fileName in RESOURCE_FILES) {
                val file = File(valuesDir, fileName)
                require(file.isFile) { "Expected string resource file missing: ${file.absolutePath}" }
                val doc = docBuilder.parse(file)
                val root = doc.documentElement

                val stringNodes = root.getElementsByTagName("string")
                for (i in 0 until stringNodes.length) {
                    val element = stringNodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("name")
                    val translatable = element.getAttribute("translatable") != "false"
                    val value = unescapeAndroidXml(element.textContent.orEmpty())
                    parsedStrings += ParsedXmlStringEntry(fileName, name, value, translatable)
                    stringValuesByName[name] = value
                }

                val pluralNodes = root.getElementsByTagName("plurals")
                for (i in 0 until pluralNodes.length) {
                    val element = pluralNodes.item(i) as? Element ?: continue
                    val name = element.getAttribute("name")
                    val quantities = LinkedHashMap<String, String>()
                    val itemNodes = element.getElementsByTagName("item")
                    for (j in 0 until itemNodes.length) {
                        val item = itemNodes.item(j) as? Element ?: continue
                        val quantity = item.getAttribute("quantity")
                        quantities[quantity] = unescapeAndroidXml(item.textContent.orEmpty())
                    }
                    parsedPlurals += ParsedXmlPluralEntry(fileName, name, quantities)
                    pluralValuesByName[name] = quantities
                }
            }

            val stringsById = reflectIds(R.string::class.java, stringValuesByName)
            val pluralsById = reflectIds(R.plurals::class.java, pluralValuesByName)

            return XmlResourcesTestContext(
                stringEntries = parsedStrings,
                pluralEntries = parsedPlurals,
                stringsById = stringsById,
                pluralsById = pluralsById
            )
        }

        private fun <T> reflectIds(
            rClass: Class<*>,
            byName: Map<String, T>
        ): Map<Int, T> {
            val result = LinkedHashMap<Int, T>(byName.size)
            for (field in rClass.declaredFields) {
                if (!Modifier.isStatic(field.modifiers)) continue
                if (field.type != Int::class.javaPrimitiveType) continue
                val value = byName[field.name] ?: continue
                val id = field.getInt(null)
                result[id] = value
            }
            return result
        }

        private fun unescapeAndroidXml(raw: String): String {
            return raw.trim()
                .replace("\\'", "'")
                .replace("\\\"", "\"")
                .replace("\\n", "\n")
                .replace("\\\\", "\\")
        }
    }
}

class UiTextTest {

    private val context = XmlResourcesTestContext.create()

    @Test
    fun dynamicString_returnsExactValueAndImplementsValueEquality() {
        val text = UiText.DynamicString("vacation_clip.mp4")
        val same = UiText.DynamicString("vacation_clip.mp4")
        val different = UiText.DynamicString("other.mp4")

        assertEquals("vacation_clip.mp4", text.asString(context))
        assertEquals(same, text)
        assertEquals(same.hashCode(), text.hashCode())
        assertNotEquals(different, text)
    }

    @Test
    fun stringResource_resolvesZeroArgPositionalAndNestedUiTextArgs() {
        val simple = UiText.StringResource(R.string.common_save_folder)
        assertEquals("Save Folder", simple.asString(context))

        val unsupportedBackup = UiText.StringResource(R.string.error_backup_unsupported_version, 42)
        assertTrue(unsupportedBackup.asString(context).contains("(42)"))

        val nested = UiText.StringResource(
            R.string.common_expand_named,
            UiText.StringResource(R.string.common_save_folder)
        )
        assertEquals("Expand Save Folder", nested.asString(context))

        val nestedCopy = UiText.StringResource(
            R.string.common_expand_named,
            UiText.StringResource(R.string.common_save_folder)
        )
        assertEquals(nestedCopy, nested)
        assertEquals(nestedCopy.hashCode(), nested.hashCode())
        assertNotEquals(UiText.StringResource(R.string.common_expand_named, "Other"), nested)
    }

    @Test
    fun pluralResource_resolvesSingularPluralExplicitAndNestedArgs() {
        val oneDay = UiText.PluralResource(R.plurals.common_days_count, 1)
        val zeroDays = UiText.PluralResource(R.plurals.common_days_count, 0)
        val fiveDays = UiText.PluralResource(R.plurals.common_days_count, 5)
        val explicitArgs = UiText.PluralResource(
            R.plurals.common_files_count,
            3,
            3
        )

        assertEquals("1 day", oneDay.asString(context))
        assertEquals("0 days", zeroDays.asString(context))
        assertEquals("5 days", fiveDays.asString(context))
        assertEquals("3 files", explicitArgs.asString(context))

        val sameOneDay = UiText.PluralResource(R.plurals.common_days_count, 1)
        assertEquals(sameOneDay, oneDay)
        assertEquals(sameOneDay.hashCode(), oneDay.hashCode())
        assertNotEquals(fiveDays, oneDay)

        val annotatedIdCheck: UiText.StringResource = UiText.StringResource(R.string.common_cancel)
        val pluralIdCheck: UiText.PluralResource = UiText.PluralResource(R.plurals.common_files_count, 1)
        @StringRes val sRes = annotatedIdCheck.id
        @PluralsRes val pRes = pluralIdCheck.id
        assertEquals(R.string.common_cancel, sRes)
        assertEquals(R.plurals.common_files_count, pRes)
    }

    @Test
    fun xmlStrings_markAllRequiredBrandsAndProtocolsNonTranslatable() {
        val requiredNonTranslatable = setOf(
            "1337 Media and File Suite",
            "1337 Suite",
            "HEVC",
            "AV1",
            "FLAC",
            "Opus",
            "ONNX",
            "SMB",
            "SFTP",
            "FTPS",
            "WebDAV",
            "Immich",
            "Navidrome",
            "Nextcloud",
            "Jellyfin",
            "Audiobookshelf",
            "Paperless-ngx",
            "OPDS",
            "LocalSend",
            "ComfyUI",
            "IOPaint",
            "SnapOtter",
            "Cryptomator"
        )

        val nonTranslatableValues = context.stringEntries
            .filter { !it.translatable }
            .map { it.value }
            .toSet()

        for (required in requiredNonTranslatable) {
            assertTrue(
                "Missing translatable=\"false\" XML string for '$required'",
                required in nonTranslatableValues
            )
        }
    }

    @Test
    fun xmlStringsAndPlurals_useStrictlyPositionalPlaceholdersAndAvoidDeveloperJargon() {
        val unindexedSpecifier = Regex(
            """%(?!\d+\$)(?:[-#+0,(]+\d*(?:\.\d+)?| \d+(?:\.\d+)?|\d*(?:\.\d+)?)?[bcdeEfgGhHosSxX]"""
        )
        val bannedJargon = Regex(
            """\b(?:Tier\s*[12]|2-Tier|SAF\s+Tree|UNMETERED|NetworkType\.CONNECTED|FGS|Mutex)\b""",
            RegexOption.IGNORE_CASE
        )

        for (entry in context.stringEntries) {
            val cleaned = entry.value.replace("%%", "")
            assertFalse(
                "Non-positional format specifier in ${entry.fileName}:${entry.name}: ${entry.value}",
                unindexedSpecifier.containsMatchIn(cleaned)
            )
            assertFalse(
                "Developer jargon found in ${entry.fileName}:${entry.name}: ${entry.value}",
                bannedJargon.containsMatchIn(entry.value)
            )
        }

        for (plural in context.pluralEntries) {
            for ((quantity, value) in plural.quantities) {
                val cleaned = value.replace("%%", "")
                assertFalse(
                    "Non-positional format specifier in ${plural.fileName}:${plural.name}[$quantity]: $value",
                    unindexedSpecifier.containsMatchIn(cleaned)
                )
                assertFalse(
                    "Developer jargon found in ${plural.fileName}:${plural.name}[$quantity]: $value",
                    bannedJargon.containsMatchIn(value)
                )
            }
        }
    }
}
