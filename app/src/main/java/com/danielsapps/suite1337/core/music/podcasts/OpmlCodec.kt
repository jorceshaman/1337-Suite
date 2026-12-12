package com.danielsapps.suite1337.core.music.podcasts

import com.danielsapps.suite1337.core.remote.dlna.DlnaSoapCodec
import com.danielsapps.suite1337.data.local.PodcastShowEntity
import org.xmlpull.v1.XmlPullParser
import java.io.Reader
import java.io.StringReader

/**
 * OPML 2.0 subscription import/export codec supporting nested category `<outline>` groups.
 */
object OpmlCodec {

    fun parseOpml(xml: String): List<OpmlSubscription> = parseOpml(StringReader(xml))

    fun parseOpml(reader: Reader): List<OpmlSubscription> {
        val parser = PodcastXmlPullParserSupport.newPullParser(reader)
        val result = LinkedHashMap<String, OpmlSubscription>()
        val categoryStack = ArrayDeque<String>()
        val pushedDepths = ArrayDeque<Int>()
        var inBody = false
        var event = parser.eventType

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name?.lowercase().orEmpty()
                    if (name == "body") {
                        inBody = true
                    } else if (inBody && name == "outline") {
                        val xmlUrl = (parser.getAttributeValue(null, "xmlUrl")
                            ?: parser.getAttributeValue(null, "xmlurl")).orEmpty().trim()
                        val text = (parser.getAttributeValue(null, "text")
                            ?: parser.getAttributeValue(null, "title")).orEmpty().trim()
                        val htmlUrl = (parser.getAttributeValue(null, "htmlUrl")
                            ?: parser.getAttributeValue(null, "htmlurl")).orEmpty().trim()
                        if (xmlUrl.isNotEmpty() && xmlUrl.startsWith("http", ignoreCase = true)) {
                            if (xmlUrl !in result) {
                                result[xmlUrl] = OpmlSubscription(
                                    title = text.ifBlank { xmlUrl },
                                    feedUrl = xmlUrl,
                                    htmlUrl = htmlUrl,
                                    category = categoryStack.lastOrNull().orEmpty()
                                )
                            }
                        } else if (text.isNotEmpty()) {
                            categoryStack.addLast(text)
                            pushedDepths.addLast(parser.depth)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val name = parser.name?.lowercase().orEmpty()
                    if (name == "body") {
                        inBody = false
                    } else if (name == "outline" && pushedDepths.lastOrNull() == parser.depth) {
                        pushedDepths.removeLast()
                        categoryStack.removeLastOrNull()
                    }
                }
            }
            event = parser.next()
        }
        return result.values.toList()
    }

    fun exportOpml(
        shows: List<PodcastShowEntity>,
        title: String = "1337 Suite Podcast Subscriptions"
    ): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<opml version="2.0">""").append('\n')
        append("  <head>\n")
        append("    <title>").append(DlnaSoapCodec.escapeXml(title)).append("</title>\n")
        append("  </head>\n")
        append("  <body>\n")
        shows.sortedBy { it.title.lowercase() }.forEach { show ->
            val safeTitle = DlnaSoapCodec.escapeXml(show.title.ifBlank { show.feedUrl })
            val safeXml = DlnaSoapCodec.escapeXml(show.feedUrl)
            val htmlAttr = show.websiteUrl.takeIf { it.isNotBlank() }?.let {
                """ htmlUrl="${DlnaSoapCodec.escapeXml(it)}""""
            }.orEmpty()
            append("""    <outline text="$safeTitle" title="$safeTitle" type="rss" xmlUrl="$safeXml"$htmlAttr/>""")
            append('\n')
        }
        append("  </body>\n")
        append("</opml>\n")
    }
}
