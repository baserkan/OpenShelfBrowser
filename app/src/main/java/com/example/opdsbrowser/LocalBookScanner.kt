package com.example.opdsbrowser

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.database.Cursor
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.util.Locale

data class LocalBookScanResult(
    val completed: Boolean,
    val records: List<DownloadedBookRecord>
)

class LocalBookScanner(private val resolver: ContentResolver) {
    private data class Entry(
        val id: String,
        val name: String,
        val mime: String,
        val size: Long?,
        val modified: Long?
    )

    fun scan(treeUri: Uri): LocalBookScanResult {
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return LocalBookScanResult(false, emptyList())
        val found = mutableListOf<DownloadedBookRecord>()
        return try {
            visit(treeUri, rootId, found)
            LocalBookScanResult(true, found)
        } catch (_: Exception) {
            LocalBookScanResult(false, emptyList())
        }
    }

    private fun visit(treeUri: Uri, directoryId: String, output: MutableList<DownloadedBookRecord>) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, directoryId)
        val entries = mutableListOf<Entry>()
        resolver.query(childrenUri, arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED
        ), null, null, null)?.use { cursor ->
            val idIx = cursor.getColumnIndex(Document.COLUMN_DOCUMENT_ID)
            val nameIx = cursor.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
            val mimeIx = cursor.getColumnIndex(Document.COLUMN_MIME_TYPE)
            val sizeIx = cursor.getColumnIndex(Document.COLUMN_SIZE)
            val modifiedIx = cursor.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
            if (idIx < 0 || nameIx < 0 || mimeIx < 0) throw IllegalStateException("Folder listing unavailable")
            while (cursor.moveToNext()) {
                entries += Entry(
                    cursor.getString(idIx),
                    cursor.getString(nameIx) ?: "",
                    cursor.getString(mimeIx) ?: "",
                    if (sizeIx >= 0 && !cursor.isNull(sizeIx)) cursor.getLong(sizeIx) else null,
                    if (modifiedIx >= 0 && !cursor.isNull(modifiedIx)) cursor.getLong(modifiedIx) else null
                )
            }
        } ?: throw IllegalStateException("Folder listing unavailable")

        val sidecars = entries.filter { it.name.equals("metadata.opf", true) }
        val covers = entries.filter { it.name.startsWith("cover.", true) || it.name.startsWith("cover_") }
        entries.filter { it.mime == Document.MIME_TYPE_DIR }.forEach { visit(treeUri, it.id, output) }
        entries.filter { isBookFile(it.name) }.forEach { file ->
            val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, file.id)
            val sidecar = sidecars.firstOrNull()
            val parsed = sidecar?.let { parseOpf(DocumentsContract.buildDocumentUriUsingTree(treeUri, it.id)) }
            val title = parsed?.first?.takeIf(String::isNotBlank)
                ?: file.name.substringBeforeLast('.').replace('_', ' ').replace('-', ' ')
            val authors = parsed?.second.orEmpty()
            val metadata = parsed?.third.orEmpty().toMutableList()
            metadata.add(OpdsMetadataField("File size", formatSize(file.size)))
            file.modified?.let { metadata.add(OpdsMetadataField("Modified", it.toString())) }
            val cover = covers.firstOrNull()?.let {
                DocumentsContract.buildDocumentUriUsingTree(treeUri, it.id).toString()
            }
            val record = DownloadedBookRecord(
                key = DownloadedBookKey("", "", ""),
                title = title,
                format = file.name.substringAfterLast('.', "").uppercase(Locale.ROOT),
                bookUri = uri.toString(),
                opfUri = sidecar?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it.id).toString() }.orEmpty(),
                authors = authors,
                metadata = metadata,
                coverHref = cover,
                thumbnailHref = cover
            )
            output += record.copy(localId = DownloadedBookRecord.createLocalId(record.key, uri.toString()))
        }
    }

    private fun isBookFile(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("epub", "pdf")

    private fun parseOpf(uri: Uri): Triple<String, List<String>, List<OpdsMetadataField>>? =
        runCatching {
            resolver.openInputStream(uri)?.use(::readOpf)
        }.getOrNull()

    private fun readOpf(input: InputStream): Triple<String, List<String>, List<OpdsMetadataField>> {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(input, null)
        }
        var title = ""
        val authors = mutableListOf<String>()
        val metadata = mutableListOf<OpdsMetadataField>()
        var currentTag: String? = null
        var text = StringBuilder()
        var inMetadata = false
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    currentTag = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                    if (currentTag == "metadata") inMetadata = true
                    if (inMetadata && currentTag == "meta") {
                        val name = parser.getAttributeValue(null, "name").orEmpty()
                        val value = parser.getAttributeValue(null, "content").orEmpty()
                        if (name.isNotBlank() && value.isNotBlank()) {
                            metadata += OpdsMetadataField(name.removePrefix("calibre:"), value)
                        }
                    }
                    text = StringBuilder()
                }
                XmlPullParser.TEXT -> text.append(parser.text)
                XmlPullParser.END_TAG -> {
                    val tag = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                    val value = text.toString().trim()
                    when (tag) {
                        "title" -> if (inMetadata && title.isBlank()) title = value
                        "creator" -> if (inMetadata && value.isNotBlank()) authors += value
                        "publisher", "date", "language", "description" ->
                            if (inMetadata && value.isNotBlank()) metadata += OpdsMetadataField(tag.replaceFirstChar(Char::uppercase), value)
                        "metadata" -> inMetadata = false
                    }
                    currentTag = null
                }
            }
            parser.next()
        }
        return Triple(title, authors.distinct(), metadata.distinctBy { it.name to it.value })
    }

    private fun formatSize(size: Long?): String = size?.let {
        when {
            it >= 1024L * 1024 -> "%.1f MB".format(Locale.ROOT, it / 1024.0 / 1024.0)
            it >= 1024 -> "%.1f KB".format(Locale.ROOT, it / 1024.0)
            else -> "$it B"
        }
    } ?: "Unknown"
}
