package com.example.opdsbrowser

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.StringReader
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

class BookMetadataEmbedder(context: Context) {
    private val applicationContext = context.applicationContext
    private val cacheDirectory = context.cacheDir

    fun embedEpub(source: File, destination: File, book: OpdsBook) {
        ZipFile(source).use { archive ->
            val packagePath = findPackageDocumentPath(archive)
            val packageEntry = archive.getEntry(packagePath)
                ?: throw IOException("EPUB package document was not found")
            val updatedPackage = archive.getInputStream(packageEntry).use { input ->
                val document = secureDocumentBuilder().parse(input)
                updateEpubMetadata(document, book)
                serializeXml(document)
            }

            ZipOutputStream(FileOutputStream(destination)).use { output ->
                output.setComment(archive.comment)
                val entries = archive.entries()
                var packageWritten = false
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val outputEntry = ZipEntry(entry.name).apply {
                        if (entry.time >= 0) time = entry.time
                        entry.comment?.let { comment = it }
                    }
                    if (entry.name == "mimetype") {
                        val bytes = archive.getInputStream(entry).use { it.readBytes() }
                        val crc = CRC32().apply { update(bytes) }
                        outputEntry.method = ZipEntry.STORED
                        outputEntry.size = bytes.size.toLong()
                        outputEntry.compressedSize = bytes.size.toLong()
                        outputEntry.crc = crc.value
                        output.putNextEntry(outputEntry)
                        output.write(bytes)
                    } else {
                        outputEntry.method = ZipEntry.DEFLATED
                        output.putNextEntry(outputEntry)
                        if (entry.name == packagePath) {
                            output.write(updatedPackage)
                            packageWritten = true
                        } else {
                            archive.getInputStream(entry).use { it.copyTo(output) }
                        }
                    }
                    output.closeEntry()
                }
                if (!packageWritten) {
                    throw IOException("EPUB package document could not be updated")
                }
            }
        }
    }

    fun embedPdf(source: File, destination: File, book: OpdsBook) {
        PDFBoxResourceLoader.init(applicationContext)
        val metadata = pdfMetadata(book)
        PDDocument.load(
            source,
            MemoryUsageSetting.setupTempFileOnly().setTempDir(cacheDirectory)
        ).use { document ->
            writePdfInfoDictionary(document, metadata)
            writePdfXmpMetadata(document, metadata)
            document.save(destination)
        }
    }

    private fun pdfMetadata(book: OpdsBook): PdfMetadata = PdfMetadata(
        title = book.title,
        authors = book.authors,
        description = metadataValue(book, "Description", "Summary", "Comments", "Calibre details").orEmpty(),
        keywords = book.metadata
            .filter { it.name.equals("Category", ignoreCase = true) }
            .map(OpdsMetadataField::value)
            .filter(String::isNotBlank)
    )

    private fun writePdfInfoDictionary(document: PDDocument, metadata: PdfMetadata) {
        document.documentInformation.apply {
            title = metadata.title
            author = metadata.authors.joinToString("; ")
            subject = metadata.description
            keywords = metadata.keywords.joinToString(", ")
        }
    }

    private fun writePdfXmpMetadata(document: PDDocument, metadata: PdfMetadata) {
        val existingPacket = document.documentCatalog.metadata
            ?.let { existing ->
                runCatching {
                    existing.exportXMPMetadata().use { it.readBytes() }
                }.getOrNull()
            }
        val xmpMetadata = PDMetadata(document)
        xmpMetadata.importXMPMetadata(createXmpPacket(metadata, existingPacket))
        document.documentCatalog.setMetadata(xmpMetadata)
    }

    private fun createXmpPacket(metadata: PdfMetadata, existingPacket: ByteArray?): ByteArray {
        val xmpDocument = existingPacket
            ?.takeIf { it.isNotEmpty() }
            ?.let { packet ->
                runCatching {
                    secureDocumentBuilder()
                        .parse(ByteArrayInputStream(packet))
                }.getOrNull()
            }
            ?: secureDocumentBuilder().newDocument()

        var root = xmpDocument.documentElement
        if (root == null) {
            root = xmpDocument.createElementNS(XMP_META_NAMESPACE, "x:xmpmeta").apply {
                setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:x", XMP_META_NAMESPACE)
            }
            xmpDocument.appendChild(root)
        }

        val rdf = if (root.namespaceURI == RDF_NAMESPACE && root.localName == "RDF") {
            root
        } else {
            root.getElementsByTagNameNS(RDF_NAMESPACE, "RDF").item(0) as? Element
                ?: xmpDocument.createElementNS(RDF_NAMESPACE, "rdf:RDF").also {
                    it.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:rdf", RDF_NAMESPACE)
                    root.appendChild(it)
                }
        }
        val descriptions = directChildElements(rdf)
            .filter { it.namespaceURI == RDF_NAMESPACE && it.localName == "Description" }
        val description = descriptions.firstOrNull()
            ?: xmpDocument.createElementNS(RDF_NAMESPACE, "rdf:Description").also {
                it.setAttributeNS(RDF_NAMESPACE, "rdf:about", "")
                rdf.appendChild(it)
            }

        listOf(DC_NAMESPACE to setOf("title", "creator", "description", "subject"),
            PDF_NAMESPACE to setOf("Keywords")
        ).forEach { (namespace, propertyNames) ->
            descriptions.ifEmpty { listOf(description) }.forEach { element ->
                directChildElements(element)
                    .filter { it.namespaceURI == namespace && it.localName in propertyNames }
                    .forEach(element::removeChild)
                for (propertyName in propertyNames) {
                    element.removeAttributeNS(namespace, propertyName)
                }
            }
        }
        description.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:rdf", RDF_NAMESPACE)
        description.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:dc", DC_NAMESPACE)
        description.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:pdf", PDF_NAMESPACE)

        appendXmpLanguageValue(xmpDocument, description, "title", metadata.title)
        appendXmpSequence(xmpDocument, description, "creator", "Seq", metadata.authors)
        appendXmpLanguageValue(xmpDocument, description, "description", metadata.description)
        appendXmpSequence(xmpDocument, description, "subject", "Bag", metadata.keywords)
        xmpDocument.createElementNS(PDF_NAMESPACE, "pdf:Keywords").apply {
            textContent = metadata.keywords.joinToString(", ")
            description.appendChild(this)
        }
        return serializeXml(xmpDocument)
    }

    private fun appendXmpLanguageValue(
        document: Document,
        description: Element,
        name: String,
        value: String
    ) {
        val property = document.createElementNS(DC_NAMESPACE, "dc:$name")
        val alternative = document.createElementNS(RDF_NAMESPACE, "rdf:Alt")
        val item = document.createElementNS(RDF_NAMESPACE, "rdf:li").apply {
            setAttributeNS(XMLConstants.XML_NS_URI, "xml:lang", "x-default")
            textContent = value
        }
        alternative.appendChild(item)
        property.appendChild(alternative)
        description.appendChild(property)
    }

    private fun appendXmpSequence(
        document: Document,
        description: Element,
        name: String,
        containerName: String,
        values: List<String>
    ) {
        val property = document.createElementNS(DC_NAMESPACE, "dc:$name")
        val container = document.createElementNS(RDF_NAMESPACE, "rdf:$containerName")
        values.forEach { value ->
            container.appendChild(document.createElementNS(RDF_NAMESPACE, "rdf:li").apply {
                textContent = value
            })
        }
        property.appendChild(container)
        description.appendChild(property)
    }

    private fun directChildElements(parent: Element): List<Element> =
        (0 until parent.childNodes.length).mapNotNull { parent.childNodes.item(it) as? Element }

    private data class PdfMetadata(
        val title: String,
        val authors: List<String>,
        val description: String,
        val keywords: List<String>
    )

    private fun findPackageDocumentPath(archive: ZipFile): String {
        val container = archive.getEntry("META-INF/container.xml")
            ?: throw IOException("EPUB container.xml was not found")
        val containerDocument = archive.getInputStream(container).use { input ->
            secureDocumentBuilder().parse(input)
        }
        val rootfile = containerDocument.getElementsByTagNameNS("*", "rootfile")
            .item(0) as? Element
            ?: throw IOException("EPUB package document path was not found")
        val path = rootfile.getAttribute("full-path")
            .takeIf(String::isNotBlank)
            ?: throw IOException("EPUB package document path was empty")
        if (path.startsWith("/") || path.split('/').any { it == ".." }) {
            throw IOException("EPUB package document path is invalid")
        }
        return path
    }

    private fun updateEpubMetadata(document: Document, book: OpdsBook) {
        val packageElement = document.documentElement
        val metadataElement = packageElement.childNodes.let { children ->
            (0 until children.length)
                .mapNotNull { children.item(it) as? Element }
                .firstOrNull { it.localName == "metadata" || it.nodeName == "metadata" }
        } ?: throw IOException("EPUB metadata section was not found")

        packageElement.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:dc", DC_NAMESPACE)
        fun replaceDcElements(name: String, values: List<String>) {
            if (values.isEmpty()) return
            val oldElements = (0 until metadataElement.childNodes.length)
                .mapNotNull { metadataElement.childNodes.item(it) as? Element }
                .filter { it.namespaceURI == DC_NAMESPACE && it.localName == name }
            oldElements.forEach(metadataElement::removeChild)
            values.filter(String::isNotBlank).forEach { value ->
                val element = document.createElementNS(DC_NAMESPACE, "dc:$name")
                element.textContent = value
                metadataElement.appendChild(element)
            }
        }

        replaceDcElements("title", listOf(book.title))
        replaceDcElements("creator", book.authors)
        metadataValue(book, "Publisher")?.let { replaceDcElements("publisher", listOf(it)) }
        metadataValue(book, "Publication date", "Date")?.let { replaceDcElements("date", listOf(it)) }
        metadataValue(book, "Description", "Summary", "Comments", "Calibre details")
            ?.let { replaceDcElements("description", listOf(it)) }
        replaceDcElements(
            "subject",
            book.metadata.filter { it.name.equals("Category", ignoreCase = true) }
                .map(OpdsMetadataField::value)
                .filter(String::isNotBlank)
        )

        val existingIdentifier = (0 until metadataElement.childNodes.length)
            .mapNotNull { metadataElement.childNodes.item(it) as? Element }
            .any { it.namespaceURI == DC_NAMESPACE && it.localName == "identifier" }
        if (!existingIdentifier) {
            val id = metadataValue(book, "ID")
            if (id != null) {
                val identifier = document.createElementNS(DC_NAMESPACE, "dc:identifier")
                val packageId = packageElement.getAttribute("unique-identifier")
                if (packageId.isNotBlank()) identifier.setAttribute("id", packageId)
                identifier.textContent = id
                metadataElement.appendChild(identifier)
            }
        }

        book.metadata.forEach { field ->
            val fieldName = field.name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
            if (fieldName.isNotBlank() && field.value.isNotBlank()) {
                val calibreName = "calibre:$fieldName"
                val existing = document.getElementsByTagNameNS(OPF_NAMESPACE, "meta")
                val meta = (0 until existing.length)
                    .mapNotNull { existing.item(it) as? Element }
                    .firstOrNull { it.getAttribute("name") == calibreName }
                    ?: document.createElementNS(OPF_NAMESPACE, "meta").also(metadataElement::appendChild)
                meta.setAttribute("name", calibreName)
                meta.setAttribute("content", field.value)
            }
        }
    }

    private fun metadataValue(book: OpdsBook, vararg names: String): String? =
        book.metadata.firstOrNull { field ->
            names.any { field.name.equals(it, ignoreCase = true) }
        }?.value?.takeIf(String::isNotBlank)

    private fun secureDocumentBuilder() =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
        }.newDocumentBuilder().apply {
            // Android's parser may not recognize the optional SAX feature flags.
            // Resolve external entities to an empty source so parsing never fetches them.
            setEntityResolver { _, _ -> InputSource(StringReader("")) }
        }

    private fun serializeXml(document: Document): ByteArray {
        val transformerFactory = TransformerFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        }
        val transformer = transformerFactory.newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.INDENT, "yes")
        }
        val output = java.io.ByteArrayOutputStream()
        transformer.transform(DOMSource(document), StreamResult(output))
        return output.toByteArray()
    }

    private companion object {
        const val OPF_NAMESPACE = "http://www.idpf.org/2007/opf"
        const val DC_NAMESPACE = "http://purl.org/dc/elements/1.1/"
        const val PDF_NAMESPACE = "http://ns.adobe.com/pdf/1.3/"
        const val RDF_NAMESPACE = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
        const val XMP_META_NAMESPACE = "adobe:ns:meta/"
    }
}
