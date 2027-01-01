package moe.kirikira.tsuzuru.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import moe.kirikira.tsuzuru.core.FrontMatter
import moe.kirikira.tsuzuru.core.MarkdownParser
import moe.kirikira.tsuzuru.core.Uploads
import moe.kirikira.tsuzuru.core.Words
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class DocInfo(
    val id: String, val title: String, val excerpt: String, val category: String, val words: Int, val created: Long, val updated: Long,
    val caret: Int, val anchor: Int, val mode: Int, val locked: Boolean, val pinned: Boolean, val trashed: Long,
)

class ImageRow(val hash: String, val ext: String, val width: Int, val height: Int, val url: String?, val tries: Int, val error: String?, val stuck: Boolean) {
    val local get() = "local:$hash.$ext"
}

class Snapshot(val file: File, val time: Long, val words: Int)

/**
 * Every article is a plain .md file with front matter; SQLite only holds what can be rebuilt from
 * it, where the reader was, and the image queue. All writes happen in order on one thread.
 */
object Store {
    private lateinit var root: File
    private lateinit var helper: SQLiteOpenHelper
    val io = Executors.newSingleThreadExecutor()!!
    val main = Handler(Looper.getMainLooper())
    private val db: SQLiteDatabase get() = helper.writableDatabase
    private val watchers = ArrayList<() -> Unit>()

    fun init(c: Context) {
        root = c.filesDir
        for (d in listOf("docs", "images", "history")) File(root, d).mkdirs()
        helper = object : SQLiteOpenHelper(c, "tsuzuru.db", null, 1) {
            override fun onConfigure(db: SQLiteDatabase) {
                db.enableWriteAheadLogging()
            }

            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE docs(id TEXT PRIMARY KEY, title TEXT NOT NULL DEFAULT '', excerpt TEXT NOT NULL DEFAULT '', category TEXT NOT NULL DEFAULT '', words INTEGER NOT NULL DEFAULT 0," +
                        "created INTEGER NOT NULL, updated INTEGER NOT NULL, caret INTEGER NOT NULL DEFAULT 0, anchor INTEGER NOT NULL DEFAULT 0, mode INTEGER NOT NULL DEFAULT 0," +
                        "locked INTEGER NOT NULL DEFAULT 0, pinned INTEGER NOT NULL DEFAULT 0, trashed INTEGER NOT NULL DEFAULT 0," +
                        // Reserved for sync; see docs/SYNC.md.
                        "hash TEXT, base_hash TEXT, base_version TEXT)",
                )
                db.execSQL("CREATE TABLE images(hash TEXT PRIMARY KEY, ext TEXT NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL, url TEXT, tries INTEGER NOT NULL DEFAULT 0, error TEXT, stuck INTEGER NOT NULL DEFAULT 0, added INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX image_url ON images(url)")
                db.execSQL("CREATE TABLE stats(day TEXT PRIMARY KEY, words INTEGER NOT NULL)")
            }

            override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit
        }
    }

    fun watch(f: () -> Unit) = watchers.add(f)
    fun unwatch(f: () -> Unit) = watchers.remove(f)
    private fun changed() = main.post { watchers.toList().forEach { it() } }

    private fun file(id: String) = File(root, "docs/$id.md")

    private fun doc(c: Cursor) = DocInfo(
        c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4), c.getLong(5), c.getLong(6),
        c.getInt(7), c.getInt(8), c.getInt(9), c.getInt(10) != 0, c.getInt(11) != 0, c.getLong(12),
    )

    private const val COLS = "id,title,excerpt,category,words,created,updated,caret,anchor,mode,locked,pinned,trashed"

    private fun <T> Cursor.all(f: (Cursor) -> T): List<T> = use { buildList { while (moveToNext()) add(f(this@all)) } }

    fun list(trash: Boolean): List<DocInfo> =
        db.rawQuery("SELECT $COLS FROM docs WHERE trashed ${if (trash) "> 0 ORDER BY trashed DESC" else "= 0 ORDER BY pinned DESC, updated DESC"}", null).all(::doc)

    fun get(id: String): DocInfo? = db.rawQuery("SELECT $COLS FROM docs WHERE id=?", arrayOf(id)).all(::doc).firstOrNull()

    /** Waits for writes that are already queued, so a document is never read half a version behind. */
    fun read(id: String): String = io.submit(Callable { readNow(id) }).get()

    private fun readNow(id: String): String = try {
        String(AtomicFile(file(id)).readFully())
    } catch (_: java.io.FileNotFoundException) {
        ""
    }

    /** Full-text search; fast enough to scan files directly for a personal library. */
    fun search(q: String): List<DocInfo> = list(false).filter { it.title.contains(q, true) || it.excerpt.contains(q, true) || readNow(it.id).contains(q, true) }

    fun create(content: String = "", then: (String) -> Unit) {
        val id = UUID.randomUUID().toString()
        io.execute {
            val now = System.currentTimeMillis()
            db.insert("docs", null, ContentValues().apply {
                put("id", id)
                put("created", now)
                put("updated", now)
            })
            write(id, content, now)
            main.post { then(id) }
        }
    }

    fun newArticle(title: String = "", body: String = ""): String {
        val f = FrontMatter("")
        f["title"] = title
        f.setRaw("date", Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString())
        f["category"] = "未分类"
        f.setRaw("tags", "[]")
        f.setRaw("draft", "true")
        return f.render() + "\n" + body
    }

    private fun write(id: String, content: String, now: Long) {
        val f = AtomicFile(file(id))
        val out = f.startWrite()
        try {
            out.write(content.toByteArray())
            f.finishWrite(out)
        } catch (e: Exception) {
            f.failWrite(out)
            throw e
        }
        val end = MarkdownParser.frontMatterEnd(content)
        val fm = FrontMatter(content.substring(0, end))
        val doc = MarkdownParser.parse(content.substring(end))
        val words = Words.count(doc)
        val before = db.rawQuery("SELECT words FROM docs WHERE id=?", arrayOf(id)).all { it.getInt(0) }.firstOrNull() ?: 0
        db.update("docs", ContentValues().apply {
            put("title", fm["title"].orEmpty())
            put("excerpt", Words.excerpt(doc))
            put("category", fm["category"].orEmpty())
            put("words", words)
            put("updated", now)
            put("hash", Uploads.sha256(content.toByteArray()))
        }, "id=?", arrayOf(id))
        if (words > before) {
            val day = LocalDate.now().toString()
            db.execSQL("INSERT OR IGNORE INTO stats(day,words) VALUES(?,0)", arrayOf(day))
            db.execSQL("UPDATE stats SET words=words+? WHERE day=?", arrayOf<Any>(words - before, day))
        }
        changed()
    }

    fun save(id: String, raw: String) {
        io.execute {
            val content = resolve(raw)
            if (readNow(id) == content) return@execute
            write(id, content, System.currentTimeMillis())
            snapshot(id, content, false)
        }
    }

    fun place(id: String, caret: Int, anchor: Int, mode: Int) = io.execute {
        db.execSQL("UPDATE docs SET caret=?, anchor=?, mode=? WHERE id=?", arrayOf<Any>(caret, anchor, mode, id))
    }

    fun flag(id: String, column: String, value: Long) = io.execute {
        db.execSQL("UPDATE docs SET $column=? WHERE id=?", arrayOf<Any>(value, id))
        changed()
    }

    fun purge(id: String) = io.execute {
        db.delete("docs", "id=?", arrayOf(id))
        file(id).delete()
        File(root, "history/$id").deleteRecursively()
        changed()
    }

    fun flush() {
        io.submit { }.get()
    }

    // ---- history ----

    private const val EVERY = 5 * 60_000L

    /** A version at most every five minutes while writing; [force] before anything drastic. */
    fun snapshot(id: String, content: String, force: Boolean) {
        val dir = File(root, "history/$id").apply { mkdirs() }
        val files = dir.listFiles().orEmpty().sortedBy { it.name }
        val now = System.currentTimeMillis()
        val last = files.lastOrNull()
        if (!force && last != null && now - last.name.substringBefore('-').toLong() < EVERY) return
        if (last != null && text(last) == content) return
        val words = Words.count(MarkdownParser.parse(content))
        GZIPOutputStream(File(dir, "$now-$words.gz").outputStream()).use { it.write(content.toByteArray()) }
        // Keep the newest 60, then one a day.
        val old = files.dropLast(60).groupBy { it.name.substringBefore('-').toLong() / 86_400_000 }
        old.values.forEach { day -> day.dropLast(1).forEach { it.delete() } }
    }

    fun history(id: String): List<Snapshot> = File(root, "history/$id").listFiles().orEmpty().sortedByDescending { it.name }.map {
        Snapshot(it, it.name.substringBefore('-').toLong(), it.name.substringAfter('-').substringBefore('.').toInt())
    }

    fun text(f: File) = GZIPInputStream(f.inputStream()).use { String(it.readBytes()) }

    fun stats(days: Int): List<Pair<LocalDate, Int>> {
        val m = db.rawQuery("SELECT day, words FROM stats", null).all { it.getString(0) to it.getInt(1) }.toMap()
        val today = LocalDate.now()
        return (days - 1 downTo 0).map { today.minusDays(it.toLong()) }.map { it to (m[it.toString()] ?: 0) }
    }

    // ---- images ----

    fun imageFile(hash: String, ext: String) = File(root, "images/$hash.$ext")

    private const val IMG = "hash,ext,width,height,url,tries,error,stuck"
    private fun image(c: Cursor) = ImageRow(c.getString(0), c.getString(1), c.getInt(2), c.getInt(3), c.getString(4), c.getInt(5), c.getString(6), c.getInt(7) != 0)

    fun addImage(hash: String, ext: String, w: Int, h: Int) = db.execSQL(
        "INSERT OR IGNORE INTO images(hash,ext,width,height,added) VALUES(?,?,?,?,?)", arrayOf<Any>(hash, ext, w, h, System.currentTimeMillis()),
    )

    fun image(hash: String) = db.rawQuery("SELECT $IMG FROM images WHERE hash=?", arrayOf(hash)).all(::image).firstOrNull()
    fun imageByUrl(url: String) = db.rawQuery("SELECT $IMG FROM images WHERE url=?", arrayOf(url)).all(::image).firstOrNull()
    fun pending(all: Boolean) = db.rawQuery("SELECT $IMG FROM images WHERE url IS NULL ${if (all) "" else "AND stuck=0"} ORDER BY added", null).all(::image)

    fun uploaded(hash: String, url: String) = db.execSQL("UPDATE images SET url=?, error=NULL, stuck=0 WHERE hash=?", arrayOf(url, hash))
    fun uploadFailed(hash: String, error: String, stuck: Boolean) =
        db.execSQL("UPDATE images SET tries=tries+1, error=?, stuck=? WHERE hash=?", arrayOf<Any>(error, if (stuck) 1 else 0, hash))

    fun unstick() = db.execSQL("UPDATE images SET stuck=0 WHERE url IS NULL")

    private val localRe = Regex("local:([0-9a-f]{64})\\.[a-z0-9]+")

    /** Local picture references in [md] that have an address by now are replaced with it. */
    fun resolve(md: String): String {
        if (!md.contains("local:")) return md
        return localRe.replace(md) { image(it.groupValues[1])?.url ?: it.value }
    }

    fun localImages(md: String): List<ImageRow> = localRe.findAll(md).map { it.groupValues[1] }.distinct().mapNotNull(::image).toList()

    /** After an upload, rewrites every article except the one being edited. */
    fun settle(open: String?) = io.execute {
        for (d in list(false) + list(true)) {
            if (d.id == open) continue
            val t = readNow(d.id)
            val r = resolve(t)
            if (r != t) write(d.id, r, d.updated)
        }
    }
}
