package com.hlkradar.app.radar

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * On-phone detection log, for every sensor.
 *  samples: one row per second per sensor while it is triggered (distance + zone)
 *  events : one row per visit to a zone (start, end, closest distance)
 * Zone codes match Zone.ordinal: 1 far, 2 rose, 3 red.
 */
class RadarLog(private val context: Context) : SQLiteOpenHelper(context, DB_NAME, null, 3) {

    companion object {
        const val DB_NAME = "sensor_log.db"
    }

    data class Bucket(val ts: Long, val minCm: Int, val maxCm: Int, val zone: Int, val count: Int)
    data class EnergyBucket(val ts: Long, val moving: Float, val still: Float, val avgMoving: Float, val avgStill: Float)
    data class Event(val start: Long, val end: Long, val zone: Int, val minCm: Int, val sensor: String)

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE samples (ts INTEGER NOT NULL, sensor TEXT NOT NULL, cm INTEGER NOT NULL, state INTEGER NOT NULL, zone INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX idx_samples_ts ON samples(ts)")
        db.execSQL("CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, sensor TEXT NOT NULL, start_ts INTEGER NOT NULL, end_ts INTEGER NOT NULL, zone INTEGER NOT NULL, min_cm INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX idx_events_start ON events(start_ts)")
        createEnergy(db)
    }

    private fun createEnergy(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS energy (ts INTEGER NOT NULL, sensor TEXT NOT NULL, moving INTEGER NOT NULL, still INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_energy_ts ON energy(sensor, ts)")
        createEnergyMinutes(db)
    }

    /** One row per radar per minute (peak + average), kept for a year. */
    private fun createEnergyMinutes(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS energy_min (ts INTEGER NOT NULL, sensor TEXT NOT NULL, mmax INTEGER NOT NULL, smax INTEGER NOT NULL, mavg REAL NOT NULL, savg REAL NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_energy_min_ts ON energy_min(sensor, ts)")
    }

    fun addEnergyMinute(ts: Long, sensor: String, mmax: Int, smax: Int, mavg: Float, savg: Float) {
        writableDatabase.execSQL("INSERT INTO energy_min (ts, sensor, mmax, smax, mavg, savg) VALUES (?, ?, ?, ?, ?, ?)", arrayOf<Any>(ts, sensor, mmax, smax, mavg, savg))
    }

    /** Raw 5-second energy is kept for a week; the per-minute table for a year. */
    fun pruneEnergy(now: Long) {
        writableDatabase.execSQL("DELETE FROM energy WHERE ts < ?", arrayOf<Any>(now - 8 * 86_400_000L))
        writableDatabase.execSQL("DELETE FROM energy_min WHERE ts < ?", arrayOf<Any>(now - 370 * 86_400_000L))
    }

    fun oldestEnergy(sensor: String): Long? {
        readableDatabase.rawQuery("SELECT MIN(ts) FROM energy_min WHERE sensor = ?", arrayOf(sensor)).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
        }
        readableDatabase.rawQuery("SELECT MIN(ts) FROM energy WHERE sensor = ?", arrayOf(sensor)).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0)
        }
        return null
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createEnergy(db)
        if (oldVersion < 3) createEnergyMinutes(db)
    }

    /** HLK radar energy, every few seconds while recording. */
    fun addEnergy(ts: Long, sensor: String, moving: Int, still: Int) {
        writableDatabase.execSQL("INSERT INTO energy (ts, sensor, moving, still) VALUES (?, ?, ?, ?)", arrayOf<Any>(ts, sensor, moving, still))
    }

    /** Highest energy per time bucket (so short movements are not averaged away). */
    fun energyBuckets(from: Long, to: Long, bucketMs: Long, sensor: String): List<EnergyBucket> {
        val b = bucketMs.coerceAtLeast(1000L)
        val out = ArrayList<EnergyBucket>()
        val args = arrayOf(sensor, from.toString(), to.toString())
        val sql = if (b < 60_000L || from > System.currentTimeMillis() - 7 * 86_400_000L && b < 300_000L) {
            "SELECT (ts / $b) * $b AS t, MAX(moving), MAX(still), AVG(moving), AVG(still) FROM energy WHERE sensor = ? AND ts >= ? AND ts < ? GROUP BY t ORDER BY t"
        } else {
            "SELECT (ts / $b) * $b AS t, MAX(mmax), MAX(smax), AVG(mavg), AVG(savg) FROM energy_min WHERE sensor = ? AND ts >= ? AND ts < ? GROUP BY t ORDER BY t"
        }
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) out.add(EnergyBucket(c.getLong(0), c.getFloat(1), c.getFloat(2), c.getFloat(3), c.getFloat(4)))
        }
        return out
    }

    fun addSample(ts: Long, sensor: String, cm: Int, state: Int, zone: Int) {
        writableDatabase.execSQL(
            "INSERT INTO samples (ts, sensor, cm, state, zone) VALUES (?, ?, ?, ?, ?)",
            arrayOf<Any>(ts, sensor, cm, state, zone),
        )
    }

    fun openEvent(sensor: String, start: Long, zone: Int, cm: Int): Long {
        val v = ContentValues().apply {
            put("sensor", sensor)
            put("start_ts", start)
            put("end_ts", start)
            put("zone", zone)
            put("min_cm", cm)
        }
        return writableDatabase.insert("events", null, v)
    }

    fun updateEvent(id: Long, end: Long, minCm: Int) {
        writableDatabase.execSQL("UPDATE events SET end_ts = ?, min_cm = ? WHERE id = ?", arrayOf<Any>(end, minCm, id))
    }

    fun prune(before: Long) {
        val db = writableDatabase
        db.execSQL("DELETE FROM samples WHERE ts < ?", arrayOf<Any>(before))
        db.execSQL("DELETE FROM events WHERE end_ts < ?", arrayOf<Any>(before))
    }

    fun clear() {
        val db = writableDatabase
        db.execSQL("DELETE FROM samples")
        db.execSQL("DELETE FROM events")
        db.execSQL("DELETE FROM energy")
        db.execSQL("DELETE FROM energy_min")
        db.execSQL("VACUUM")
    }

    private fun filter(zone: Int?, sensor: String?, args: MutableList<String>): String {
        var s = ""
        if (zone != null) s += " AND zone = $zone"
        if (sensor != null) {
            s += " AND sensor = ?"
            args.add(sensor)
        }
        return s
    }

    fun buckets(from: Long, to: Long, bucketMs: Long, zone: Int?, sensor: String?): List<Bucket> {
        val b = bucketMs.coerceAtLeast(1000L)
        val args = mutableListOf(from.toString(), to.toString())
        val f = filter(zone, sensor, args)
        val out = ArrayList<Bucket>()
        readableDatabase.rawQuery(
            "SELECT (ts / $b) * $b AS t, MIN(cm), MAX(cm), MAX(zone), COUNT(*) FROM samples WHERE ts >= ? AND ts < ?$f GROUP BY t ORDER BY t",
            args.toTypedArray(),
        ).use { c -> while (c.moveToNext()) out.add(Bucket(c.getLong(0), c.getInt(1), c.getInt(2), c.getInt(3), c.getInt(4))) }
        return out
    }

    fun zoneSeconds(from: Long, to: Long, sensor: String?): Map<Int, Int> {
        val args = mutableListOf(from.toString(), to.toString())
        val f = filter(null, sensor, args)
        return countBy("SELECT zone, COUNT(*) FROM samples WHERE ts >= ? AND ts < ?$f GROUP BY zone", args)
    }

    fun eventCounts(from: Long, to: Long, sensor: String?): Map<Int, Int> {
        val args = mutableListOf(from.toString(), to.toString())
        val f = filter(null, sensor, args)
        return countBy("SELECT zone, COUNT(*) FROM events WHERE start_ts >= ? AND start_ts < ?$f GROUP BY zone", args)
    }

    private fun countBy(sql: String, args: List<String>): Map<Int, Int> {
        val out = HashMap<Int, Int>()
        readableDatabase.rawQuery(sql, args.toTypedArray()).use { c -> while (c.moveToNext()) out[c.getInt(0)] = c.getInt(1) }
        return out
    }

    fun events(from: Long, to: Long, zone: Int?, sensor: String?, limit: Int): List<Event> {
        val args = mutableListOf(from.toString(), to.toString())
        val f = filter(zone, sensor, args)
        val out = ArrayList<Event>()
        readableDatabase.rawQuery(
            "SELECT start_ts, end_ts, zone, min_cm, sensor FROM events WHERE start_ts >= ? AND start_ts < ?$f ORDER BY start_ts DESC LIMIT $limit",
            args.toTypedArray(),
        ).use { c -> while (c.moveToNext()) out.add(Event(c.getLong(0), c.getLong(1), c.getInt(2), c.getInt(3), c.getString(4))) }
        return out
    }

    fun allEvents(from: Long, to: Long): List<Event> {
        val out = ArrayList<Event>()
        readableDatabase.rawQuery(
            "SELECT start_ts, end_ts, zone, min_cm, sensor FROM events WHERE start_ts >= ? AND start_ts < ? ORDER BY start_ts",
            arrayOf(from.toString(), to.toString()),
        ).use { c -> while (c.moveToNext()) out.add(Event(c.getLong(0), c.getLong(1), c.getInt(2), c.getInt(3), c.getString(4))) }
        return out
    }

    fun oldestSample(): Long? {
        readableDatabase.rawQuery("SELECT MIN(ts) FROM samples", null).use { c ->
            return if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }

    fun sizeBytes(): Long {
        val f = context.getDatabasePath(DB_NAME)
        val wal = java.io.File(f.path + "-wal")
        return f.length() + (if (wal.exists()) wal.length() else 0L)
    }
}
