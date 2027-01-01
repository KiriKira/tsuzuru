package moe.kirikira.tsuzuru.edit

import android.graphics.Canvas
import android.graphics.Paint
import android.text.Editable
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.TextUtils
import moe.kirikira.tsuzuru.core.Block
import moe.kirikira.tsuzuru.core.CodeHighlighter
import moe.kirikira.tsuzuru.core.Kind
import moe.kirikira.tsuzuru.core.Mark
import moe.kirikira.tsuzuru.core.MarkRange
import moe.kirikira.tsuzuru.core.MarkdownParser
import moe.kirikira.tsuzuru.core.OBJ
import moe.kirikira.tsuzuru.core.Token
import moe.kirikira.tsuzuru.core.isObject
import moe.kirikira.tsuzuru.data.Images
import moe.kirikira.tsuzuru.ui.RichStyle
import kotlin.math.max

fun CharSequence.lineStart(i: Int): Int = TextUtils.lastIndexOf(this, '\n', 0, i - 1) + 1

/** Just past the newline that ends the line, or the end of the text. */
fun CharSequence.lineEnd(i: Int): Int = TextUtils.indexOf(this, '\n', i).let { if (it < 0) length else it + 1 }

/**
 * Converts between blocks and styled text, and keeps the two rules every edit must preserve: each
 * line has exactly one [BlockSpan], and the text ends with a newline.
 */
class RichText(val style: RichStyle, val frame: Frame, val loader: Images.Loader) {

    fun build(blocks: List<Block>): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        for (b in blocks) append(sb, b)
        decorate(sb, 0, sb.length)
        return sb
    }

    private fun append(sb: SpannableStringBuilder, b: Block) {
        val base = sb.length
        sb.append(b.text).append('\n')
        var s = base
        var head: BlockSpan? = null
        while (s < sb.length) {
            val e = sb.lineEnd(s)
            val span = BlockSpan(style, b.kind, b.level, b.quote, b.indent, b.number, b.checked, if (b.kind == Kind.CODE || !b.kind.isObject) b.data else "", b.album, head != null, if (head == null) b.origin else null)
            if (head == null) head = span
            sb.setSpan(span, s, e, SPAN_EXCLUSIVE_EXCLUSIVE)
            s = e
        }
        head!!.cache = b
        if (b.kind.isObject) {
            sb.setSpan(objectFor(b, style, frame, loader, head.margin), base, base + 1, SPAN_EXCLUSIVE_EXCLUSIVE)
        } else if (b.kind == Kind.CODE) colour(sb, base, sb.length, b.data)
        for (m in b.marks) {
            val span: Any = when (val k = m.mark) {
                is Mark.Image -> ImageObject(style, frame, k, b.text.all { it == OBJ || it.isWhitespace() }, loader).also { it.margin = head.margin }
                is Mark.Math -> MathObject(style, frame, k.tex, false).also { it.margin = head.margin }
                Mark.SoftBreak -> SoftBreakSpan()
                else -> MarkSpan(style, k)
            }
            sb.setSpan(span, base + m.start, base + m.end, SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    fun spanAt(t: Spanned, i: Int): BlockSpan? {
        val s = t.lineStart(i)
        val e = t.lineEnd(i)
        if (s >= e) return null
        return t.getSpans(s, e, BlockSpan::class.java).firstOrNull { t.getSpanStart(it) <= s && t.getSpanEnd(it) > s }
    }

    /** First offset of the block that contains [i]. */
    fun blockStart(t: Spanned, i: Int): Int {
        var s = t.lineStart(i)
        while (s > 0 && spanAt(t, s)?.cont == true) s = t.lineStart(s - 1)
        return s
    }

    fun blockEnd(t: Spanned, i: Int): Int {
        var e = t.lineEnd(i)
        while (e < t.length && spanAt(t, e)?.cont == true) e = t.lineEnd(e)
        return e
    }

    class Read(val blocks: List<Block>, /** Start of each block in the text. */ val starts: IntArray)

    fun read(t: Spanned): Read {
        val blocks = ArrayList<Block>()
        val starts = ArrayList<Int>()
        // All spans at once: asking for them line by line takes far longer in a long article.
        val heads = t.getSpans(0, t.length, BlockSpan::class.java).filter { !it.cont }.map { t.getSpanStart(it) to it }.sortedBy { it.first }
        for ((i, h) in heads.withIndex()) {
            val (s, head) = h
            val e = if (i + 1 < heads.size) heads[i + 1].first else t.length
            val b = head.cache ?: block(t, s, e - 1, head).also { head.cache = it }
            // Markdown has no empty paragraph.
            if (!(b.text.isBlank() && b.kind == Kind.PARAGRAPH)) {
                blocks += b
                starts += s
            }
        }
        return Read(blocks, starts.toIntArray())
    }

    private fun block(t: Spanned, s: Int, e: Int, h: BlockSpan): Block {
        val obj = t.getSpans(s, e, ObjectSpan::class.java)
        if (h.kind.isObject) {
            val o = obj.firstOrNull() ?: return Block(Kind.PARAGRAPH, t.substring(s, e))
            return Block(
                h.kind, OBJ.toString(), quote = h.quote, indent = h.indent, origin = h.origin, album = h.album,
                image = (o as? ImageObject)?.image,
                data = when (o) {
                    is TableObject -> o.source
                    is RawObject -> o.source
                    is MathObject -> o.source
                    else -> ""
                },
            )
        }
        val marks = ArrayList<MarkRange>()
        if (h.kind != Kind.CODE) {
            fun add(span: Any, m: Mark) {
                val a = max(t.getSpanStart(span), s) - s
                val b = minOf(t.getSpanEnd(span), e) - s
                if (b > a) marks += MarkRange(a, b, m)
            }
            for (o in obj) add(o, if (o is ImageObject) o.image else Mark.Math((o as? MathObject)?.tex ?: continue))
            for (m in t.getSpans(s, e, MarkSpan::class.java)) add(m, m.mark)
            for (m in t.getSpans(s, e, SoftBreakSpan::class.java)) if (t.getSpanEnd(m) > t.getSpanStart(m) && t[t.getSpanStart(m)] == ' ') add(m, Mark.SoftBreak)
        }
        return Block(h.kind, t.substring(s, e), MarkdownParser.merge(marks), h.level, h.quote, h.indent, h.number, h.checked, h.data, origin = h.origin)
    }

    /**
     * Repairs block spans after the text in [from, to] changed. [newLine] makes the span of a line
     * that was split off the one given.
     */
    fun fix(t: Editable, from: Int, to: Int, newLine: (BlockSpan?) -> BlockSpan) {
        if (t.isEmpty() || t[t.length - 1] != '\n') t.append('\n')
        var s = t.lineStart(from.coerceIn(0, t.length))
        val stop = to.coerceIn(0, t.length)
        var prev: BlockSpan? = if (s > 0) spanAt(t, s - 1) else null
        val first = s
        while (s < t.length) {
            val e = t.lineEnd(s)
            val all = t.getSpans(s, e, BlockSpan::class.java).filter { t.getSpanStart(it) < e && t.getSpanEnd(it) > s }
            val own = all.filter { it !== prev }.minByOrNull { t.getSpanStart(it) }
            for (x in all) if (x !== own && x !== prev) t.removeSpan(x)
            val span = own ?: newLine(prev)
            if (own == null || t.getSpanStart(own) != s || t.getSpanEnd(own) != e) {
                // The previous line may still reach into this one.
                prev?.let { p -> if (t.getSpanEnd(p) > s) t.setSpan(p, t.getSpanStart(p), s, SPAN_EXCLUSIVE_EXCLUSIVE) }
                t.setSpan(span, s, e, SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            prev = span
            s = e
            if (s > stop) break
        }
        touch(t, first, minOf(stop, t.length))
        decorate(t, first, minOf(s, t.length))
    }

    /** Forgets what was cached about the blocks in a range. */
    fun touch(t: Spanned, from: Int, to: Int) {
        var s = blockStart(t, from)
        while (s < t.length) {
            spanAt(t, s)?.cache = null
            s = t.lineEnd(s)
            if (s > to) break
        }
    }

    /** Vertical rhythm depends on the neighbours, so it is worked out for a range plus one line each side. */
    fun decorate(t: Spannable, from: Int, to: Int) {
        if (t.isEmpty()) return
        var s = t.lineStart(from.coerceAtMost(t.length - 1))
        if (s > 0) s = t.lineStart(s - 1)
        var prev = if (s > 0) spanAt(t, s - 1) else null
        var cur = spanAt(t, s)
        var beyond = false
        while (s < t.length && cur != null) {
            val e = t.lineEnd(s)
            val next = if (e < t.length) spanAt(t, e) else null
            val b = cur
            val p = prev
            val newCode = b.isCode && !b.cont
            val quoteIn = b.quote > 0 && (p == null || p.quote == 0)
            val quoteOut = b.quote > 0 && (next == null || next.quote == 0)
            val codeOut = b.isCode && (next == null || !next.cont)
            val m = when {
                p == null -> 0f
                b.cont -> 0f
                quoteIn -> style.size * 1.2f
                b.kind.isList && p.kind.isList -> style.size * .12f
                b.album -> style.dp(8f)
                else -> max(p.below, b.above)
            }
            val pt = (if (newCode) style.dp(12f) else 0f) + (if (quoteIn) style.dp(10f) + b.above else 0f)
            val pb = (if (codeOut) style.dp(12f) else 0f) + (if (quoteOut) style.dp(10f) + b.below else 0f)
            if (m != b.marginTop || pt != b.padTop || pb != b.padBottom) {
                b.marginTop = m
                b.padTop = pt
                b.padBottom = pb
                t.setSpan(b, s, e, SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            prev = b
            cur = next
            s = e
            if (s > to) {
                if (beyond) break
                beyond = true
            }
        }
    }

    fun renumber(t: Spannable) {
        val at = ArrayList<Int>()
        var s = 0
        while (s < t.length) {
            val b = spanAt(t, s)
            val e = t.lineEnd(s)
            if (b != null && !b.cont) {
                val depth = if (b.kind.isList) b.indent + 1 else b.indent
                while (at.size > depth) at.removeAt(at.size - 1)
                while (at.size < depth) at += 0
                if (b.kind == Kind.ORDERED) {
                    val n = if (at[depth - 1] == 0) b.number else at[depth - 1] + 1
                    at[depth - 1] = n
                    if (n != b.number) {
                        b.number = n
                        b.cache = null
                        t.setSpan(b, s, e, SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                } else if (b.kind.isList) at[depth - 1] = 0
            }
            s = e
        }
    }

    fun colour(t: Spannable, from: Int, to: Int, lang: String) {
        for (x in t.getSpans(from, to, ToneSpan::class.java)) t.removeSpan(x)
        if (to - from > 20_000) return
        var s = from
        var st = 0
        val out = ArrayList<Token>()
        val l = lang.substringBefore(' ').lowercase()
        while (s < to) {
            val e = t.lineEnd(s)
            out.clear()
            st = CodeHighlighter.line(t.substring(s, if (e > s && t[e - 1] == '\n') e - 1 else e), l, st, out)
            for (k in out) t.setSpan(ToneSpan(style.palette.tone(k.tone)), s + k.start, s + k.end, SPAN_EXCLUSIVE_EXCLUSIVE)
            s = e
        }
    }

    // ---- backgrounds ----

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun card(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int) {
        paint.color = color
        if (style.shadows) paint.setShadowLayer(style.dp(6f), 0f, style.dp(1.5f), style.palette.shadow)
        c.drawRoundRect(l, t, r, b, style.dp(2f), style.dp(2f), paint)
        paint.clearShadowLayer()
    }

    /** Quote cards, code cards and inline code chips, drawn under the text. */
    fun drawBehind(c: Canvas, t: Spanned, layout: Layout, width: Int, from: Int = 0, to: Int = Int.MAX_VALUE) {
        val over = style.dp(12f)
        var quoteTop = -1f
        var codeTop = -1f
        var codeLeft = 0f
        if (t.isEmpty()) return
        var s = t.lineStart(layout.getLineStart(layout.getLineForVertical(max(0, from))))
        // A card that begins further up is drawn whole.
        while (s > 0 && spanAt(t, s)?.let { it.cont || it.quote > 0 } == true) s = t.lineStart(s - 1)
        val end = if (to == Int.MAX_VALUE) t.length else layout.getLineEnd(layout.getLineForVertical(to))
        val first = s
        while (s < t.length) {
            if (s >= end && quoteTop < 0 && codeTop < 0) break
            val b = spanAt(t, s)
            val e = t.lineEnd(s)
            if (b != null && (b.quote > 0 || b.isCode)) {
                val top = layout.getLineTop(layout.getLineForOffset(s)) + b.marginTop
                val bottom = layout.getLineBottom(layout.getLineForOffset(e - 1)).toFloat()
                if (b.quote > 0) {
                    if (quoteTop < 0) quoteTop = top
                    val next = if (e < t.length) spanAt(t, e) else null
                    if (next == null || next.quote == 0) {
                        card(c, 0f, quoteTop, width.toFloat(), bottom, style.palette.raised)
                        paint.color = style.palette.green
                        c.drawRect(0f, quoteTop, style.dp(4f), bottom, paint)
                        quoteTop = -1f
                    }
                }
                if (b.isCode) {
                    if (codeTop < 0) {
                        codeTop = top + if (b.quote > 0) b.padTop - style.dp(12f) else 0f
                        codeLeft = b.margin - over
                    }
                    val next = if (e < t.length) spanAt(t, e) else null
                    if (next == null || !next.cont) {
                        card(c, codeLeft, codeTop, width + if (b.quote > 0) -over else over, bottom - if (b.quote > 0) b.padBottom - style.dp(12f) else 0f, style.palette.codeBg)
                        codeTop = -1f
                    }
                }
            }
            s = e
        }
        for (m in t.getSpans(first, end, MarkSpan::class.java)) {
            if (m.mark != Mark.Code) continue
            paint.color = style.palette.codeBg
            val r = style.dp(3f)
            eachLine(layout, t, t.getSpanStart(m), t.getSpanEnd(m)) { l, top, rr, bottom ->
                c.drawRoundRect(l - style.dp(2f), top, rr + style.dp(2f), bottom, r, r, paint)
                if (!style.palette.dark) {
                    paint.style = Paint.Style.STROKE
                    paint.color = style.palette.border
                    c.drawRoundRect(l - style.dp(2f), top, rr + style.dp(2f), bottom, r, r, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = style.palette.codeBg
                }
            }
        }
    }

    private inline fun eachLine(layout: Layout, t: Spanned, s: Int, e: Int, f: (Float, Float, Float, Float) -> Unit) {
        if (e <= s) return
        val size = spanAt(t, s)?.textSize ?: style.size
        for (i in layout.getLineForOffset(s)..layout.getLineForOffset(e)) {
            val a = max(s, layout.getLineStart(i))
            val b = minOf(e, layout.getLineVisibleEnd(i))
            if (b <= a) continue
            val base = layout.getLineBaseline(i)
            f(layout.getPrimaryHorizontal(a), base - size * .98f, if (b == layout.getLineVisibleEnd(i)) layout.getLineRight(i) else layout.getPrimaryHorizontal(b), base + size * .3f)
        }
    }
}

/** Kept apart so [RichText] needs no knowledge of which marks sit on objects. */
val Mark.isInline get() = !isObject && this !is Mark.SoftBreak
