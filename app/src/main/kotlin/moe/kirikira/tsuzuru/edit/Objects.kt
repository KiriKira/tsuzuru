package moe.kirikira.tsuzuru.edit

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ReplacementSpan
import moe.kirikira.tsuzuru.core.Block
import moe.kirikira.tsuzuru.core.Kind
import moe.kirikira.tsuzuru.core.Mark
import moe.kirikira.tsuzuru.core.MarkdownParser
import moe.kirikira.tsuzuru.data.Images
import moe.kirikira.tsuzuru.ui.Fonts
import moe.kirikira.tsuzuru.ui.RichStyle
import ru.noties.jlatexmath.JLatexMathDrawable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Something drawn in place of one [moe.kirikira.tsuzuru.core.OBJ] character. */
abstract class ObjectSpan(val style: RichStyle, val frame: Frame) : ReplacementSpan() {
    var margin = 0

    /** In a fold that is closed. */
    var hidden = false
    protected var w = 0
    protected var h = 0
    protected val room get() = max(1, frame.width - margin)

    /** Sets [w] and [h]. */
    protected abstract fun measure()
    protected abstract fun paint(c: Canvas)
    protected open val depth get() = 0

    /** How far it reaches above and below the baseline, once measured. */
    val rise get() = h - depth
    val drop get() = depth

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (hidden) return 0
        measure()
        if (fm != null) {
            fm.ascent = -(h - depth)
            fm.top = fm.ascent
            fm.descent = depth
            fm.bottom = depth
        }
        return w
    }

    override fun draw(c: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        if (hidden) return
        val n = c.save()
        c.translate(x, (y - h + depth).toFloat())
        paint(c)
        c.restoreToCount(n)
    }

    protected fun textPaint(size: Float, color: Int, face: android.graphics.Typeface = Fonts.body) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = face
    }

    protected fun layout(s: CharSequence, p: TextPaint, width: Int, lines: Int = Int.MAX_VALUE, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL, spacing: Float = 1.35f) =
        StaticLayout.Builder.obtain(s, 0, s.length, p, max(1, width)).setAlignment(align).setMaxLines(lines)
            .setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(0f, spacing).setIncludePad(false).build()
}

class ImageObject(style: RichStyle, frame: Frame, val image: Mark.Image, private val block: Boolean, private val loader: Images.Loader) : ObjectSpan(style, frame) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var iw = 0
    private var ih = 0
    private var ix = 0f
    private var caption: StaticLayout? = null
    private val media = Regex("\\.(mp4|webm|mov|mp3|m4a|ogg)(\\?.*)?$", RegexOption.IGNORE_CASE).containsMatchIn(image.url)

    override fun measure() {
        val size = loader.size(image.url)
        if (!block) {
            // Same as .img-inline: small pictures keep to the line.
            val line = style.size * 1.6f
            if (size != null && size.height <= 64) {
                val k = min(1f, line / (size.height * style.density))
                iw = (size.width * style.density * k).roundToInt()
                ih = (size.height * style.density * k).roundToInt()
                w = iw + style.dp(4f).roundToInt()
                h = ih
                ix = style.dp(2f)
                caption = null
                return
            }
        }
        val s = if (media) android.util.Size(1600, 320) else size ?: android.util.Size(1600, 900)
        val (a, b) = fit(s.width, s.height, frame, margin, style)
        iw = a
        ih = b
        w = if (block) room else iw
        ix = (w - iw) / 2f
        val t = image.title
        caption = if (block && !t.isNullOrEmpty()) layout(t, textPaint(style.size * 13 / 15, style.palette.faint), room, align = Layout.Alignment.ALIGN_CENTER) else null
        h = ih + (caption?.let { it.height + style.dp(8f).roundToInt() } ?: 0)
    }

    override val depth get() = if (!block && h < style.size * 1.7f) (h * .22f).roundToInt() else 0

    override fun paint(c: Canvas) {
        val r = style.dp(2f)
        val bmp = if (media) null else loader.get(image.url, iw)
        if (bmp == null) {
            fill.shader = null
            fill.clearShadowLayer()
            fill.color = style.palette.muted
            c.drawRoundRect(ix, 0f, ix + iw, ih.toFloat(), r, r, fill)
            val label = if (media) image.url.substringAfterLast('/') else if (loader.failed(image.url)) "图片没有加载出来" else ""
            if (label.isNotEmpty()) {
                val l = layout(label, textPaint(style.size * .87f, style.palette.faint), iw - style.dp(32f).toInt(), 1, Layout.Alignment.ALIGN_CENTER)
                c.save()
                c.translate(ix + style.dp(16f), (ih - l.height) / 2f)
                l.draw(c)
                c.restore()
            }
        } else {
            if (style.shadows && block) {
                fill.shader = null
                fill.color = style.palette.page
                fill.setShadowLayer(style.dp(6f), 0f, style.dp(2f), style.palette.shadow)
                c.drawRoundRect(ix, 0f, ix + iw, ih.toFloat(), r, r, fill)
                fill.clearShadowLayer()
            }
            fill.color = -1
            fill.shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply {
                    setScale(iw / bmp.width.toFloat(), ih / bmp.height.toFloat())
                    postTranslate(ix, 0f)
                })
            }
            c.drawRoundRect(ix, 0f, ix + iw, ih.toFloat(), r, r, fill)
            fill.shader = null
        }
        caption?.let {
            c.save()
            c.translate(0f, ih + style.dp(8f))
            it.draw(c)
            c.restore()
        }
    }

    /** A ring in the corner while the picture is not in the cloud. [turn] is in degrees; origin at the object's top left. */
    fun badge(c: Canvas, state: Images.Upload, turn: Float) {
        val d = min(style.dp(24f), min(iw, ih) * .6f)
        val gap = min(style.dp(8f), d * .33f)
        val x = ix + iw - gap - d / 2
        val y = gap + d / 2
        fill.color = if (state == Images.Upload.FAILED) style.palette.accent else 0xB3101315.toInt()
        c.drawCircle(x, y, d / 2, fill)
        line.strokeWidth = d * .09f
        line.color = -1
        if (state == Images.Upload.FAILED) {
            c.drawLine(x, y - d * .22f, x, y + d * .05f, line)
            c.drawPoint(x, y + d * .22f, line)
            return
        }
        val r = d * .27f
        line.alpha = 80
        c.drawCircle(x, y, r, line)
        line.alpha = 255
        c.drawArc(x - r, y - r, x + r, y + r, turn - 90, 100f, false, line)
    }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
}

class RuleObject(style: RichStyle, frame: Frame) : ObjectSpan(style, frame) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun measure() {
        w = room
        h = (style.size * 2.6f).roundToInt()
    }

    override fun paint(c: Canvas) {
        p.color = style.palette.border
        c.drawRect(0f, h / 2f, w.toFloat(), h / 2f + max(1f, style.dp(1f)), p)
    }
}

class MathObject(style: RichStyle, frame: Frame, val tex: String, private val block: Boolean, val source: String = "") : ObjectSpan(style, frame) {
    private val drawable: JLatexMathDrawable? = try {
        JLatexMathDrawable.builder(tex.trim()).textSize(style.size * if (block) 1.25f else 1.05f).color(style.palette.text).build()
    } catch (_: Throwable) {
        null
    }
    private var bad: StaticLayout? = null
    private var k = 1f

    override fun measure() {
        val d = drawable
        if (d == null) {
            val p = textPaint(style.size * .87f, style.palette.accent, Fonts.mono)
            bad = layout(tex.ifBlank { "公式" }, p, if (block) room else min(room, p.measureText(tex).roundToInt() + 2))
            w = if (block) room else bad!!.width
            h = bad!!.height
            return
        }
        k = min(1f, room / d.intrinsicWidth.toFloat())
        w = if (block) room else (d.intrinsicWidth * k).roundToInt() + style.dp(4f).roundToInt()
        h = (d.intrinsicHeight * k).roundToInt() + if (block) style.dp(12f).roundToInt() else 0
    }

    override val depth get() = if (block) 0 else max(0, (h / 2f - style.size * .35f).roundToInt())

    override fun paint(c: Canvas) {
        val d = drawable ?: return bad!!.draw(c)
        c.translate((w - d.intrinsicWidth * k) / 2f, if (block) style.dp(6f) else 0f)
        c.scale(k, k)
        d.setBounds(0, 0, d.intrinsicWidth, d.intrinsicHeight)
        d.draw(c)
    }
}

class TableObject(style: RichStyle, frame: Frame, val source: String) : ObjectSpan(style, frame) {
    private class Cell(val text: String, val align: Layout.Alignment, val head: Boolean)

    private val rows: List<List<Cell>> = parse()
    private var cols = IntArray(0)
    private var tops = IntArray(0)
    private var cells: List<List<StaticLayout>> = emptyList()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private var measured = -1

    private fun parse(): List<List<Cell>> {
        fun split(l: String): List<String> {
            val out = ArrayList<String>()
            val b = StringBuilder()
            var i = 0
            val t = l.trim().removePrefix("|").let { if (it.endsWith("|") && !it.endsWith("\\|")) it.dropLast(1) else it }
            while (i < t.length) {
                if (t[i] == '\\' && t.getOrNull(i + 1) == '|') {
                    b.append('|')
                    i += 2
                } else if (t[i] == '|') {
                    out += b.toString().trim()
                    b.clear()
                    i++
                } else b.append(t[i++])
            }
            return out + b.toString().trim()
        }
        val lines = source.trim().split('\n')
        if (lines.size < 2) return emptyList()
        val align = split(lines[1]).map {
            when {
                it.startsWith(":") && it.endsWith(":") -> Layout.Alignment.ALIGN_CENTER
                it.endsWith(":") -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_NORMAL
            }
        }
        return (listOf(lines[0]) + lines.drop(2)).mapIndexed { r, l ->
            val c = split(l)
            align.mapIndexed { i, a -> Cell(plain(c.getOrElse(i) { "" }), a, r == 0) }
        }
    }

    private fun plain(s: String) = if (s.any { it in "*_`[~\\<$" }) MarkdownParser.parseInline(s).text.replace(moe.kirikira.tsuzuru.core.OBJ.toString(), "▣") else s

    override fun measure() {
        if (measured == room && cells.isNotEmpty()) return
        measured = room
        val pad = style.dp(12f)
        if (rows.isEmpty() || rows[0].isEmpty()) {
            w = room
            h = style.dp(24f).toInt()
            return
        }
        val body = textPaint(style.size, style.palette.text)
        val head = textPaint(style.size, style.palette.heading, Fonts.bodyBold)
        val n = rows[0].size
        val want = FloatArray(n) { c -> rows.maxOf { (if (it[c].head) head else body).measureText(it[c].text) } + pad * 2 + 2 }
        val total = want.sum()
        cols = if (total <= room) IntArray(n) { want[it].roundToInt() } else {
            // Narrow columns keep their width; the wide ones share what is left.
            val fair = room / n.toFloat()
            val small = want.filter { it <= fair }.sum()
            val big = want.filter { it > fair }.sum()
            IntArray(n) { if (want[it] <= fair) want[it].toInt() else ((room - small) * want[it] / big).toInt() }
        }
        cells = rows.map { r -> r.mapIndexed { i, c -> layout(c.text, if (c.head) head else body, cols[i] - (pad * 2).toInt(), align = c.align, spacing = 1.5f) } }
        tops = IntArray(rows.size + 1)
        for (r in rows.indices) tops[r + 1] = tops[r] + cells[r].maxOf { it.height } + style.dp(13f).toInt()
        w = cols.sum()
        h = tops.last() + 1
    }

    override fun paint(c: Canvas) {
        if (cells.isEmpty()) return
        val t = max(1f, style.dp(1f))
        line.color = style.palette.border
        for (y in tops) c.drawRect(0f, y.toFloat(), w.toFloat(), y + t, line)
        var x = 0f
        for (i in 0..cols.size) {
            c.drawRect(x, 0f, x + t, h.toFloat(), line)
            if (i < cols.size) x += cols[i]
        }
        for (r in cells.indices) {
            x = 0f
            for (i in cells[r].indices) {
                c.save()
                c.translate(x + style.dp(12f), tops[r] + style.dp(7f))
                cells[r][i].draw(c)
                c.restore()
                x += cols[i]
            }
        }
    }
}

/** HTML and other source the editor shows but does not interpret. */
class RawObject(style: RichStyle, frame: Frame, val source: String) : ObjectSpan(style, frame) {
    private var text: StaticLayout? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = when {
        source.contains("<iframe") -> "嵌入内容"
        source.contains("<video") -> "视频"
        source.contains("<details") || source.trim() == "</details>" -> "折叠内容"
        source.startsWith("[^") -> "脚注"
        source.startsWith("<") -> "HTML"
        else -> "Markdown 原文"
    }

    override fun measure() {
        val s = source.trim().let { if (it.length > 600) it.take(600) else it }
        text = layout(s, textPaint(style.size * 12 / 15, style.palette.textMuted, Fonts.mono), room - style.dp(28f).toInt(), 6, spacing = 1.3f)
        w = room
        h = text!!.height + style.dp(42f).toInt()
    }

    override fun paint(c: Canvas) {
        p.color = style.palette.codeBg
        c.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), style.dp(2f), style.dp(2f), p)
        p.color = style.palette.faint
        c.drawRect(0f, 0f, style.dp(3f), h.toFloat(), p)
        c.drawText(label, style.dp(14f), style.dp(20f), textPaint(style.dp(11f), style.palette.faint, Fonts.ui))
        c.translate(style.dp(14f), style.dp(30f))
        text!!.draw(c)
    }
}

fun objectFor(b: Block, style: RichStyle, frame: Frame, loader: Images.Loader, margin: Int): ObjectSpan = when (b.kind) {
    Kind.IMAGE -> ImageObject(style, frame, b.image!!, true, loader)
    Kind.RULE -> RuleObject(style, frame)
    Kind.TABLE -> TableObject(style, frame, b.data)
    Kind.MATH -> MathObject(style, frame, b.data.trim().removeSurrounding("$$"), true, b.data)
    else -> RawObject(style, frame, b.data)
}.also { it.margin = margin }
