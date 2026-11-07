package com.example.opdsbrowser

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

data class DownloadedBookKey(
    val serverIdentity: String,
    val libraryIdentity: String,
    val bookId: String
)

data class DownloadedBookRecord(
    val key: DownloadedBookKey,
    val title: String,
    val format: String,
    val bookUri: String,
    val opfUri: String,
    val authors: List<String> = emptyList(),
    val metadata: List<OpdsMetadataField> = emptyList(),
    val coverHref: String? = null,
    val thumbnailHref: String? = null
)

class DownloadedBooksDatabase(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_NAME (
                $COLUMN_SERVER TEXT NOT NULL,
                $COLUMN_LIBRARY TEXT NOT NULL,
                $COLUMN_BOOK_ID TEXT NOT NULL,
                $COLUMN_TITLE TEXT NOT NULL,
                $COLUMN_FORMAT TEXT NOT NULL,
                $COLUMN_BOOK_URI TEXT NOT NULL,
                $COLUMN_OPF_URI TEXT NOT NULL,
                $COLUMN_DOWNLOADED_AT INTEGER NOT NULL,
                $COLUMN_AUTHORS TEXT NOT NULL DEFAULT '[]',
                $COLUMN_METADATA TEXT NOT NULL DEFAULT '[]',
                $COLUMN_COVER_HREF TEXT,
                $COLUMN_THUMBNAIL_HREF TEXT,
                PRIMARY KEY ($COLUMN_SERVER, $COLUMN_LIBRARY, $COLUMN_BOOK_ID)
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE $TABLE_NAME ADD COLUMN $COLUMN_AUTHORS TEXT NOT NULL DEFAULT '[]'")
            db.execSQL("ALTER TABLE $TABLE_NAME ADD COLUMN $COLUMN_METADATA TEXT NOT NULL DEFAULT '[]'")
            db.execSQL("ALTER TABLE $TABLE_NAME ADD COLUMN $COLUMN_COVER_HREF TEXT")
            db.execSQL("ALTER TABLE $TABLE_NAME ADD COLUMN $COLUMN_THUMBNAIL_HREF TEXT")
        }
    }

    fun getAllRecords(): List<DownloadedBookRecord> {
        val records = mutableListOf<DownloadedBookRecord>()
        readableDatabase.query(
            TABLE_NAME,
            arrayOf(
                COLUMN_SERVER,
                COLUMN_LIBRARY,
                COLUMN_BOOK_ID,
                COLUMN_TITLE,
                COLUMN_FORMAT,
                COLUMN_BOOK_URI,
                COLUMN_OPF_URI,
                COLUMN_AUTHORS,
                COLUMN_METADATA,
                COLUMN_COVER_HREF,
                COLUMN_THUMBNAIL_HREF
            ),
            null,
            null,
            null,
            null,
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                records.add(
                    DownloadedBookRecord(
                        key = DownloadedBookKey(cursor.getString(0), cursor.getString(1), cursor.getString(2)),
                        title = cursor.getString(3),
                        format = cursor.getString(4),
                        bookUri = cursor.getString(5),
                        opfUri = cursor.getString(6),
                        authors = parseStringArray(cursor.getString(7)),
                        metadata = parseMetadata(cursor.getString(8)),
                        coverHref = cursor.getString(9),
                        thumbnailHref = cursor.getString(10)
                    )
                )
            }
        }
        return records
    }

    fun delete(key: DownloadedBookKey) {
        writableDatabase.delete(
            TABLE_NAME,
            "$COLUMN_SERVER = ? AND $COLUMN_LIBRARY = ? AND $COLUMN_BOOK_ID = ?",
            arrayOf(key.serverIdentity, key.libraryIdentity, key.bookId)
        )
    }

    fun recordDownload(record: DownloadedBookRecord) {
        val values = ContentValues().apply {
            put(COLUMN_SERVER, record.key.serverIdentity)
            put(COLUMN_LIBRARY, record.key.libraryIdentity)
            put(COLUMN_BOOK_ID, record.key.bookId)
            put(COLUMN_TITLE, record.title)
            put(COLUMN_FORMAT, record.format)
            put(COLUMN_BOOK_URI, record.bookUri)
            put(COLUMN_OPF_URI, record.opfUri)
            put(COLUMN_AUTHORS, JSONArray(record.authors).toString())
            put(COLUMN_METADATA, metadataToJson(record.metadata))
            put(COLUMN_COVER_HREF, record.coverHref)
            put(COLUMN_THUMBNAIL_HREF, record.thumbnailHref)
            put(COLUMN_DOWNLOADED_AT, System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict(
            TABLE_NAME,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    private fun parseStringArray(json: String): List<String> = runCatching {
        val array = JSONArray(json)
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }.getOrDefault(emptyList())

    private fun metadataToJson(fields: List<OpdsMetadataField>): String = JSONArray().apply {
        fields.forEach { field ->
            put(JSONObject().put("name", field.name).put("value", field.value))
        }
    }.toString()

    private fun parseMetadata(json: String): List<OpdsMetadataField> = runCatching {
        val array = JSONArray(json)
        (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { field ->
                val name = field.optString("name")
                val value = field.optString("value")
                if (name.isNotBlank()) OpdsMetadataField(name, value) else null
            }
        }
    }.getOrDefault(emptyList())

    companion object {
        private const val DATABASE_NAME = "downloaded_books.db"
        private const val DATABASE_VERSION = 2
        private const val TABLE_NAME = "downloaded_books"
        private const val COLUMN_SERVER = "server_identity"
        private const val COLUMN_LIBRARY = "library_identity"
        private const val COLUMN_BOOK_ID = "book_id"
        private const val COLUMN_TITLE = "title"
        private const val COLUMN_FORMAT = "format"
        private const val COLUMN_BOOK_URI = "book_uri"
        private const val COLUMN_OPF_URI = "opf_uri"
        private const val COLUMN_DOWNLOADED_AT = "downloaded_at"
        private const val COLUMN_AUTHORS = "authors_json"
        private const val COLUMN_METADATA = "metadata_json"
        private const val COLUMN_COVER_HREF = "cover_href"
        private const val COLUMN_THUMBNAIL_HREF = "thumbnail_href"
    }
}
