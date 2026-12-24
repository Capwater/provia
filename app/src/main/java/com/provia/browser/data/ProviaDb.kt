package com.provia.browser.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

data class BookmarkEntry(val id: Long, val title: String, val url: String, val createdAt: Long)
data class HistoryEntry(val id: Long, val title: String, val url: String, val visitedAt: Long)
data class ShortcutEntry(val id: Long, val title: String, val url: String, val sortOrder: Int)
data class DownloadRecord(val id: Long, val title: String, val url: String, val dmId: Long, val createdAt: Long)

class ProviaDb(context: Context) : SQLiteOpenHelper(context, "provia.db", null, 1) {

    private val historyInsertCount = AtomicInteger(0)

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        // WAL mode eliminates read/write stalls during concurrent browsing
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE bookmarks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                url TEXT NOT NULL UNIQUE,
                created_at INTEGER NOT NULL
            )"""
        )
        db.execSQL(
            """CREATE TABLE history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                url TEXT NOT NULL,
                visited_at INTEGER NOT NULL
            )"""
        )
        db.execSQL(
            """CREATE TABLE shortcuts (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                url TEXT NOT NULL,
                sort_order INTEGER NOT NULL
            )"""
        )
        db.execSQL(
            """CREATE TABLE downloads (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                url TEXT NOT NULL,
                dm_id INTEGER NOT NULL,
                created_at INTEGER NOT NULL
            )"""
        )
        seedDefaultShortcuts(db)
    }

    private fun seedDefaultShortcuts(db: SQLiteDatabase) {
        val defaults = listOf(
            "GitHub" to "https://github.com",
            "B站" to "https://m.bilibili.com",
            "V2EX" to "https://www.v2ex.com",
            "知乎" to "https://www.zhihu.com",
            "酷安" to "https://www.coolapk.com",
            "豆瓣" to "https://m.douban.com",
            "必应" to "https://www.bing.com"
        )
        defaults.forEachIndexed { idx, (title, url) ->
            val cv = ContentValues().apply {
                put("title", title)
                put("url", url)
                put("sort_order", idx)
            }
            db.insert("shortcuts", null, cv)
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    // --- Bookmarks ---
    fun addBookmark(title: String, url: String) {
        val cv = ContentValues().apply {
            put("title", title.ifBlank { url })
            put("url", url)
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("bookmarks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteBookmark(id: Long) {
        writableDatabase.delete("bookmarks", "id = ?", arrayOf(id.toString()))
    }

    fun getBookmarks(query: String = ""): List<BookmarkEntry> {
        val list = mutableListOf<BookmarkEntry>()
        val sel = if (query.isBlank()) null else "title LIKE ? OR url LIKE ?"
        val args = if (query.isBlank()) null else arrayOf("%$query%", "%$query%")
        readableDatabase.query("bookmarks", null, sel, args, null, null, "created_at DESC").use { c ->
            while (c.moveToNext()) {
                list.add(
                    BookmarkEntry(
                        c.getLong(c.getColumnIndexOrThrow("id")),
                        c.getString(c.getColumnIndexOrThrow("title")),
                        c.getString(c.getColumnIndexOrThrow("url")),
                        c.getLong(c.getColumnIndexOrThrow("created_at"))
                    )
                )
            }
        }
        return list
    }

    // --- History ---
    fun addHistory(title: String, url: String) {
        if (url.isBlank() || url.startsWith("about:")) return
        val cv = ContentValues().apply {
            put("title", title.ifBlank { url })
            put("url", url)
            put("visited_at", System.currentTimeMillis())
        }
        writableDatabase.insert("history", null, cv)
        // Prune only once every 50 visits instead of scanning the full table on every page load
        if (historyInsertCount.incrementAndGet() % 50 == 0) {
            writableDatabase.execSQL(
                "DELETE FROM history WHERE id NOT IN (SELECT id FROM history ORDER BY visited_at DESC LIMIT 500)"
            )
        }
    }

    fun clearHistory() {
        writableDatabase.delete("history", null, null)
    }

    fun getHistory(query: String = "", limit: Int = 200): List<HistoryEntry> {
        val list = mutableListOf<HistoryEntry>()
        val sel = if (query.isBlank()) null else "title LIKE ? OR url LIKE ?"
        val args = if (query.isBlank()) null else arrayOf("%$query%", "%$query%")
        readableDatabase.query(
            "history", null, sel, args, null, null, "visited_at DESC", limit.toString()
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    HistoryEntry(
                        c.getLong(c.getColumnIndexOrThrow("id")),
                        c.getString(c.getColumnIndexOrThrow("title")),
                        c.getString(c.getColumnIndexOrThrow("url")),
                        c.getLong(c.getColumnIndexOrThrow("visited_at"))
                    )
                )
            }
        }
        return list
    }

    // --- Shortcuts ---
    fun getShortcuts(): List<ShortcutEntry> {
        val list = mutableListOf<ShortcutEntry>()
        readableDatabase.query("shortcuts", null, null, null, null, null, "sort_order ASC, id ASC").use { c ->
            while (c.moveToNext()) {
                list.add(
                    ShortcutEntry(
                        c.getLong(c.getColumnIndexOrThrow("id")),
                        c.getString(c.getColumnIndexOrThrow("title")),
                        c.getString(c.getColumnIndexOrThrow("url")),
                        c.getInt(c.getColumnIndexOrThrow("sort_order"))
                    )
                )
            }
        }
        return list
    }

    fun addShortcut(title: String, url: String) {
        val cv = ContentValues().apply {
            put("title", title.ifBlank { url })
            put("url", url)
            put("sort_order", getShortcuts().size)
        }
        writableDatabase.insert("shortcuts", null, cv)
    }

    fun deleteShortcut(id: Long) {
        writableDatabase.delete("shortcuts", "id = ?", arrayOf(id.toString()))
    }

    // --- Downloads ---
    fun addDownload(title: String, url: String, dmId: Long) {
        val cv = ContentValues().apply {
            put("title", title)
            put("url", url)
            put("dm_id", dmId)
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insert("downloads", null, cv)
    }

    fun getDownloads(): List<DownloadRecord> {
        val list = mutableListOf<DownloadRecord>()
        readableDatabase.query("downloads", null, null, null, null, null, "created_at DESC").use { c ->
            while (c.moveToNext()) {
                list.add(
                    DownloadRecord(
                        c.getLong(c.getColumnIndexOrThrow("id")),
                        c.getString(c.getColumnIndexOrThrow("title")),
                        c.getString(c.getColumnIndexOrThrow("url")),
                        c.getLong(c.getColumnIndexOrThrow("dm_id")),
                        c.getLong(c.getColumnIndexOrThrow("created_at"))
                    )
                )
            }
        }
        return list
    }

    fun deleteDownload(id: Long) {
        writableDatabase.delete("downloads", "id = ?", arrayOf(id.toString()))
    }

    fun clearDownloads() {
        writableDatabase.delete("downloads", null, null)
    }

    fun exportAllJson(prefs: Prefs): String {
        val bmArr = JSONArray()
        getBookmarks().forEach {
            bmArr.put(JSONObject().put("title", it.title).put("url", it.url))
        }
        val scArr = JSONArray()
        getShortcuts().forEach {
            scArr.put(JSONObject().put("title", it.title).put("url", it.url))
        }
        return JSONObject()
            .put("app", "Provia")
            .put("version", BuildConfig_VERSION)
            .put("exportedAt", System.currentTimeMillis())
            .put("prefs", prefs.exportPrefsJson())
            .put("bookmarks", bmArr)
            .put("shortcuts", scArr)
            .toString(2)
    }

    companion object {
        private const val BuildConfig_VERSION = "0.1.0"
    }
}
