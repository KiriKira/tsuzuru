package moe.kirikira.tsuzuru.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import moe.kirikira.tsuzuru.core.FrontMatter
import moe.kirikira.tsuzuru.core.MarkdownParser
import moe.kirikira.tsuzuru.edit.BlockSpan
import moe.kirikira.tsuzuru.edit.Frame
import moe.kirikira.tsuzuru.edit.RichText
import moe.kirikira.tsuzuru.ui.Fonts
import moe.kirikira.tsuzuru.ui.Palette
import moe.kirikira.tsuzuru.ui.RichStyle
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Lays the article out without any view, so all of this can run off the main thread. */
object Export {
    private class Sheet(val style: RichStyle, val title: StaticLayout?, val meta: StaticLayout?, val body: StaticLayout, val rich: RichText, val width: Int) {
        val gap = style.dp(14f).toInt()
        val top = (title?.let { it.height + gap } ?: 0) + (meta?.let { it.height + gap } ?: 0) + if (title != null || meta != null) style.dp(18f).toInt() else 0
        val height get() = top + body.height

        fun draw(c: Canvas, from: Int = 0, to: Int = Int.MAX_VALUE) {
            val n = c.save()
            title?.let {
                it.draw(c)
                c.translate(0f, (it.height + gap).toFloat())
            }
            meta?.draw(c)
            c.restoreToCount(n)
            c.translate(0f, top.toFloat())
            rich.drawBehind(c, body.text as android.text.Spanned, body, body.width, from - top, if (to == Int.MAX_VALUE) to else to - top)
            body.draw(c)
            c.restoreToCount(n)
        }
    }

    private fun sheet(md: String, style: RichStyle, width: Int): Sheet {
        val end = MarkdownParser.frontMatterEnd(md)
        val fm = FrontMatter(md.substring(0, end))
        val doc = MarkdownParser.parse(md.substring(end))
        val rich = RichText(style, Frame(width, (width * 1.5f).toInt()), Images.export)
        val text = rich.build(doc.blocks, true)
        // The closing newline would add an empty line.
        if (text.isNotEmpty()) text.delete(text.length - 1, text.length)
        fun paint(size: Float, color: Int, face: android.graphics.Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = size
            this.color = color
            typeface = face
        }
        val body = StaticLayout.Builder.obtain(text, 0, text.length, paint(style.size, style.palette.text, Fonts.body), width)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setUseLineSpacingFromFallbacks(false).setIncludePad(false).build()
        val title = fm["title"]?.takeIf { it.isNotBlank() }?.let { StaticLayout.Builder.obtain(it, 0, it.length, paint(style.size * 28 / 15, style.palette.textMuted, Fonts.head), width).setLineSpacing(0f, 1.2f).setIncludePad(false).build() }
        val meta = listOfNotNull(date(fm[fm.key(FrontMatter.DATE)]), fm.categories.firstOrNull()?.takeIf { it != "未分类" }).joinToString("　").takeIf { it.isNotEmpty() && title != null }
            ?.let { StaticLayout.Builder.obtain(it, 0, it.length, paint(style.size * 12 / 15, 0xFF989898.toInt(), Fonts.ui), width).setIncludePad(false).build() }
        return Sheet(style, title, meta, body, rich, width)
    }

    private val DAY = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})(?:[T ]\d.*)?""")

    /** The day as written, whatever time and offset follow it. */
    fun date(s: String?): String? {
        val (y, m, d) = (DAY.matchEntire(s?.trim() ?: return null) ?: return null).destructured
        return try {
            java.time.LocalDate.of(y.toInt(), m.toInt(), d.toInt()).let { "${it.year}年${it.monthValue}月${it.dayOfMonth}日" }
        } catch (_: java.time.DateTimeException) {
            null
        }
    }

    fun name(md: String): String {
        val t = FrontMatter(md.substring(0, MarkdownParser.frontMatterEnd(md)))["title"].orEmpty()
        return t.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").trim().trim('.').take(60).ifEmpty { "无标题" }
    }

    private fun out(c: Context, name: String) = File(ShareProvider.dir(c), name)

    fun clean(c: Context) = ShareProvider.dir(c).listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3_600_000) it.delete() }

    fun markdown(c: Context, md: String) = out(c, name(md) + ".md").apply { writeText(Store.resolve(md)) }

    /** The markdown plus an `images` folder for pictures that only exist on this phone. */
    fun bundle(c: Context, md: String): File {
        val text = Store.resolve(md)
        val f = out(c, name(md) + ".zip")
        ZipOutputStream(f.outputStream().buffered()).use { z ->
            var body = text
            for (r in Store.localImages(text)) {
                val n = "images/${r.hash.take(16)}.${r.ext}"
                body = body.replace(r.local, n)
                val src = Store.imageFile(r.hash, r.ext)
                if (!src.exists()) continue
                z.putNextEntry(ZipEntry(n))
                src.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
            z.putNextEntry(ZipEntry(name(md) + ".md"))
            z.write(body.toByteArray())
            z.closeEntry()
        }
        return f
    }

    /** A phone-width page at 3x. Very long articles become several pictures, cut between lines. */
    fun picture(c: Context, md: String, dark: Boolean): List<File> {
        val k = 3f
        val style = RichStyle(if (dark) Palette.dark else Palette.light, k, 15 * k, 1.85f, false)
        val side = (22 * k).toInt()
        val pad = (30 * k).toInt()
        val width = 1170
        val s = sheet(md, style, width - side * 2)
        val cuts = slices(s, 21_000, 21_000)
        return cuts.mapIndexed { i, (a, b) ->
            val bmp = Bitmap.createBitmap(width, b - a + pad * 2, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            cv.drawColor(style.palette.page)
            cv.translate(side.toFloat(), (pad - a).toFloat())
            cv.clipRect(-side, a - pad, width, b + if (i == cuts.size - 1) pad else 0)
            s.draw(cv, a, b)
            val photo = md.contains("![")
            val f = out(c, name(md) + (if (cuts.size > 1) "-${i + 1}" else "") + if (photo) ".jpg" else ".png")
            f.outputStream().use { bmp.compress(if (photo) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 94, it) }
            bmp.recycle()
            f
        }
    }

    /** A4 with real, selectable text. */
    fun pdf(c: Context, md: String): File {
        val pw = 595
        val ph = 842
        val margin = 54f
        // Laid out at 4 units per point, so hairlines and rounding stay fine.
        val k = 4f
        val style = RichStyle(Palette.light, k * .8f, 11 * k, 1.75f, true, shadows = false)
        val s = sheet(md, style, ((pw - margin * 2) * k).toInt())
        val room = ((ph - margin * 2) * k).toInt()
        val doc = PdfDocument()
        slices(s, room, room).forEachIndexed { i, (a, b) ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(pw, ph, i + 1).create())
            val cv = page.canvas
            cv.save()
            cv.translate(margin, margin)
            cv.scale(1 / k, 1 / k)
            cv.clipRect(-margin * k, 0f, pw * k, (b - a).toFloat())
            cv.translate(0f, -a.toFloat())
            s.draw(cv, a, b)
            cv.restore()
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 8f
                color = 0xFF999999.toInt()
                typeface = Fonts.ui
            }
            val t = "${i + 1}"
            cv.drawText(t, (pw - p.measureText(t)) / 2, ph - 28f, p)
            doc.finishPage(page)
        }
        val f = out(c, name(md) + ".pdf")
        f.outputStream().use { doc.writeTo(it) }
        doc.close()
        return f
    }

    /** Cuts the article at line boundaries; a heading is never left at the foot of a page. */
    private fun slices(s: Sheet, first: Int, room: Int): List<Pair<Int, Int>> {
        val l = s.body
        val t = l.text as android.text.Spanned
        val out = ArrayList<Pair<Int, Int>>()
        var from = 0
        var line = 0
        while (true) {
            if (s.height - from <= (if (out.isEmpty()) first else room) || line >= l.lineCount) {
                out += from to s.height
                return out
            }
            val limit = from + (if (out.isEmpty()) first else room) - s.top
            var end = line
            while (end < l.lineCount && l.getLineBottom(end) <= limit) end++
            if (end == line) end++ // A single line taller than a page.
            var cut = end
            while (cut > line + 1 && t.getSpans(l.getLineStart(cut - 1), l.getLineStart(cut - 1) + 1, BlockSpan::class.java).any { it.kind == moe.kirikira.tsuzuru.core.Kind.HEADING }) cut--
            val y = min(s.height, max(from + 1, s.top + l.getLineBottom(cut - 1)))
            out += from to min(y, from + ceil(room * 1.0).toInt())
            from = y
            line = cut
            if (line >= l.lineCount) return out
        }
    }
}
