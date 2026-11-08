package com.example.opdsbrowser

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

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
    val thumbnailHref: String? = null,
    val localId: String = createLocalId(key, bookUri)
) {
    companion object {
        fun createLocalId(key: DownloadedBookKey, bookUri: String): String {
            val parts = listOf(key.serverIdentity, key.libraryIdentity, key.bookId)
            val raw = if (parts.all(String::isNotBlank)) "remote:" + parts.joinToString("\u001f")
                else "local:$bookUri"
            return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    }
}

class DownloadedBooksDatabase(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) = createTable(db, TABLE_NAME)

    private fun createTable(db: SQLiteDatabase, name: String) {
        db.execSQL("""
            CREATE TABLE $name (
                $COLUMN_LOCAL_ID TEXT NOT NULL PRIMARY KEY,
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
                $COLUMN_THUMBNAIL_HREF TEXT
            )
        """.trimIndent())
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE $TABLE_NAME ADD COLUMN $COLUMN_AUTHORS TEXT NOT NULL DEFAULT '[]'")
            db.execSQL("ALTER TABLE $TABLE_NAME ADD COLUMN $COLUMN_METADATA TEXT NOT NULL DEFAULT '[]'")
            db.execSQL("ALTER TABLE $TABLE_NAME ADD COLUMN $COLUMN_COVER_HREF TEXT")
            db.execSQL("ALTER TABLE $TABLE_NAME ADD COLUMN $COLUMN_THUMBNAIL_HREF TEXT")
        }
        if (oldVersion < 3) {
            db.beginTransaction()
            try {
                db.execSQL("ALTER TABLE " + TABLE_NAME + " RENAME TO " + TABLE_NAME + "_old")
                createTable(db, TABLE_NAME)
                db.execSQL("""
                    INSERT INTO $TABLE_NAME (
                        $COLUMN_LOCAL_ID, $COLUMN_SERVER, $COLUMN_LIBRARY, $COLUMN_BOOK_ID,
                        $COLUMN_TITLE, $COLUMN_FORMAT, $COLUMN_BOOK_URI, $COLUMN_OPF_URI,
                        $COLUMN_DOWNLOADED_AT, $COLUMN_AUTHORS, $COLUMN_METADATA,
                        $COLUMN_COVER_HREF, $COLUMN_THUMBNAIL_HREF
                    )
                    SELECT lower(hex(randomblob(16))), $COLUMN_SERVER, $COLUMN_LIBRARY, $COLUMN_BOOK_ID,
                        $COLUMN_TITLE, $COLUMN_FORMAT, $COLUMN_BOOK_URI, $COLUMN_OPF_URI,
                        $COLUMN_DOWNLOADED_AT, $COLUMN_AUTHORS, $COLUMN_METADATA,
                        $COLUMN_COVER_HREF, $COLUMN_THUMBNAIL_HREF
                    FROM ${TABLE_NAME}_old
                """.trimIndent())
                db.execSQL("DROP TABLE " + TABLE_NAME + "_old")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun getAllRecords(): List<DownloadedBookRecord> {
        val records = mutableListOf<DownloadedBookRecord>()
        readableDatabase.query(TABLE_NAME, arrayOf(
            COLUMN_LOCAL_ID, COLUMN_SERVER, COLUMN_LIBRARY, COLUMN_BOOK_ID, COLUMN_TITLE,
            COLUMN_FORMAT, COLUMN_BOOK_URI, COLUMN_OPF_URI, COLUMN_AUTHORS, COLUMN_METADATA,
            COLUMN_COVER_HREF, COLUMN_THUMBNAIL_HREF
        ), null, null, null, null, null).use { cursor ->
            while (cursor.moveToNext()) records.add(DownloadedBookRecord(
                key = DownloadedBookKey(cursor.getString(1), cursor.getString(2), cursor.getString(3)),
                title = cursor.getString(4),
                format = cursor.getString(5),
                bookUri = cursor.getString(6),
                opfUri = cursor.getString(7),
                authors = parseStringArray(cursor.getString(8)),
                metadata = parseMetadata(cursor.getString(9)),
                coverHref = cursor.getString(10),
                thumbnailHref = cursor.getString(11),
                localId = cursor.getString(0)
            ))
        }
        return records
    }

    fun delete(key: DownloadedBookKey) {
        writableDatabase.delete(TABLE_NAME,
            "$COLUMN_SERVER = ? AND $COLUMN_LIBRARY = ? AND $COLUMN_BOOK_ID = ?",
            arrayOf(key.serverIdentity, key.libraryIdentity, key.bookId))
    }

    fun delete(localId: String) {
        writableDatabase.delete(TABLE_NAME, "$COLUMN_LOCAL_ID = ?", arrayOf(localId))
    }

    fun recordDownload(record: DownloadedBookRecord) = upsert(record)
    fun recordDiscovered(record: DownloadedBookRecord) = upsert(record)

    private fun upsert(record: DownloadedBookRecord) {
        val values = ContentValues().apply {
            put(COLUMN_LOCAL_ID, record.localId)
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
        val database = writableDatabase
        val remoteIdentity = listOf(
            record.key.serverIdentity,
            record.key.libraryIdentity,
            record.key.bookId
        )
        if (remoteIdentity.all(String::isNotBlank)) {
            database.delete(
                TABLE_NAME,
                "$COLUMN_SERVER = ? AND $COLUMN_LIBRARY = ? AND $COLUMN_BOOK_ID = ?",
                remoteIdentity.toTypedArray()
            )
        }
        database.insertWithOnConflict(TABLE_NAME, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun parseStringArray(json: String): List<String> = runCatching {
        val array = JSONArray(json)
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }.getOrDefault(emptyList())

    private fun metadataToJson(fields: List<OpdsMetadataField>): String = JSONArray().apply {
        fields.forEach { put(JSONObject().put("name", it.name).put("value", it.value)) }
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
        private const val DATABASE_VERSION = 3
        private const val TABLE_NAME = "downloaded_books"
        private const val COLUMN_LOCAL_ID = "local_id"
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
