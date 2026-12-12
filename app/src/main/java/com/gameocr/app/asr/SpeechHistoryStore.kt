package com.gameocr.app.asr

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Writer
import javax.inject.Inject
import javax.inject.Singleton

internal data class RecordedSpeechSession(val id: String, val startedAt: Long, val count: Long)

/** Separate additive store. No preferences, keystore, existing databases or model paths change. */
@Singleton
internal class SpeechHistoryStore @Inject constructor(@ApplicationContext context: Context) :
    SQLiteOpenHelper(context, "speech-history.db", null, 1) {
    val manualEdits = MutableSharedFlow<String>(extraBufferCapacity = 4)
    fun notifyManualEdit(session: String) { manualEdits.tryEmit(session) }

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    suspend fun between(session: String, first: Long, last: Long) = withContext(Dispatchers.IO) {
        read("SELECT body, state FROM segments WHERE session=? AND seq BETWEEN ? AND ? ORDER BY seq",
            arrayOf(session, first.toString(), last.toString()))
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE segments(session TEXT NOT NULL, seq INTEGER NOT NULL, " +
                "generation INTEGER NOT NULL, created INTEGER NOT NULL, state TEXT NOT NULL, body TEXT NOT NULL, " +
                "PRIMARY KEY(session, seq))",
        )
        db.execSQL("CREATE INDEX segments_pending ON segments(session, generation, state, seq)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Missing speech history migration $oldVersion to $newVersion")
    }

    suspend fun write(record: SpeechHistoryRecord) = withContext(Dispatchers.IO) {
        put(writableDatabase, record)
    }

    suspend fun pending(session: String, generation: Long, after: Long, limit: Int) = withContext(Dispatchers.IO) {
        read(
            "SELECT body, state FROM segments WHERE session=? AND generation=? AND state='queued' AND seq>? ORDER BY seq LIMIT ?",
            arrayOf(session, generation.toString(), after.toString(), limit.toString()),
        )
    }

    suspend fun cancelPending(session: String, generation: Long?) = withContext(Dispatchers.IO) {
        val clause = if (generation == null) "session=?" else "session=? AND generation<>?"
        val args = if (generation == null) arrayOf(session) else arrayOf(session, generation.toString())
        writableDatabase.execSQL(
            "UPDATE segments SET state='canceled' WHERE $clause AND state IN ('queued','translating')", args,
        )
    }

    suspend fun sessions(): List<RecordedSpeechSession> = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery(
            "SELECT session, MIN(created), COUNT(*) FROM segments GROUP BY session ORDER BY MIN(created) DESC",
            null,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(RecordedSpeechSession(cursor.getString(0), cursor.getLong(1), cursor.getLong(2)))
            }
        }
    }

    suspend fun page(session: String, after: Long = 0, limit: Int = 100) = withContext(Dispatchers.IO) {
        read(
            "SELECT body, state FROM segments WHERE session=? AND seq>? ORDER BY seq LIMIT ?",
            arrayOf(session, after.toString(), limit.toString()),
        )
    }

    suspend fun before(session: String, sequence: Long, limit: Int) = withContext(Dispatchers.IO) {
        read("SELECT body, state FROM segments WHERE session=? AND seq<? ORDER BY seq DESC LIMIT ?",
            arrayOf(session, sequence.toString(), limit.toString())).asReversed()
    }

    /** Commit a complete response or none, including merge groups and revision checks. */
    suspend fun apply(expected: List<SpeechHistoryRecord>, changed: List<SpeechHistoryRecord>): Boolean =
        withContext(Dispatchers.IO) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                if (expected.any { record ->
                    read("SELECT body, state FROM segments WHERE session=? AND seq=?",
                        arrayOf(record.session, record.sequence.toString())).singleOrNull() != record
                }) return@withContext false
                changed.forEach { put(db, it) }
                db.setTransactionSuccessful()
                true
            } finally {
                db.endTransaction()
            }
        }

    suspend fun export(session: String, writer: Writer, format: SpeechExportFormat, mode: SpeechTextMode) {
        val output = SpeechExportWriter(writer, format, mode)
        forEachBatch(session, 100) { rows -> rows.forEach(output::add) }
        output.finish()
    }

    suspend fun forEachBatch(session: String, count: Int, action: suspend (List<SpeechHistoryRecord>) -> Unit) {
        var after = 0L
        while (true) {
            val rows = page(session, after, count)
            if (rows.isEmpty()) return
            action(rows)
            after = rows.last().sequence
        }
    }

    private fun put(db: SQLiteDatabase, record: SpeechHistoryRecord) {
        val values = ContentValues().apply {
            put("session", record.session)
            put("seq", record.sequence)
            put("generation", record.generation)
            put("created", record.finalizedAtMs)
            put("state", record.state)
            put("body", json.encodeToString(record))
        }
        check(db.insertWithOnConflict("segments", null, values, SQLiteDatabase.CONFLICT_REPLACE) >= 0)
    }

    private fun read(sql: String, args: Array<String>): List<SpeechHistoryRecord> =
        readableDatabase.rawQuery(sql, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val record = json.decodeFromString<SpeechHistoryRecord>(cursor.getString(0))
                    val state = cursor.getString(1)
                    add(if (state == record.state) record else record.copy(state = state))
                }
            }
        }
}
