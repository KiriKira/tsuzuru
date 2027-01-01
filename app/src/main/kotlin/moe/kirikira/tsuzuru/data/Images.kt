package moe.kirikira.tsuzuru.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import android.util.Size
import moe.kirikira.tsuzuru.core.Uploads
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

object Images {
    private lateinit var app: Context
    private val pool = Executors.newFixedThreadPool(3)
    private val cache = object : LruCache<String, Bitmap>(96 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val sizes = ConcurrentHashMap<String, Size>()
    private val failures = ConcurrentHashMap<String, Long>()
    private val running = ConcurrentHashMap.newKeySet<String>()
    private val watchers = ArrayList<(String) -> Unit>()

    fun init(c: Context) {
        app = c.applicationContext
        File(app.cacheDir, "web").mkdirs()
    }

    /** Called on the main thread with the address of a picture that became available or changed state. */
    fun watch(f: (String) -> Unit) = watchers.add(f)
    fun unwatch(f: (String) -> Unit) = watchers.remove(f)
    fun notify(url: String) = Store.main.post { watchers.toList().forEach { it(url) } }

    private fun local(url: String): File? {
        if (!url.startsWith("local:")) return null
        val name = url.substring(6)
        if (name.any { !it.isLetterOrDigit() && it != '.' }) return null
        return Store.imageFile(name.substringBefore('.'), name.substringAfter('.'))
    }

    private fun web(url: String) = File(app.cacheDir, "web/" + Uploads.sha256(url.toByteArray()))

    /** The picture on disk, downloading it first if need be. Never on the main thread. */
    private fun fetch(url: String): File? {
        local(url)?.let { return it.takeIf(File::exists) }
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        Store.imageByUrl(url)?.let { r -> Store.imageFile(r.hash, r.ext).takeIf(File::exists)?.let { return it } }
        val f = web(url)
        if (f.exists()) return f
        // Some old posts link plain http, which the platform blocks; every such host also serves https.
        val c = URL(url.replaceFirst("http://", "https://")).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        try {
            if (c.responseCode != 200 || c.contentLengthLong > 40L * 1024 * 1024) return null
            val tmp = File.createTempFile("dl", null, f.parentFile)
            c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            tmp.renameTo(f)
        } finally {
            c.disconnect()
        }
        return f
    }

    private fun bounds(f: File): Size? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        return if (o.outWidth > 0) Size(o.outWidth, o.outHeight) else null
    }

    private fun decode(f: File, width: Int, software: Boolean): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { d, info, _ ->
        val w = min(max(width, 1), info.size.width)
        d.setTargetSize(w, max(1, (info.size.height.toLong() * w / info.size.width).toInt()))
        d.allocator = if (software) ImageDecoder.ALLOCATOR_SOFTWARE else ImageDecoder.ALLOCATOR_HARDWARE
        if (!software) sizes[f.path] = info.size
    }

    interface Loader {
        fun size(url: String): Size?
        fun get(url: String, width: Int): Bitmap?
        fun failed(url: String): Boolean
        fun badge(url: String): String?
    }

    /** For the screen: answers at once, loads in the background, then tells the watchers. */
    val screen = object : Loader {
        override fun size(url: String): Size? {
            sizes[url]?.let { return it }
            val f = local(url)
            if (f != null) return bounds(f)?.also { sizes[url] = it }
            request(url, 0)
            return null
        }

        override fun get(url: String, width: Int): Bitmap? {
            // Widths are rounded so a small resize does not decode everything again.
            val w = (width + 63) / 64 * 64
            cache.get("$w $url")?.let { return it }
            request(url, w)
            return null
        }

        override fun failed(url: String) = failures.containsKey(url)

        override fun badge(url: String): String? {
            if (!url.startsWith("local:")) return null
            return badges[url]
        }
    }

    val badges = ConcurrentHashMap<String, String>()

    private fun request(url: String, width: Int) {
        val last = failures[url]
        if (last != null && System.currentTimeMillis() - last < 60_000) return
        if (!running.add("$width $url")) return
        pool.execute {
            try {
                val f = fetch(url) ?: throw java.io.IOException()
                if (sizes[url] == null) sizes[url] = bounds(f) ?: throw java.io.IOException()
                if (width > 0) cache.put("$width $url", decode(f, width, false))
                failures.remove(url)
                notify(url)
            } catch (_: Throwable) {
                failures[url] = System.currentTimeMillis()
                notify(url)
            } finally {
                running.remove("$width $url")
            }
        }
    }

    /** For export: waits, and decodes into memory a software canvas can read. */
    val export = object : Loader {
        private val got = LruCache<String, Bitmap>(4)
        override fun size(url: String): Size? = sizes[url] ?: try {
            fetch(url)?.let(::bounds)?.also { sizes[url] = it }
        } catch (_: java.io.IOException) {
            null
        }

        override fun get(url: String, width: Int): Bitmap? = got.get("$width $url") ?: try {
            fetch(url)?.let { decode(it, width, true) }?.also { got.put("$width $url", it) }
        } catch (_: java.io.IOException) {
            null
        }

        override fun failed(url: String) = true
        override fun badge(url: String): String? = null
    }

    /**
     * Copies a picked picture into the library: WebP, at most 2400 px wide or tall like the site's own
     * uploader, which also drops location data. GIF and SVG are kept as they are.
     */
    fun import(uri: Uri): ImageRow {
        val type = app.contentResolver.getType(uri).orEmpty()
        val raw = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val keep = type == "image/gif" || (!Prefs.shrink && type in setOf("image/png", "image/webp", "image/jpeg"))
        val bytes: ByteArray
        val ext: String
        val w: Int
        val h: Int
        if (keep) {
            bytes = raw
            ext = if (type == "image/jpeg") "jpg" else type.substringAfter('/')
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, o)
            w = o.outWidth
            h = o.outHeight
        } else {
            val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(raw))) { d, info, _ ->
                val k = min(1f, 2400f / max(info.size.width, info.size.height))
                d.setTargetSize(max(1, (info.size.width * k).toInt()), max(1, (info.size.height * k).toInt()))
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, 86, out)
            bytes = out.toByteArray()
            ext = "webp"
            w = bmp.width
            h = bmp.height
        }
        require(w > 0 && h > 0) { "不是图片" }
        // Sixteen digits are plenty to tell pictures apart and keep the Markdown readable.
        val hash = Uploads.sha256(bytes).take(16)
        val f = Store.imageFile(hash, ext)
        if (!f.exists()) {
            val tmp = File(f.path + ".tmp")
            tmp.outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
            tmp.renameTo(f)
        }
        Store.addImage(hash, ext, w, h)
        return Store.image(hash)!!
    }
}
