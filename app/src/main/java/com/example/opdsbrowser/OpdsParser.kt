package com.example.opdsbrowser

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

/**
 * Extracts Calibre library names from the library entries in an OPDS Atom feed.
 */
class OpdsParser {
    fun parseLibraries(input: InputStream): List<String> {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(input, null)
        }

        val libraries = mutableListOf<String>()
        var entryDepth = -1
        var entryId: String? = null
        var entryTitle: String? = null

        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    if (parser.name == "entry" && entryDepth == -1) {
                        entryDepth = parser.depth
                        entryId = null
                        entryTitle = null
                    } else if (entryDepth != -1 && parser.depth == entryDepth + 1) {
                        when (parser.name) {
                            "id" -> entryId = parser.nextText().trim()
                            "title" -> entryTitle = parser.nextText().trim()
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    if (parser.name == "entry" && parser.depth == entryDepth) {
                        if (entryId?.startsWith(CALIBRE_LIBRARY_ID_PREFIX) == true) {
                            entryTitle?.let { title ->
                                title.substringAfter(": ", title)
                                    .trim()
                                    .takeIf(String::isNotBlank)
                                    ?.let(libraries::add)
                            }
                        }
                        entryDepth = -1
                        entryId = null
                        entryTitle = null
                    }
                }
            }
        }
        return libraries
    }

    private companion object {
        const val CALIBRE_LIBRARY_ID_PREFIX = "calibre-library:"
    }
}
