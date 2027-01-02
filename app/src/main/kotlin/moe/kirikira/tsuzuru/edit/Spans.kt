package moe.kirikira.tsuzuru.edit

import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import moe.kirikira.tsuzuru.core.Block
import moe.kirikira.tsuzuru.core.Kind
import moe.kirikira.tsuzuru.core.Mark
import moe.kirikira.tsuzuru.core.Origin
import moe.kirikira.tsuzuru.ui.Fonts
import moe.kirikira.tsuzuru.ui.RichStyle
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Exactly one per line of the rich editor, covering the line and its newline. It is both the block
 * model and its typography, so changing one line only ever lays out that line again.
 */
class BlockSpan(
    val style: RichStyle,
    val kind: Kind,
    val level: Int = 0,
    val quote: Int = 0,
    val indent: Int = 0,
    var number: Int = 1,
    val checked: Boolean = false,
    val data: String = "",
    val album: Boolean = false,
    /** A further line of the block above: code, or a hard line break. */
    val cont: Boolean = false,
    /** Inside a fold; true for its summary as well. */
    val fold: Boolean = false,
    var origin: Origin? = null,
) : MetricAffectingSpan(), LineHeightSpan, LeadingMarginSpan {

    /** The block starting on this line as last read; cleared when any of its lines changes. */
    var cache: Block? = null

    /** Whether this summary shows what follows it. Only a matter of looking, never written down. */
    var open = false

    /** In a fold that is closed: the line stays in the text and takes up no room. */
    var hidden = false

    /** Space above the line, outside (margin) and inside (padding) its background, and padding below. */
    var marginTop = 0f
    var padTop = 0f
    var padBottom = 0f

    fun with(
        kind: Kind = this.kind, level: Int = this.level, quote: Int = this.quote, indent: Int = this.indent,
        number: Int = this.number, checked: Boolean = this.checked, data: String = this.data, cont: Boolean = this.cont, fold: Boolean = this.fold,
    ) = BlockSpan(style, kind, level, quote, indent, number, checked, data, false, cont, fold, if (cont) null else origin).also {
        it.open = open
        it.hidden = hidden && fold
    }

    val isCode get() = kind == Kind.CODE

    val textSize: Float = when (kind) {
        Kind.HEADING -> style.size * when (level) {
            1 -> 1.9f
            2 -> 1.5f
            3 -> 1.25f
            else -> 1.05f
        }
        Kind.CODE -> style.size * 13f / 15f
        else -> style.size
    }

    private val lineHeight = textSize * when (kind) {
        Kind.HEADING -> 1.35f
        Kind.CODE -> 1.6f
        else -> style.lineHeight
    }

    /** Margins of the default style. */
    val above: Float = when (kind) {
        Kind.HEADING -> textSize * when (level) {
            1 -> 0.8f
            2 -> 1.6f
            3 -> 1.4f
            else -> 1.2f
        }
        Kind.RULE -> 0f
        Kind.SUMMARY -> style.size * 1.2f
        Kind.IMAGE -> style.size * 1.6f
        Kind.CODE, Kind.TABLE, Kind.RAW, Kind.MATH -> style.size * 1.2f
        else -> style.size * 1.1f
    }
    val below: Float = when (kind) {
        Kind.HEADING -> textSize * when (level) {
            1, 2 -> 0.6f
            3 -> 0.5f
            else -> 0.4f
        }
        Kind.SUMMARY -> style.size * .7f
        else -> above
    }

    val margin: Int = (
        (if (kind == Kind.SUMMARY) style.dp(34f) else if (fold) style.dp(16f) else 0f) +
            (if (quote > 0) style.dp(24f) + (quote - 1) * style.dp(16f) else 0f) +
            (if (kind.isList) (indent + 1) * style.dp(24f) else indent * style.dp(24f))
        ).roundToInt()

    private fun common(p: TextPaint) {
        p.textSize = if (hidden) .01f else textSize
        when (kind) {
            Kind.SUMMARY -> p.typeface = Fonts.bodyBold
            Kind.HEADING -> p.typeface = Fonts.head
            Kind.CODE -> p.typeface = Fonts.mono
            else -> if (quote > 0) p.textSkewX = -0.18f
        }
    }

    override fun updateMeasureState(p: TextPaint) = common(p)

    override fun updateDrawState(p: TextPaint) {
        common(p)
        when {
            kind == Kind.HEADING -> p.color = style.palette.heading
            kind == Kind.TASK && checked -> p.color = style.palette.faint
            quote > 0 && !isCode -> p.color = style.palette.textMuted
        }
    }

    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt) {
        if (hidden) {
            fm.ascent = 0
            fm.top = 0
            fm.descent = 0
            fm.bottom = 0
            fm.leading = 0
            return
        }
        val s = text as Spanned
        // Centre of a Han glyph sits about 0.35em above the baseline.
        var asc = -(lineHeight / 2 + textSize * 0.35f)
        var desc = lineHeight + asc
        if (kind.isObject) {
            asc = fm.ascent.toFloat()
            desc = fm.descent.toFloat()
        } else for (o in s.getSpans(start, end, ObjectSpan::class.java)) {
            // [fm] can't be asked: the layout hands on what was set here for the line before.
            if (o.rise > -asc) asc = -(o.rise + style.dp(4f))
            desc = max(desc, o.drop.toFloat())
        }
        if (start <= s.getSpanStart(this)) asc -= marginTop + padTop
        if (end >= s.getSpanEnd(this)) desc += padBottom
        fm.ascent = asc.roundToInt()
        fm.top = fm.ascent
        fm.descent = desc.roundToInt()
        fm.bottom = fm.descent
        fm.leading = 0
    }

    override fun getLeadingMargin(first: Boolean) = if (hidden) 0 else margin

    override fun drawLeadingMargin(
        c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
        text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout?,
    ) {
        if (hidden) return
        if (kind == Kind.SUMMARY && first) {
            // Exports lay out everything open; there is nothing to press on paper, and the arrow still says what it is.
            arrow(c, p, x + style.dp(20f), baseline - textSize * .35f)
            return
        }
        if (!first || cont || !kind.isList) return
        val color = p.color
        val st = p.style
        val skew = p.textSkewX
        val right = x + margin.toFloat()
        val mid = baseline - textSize * 0.35f
        p.textSkewX = 0f
        when (kind) {
            Kind.BULLET -> {
                p.color = style.palette.text
                val r = textSize * 0.16f
                val cx = right - style.dp(13f)
                p.style = if (indent == 1) Paint.Style.STROKE else Paint.Style.FILL
                p.strokeWidth = style.dp(1.2f)
                if (indent >= 2) c.drawRect(cx - r, mid - r, cx + r, mid + r, p) else c.drawCircle(cx, mid, r, p)
            }
            Kind.ORDERED -> {
                p.color = style.palette.text
                p.style = Paint.Style.FILL
                val t = "$number."
                c.drawText(t, right - style.dp(6f) - p.measureText(t), baseline.toFloat(), p)
            }
            else -> {
                val r = style.dp(7.5f)
                val cx = right - style.dp(14f)
                p.strokeWidth = style.dp(1.5f)
                p.color = if (checked) style.palette.green else style.palette.faint
                p.style = if (checked) Paint.Style.FILL else Paint.Style.STROKE
                c.drawRoundRect(cx - r, mid - r, cx + r, mid + r, style.dp(3.5f), style.dp(3.5f), p)
                if (checked) {
                    p.color = 0xFFFFFFFF.toInt()
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = style.dp(1.8f)
                    c.drawLine(cx - r * .48f, mid, cx - r * .08f, mid + r * .4f, p)
                    c.drawLine(cx - r * .08f, mid + r * .4f, cx + r * .52f, mid - r * .36f, p)
                }
            }
        }
        p.color = color
        p.style = st
        p.textSkewX = skew
    }

    /** 0 points right, 1 down. */
    var turn = -1f

    private fun arrow(c: Canvas, p: Paint, x: Float, y: Float) {
        val color = p.color
        val st = p.style
        val w = p.strokeWidth
        val cap = p.strokeCap
        p.color = style.palette.textMuted
        p.style = Paint.Style.STROKE
        p.strokeWidth = style.dp(1.8f)
        p.strokeCap = Paint.Cap.ROUND
        val r = style.dp(4f)
        val n = c.save()
        c.rotate(90f * if (turn >= 0) turn else if (open) 1f else 0f, x, y)
        c.drawLine(x - r * .5f, y - r, x + r * .5f, y, p)
        c.drawLine(x + r * .5f, y, x - r * .5f, y + r, p)
        c.restoreToCount(n)
        p.color = color
        p.style = st
        p.strokeWidth = w
        p.strokeCap = cap
    }
}

class MarkSpan(val style: RichStyle, val mark: Mark) : MetricAffectingSpan() {
    private fun common(p: TextPaint) {
        when (mark) {
            Mark.Bold -> p.typeface = if (p.typeface === Fonts.body || p.typeface === Fonts.bodyBold || p.typeface == null) Fonts.bodyBold else bold(p.typeface)
            Mark.Italic -> p.textSkewX = -0.18f
            Mark.Code -> {
                p.typeface = Fonts.mono
                p.textSize *= 0.88f
            }
            Mark.Verbatim -> {
                p.typeface = Fonts.mono
                p.textSize *= 0.8f
            }
            Mark.Sub -> {
                p.baselineShift += (p.textSize * 0.2f).roundToInt()
                p.textSize *= 0.75f
            }
            else -> Unit
        }
    }

    private fun bold(t: android.graphics.Typeface) = android.graphics.Typeface.create(t, 700, false)

    override fun updateMeasureState(p: TextPaint) = common(p)
    override fun updateDrawState(p: TextPaint) {
        common(p)
        when (mark) {
            Mark.Strike -> p.isStrikeThruText = true
            is Mark.Link -> {
                p.color = style.palette.accent
                p.isUnderlineText = true
            }
            Mark.Verbatim -> p.color = style.palette.faint
            else -> Unit
        }
    }
}

/** Marks the space that stands for a newline in the source. */
class SoftBreakSpan

/** Syntax colour inside code blocks. */
class ToneSpan(color: Int) : android.text.style.ForegroundColorSpan(color)

/** Shared geometry: the width text can use and how tall a picture may be. */
class Frame(var width: Int, var maxHeight: Int)

fun fit(w: Int, h: Int, frame: Frame, margin: Int, style: RichStyle): Pair<Int, Int> {
    val room = max(1, frame.width - margin)
    val share = when {
        w > h * 1.1f -> if (style.wide) .8f else 1f
        h > w * 1.1f -> if (style.wide) .5f else .66f
        else -> if (style.wide) .6f else .76f
    }
    val ratio = h / max(1f, w.toFloat())
    val out = min(min(room * share, w * style.density), frame.maxHeight * .8f / ratio).coerceAtLeast(style.dp(24f))
    return out.roundToInt() to (out * ratio).roundToInt()
}
