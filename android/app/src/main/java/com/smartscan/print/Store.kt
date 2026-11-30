package com.smartscan.print

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

val PAPER_NAMES = listOf("A4", "A3", "A5", "Letter", "Custom")

/** Settings, kept on the device only. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("smartscan", Context.MODE_PRIVATE)

    var paper: Int
        get() = sp.getInt("paper", 0)
        set(v) = sp.edit().putInt("paper", v).apply()
    var quality: Int // 0 small, 1 balanced, 2 high
        get() = sp.getInt("quality", 1)
        set(v) = sp.edit().putInt("quality", v).apply()
    var marginMm: Int
        get() = sp.getInt("margin", 5)
        set(v) = sp.edit().putInt("margin", v).apply()
    var customW: Int
        get() = sp.getInt("cw", 210)
        set(v) = sp.edit().putInt("cw", v.coerceIn(50, 1200)).apply()
    var customH: Int
        get() = sp.getInt("ch", 297)
        set(v) = sp.edit().putInt("ch", v.coerceIn(50, 1200)).apply()
    var autoCrop: Boolean
        get() = sp.getBoolean("crop", true)
        set(v) = sp.edit().putBoolean("crop", v).apply()

    /** Show the crop editor (corners can be dragged) after every capture or import. */
    var confirmCrop: Boolean
        get() = sp.getBoolean("confirm_crop", true)
        set(v) = sp.edit().putBoolean("confirm_crop", v).apply()
    var autoCapture: Boolean
        get() = sp.getBoolean("auto_capture", true)
        set(v) = sp.edit().putBoolean("auto_capture", v).apply()
    /** How long the page must stay detected and steady before the camera shoots by itself. */
    var autoCaptureMs: Int
        get() = sp.getInt("auto_ms", 1200)
        set(v) = sp.edit().putInt("auto_ms", v.coerceIn(500, 4000)).apply()
    var ocrLang: Int
        get() = sp.getInt("ocr_lang", 3)
        set(v) = sp.edit().putInt("ocr_lang", v).apply()
    var timerSec: Int
        get() = sp.getInt("timer", 0)
        set(v) = sp.edit().putInt("timer", v).apply()

    /** Portrait paper size in PDF points. */
    fun paperPt(): Pair<Double, Double> = when (paper) {
        0 -> 595.276 to 841.89
        1 -> 841.89 to 1190.551
        2 -> 419.528 to 595.276
        3 -> 612.0 to 792.0
        else -> customW * 72.0 / 25.4 to customH * 72.0 / 25.4
    }

    fun jpegQuality(): Int = intArrayOf(70, 85, 95)[quality.coerceIn(0, 2)]
    fun marginPt(): Double = marginMm * 72.0 / 25.4
}

data class DocEntry(
    val id: Long, val name: String, val pdf: String, val pages: Int, val mode: Int, val created: Long,
    val folder: String = "", val fav: Boolean = false, val deletedAt: Long = 0L, val ocr: String = ""
)

/** Local document history (SQLite). Never leaves the device. */
class History(private val ctx: Context) : SQLiteOpenHelper(ctx, "history.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE docs(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, pdf TEXT NOT NULL, " +
                "pages INTEGER NOT NULL, mode INTEGER NOT NULL, created INTEGER NOT NULL, " +
                "folder TEXT NOT NULL DEFAULT '', fav INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, ocr TEXT NOT NULL DEFAULT '')"
        )
        db.execSQL("CREATE TABLE folders(name TEXT PRIMARY KEY)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE docs ADD COLUMN folder TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE docs ADD COLUMN fav INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE docs ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE docs ADD COLUMN ocr TEXT NOT NULL DEFAULT ''")
            db.execSQL("CREATE TABLE IF NOT EXISTS folders(name TEXT PRIMARY KEY)")
        }
    }

    fun upsert(id: Long, name: String, pdf: String, pages: Int, mode: Int): Long {
        val v = ContentValues().apply {
            put("name", name); put("pdf", pdf); put("pages", pages); put("mode", mode)
        }
        if (id >= 0) {
            writableDatabase.update("docs", v, "id=?", arrayOf(id.toString()))
            return id
        }
        v.put("created", System.currentTimeMillis())
        return writableDatabase.insert("docs", null, v)
    }

    private fun query(where: String): List<DocEntry> {
        val out = ArrayList<DocEntry>()
        readableDatabase.rawQuery(
            "SELECT id,name,pdf,pages,mode,created,folder,fav,deleted,ocr FROM docs WHERE $where ORDER BY created DESC LIMIT 500", null
        ).use { c ->
            while (c.moveToNext()) out += DocEntry(
                c.getLong(0), c.getString(1), c.getString(2), c.getInt(3), c.getInt(4), c.getLong(5),
                c.getString(6), c.getInt(7) == 1, c.getLong(8), c.getString(9)
            )
        }
        return out
    }

    fun list(): List<DocEntry> = query("deleted=0")

    /** Recently deleted documents; anything older than 30 days is removed for good. */
    fun listTrash(): List<DocEntry> {
        val limit = System.currentTimeMillis() - 30L * 24 * 3600 * 1000
        query("deleted>0 AND deleted<$limit").forEach { delete(it) }
        return query("deleted>0")
    }

    fun rename(id: Long, name: String, pdf: String) {
        val v = ContentValues().apply { put("name", name); put("pdf", pdf) }
        writableDatabase.update("docs", v, "id=?", arrayOf(id.toString()))
    }

    private fun set(id: Long, col: String, value: Any) {
        val v = ContentValues()
        when (value) {
            is Int -> v.put(col, value)
            is Long -> v.put(col, value)
            else -> v.put(col, value.toString())
        }
        writableDatabase.update("docs", v, "id=?", arrayOf(id.toString()))
    }

    fun setFolder(id: Long, folder: String) = set(id, "folder", folder)
    fun setFav(id: Long, fav: Boolean) = set(id, "fav", if (fav) 1 else 0)
    fun setOcr(id: Long, text: String) = set(id, "ocr", text)
    fun trash(id: Long) = set(id, "deleted", System.currentTimeMillis())
    fun restore(id: Long) = set(id, "deleted", 0L)

    fun folders(): List<String> {
        val out = ArrayList<String>()
        readableDatabase.rawQuery("SELECT name FROM folders ORDER BY name COLLATE NOCASE", null).use { c -> while (c.moveToNext()) out += c.getString(0) }
        return out
    }

    fun addFolder(name: String) {
        writableDatabase.insertWithOnConflict("folders", null, ContentValues().apply { put("name", name) }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun renameFolder(old: String, new: String) {
        writableDatabase.update("folders", ContentValues().apply { put("name", new) }, "name=?", arrayOf(old))
        writableDatabase.update("docs", ContentValues().apply { put("folder", new) }, "folder=?", arrayOf(old))
    }

    /** Documents of the folder go back to the main list. */
    fun deleteFolder(name: String) {
        writableDatabase.delete("folders", "name=?", arrayOf(name))
        writableDatabase.update("docs", ContentValues().apply { put("folder", "") }, "folder=?", arrayOf(name))
    }

    /** Removes the file and the row for good. */
    fun delete(e: DocEntry) {
        File(e.pdf).delete()
        writableDatabase.delete("docs", "id=?", arrayOf(e.id.toString()))
    }

    /** Deletes history rows, generated PDFs and stored copies of the originals. */
    fun clearEverything() {
        writableDatabase.delete("docs", null, null)
        writableDatabase.delete("folders", null, null)
        File(ctx.filesDir, "docs").deleteRecursively()
        File(ctx.filesDir, "originals").deleteRecursively()
        File(ctx.cacheDir, "camera").deleteRecursively()
        File(ctx.cacheDir, "tools").deleteRecursively()
    }
}
