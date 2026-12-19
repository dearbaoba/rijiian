package com.rijiian.daybrief

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.concurrent.Callable
import java.util.concurrent.Executors

data class BriefRow(
    val day: String,
    val generatedAt: Long,
    val screenMin: Int,
    val body: String,
)

object Store {
    private lateinit var helper: Db
    private val exec = Executors.newSingleThreadExecutor()
    private val seen = HashMap<String, Long>()
    @Volatile private var ready = false

    fun init(ctx: Context) {
        if (ready) return
        synchronized(this) {
            if (ready) return
            helper = Db(ctx.applicationContext)
            ready = true
        }
    }

    fun insertAsync(e: Ev) {
        if (!ready) return
        exec.execute { insertDedup(e) }
    }

    /** 同一屏只留一条，停留变长时用新的秒数换掉旧记录。 */
    fun replaceDwell(e: Ev) {
        if (!ready) return
        exec.execute {
            val db = helper.writableDatabase
            db.delete(
                "events",
                "kind=? AND pkg=? AND detail=? AND ts>?",
                arrayOf("read", e.pkg, e.detail, (e.ts - 30 * 60_000).toString()),
            )
            val cv = ContentValues().apply {
                put("ts", e.ts)
                put("kind", e.kind)
                put("pkg", e.pkg)
                put("label", e.label)
                put("title", e.title)
                put("detail", e.detail)
            }
            db.insert("events", null, cv)
        }
    }

    fun events(from: Long, to: Long): List<Ev> = call {
        val c = helper.readableDatabase.query(
            "events",
            arrayOf("ts", "kind", "pkg", "label", "title", "detail"),
            "ts>=? AND ts<?",
            arrayOf(from.toString(), to.toString()),
            null, null, "ts ASC", "20000",
        )
        val out = ArrayList<Ev>(c.count.coerceAtLeast(0))
        c.use {
            while (it.moveToNext()) {
                out.add(
                    Ev(
                        it.getLong(0),
                        it.getString(1) ?: "",
                        it.getString(2) ?: "",
                        it.getString(3) ?: "",
                        it.getString(4) ?: "",
                        it.getString(5) ?: "",
                    ),
                )
            }
        }
        out
    }

    fun briefs(): List<BriefRow> = call {
        val c = helper.readableDatabase.query("briefings", null, null, null, null, null, "day DESC")
        val out = ArrayList<BriefRow>()
        c.use {
            while (it.moveToNext()) {
                out.add(
                    BriefRow(
                        it.getString(it.getColumnIndexOrThrow("day")),
                        it.getLong(it.getColumnIndexOrThrow("generated_at")),
                        it.getInt(it.getColumnIndexOrThrow("screen_min")),
                        it.getString(it.getColumnIndexOrThrow("body")) ?: "",
                    ),
                )
            }
        }
        out
    }

    fun recordedDays(): List<String> = call {
        val c = helper.readableDatabase.rawQuery(
            "SELECT DISTINCT strftime('%Y-%m-%d', ts/1000, 'unixepoch', 'localtime') AS d FROM events ORDER BY d DESC",
            null,
        )
        val out = ArrayList<String>()
        c.use {
            while (it.moveToNext()) {
                val day = it.getString(0) ?: continue
                if (day.length == 10) out.add(day)
            }
        }
        out
    }

    fun saveBrief(day: String, at: Long, screenMin: Int, body: String) = call {
        val cv = ContentValues().apply {
            put("day", day)
            put("generated_at", at)
            put("screen_min", screenMin)
            put("body", body)
        }
        helper.writableDatabase.insertWithOnConflict("briefings", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        Unit
    }

    fun clearBlocking() = call {
        val db = helper.writableDatabase
        db.delete("events", null, null)
        db.delete("briefings", null, null)
        seen.clear()
        Unit
    }

    fun pruneAsync() {
        if (!ready) return
        exec.execute {
            val db = helper.writableDatabase
            val cut = System.currentTimeMillis() - 14L * 24 * 3600_000
            db.delete("events", "ts<?", arrayOf(cut.toString()))
            val cutB = System.currentTimeMillis() - 120L * 24 * 3600_000
            db.delete("briefings", "generated_at<?", arrayOf(cutB.toString()))
        }
    }

    private fun insertDedup(e: Ev) {
        val key = e.kind + "|" + e.pkg + "|" + e.title + "|" + e.detail
        val window = when (e.kind) {
            "click" -> 900L
            "type" -> 8_000L
            "search" -> 8_000L
            "read" -> 20_000L
            "media" -> 600_000L
            else -> 12_000L
        }
        val prev = seen[key] ?: 0L
        if (e.ts - prev < window) return
        seen[key] = e.ts
        if (seen.size > 300) seen.clear()
        val cv = ContentValues().apply {
            put("ts", e.ts)
            put("kind", e.kind)
            put("pkg", e.pkg)
            put("label", e.label)
            put("title", e.title)
            put("detail", e.detail)
        }
        helper.writableDatabase.insert("events", null, cv)
    }

    private fun <T> call(block: () -> T): T = exec.submit(Callable { block() }).get()

    private class Db(ctx: Context) : SQLiteOpenHelper(ctx, "rijiian.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE events (
                  id INTEGER PRIMARY KEY AUTOINCREMENT,
                  ts INTEGER NOT NULL,
                  kind TEXT NOT NULL,
                  pkg TEXT NOT NULL DEFAULT '',
                  label TEXT NOT NULL DEFAULT '',
                  title TEXT NOT NULL DEFAULT '',
                  detail TEXT NOT NULL DEFAULT ''
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX idx_events_ts ON events(ts)")
            db.execSQL(
                """
                CREATE TABLE briefings (
                  day TEXT PRIMARY KEY,
                  generated_at INTEGER NOT NULL,
                  screen_min INTEGER NOT NULL,
                  body TEXT NOT NULL
                )
                """.trimIndent(),
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
}
