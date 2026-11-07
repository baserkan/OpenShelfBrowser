package com.example.opdsbrowser

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

data class OpdsLibrary(val name: String, val href: String)

data class OpdsCatalog(
    val libraries: List<OpdsLibrary>,
    val allBooksHref: String?
)

data class OpdsMetadataField(val name: String, val value: String)

data class OpdsAcquisition(
    val format: String,
    val href: String,
    val mimeType: String?,
    val sizeBytes: Long? = null
)

data class OpdsBook(
    val title: String,
    val authors: List<String>,
    val thumbnailHref: String?,
    val coverHref: String?,
    val metadata: List<OpdsMetadataField>,
    val acquisitions: List<OpdsAcquisition>,
    val downloadedRecord: DownloadedBookRecord? = null
)

data class OpdsBooksPage(
    val books: List<OpdsBook>,
    val nextHref: String?,
    val previousHref: String?,
    val lastHref: String?,
    val startIndex: Int?,
    val itemsPerPage: Int?,
    val totalResults: Int?
)

/**
 * Extracts Calibre libraries and book metadata from OPDS Atom feeds.
 */
class OpdsParser {
    fun parseCatalog(input: InputStream): OpdsCatalog {
        val parser = newParser(input)
        val libraries = mutableListOf<OpdsLibrary>()
        var allBooksHref: String? = null
        var entryDepth = -1
        var entryId: String? = null
        var entryTitle: String? = null
        var entryHref: String? = null

        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    if (parser.name == "entry" && entryDepth == -1) {
                        entryDepth = parser.depth
                        entryId = null
                        entryTitle = null
                        entryHref = null
                    } else if (entryDepth != -1 && parser.depth == entryDepth + 1) {
                        when (parser.name) {
                            "id" -> entryId = readElementText(parser).trim()
                            "title" -> entryTitle = readElementText(parser).trim()
                            "link" -> entryHref = parser.getAttributeValue(null, "href")
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    if (parser.name == "entry" && parser.depth == entryDepth) {
                        when {
                            entryId?.startsWith(CALIBRE_LIBRARY_ID_PREFIX) == true -> {
                                val name = entryTitle?.let { title ->
                                    title.substringAfter(": ", title).trim()
                                }
                                if (!name.isNullOrBlank() && !entryHref.isNullOrBlank()) {
                                    libraries.add(OpdsLibrary(name, entryHref!!))
                                }
                            }

                            entryId?.startsWith(CALIBRE_NAVCATALOG_ID_PREFIX) == true &&
                                entryHref.isTitleCatalogHref() -> {
                                allBooksHref = entryHref
                            }
                        }
                        entryDepth = -1
                    }
                }
            }
        }
        return OpdsCatalog(libraries, allBooksHref)
    }

    fun parseBooksPage(input: InputStream): OpdsBooksPage {
        val parser = newParser(input)
        val books = mutableListOf<OpdsBook>()
        var nextHref: String? = null
        var previousHref: String? = null
        var lastHref: String? = null
        var startIndex: Int? = null
        var itemsPerPage: Int? = null
        var totalResults: Int? = null
        var entryDepth = -1
        var entryId: String? = null
        var entryTitle: String? = null
        var entryUpdated: String? = null
        var entryAdded: String? = null
        var entryPublicationDate: String? = null
        var entryDetails: String? = null
        var entryThumbnailHref: String? = null
        var entryCoverHref: String? = null
        var authorDepth = -1
        val authors = mutableListOf<String>()
        val extraFields = mutableListOf<OpdsMetadataField>()
        val acquisitions = mutableListOf<OpdsAcquisition>()

        fun finishEntry() {
            if (entryId?.startsWith(BOOK_ID_PREFIX) == true && !entryTitle.isNullOrBlank()) {
                val metadata = mutableListOf<OpdsMetadataField>()
                metadata.add(OpdsMetadataField("Title", entryTitle!!))
                if (authors.isNotEmpty()) {
                    metadata.add(OpdsMetadataField("Authors", authors.joinToString()))
                }
                entryId?.let { metadata.add(OpdsMetadataField("ID", it)) }
                entryUpdated?.let { metadata.add(OpdsMetadataField("Updated", it)) }
                entryAdded?.let { metadata.add(OpdsMetadataField("Added", it)) }
                entryPublicationDate?.let { metadata.add(OpdsMetadataField("Publication date", it)) }
                metadata.addAll(extraFields)
                entryDetails?.takeIf(String::isNotBlank)?.let {
                    metadata.add(OpdsMetadataField("Calibre details", it))
                }
                val availableFormats = acquisitions.map(OpdsAcquisition::format).distinct()
                if (availableFormats.isNotEmpty()) {
                    metadata.add(OpdsMetadataField("Available formats", availableFormats.joinToString()))
                }
                books.add(
                    OpdsBook(
                        title = entryTitle!!,
                        authors = authors.toList(),
                        thumbnailHref = entryThumbnailHref,
                        coverHref = entryCoverHref,
                        metadata = metadata,
                        acquisitions = acquisitions.distinctBy(OpdsAcquisition::href)
                    )
                )
            }
            authors.clear()
            extraFields.clear()
            acquisitions.clear()
            entryDepth = -1
            authorDepth = -1
        }

        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    if (entryDepth == -1 && parser.depth == 2 && parser.name != "entry") {
                        if (parser.name == "link") {
                            when (parser.getAttributeValue(null, "rel")) {
                                NEXT_REL -> nextHref = parser.getAttributeValue(null, "href")
                                PREVIOUS_REL, "prev" -> previousHref = parser.getAttributeValue(null, "href")
                                LAST_REL -> lastHref = parser.getAttributeValue(null, "href")
                            }
                        } else {
                            when (parser.name) {
                                "startIndex" -> startIndex = readElementText(parser).toIntOrNull()
                                "itemsPerPage" -> itemsPerPage = readElementText(parser).toIntOrNull()
                                "totalResults" -> totalResults = readElementText(parser).toIntOrNull()
                            }
                        }
                    } else if (parser.name == "entry" && entryDepth == -1) {
                        entryDepth = parser.depth
                        entryId = null
                        entryTitle = null
                        entryUpdated = null
                        entryAdded = null
                        entryPublicationDate = null
                        entryDetails = null
                        entryThumbnailHref = null
                        entryCoverHref = null
                        authors.clear()
                        extraFields.clear()
                        acquisitions.clear()
                    } else if (entryDepth != -1) {
                        if (parser.name == "author" && parser.depth == entryDepth + 1) {
                            authorDepth = parser.depth
                        } else if (parser.name == "name" && authorDepth != -1) {
                            readElementText(parser).trim()
                                .takeIf(String::isNotBlank)
                                ?.let(authors::add)
                        } else if (parser.depth == entryDepth + 1) {
                            when (parser.name) {
                                "id" -> entryId = readElementText(parser).trim()
                                "title" -> entryTitle = readElementText(parser).trim()
                                "updated" -> entryUpdated = readElementText(parser).trim()
                                "published" -> entryAdded = readElementText(parser).trim()
                                "date" -> entryPublicationDate = readElementText(parser).trim()
                                "content" -> entryDetails = readElementText(parser).trim()
                                "category" -> {
                                    parser.getAttributeValue(null, "term")
                                        ?.takeIf(String::isNotBlank)
                                        ?.let { extraFields.add(OpdsMetadataField("Category", it)) }
                                }
                                "link" -> {
                                    val relation = parser.getAttributeValue(null, "rel").orEmpty()
                                    val href = parser.getAttributeValue(null, "href")
                                    when {
                                        href != null && relation.contains("thumbnail") ->
                                            entryThumbnailHref = href
                                        href != null && relation.endsWith("cover") ->
                                            entryCoverHref = href
                                        relation.contains("acquisition") && href != null -> {
                                            val mimeType = parser.getAttributeValue(null, "type")
                                            val extension = mimeType
                                                ?.substringAfter("/")
                                                ?.substringBefore("+")
                                                ?.substringAfterLast('.')
                                                ?.takeIf(String::isNotBlank)
                                                ?.uppercase()
                                                ?: href.substringBefore('?').substringAfterLast('.')
                                                    .takeIf(String::isNotBlank)?.uppercase()
                                                ?: "BOOK"
                                            val sizeBytes = parser.getAttributeValue(null, "length")
                                                ?.toLongOrNull()
                                                ?.takeIf { it >= 0 }
                                            acquisitions.add(
                                                OpdsAcquisition(extension, href, mimeType, sizeBytes)
                                            )
                                        }
                                    }
                                }
                                else -> {
                                    val value = readElementText(parser).trim()
                                    if (value.isNotBlank()) {
                                        extraFields.add(
                                            OpdsMetadataField(parser.name.replaceFirstChar(Char::uppercase), value)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    if (parser.name == "author" && parser.depth == authorDepth) {
                        authorDepth = -1
                    }
                    if (parser.name == "entry" && parser.depth == entryDepth) {
                        finishEntry()
                    }
                }
            }
        }
        return OpdsBooksPage(
            books = books,
            nextHref = nextHref,
            previousHref = previousHref,
            lastHref = lastHref,
            startIndex = startIndex,
            itemsPerPage = itemsPerPage,
            totalResults = totalResults
        )
    }

    private fun readElementText(parser: XmlPullParser): String {
        val elementDepth = parser.depth
        val text = StringBuilder()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> text.append(parser.text)
                XmlPullParser.START_TAG -> if (parser.name == "br") text.append('\n')
                XmlPullParser.END_TAG -> {
                    if (parser.name == "br" || parser.name == "p" || parser.name == "div") {
                        text.append('\n')
                    }
                    if (parser.depth == elementDepth) break
                }
            }
        }
        return text.toString().replace(Regex("[ \\t]+\\n"), "\n").trim()
    }

    private fun newParser(input: InputStream): XmlPullParser =
        Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(input, null)
        }

    private fun String?.isTitleCatalogHref(): Boolean =
        this?.substringBefore('?')?.endsWith(TITLE_CATALOG_PATH) == true

    private companion object {
        const val CALIBRE_LIBRARY_ID_PREFIX = "calibre-library:"
        const val CALIBRE_NAVCATALOG_ID_PREFIX = "calibre-navcatalog:"
        const val BOOK_ID_PREFIX = "urn:uuid:"
        const val TITLE_CATALOG_PATH = "/opds/navcatalog/4f7469746c65"
        const val NEXT_REL = "next"
        const val PREVIOUS_REL = "previous"
        const val LAST_REL = "last"
    }
}
