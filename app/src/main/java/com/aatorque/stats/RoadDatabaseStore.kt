package com.aatorque.stats

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import java.io.File

/** State archives are self-contained SQLite files. Only a bounded local set of geometry is read.
 * All methods are for background workers; callers must not run them on the UI thread.
 */
internal class RoadDatabaseStore(context: Context) {
    private val app = context.applicationContext

    data class Bounds(val south: Double, val west: Double, val north: Double, val east: Double) {
        init {
            require(south in -90.0..90.0 && north in south..90.0 &&
                west in -180.0..180.0 && east in west..180.0)
        }
    }

    data class Segment(val recordId: Long, val part: Int, val mph: Int,
        val direction: String?, val bounds: Bounds, val geometry: ByteArray,
        val updated: String? = null)

    companion object {
        private const val SCHEMA = 3
        private const val MAX_GEOMETRY_BYTES = 800_000
        private const val MAX_CANDIDATE_BYTES = 4 * 1024 * 1024
        private const val MAX_CANDIDATES = 512
        private val writerLock = Any()
        private val readerLock = Any()
    }

    internal fun stateFile(state: String): File {
        require(state in setOf("DE", "PA", "MD"))
        return File(RoadDataStorage.directory(app), "road-cache-$state.db")
    }

    private fun readOnly(file: File): SQLiteDatabase = SQLiteDatabase.openDatabase(
        file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)

    class Writer internal constructor(private val db: SQLiteDatabase) {
        var count = 0L
            private set

        fun insert(segment: Segment) {
            require(segment.recordId >= 0 && segment.part >= 0 && segment.mph in 1..120)
            require(segment.geometry.isNotEmpty() && segment.geometry.size <= MAX_GEOMETRY_BYTES)
            val row = db.insertOrThrow("roads", null, ContentValues().apply {
                put("record_id", segment.recordId)
                put("part", segment.part)
                put("mph", segment.mph)
                put("direction", segment.direction)
                put("geometry", segment.geometry)
                put("record_updated", segment.updated)
            })
            val b = segment.bounds
            db.insertOrThrow("road_bounds", null, ContentValues().apply {
                put("id", row)
                put("south", b.south)
                put("north", b.north)
                put("west", b.west)
                put("east", b.east)
            })
            // Use built-in SQLite B-tree indexes, not the optional R-Tree extension.
            // Long or unusually wide geometries go in a shared overflow bucket.
            val cells = RoadSpatialGrid.cells(b.south, b.west, b.north, b.east)
                ?: longArrayOf(RoadSpatialGrid.OVERFLOW)
            for (cell in cells) {
                db.insertOrThrow("road_cells", null, ContentValues().apply {
                    put("cell", cell)
                    put("road_id", row)
                })
            }
            count++
        }
    }

    /** Build separately from the live file. A failed or interrupted build cannot replace it.
     * populate must throw if the source download is incomplete. expectedParts, when known,
     * is the number of geometry parts, not the count of original multipart features.
     */
    fun replace(state: String, expectedParts: Long? = null, populate: (Writer) -> Unit): Long =
        synchronized(writerLock) {
            val target = stateFile(state)
            val temp = File.createTempFile("road-$state-", ".partial", target.parentFile)
            try {
                val count = SQLiteDatabase.openOrCreateDatabase(temp, null).use { db ->
                    db.rawQuery("PRAGMA journal_mode=DELETE", null).use {
                        check(it.moveToFirst() && it.getString(0).equals("delete", true))
                    }
                    db.execSQL("CREATE TABLE roads (id INTEGER PRIMARY KEY, record_id INTEGER NOT NULL, " +
                        "part INTEGER NOT NULL, mph INTEGER NOT NULL, direction TEXT, geometry BLOB NOT NULL, record_updated TEXT, " +
                        "UNIQUE(record_id,part))")
                    db.execSQL("CREATE TABLE road_bounds (id INTEGER PRIMARY KEY, south REAL NOT NULL, " +
                        "north REAL NOT NULL, west REAL NOT NULL, east REAL NOT NULL)")
                    db.execSQL("CREATE TABLE road_cells (cell INTEGER NOT NULL, road_id INTEGER NOT NULL, " +
                        "PRIMARY KEY(cell,road_id)) WITHOUT ROWID")
                    db.execSQL("CREATE INDEX road_cells_road_id ON road_cells(road_id)")
                    db.version = SCHEMA
                    val writer = Writer(db)
                    db.beginTransaction()
                    try {
                        populate(writer)
                        check(writer.count > 0 && (expectedParts == null || writer.count == expectedParts)) {
                            "Incomplete road database"
                        }
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                    writer.count
                }
                readOnly(temp).use { db ->
                    db.rawQuery("PRAGMA integrity_check", null).use {
                        check(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext())
                    }
                    check(validateIndex(db) == count) { "Incomplete geographic index" }
                }
                check(listOf("-wal", "-shm", "-journal").none { File(temp.path + it).exists() })
                synchronized(readerLock) {
                    check(listOf("-wal", "-shm", "-journal").none { File(target.path + it).exists() })
                    // Same-directory rename is atomic: the previous live file stays intact until publication.
                    Os.rename(temp.path, target.path)
                }
                count
            } finally {
                temp.delete()
                listOf("-wal", "-shm", "-journal").forEach { File(temp.path + it).delete() }
            }
        }

    /** Validate an existing archive once on startup or when its file identity changes. */
    fun inspect(state: String): Long? = synchronized(readerLock) {
        val file = stateFile(state)
        if (!file.isFile || file.length() <= 0) return@synchronized null
        readOnly(file).use { db ->
            check(db.version in 2..SCHEMA)
            db.rawQuery("PRAGMA quick_check", null).use {
                check(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext())
            }
            validateIndex(db)
        }
    }

    private fun validateIndex(db: SQLiteDatabase): Long =
        db.rawQuery("SELECT (SELECT COUNT(*) FROM roads), (SELECT COUNT(*) FROM road_bounds), " +
            "(SELECT COUNT(*) FROM roads r WHERE NOT EXISTS " +
            "(SELECT 1 FROM road_cells c WHERE c.road_id=r.id) OR NOT EXISTS " +
            "(SELECT 1 FROM road_bounds b WHERE b.id=r.id)), " +
            "(SELECT COUNT(*) FROM road_cells c WHERE NOT EXISTS (SELECT 1 FROM roads r WHERE r.id=c.road_id))",
            null).use {
            check(it.moveToFirst() && it.getLong(0) > 0 && it.getLong(0) == it.getLong(1) &&
                it.getLong(2) == 0L && it.getLong(3) == 0L) { "Invalid geographic index" }
            it.getLong(0)
        }

    /** Null indicates unavailable or too many candidates. Never return a silently truncated set. */
    fun nearby(state: String, box: Bounds): List<Segment>? = synchronized(readerLock) {
        val file = stateFile(state)
        if (!file.isFile) return@synchronized null
        readOnly(file).use { db ->
            check(db.version in 2..SCHEMA)
            val cells = RoadSpatialGrid.cells(box.south, box.west, box.north, box.east)
                ?: return@synchronized null
            val keys = cells + RoadSpatialGrid.OVERFLOW
            val placeholders = keys.joinToString(",") { "?" }
            val args = keys.map { it.toString() } + listOf(box.north.toString(),
                box.south.toString(), box.east.toString(), box.west.toString(), (MAX_CANDIDATES + 1).toString())
            db.rawQuery("SELECT r.record_id,r.part,r.mph,r.direction,b.south,b.west,b.north,b.east," +
                "length(r.geometry),r.geometry," + (if (db.version >= 3) "r.record_updated" else "NULL") + " FROM " +
                "(SELECT DISTINCT road_id FROM road_cells WHERE cell IN ($placeholders)) c " +
                "JOIN road_bounds b ON b.id=c.road_id JOIN roads r ON r.id=c.road_id " +
                "WHERE b.south<=? AND b.north>=? AND b.west<=? AND b.east>=? LIMIT ?",
                args.toTypedArray()).use { cursor ->
                val candidates = ArrayList<Segment>()
                var bytes = 0
                while (cursor.moveToNext()) {
                    val size = cursor.getInt(8)
                    if (candidates.size == MAX_CANDIDATES || size !in 1..MAX_GEOMETRY_BYTES ||
                        bytes + size > MAX_CANDIDATE_BYTES) return@synchronized null
                    bytes += size
                    candidates.add(Segment(cursor.getLong(0), cursor.getInt(1), cursor.getInt(2),
                        if (cursor.isNull(3)) null else cursor.getString(3),
                        Bounds(cursor.getDouble(4).coerceAtLeast(-90.0), cursor.getDouble(5).coerceAtLeast(-180.0),
                            cursor.getDouble(6).coerceAtMost(90.0), cursor.getDouble(7).coerceAtMost(180.0)),
                        cursor.getBlob(9), if (cursor.isNull(10)) null else cursor.getString(10)))
                }
                candidates
            }
        }
    }
}
