package moe.kirikira.tsuzuru.edit

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.text.Editable
import android.text.Layout
import android.text.Spannable
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.style.CharacterStyle
import android.util.TypedValue
import android.view.MotionEvent
import android.view.ViewConfiguration
import moe.kirikira.tsuzuru.core.Block
import moe.kirikira.tsuzuru.core.Kind
import moe.kirikira.tsuzuru.core.Mark
import moe.kirikira.tsuzuru.core.MarkdownWriter
import moe.kirikira.tsuzuru.core.OBJ
import moe.kirikira.tsuzuru.data.Images
import moe.kirikira.tsuzuru.ui.EASE
import moe.kirikira.tsuzuru.ui.Fonts
import moe.kirikira.tsuzuru.ui.RichStyle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Writing mode: the article as it will look, edited in place. */
class RichEdit(context: Context, style: RichStyle) : BaseEdit(context, style.palette) {
    private val frame = Frame(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
    var rich = RichText(style, frame, Images.screen)
        private set

    /** Marks for the next character, when they differ from the one before the caret. */
    private var pending: Set<Mark>? = null
    private var typing: Set<Mark> = emptySet()

    var onObject: ((Block, offset: Int) -> Unit)? = null
    var onPaste: ((String) -> Unit)? = null

    private val open = setOf(Mark.Bold, Mark.Italic, Mark.Strike, Mark.Sub, Mark.Code)
    private var down = -1
    private var downX = 0f
    private var downY = 0f

    init {
        ready = true
        look(style)
        setText(rich.build(listOf(Block(Kind.PARAGRAPH))))
    }

    private fun look(style: RichStyle) {
        palette = style.palette
        typeface = Fonts.body
        setTextColor(palette.text)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, style.size)
        setLineSpacing(0f, 1f)
    }

    /** Theme, font or size changed: everything is built anew. */
    fun apply(style: RichStyle) {
        val blocks = rich.read(text).blocks
        val caret = selectionEnd
        val open = rich.summaries(text).map { it.open }
        rich = RichText(style, frame, Images.screen)
        internally {
            look(style)
            setText(rich.build(blocks.ifEmpty { listOf(Block(Kind.PARAGRAPH)) }).also { reopen(it, open) })
            setSelection(caret.coerceIn(0, text.length))
        }
    }

    /** Every line ends with a break here, the last one too. */
    override val closing get() = 1

    override fun sizeAt(offset: Int) = rich.spanAt(text, offset.coerceAtMost(text.length - 1))?.textSize ?: textSize

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        val room = w - compoundPaddingLeft - compoundPaddingRight
        if (w != ow && room > 0 && room != frame.width) {
            frame.width = room
            post { refresh { true } }
        }
    }

    /** Opens and closes the folds of [t], in order, the way they were. */
    private fun reopen(t: Spannable, open: List<Boolean>) {
        var i = 0
        rich.settle(t, strict = false) { s -> open.getOrNull(i++)?.let { s.open = it } }
        rich.decorate(t, 0, t.length)
    }

    /** Measures and draws the chosen objects again. */
    private fun refresh(which: (ObjectSpan) -> Boolean) = internally {
        val t = text
        for (o in t.getSpans(0, t.length, ObjectSpan::class.java)) if (which(o)) {
            val s = t.getSpanStart(o)
            val e = t.getSpanEnd(o)
            t.removeSpan(o)
            t.setSpan(o, s, e, SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    fun imageChanged(url: String) = refresh { it is ImageObject && it.image.url == url }

    /** An upload finished: same picture, new address. Does not disturb what is being typed. */
    fun replaceUrl(from: String, to: String) = internally {
        val t = text
        for (o in t.getSpans(0, t.length, ImageObject::class.java)) if (o.image.url == from) {
            val s = t.getSpanStart(o)
            val b = rich.spanAt(t, s) ?: continue
            val n = ImageObject(rich.style, frame, o.image.copy(url = to), b.kind == Kind.IMAGE, Images.screen).also {
                it.margin = b.margin
                it.hidden = b.hidden
            }
            t.removeSpan(o)
            t.setSpan(n, s, s + 1, SPAN_EXCLUSIVE_EXCLUSIVE)
            rich.touch(t, s, s)
        }
    }

    fun read() = rich.read(text)

    /** Makes the document [blocks], replacing only the blocks that differ. */
    fun show(blocks: List<Block>) {
        val now = rich.read(text)
        val old = now.blocks
        fun same(a: Block, b: Block) = a == b || a.copy(origin = null) == b.copy(origin = null)
        var p = 0
        while (p < old.size && p < blocks.size && same(old[p], blocks[p])) p++
        var q = 0
        while (q < old.size - p && q < blocks.size - p && same(old[old.size - 1 - q], blocks[blocks.size - 1 - q])) q++
        internally {
            val t = text
            fun adopt(i: Int, b: Block) {
                val h = rich.spanAt(t, now.starts[i]) ?: return
                h.cache = b
                h.origin = b.origin
            }
            for (i in 0 until p) adopt(i, blocks[i])
            for (i in 1..q) adopt(old.size - i, blocks[blocks.size - i])
            if (p + q == old.size && p + q == blocks.size) return
            val from = if (p < old.size) now.starts[p] else if (p == 0) 0 else rich.blockEnd(t, now.starts[p - 1])
            val to = if (q > 0) now.starts[old.size - q] else t.length
            // Folds stay as open as they were. One that was not there before shows itself, except when the article is just opening.
            val before = rich.summaries(t).filter { t.getSpanStart(it) in from until to }
            val fresh = old.isEmpty()
            val mid = rich.build(blocks.subList(p, blocks.size - q).ifEmpty { if (p + q == 0) listOf(Block(Kind.PARAGRAPH)) else emptyList() })
            if (!fresh) rich.summaries(mid).let { now -> if (now.isNotEmpty()) reopen(mid, if (now.size == before.size) before.map { it.open } else now.map { true }) }
            if (from == 0 && to == t.length) setText(mid) else {
                for (x in t.getSpans(from, to, CharacterStyle::class.java)) if (t.getSpanStart(x) >= from && t.getSpanEnd(x) <= to) t.removeSpan(x)
                t.replace(from, to, mid)
                rich.settle(t)
                rich.decorate(t, from, from + mid.length)
            }
        }
        pending = null
    }

    /**
     * Upload rings go on top, not into the text: the system keeps drawn text and would not turn them.
     * They only turn, and only ask for frames, while something in sight is really being sent.
     */
    private fun page(c: Canvas, by: Float) {
        paint(c, by)
        val l = layout ?: return
        if (Images.badges.isEmpty()) return
        val clip = c.clipBounds
        val t = text
        val from = l.getLineStart(l.getLineForVertical(clip.top - extendedPaddingTop))
        val to = l.getLineEnd(l.getLineForVertical(clip.bottom - extendedPaddingTop))
        val moving = ValueAnimator.areAnimatorsEnabled()
        var turning = false
        for (o in t.getSpans(from, to, ImageObject::class.java)) {
            if (o.hidden) continue
            val state = Images.badges[o.image.url] ?: continue
            val at = t.getSpanStart(o)
            val sending = moving && state == Images.Upload.SENDING
            val n = c.save()
            c.translate(compoundPaddingLeft + l.getPrimaryHorizontal(at), (extendedPaddingTop + l.getLineBaseline(l.getLineForOffset(at)) - o.rise).toFloat())
            o.badge(c, state, if (sending) SystemClock.uptimeMillis() % 900 * .4f else 0f)
            c.restoreToCount(n)
            turning = turning || sending
        }
        if (turning) postInvalidateOnAnimation()
    }

    override fun drawBehind(c: Canvas, l: Layout, top: Int, bottom: Int) = rich.drawBehind(c, text, l, l.width, top, bottom)

    // ---- typing ----

    private fun marksAt(s: Editable, i: Int): Set<Mark> {
        if (i <= 0 || s[i - 1] == '\n') return emptySet()
        return s.getSpans(i - 1, i, MarkSpan::class.java).filter {
            s.getSpanStart(it) <= i - 1 && (s.getSpanEnd(it) > i || (s.getSpanEnd(it) == i && it.mark in open))
        }.map { it.mark }.toSet()
    }

    /** What the toolbar lights up. */
    fun marks(): Set<Mark> {
        pending?.let { return it }
        val s = min(selectionStart, selectionEnd)
        val e = max(selectionStart, selectionEnd)
        return if (s == e) marksAt(text, s) else text.getSpans(s, e, MarkSpan::class.java).filter { text.getSpanStart(it) <= s && text.getSpanEnd(it) >= e }.map { it.mark }.toSet()
    }

    fun block(): BlockSpan? = rich.spanAt(text, min(selectionStart, text.length - 1).coerceAtLeast(0))

    override fun onSelectionChanged(s: Int, e: Int) {
        if (ready && !internal) pending = null
        super.onSelectionChanged(s, e)
        if (ready && hides(e)) {
            // Not right away: an edit that is going on passes through here as well.
            removeCallbacks(peek)
            post(peek)
        }
    }

    override fun before(s: Editable, start: Int, count: Int, after: Int) {
        typing = pending ?: if (count > 0) s.getSpans(start, start + 1, MarkSpan::class.java).filter { s.getSpanStart(it) <= start && s.getSpanEnd(it) > start }.map { it.mark }.toSet() else marksAt(s, start)
    }

    override fun after(s: Editable, start: Int, before: Int, count: Int) {
        val end = start + count
        val at = rich.spanAt(s, start)
        if (count > 0) {
            val inCode = at?.isCode == true || at?.kind == Kind.SUMMARY
            setMarks(s, start, end, if (inCode) emptySet() else typing)
            if (pending != null && !composing) pending = null
        }
        val typed = if (count == 1) s[start] else null
        val head = s.lineStart(start)
        val wasStart = count == 1 && start == head
        rich.fix(s, start, end) { prev -> follow(prev, wasStart) }
        orphans(s, start, end)
        if (count == 1 && before == 0 && s[start] == '\n') enter(s, start)
        separate(s, start)
        if (count == 1 && s.getOrNull(start) == ' ' && before == 0 && !composing) shortcut(s, start)
        // A shortcut may have taken the typed characters away again.
        if (typed == s.getOrNull(start) || typed == null) pair(s, start, before, count)
        rich.spanAt(s, min(start, s.length - 1))?.takeIf { it.isCode }?.let {
            rich.colour(s, rich.blockStart(s, start), rich.blockEnd(s, min(end, s.length - 1)), codeData(s, start))
        }
    }

    /** Lines whose summary was just deleted are ordinary lines again. */
    private fun orphans(s: Editable, from: Int, to: Int) {
        val here = s.lineStart(min(from, s.length - 1))
        for (i in intArrayOf(here, s.lineEnd(min(to, s.length - 1)))) {
            val b = if (i < s.length) rich.spanAt(s, i) else null
            if (b == null || !b.fold || b.kind == Kind.SUMMARY || (i > 0 && rich.spanAt(s, i - 1)?.fold == true)) continue
            rich.settle(s)
            rich.decorate(s, here, s.length)
            return
        }
    }

    private fun codeData(s: Editable, i: Int) = rich.spanAt(s, rich.blockStart(s, i))?.data.orEmpty()

    /** The line that Enter opens. */
    private fun follow(prev: BlockSpan?, wasStart: Boolean): BlockSpan {
        if (prev == null) return BlockSpan(rich.style, Kind.PARAGRAPH)
        return when {
            prev.isCode -> prev.with(cont = true)
            prev.kind == Kind.SUMMARY -> BlockSpan(rich.style, Kind.PARAGRAPH, fold = true)
            prev.kind.isList -> prev.with(number = prev.number + 1, checked = false).also { it.origin = null }
            prev.kind == Kind.HEADING && wasStart -> prev.with()
            else -> BlockSpan(rich.style, Kind.PARAGRAPH, quote = prev.quote, indent = prev.indent, fold = prev.fold)
        }
    }

    private fun setSpan(s: Editable, line: Int, b: BlockSpan) {
        val ls = s.lineStart(line)
        rich.spanAt(s, ls)?.let { s.removeSpan(it) }
        s.setSpan(b, ls, s.lineEnd(ls), SPAN_EXCLUSIVE_EXCLUSIVE)
        rich.touch(s, ls, ls)
    }

    private fun enter(s: Editable, at: Int) {
        val ls = s.lineStart(at)
        val b = rich.spanAt(s, ls) ?: return
        val next = at + 1
        val nextEmpty = s.getOrNull(next) == '\n'
        val after = s.lineEnd(min(next, s.length - 1))
        when {
            // Enter in a summary goes on to the empty line that waits below it.
            b.kind == Kind.SUMMARY && nextEmpty && s.getOrNull(after) == '\n' && rich.spanAt(s, after)?.let { it.fold && it.kind == Kind.PARAGRAPH } == true -> {
                s.delete(next, next + 1)
                rich.fix(s, at, next) { follow(it, false) }
            }
            // Enter on an empty item or quote leaves it.
            ls == at && nextEmpty && b.kind != Kind.SUMMARY && (b.kind.isList || b.quote > 0 || b.indent > 0 || (b.fold && s.lineEnd(next) == (rich.foldAt(s, at)?.last ?: -2) + 1)) && !b.isCode -> {
                s.delete(at, at + 1)
                rich.fix(s, at, at) { follow(it, false) }
                setSpan(s, at, outward(b))
            }
            // A blank last line ends a code block.
            b.isCode && b.cont && ls == at && nextEmpty && rich.blockEnd(s, next) == s.lineEnd(next) -> {
                s.delete(at, at + 1)
                rich.fix(s, at, at) { follow(it, false) }
                setSpan(s, at, BlockSpan(rich.style, Kind.PARAGRAPH, quote = b.quote, fold = b.fold))
            }
            b.kind == Kind.HEADING && ls == at && !nextEmpty -> setSpan(s, at, BlockSpan(rich.style, Kind.PARAGRAPH, quote = b.quote, fold = b.fold))
            b.kind == Kind.PARAGRAPH && !b.cont && s.substring(ls, at).startsWith("```") -> {
                val lang = s.substring(ls, at).trim('`', ' ')
                s.delete(ls, at + 1)
                rich.fix(s, ls, ls) { follow(it, false) }
                setSpan(s, ls, BlockSpan(rich.style, Kind.CODE, quote = b.quote, data = lang, fold = b.fold))
            }
        }
        rich.renumber(s)
        rich.decorate(s, ls, min(next, s.length))
    }

    private fun outward(b: BlockSpan) = when {
        b.kind.isList && b.indent > 0 -> b.with(indent = b.indent - 1)
        b.kind.isList -> b.with(kind = Kind.PARAGRAPH, checked = false)
        b.indent > 0 -> b.with(indent = b.indent - 1)
        b.quote > 0 -> b.with(quote = b.quote - 1)
        b.fold && b.kind == Kind.PARAGRAPH -> b.with(fold = false)
        else -> b.with(kind = Kind.PARAGRAPH)
    }

    /** Text typed beside a picture or rule moves to a line of its own. */
    private fun separate(s: Editable, at: Int) {
        val ls = s.lineStart(min(at, s.length - 1))
        val b = rich.spanAt(s, ls) ?: return
        if (!b.kind.isObject) return
        val le = s.lineEnd(ls) - 1
        val o = s.getSpans(ls, le, ObjectSpan::class.java).firstOrNull()
        if (o == null) {
            setSpan(s, ls, BlockSpan(rich.style, Kind.PARAGRAPH, quote = b.quote, fold = b.fold))
            return
        }
        val i = s.getSpanStart(o)
        if (i + 1 < le) s.insert(i + 1, "\n")
        if (i > ls) s.insert(i, "\n")
        if (i + 1 >= le && i <= ls) return
        // The object's own span has to stay with the object.
        val para = { BlockSpan(rich.style, Kind.PARAGRAPH, quote = b.quote, fold = b.fold) }
        for (x in s.getSpans(ls, min(s.length, le + 3), BlockSpan::class.java)) if (x === b) s.removeSpan(x)
        val oi = s.getSpanStart(o)
        s.setSpan(b, oi, oi + 2, SPAN_EXCLUSIVE_EXCLUSIVE)
        rich.fix(s, ls, min(s.length, le + 2)) { para() }
    }

    /** `# `, `- `, `1. `, `> ` and `[] ` at the start of a paragraph turn into the real thing. */
    private fun shortcut(s: Editable, at: Int) {
        val ls = s.lineStart(at)
        val b = rich.spanAt(s, ls) ?: return
        if (b.kind != Kind.PARAGRAPH || b.cont) return
        val lead = s.substring(ls, at)
        val n = when {
            lead.length in 1..6 && lead.all { it == '#' } -> b.with(kind = Kind.HEADING, level = lead.length)
            lead == "-" || lead == "*" || lead == "+" -> b.with(kind = Kind.BULLET)
            lead == ">" || lead == "》" -> b.with(quote = b.quote + 1)
            lead == "[]" || lead == "[ ]" || lead == "【】" -> b.with(kind = Kind.TASK)
            lead.length in 2..4 && lead.last() in ".)" && lead.dropLast(1).all { it.isDigit() } -> b.with(kind = Kind.ORDERED, number = lead.dropLast(1).toInt())
            else -> return
        }
        s.delete(ls, at + 1)
        setSpan(s, ls, n)
        rich.renumber(s)
        rich.decorate(s, ls, ls)
    }

    override fun backspace(): Boolean {
        val s = text
        val i = selectionStart
        val b = rich.spanAt(s, min(i, s.length - 1)) ?: return false
        if (s.lineStart(i) != i) return unpair()
        if (b.cont) return false
        if (i >= s.length) return false
        val prev = if (i > 0) rich.spanAt(s, i - 1) else null
        val plain = b.kind == Kind.PARAGRAPH && b.quote == 0 && b.indent == 0
        when {
            b.kind == Kind.SUMMARY -> unfold(i)
            b.isCode -> if (rich.blockEnd(s, i) == i + 1) change(i) { setSpan(s, i, BlockSpan(rich.style, Kind.PARAGRAPH, quote = b.quote, fold = b.fold)) }
            !plain && !b.kind.isObject -> change(i) { setSpan(s, i, outward(b)) }
            prev == null -> Unit
            // What is in the fold does not run into its summary, which could not hold it.
            prev.kind == Kind.SUMMARY && s[i] != '\n' -> setSelection(i - 1)
            prev.kind.isObject -> change(i) {
                if (s[i] == '\n' && !b.kind.isObject) s.delete(i, i + 1) else s.delete(s.lineStart(i - 1), i)
                rich.fix(s, min(i, s.length), min(i, s.length)) { follow(it, false) }
            }
            prev.isCode && s[i] != '\n' -> setSelection(i - 1)
            else -> return false
        }
        return true
    }

    // ---- folds ----

    private val peek = Runnable { reveal(selectionEnd) }

    private fun hides(i: Int) = rich.spanAt(text, i.coerceIn(0, text.length - 1))?.hidden == true

    /** Opens the fold that hides [i], so the caret is never somewhere that can't be seen. */
    fun reveal(i: Int) {
        if (hides(i)) rich.foldAt(text, i)?.let { set(it.first, true) }
    }

    private fun set(summary: Int, open: Boolean) {
        val t = text
        val r = rich.foldAt(t, summary) ?: return
        internally {
            rich.settle(t, r.first, r.last + 1) { it.open = open }
            rich.decorate(t, r.first, min(r.last + 1, t.length - 1))
            rich.spanAt(t, r.first)?.let { t.setSpan(it, r.first, t.lineEnd(r.first), SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        onCaret?.invoke()
    }

    /** What opens or closes right now: always laid out open, and shown up to [shown] of its height. */
    private class Slide(val span: BlockSpan, val summary: Int, val opening: Boolean) {
        var shown = if (opening) 0f else 1f
        var run: ValueAnimator? = null
    }

    private var slide: Slide? = null

    fun toggleFold(at: Int) {
        land()
        val r = rich.foldAt(text, at) ?: return
        val b = rich.spanAt(text, r.first) ?: return
        val opening = !b.open
        val first = text.lineEnd(r.first)
        // The caret can't stay in what is closing.
        if (!opening && selectionEnd in first..r.last) setSelection(first - 1)
        if (opening) set(r.first, true)
        if (!ValueAnimator.areAnimatorsEnabled() || first > r.last || !isLaidOut) {
            if (!opening) set(r.first, false)
            return
        }
        val s = Slide(b, r.first, opening)
        slide = s
        b.turn = if (opening) 0f else 1f
        s.run = ValueAnimator.ofFloat(if (opening) 0f else 1f, if (opening) 1f else 0f).apply {
            duration = 260
            interpolator = EASE
            addUpdateListener {
                s.shown = it.animatedValue as Float
                b.turn = s.shown
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    if (slide === s) land()
                }
            })
            start()
        }
        invalidate()
    }

    /** Ends the movement where it was going. */
    private fun land() {
        val s = slide ?: return
        slide = null
        s.run?.cancel()
        s.span.turn = -1f
        val at = text.getSpanStart(s.span)
        if (!s.opening && at >= 0) set(at, false)
        invalidate()
    }

    /** While a fold moves, what comes after it is drawn apart, closer by what does not show yet. */
    override fun onDraw(c: Canvas) {
        val s = slide
        val l = layout
        val r = s?.let { x -> text.getSpanStart(x.span).takeIf { it >= 0 }?.let { rich.foldAt(text, it) } }
        if (s == null || l == null || r == null) return page(c, 0f)
        val a = (extendedPaddingTop + l.getLineBottom(l.getLineForOffset(text.lineEnd(r.first) - 1))).toFloat()
        val z = (extendedPaddingTop + l.getLineBottom(l.getLineForOffset(r.last))).toFloat()
        // Of a long one only as much moves as fits on the screen.
        val cut = a + min(z - a, windowSpan / 2f) * s.shown
        var n = c.save()
        c.clipRect(0f, 0f, width.toFloat(), cut)
        page(c, 0f)
        c.restoreToCount(n)
        n = c.save()
        c.clipRect(0f, cut, width.toFloat(), height.toFloat())
        page(c, cut - z)
        c.restoreToCount(n)
    }

    /** Takes a fold apart: its summary and everything in it become ordinary lines. */
    private fun unfold(at: Int) {
        land()
        val r = rich.foldAt(text, at) ?: return
        set(r.first, true)
        change(at) {
            setSpan(text, r.first, BlockSpan(rich.style, Kind.PARAGRAPH))
            rich.settle(text)
            rich.decorate(text, r.first, r.last)
        }
    }

    /**
     * Puts a fold where the caret is and the caret in its summary. Selected lines go into it;
     * otherwise there is an empty line to write on.
     */
    fun insertFold(blocks: List<Block>) {
        land()
        val a = min(selectionStart, selectionEnd)
        val z = max(selectionStart, selectionEnd)
        val lines = ArrayList<Pair<Int, BlockSpan>>()
        if (z > a) eachLine { s, b -> lines += s to b }
        if (lines.isNotEmpty() && lines.none { it.second.fold }) {
            change(a) {
                val t = text
                val from = rich.blockStart(t, lines.first().first)
                var end = rich.blockEnd(t, lines.last().first)
                var s = from
                while (s < end) {
                    rich.spanAt(t, s)?.let { b -> setSpan(t, s, b.with(fold = true).also { it.origin = b.origin }) }
                    s = t.lineEnd(s)
                }
                val head = rich.build(blocks.take(1), true)
                t.insert(from, head)
                end += head.length
                if (end >= t.length) {
                    t.append("\n")
                    t.setSpan(BlockSpan(rich.style, Kind.PARAGRAPH), end, end + 1, SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                rich.settle(t)
                rich.decorate(t, from, end)
                setSelection(from + head.length - 1)
            }
            return
        }
        insert(if (blocks.size > 1) blocks else blocks + Block(Kind.PARAGRAPH, fold = true))
        // Back from the line after the fold to its summary.
        val at = text.lineStart(selectionEnd)
        val r = (if (at > 0) rich.foldAt(text, at - 1) else null) ?: rich.foldAt(text, at) ?: return
        set(r.first, true)
        setSelection(text.lineEnd(r.first) - 1)
    }

    /** A structural edit by the program on the writer's behalf. */
    private inline fun change(at: Int, f: () -> Unit) {
        onChanging?.invoke(false, true)
        internally {
            f()
            rich.renumber(text)
            val i = at.coerceIn(0, text.length)
            rich.decorate(text, i, i)
        }
        onEdited?.invoke()
        onCaret?.invoke()
    }

    // ---- marks ----

    private fun setMarks(s: Editable, a: Int, b: Int, want: Set<Mark>) {
        for (m in s.getSpans(a, b, MarkSpan::class.java)) {
            val x = s.getSpanStart(m)
            val y = s.getSpanEnd(m)
            if (x >= b || y <= a || m.mark in want) continue
            cut(s, m, a, b)
        }
        for (m in want) cover(s, m, a, b)
    }

    private fun cut(s: Editable, m: MarkSpan, a: Int, b: Int) {
        val x = s.getSpanStart(m)
        val y = s.getSpanEnd(m)
        s.removeSpan(m)
        if (x < a) s.setSpan(MarkSpan(rich.style, m.mark), x, a, SPAN_EXCLUSIVE_EXCLUSIVE)
        if (y > b) s.setSpan(MarkSpan(rich.style, m.mark), b, y, SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun cover(s: Editable, mark: Mark, a: Int, b: Int) {
        var x = a
        var y = b
        for (m in s.getSpans(a, b, MarkSpan::class.java)) if (m.mark == mark) {
            x = min(x, s.getSpanStart(m))
            y = max(y, s.getSpanEnd(m))
            s.removeSpan(m)
        }
        if (y > x) s.setSpan(MarkSpan(rich.style, mark), x, y, SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    fun toggle(mark: Mark) {
        val a = min(selectionStart, selectionEnd)
        val b = max(selectionStart, selectionEnd)
        if (block()?.let { it.isCode || it.kind == Kind.SUMMARY } == true) return
        val now = marks()
        if (a == b) {
            pending = if (mark in now) now - mark else now + mark
            onCaret?.invoke()
            return
        }
        onChanging?.invoke(false, true)
        internally {
            if (mark in now) for (m in text.getSpans(a, b, MarkSpan::class.java)) {
                if (m.mark == mark) cut(text, m, a, b)
            } else cover(text, mark, a, b)
            rich.touch(text, a, b)
        }
        onEdited?.invoke()
        onCaret?.invoke()
    }

    fun linkAt(): Pair<Mark.Link, IntRange>? {
        val i = selectionEnd
        val m = text.getSpans(max(0, i - 1), min(text.length, i + 1), MarkSpan::class.java).firstOrNull { it.mark is Mark.Link && text.getSpanStart(it) <= i && text.getSpanEnd(it) >= i } ?: return null
        return m.mark as Mark.Link to (text.getSpanStart(m) until text.getSpanEnd(m))
    }

    fun setLink(from: Int, to: Int, label: String, url: String) {
        if (rich.spanAt(text, from)?.kind == Kind.SUMMARY) return
        onChanging?.invoke(false, true)
        internally {
            val t = text
            if (t.substring(from, to) != label) t.replace(from, to, label)
            val e = from + label.length
            for (m in t.getSpans(from, e, MarkSpan::class.java)) if (m.mark is Mark.Link) cut(t, m, from, e)
            if (url.isNotBlank()) cover(t, Mark.Link(url.trim()), from, e)
            rich.fix(t, from, e) { follow(it, false) }
            setSelection(e)
        }
        onEdited?.invoke()
        onCaret?.invoke()
    }

    // ---- blocks ----

    private inline fun eachLine(f: (Int, BlockSpan) -> Unit) {
        val a = min(selectionStart, selectionEnd)
        val z = max(selectionStart, selectionEnd)
        var s = text.lineStart(a)
        while (s < text.length) {
            rich.spanAt(text, s)?.let { f(s, it) }
            s = text.lineEnd(s)
            if (s > z || (s == z && a != z)) break
        }
    }

    private fun clearMarks(a: Int, b: Int) {
        for (m in text.getSpans(a, b, MarkSpan::class.java)) cut(text, m, a, b)
        for (m in text.getSpans(a, b, SoftBreakSpan::class.java)) text.removeSpan(m)
    }

    /** Turns the selected lines into [kind], or back into paragraphs when they already are. */
    fun setKind(kind: Kind, level: Int = 0) {
        val lines = ArrayList<Pair<Int, BlockSpan>>()
        eachLine { s, b -> if (!b.kind.isObject && b.kind != Kind.SUMMARY) lines += s to b }
        if (lines.isEmpty()) return
        val off = lines.all { it.second.kind == kind && it.second.level == level }
        val code = lines.any { it.second.isCode }
        // Code is one block, which can't reach from inside a fold to outside of it.
        if ((kind == Kind.CODE || code) && (lines.any { it.second.fold != lines[0].second.fold } || rich.foldAt(text, lines.first().first)?.first != rich.foldAt(text, lines.last().first)?.first)) return
        change(lines[0].first) {
            if (kind == Kind.CODE || code) {
                val from = rich.blockStart(text, lines.first().first)
                val to = rich.blockEnd(text, lines.last().first)
                clearMarks(from, to)
                for (x in text.getSpans(from, to, ToneSpan::class.java)) text.removeSpan(x)
                var s = from
                var first = true
                val q = lines[0].second.quote
                val f = lines[0].second.fold
                while (s < to) {
                    setSpan(text, s, if (off || kind != Kind.CODE) BlockSpan(rich.style, if (off) Kind.PARAGRAPH else kind, level, quote = q, fold = f) else BlockSpan(rich.style, Kind.CODE, quote = q, cont = !first, fold = f))
                    first = false
                    s = text.lineEnd(s)
                }
            } else for ((s, b) in lines) {
                if (off) setSpan(text, s, b.with(kind = Kind.PARAGRAPH, level = 0, indent = 0))
                else setSpan(text, s, b.with(kind = kind, level = level, checked = false, number = 1, indent = if (kind.isList && b.kind.isList) b.indent else 0, cont = false))
            }
            // What followed in the same block stands on its own now.
            val next = text.lineEnd(lines.last().first)
            if (next < text.length) rich.spanAt(text, next)?.let { if (it.cont && !it.isCode) setSpan(text, next, it.with(cont = false)) }
            rich.decorate(text, lines.first().first, lines.last().first)
        }
        post { onCaret?.invoke() }
    }

    fun toggleQuote() {
        val lines = ArrayList<Pair<Int, BlockSpan>>()
        eachLine { s, b -> if ((!b.kind.isObject && b.kind != Kind.SUMMARY) || b.kind == Kind.IMAGE) lines += s to b }
        val off = lines.all { it.second.quote > 0 }
        change(lines.firstOrNull()?.first ?: return) {
            for ((s, b) in lines) setSpan(text, s, b.with(quote = if (off) 0 else max(1, b.quote)))
            rich.decorate(text, lines.first().first, lines.last().first)
        }
    }

    fun indent(by: Int) {
        val lines = ArrayList<Pair<Int, BlockSpan>>()
        eachLine { s, b -> if (b.kind.isList) lines += s to b }
        if (lines.isEmpty()) return
        change(lines[0].first) {
            for ((s, b) in lines) {
                // An item can be at most one level deeper than the one above it.
                val above = if (s > 0) rich.spanAt(text, s - 1) else null
                val most = if (above != null && above.kind.isList && above.fold == b.fold) above.indent + 1 else 0
                setSpan(text, s, b.with(indent = (b.indent + by).coerceIn(0, max(0, most)), number = 1))
            }
        }
    }

    /** Adds blocks after the caret's block, replacing it when it is empty. */
    fun insert(blocks: List<Block>) {
        onChanging?.invoke(false, true)
        internally {
            val t = text
            var i = min(selectionEnd, t.length - 1).coerceAtLeast(0)
            // Folds are not put into each other.
            val apart = blocks.any { it.kind == Kind.SUMMARY }
            if (apart) rich.foldAt(t, i)?.let { i = it.last }
            val s = rich.blockStart(t, i)
            val e = rich.blockEnd(t, i)
            val b = rich.spanAt(t, s)
            val empty = b != null && b.kind == Kind.PARAGRAPH && t.substring(s, e).isBlank() && !(apart && b.fold)
            val quote = b?.quote ?: 0
            val fold = !apart && b?.fold == true
            val made = rich.build(blocks.map { if (quote > 0 && it.kind == Kind.IMAGE) it.copy(quote = quote) else it }.map { if (fold) it.copy(fold = true) else it }, true)
            val from = if (empty) s else e
            if (empty) b?.let { t.removeSpan(it) }
            t.replace(from, e, made)
            var caret = from + made.length
            if ((blocks.last().kind.isObject || apart) && (caret >= t.length || rich.spanAt(t, caret).let { it?.kind != Kind.PARAGRAPH || it.fold != fold })) {
                t.insert(caret, "\n")
                t.setSpan(BlockSpan(rich.style, Kind.PARAGRAPH, quote = if (apart) 0 else quote, fold = fold), caret, caret + 1, SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (!blocks.last().kind.isObject && !apart) caret--
            rich.fix(t, from, min(caret + 1, t.length)) { follow(it, false) }
            rich.settle(t)
            rich.renumber(t)
            setSelection(caret.coerceAtMost(t.length))
        }
        onEdited?.invoke()
        onCaret?.invoke()
    }

    /** Replaces the object at [offset]; an empty list removes it. */
    fun replaceObject(offset: Int, blocks: List<Block>) {
        onChanging?.invoke(false, true)
        internally {
            val t = text
            val s = t.lineStart(offset)
            val e = t.lineEnd(offset)
            val b = rich.spanAt(t, s)
            val made = rich.build(blocks.map { if (b?.fold == true) it.copy(fold = true) else it })
            b?.let { t.removeSpan(it) }
            t.replace(s, e, made)
            rich.fix(t, s, min(s + made.length, t.length)) { follow(it, false) }
            rich.settle(t)
        }
        onEdited?.invoke()
    }

    // ---- touch ----

    /** Line start of the picture, table… or check box under the finger. */
    private fun target(x: Float, y: Float): Int {
        val l = layout ?: return -1
        val ty = (y - extendedPaddingTop).toInt()
        if (ty < 0 || ty > l.height) return -1
        val line = l.getLineForVertical(ty)
        val s = text.lineStart(l.getLineStart(line))
        val b = rich.spanAt(text, s) ?: return -1
        val tx = x - compoundPaddingLeft
        if (b.kind == Kind.TASK) return if (tx < b.margin && tx > b.margin - rich.style.dp(40f)) s else -1
        // While only reading, all of the line opens the fold.
        if (b.kind == Kind.SUMMARY) return if (ty > l.getLineTop(line) + b.marginTop && (tx < b.margin || !isFocusable)) s else -1
        if (!b.kind.isObject || b.kind == Kind.RULE) return -1
        return if (ty > l.getLineTop(line) + b.marginTop && tx <= l.getLineRight(line)) s else -1
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                down = target(e.x, e.y)
                downX = e.x
                downY = e.y
                if (down >= 0) return true
            }
            MotionEvent.ACTION_UP -> if (down >= 0) {
                val slop = ViewConfiguration.get(context).scaledTouchSlop
                if (abs(e.x - downX) < slop && abs(e.y - downY) < slop) tap(down)
                down = -1
                return true
            }
            MotionEvent.ACTION_CANCEL -> if (down >= 0) {
                down = -1
                return true
            }
        }
        return if (down >= 0) true else super.onTouchEvent(e)
    }

    private fun tap(s: Int) {
        val b = rich.spanAt(text, s) ?: return
        if (b.kind == Kind.SUMMARY) {
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            toggleFold(s)
        } else if (b.kind == Kind.TASK) {
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            change(s) { setSpan(text, s, b.with(checked = !b.checked)) }
        } else {
            val read = rich.read(text)
            val i = read.starts.indexOfFirst { it == s }
            if (i >= 0) onObject?.invoke(read.blocks[i], s)
        }
    }

    // ---- clipboard ----

    override fun onTextContextMenuItem(id: Int): Boolean {
        val cm = context.getSystemService(ClipboardManager::class.java)
        when (id) {
            android.R.id.paste, android.R.id.pasteAsPlainText -> {
                val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() ?: return true
                val b = block()
                if (b?.kind == Kind.SUMMARY) {
                    text.replace(min(selectionStart, selectionEnd), max(selectionStart, selectionEnd), t.trim().replace(Regex("\\s*\\n\\s*"), " "))
                    return true
                }
                if (b?.isCode == true || id == android.R.id.pasteAsPlainText || (!t.contains('\n') && !SYNTAX.containsMatchIn(t))) {
                    text.replace(min(selectionStart, selectionEnd), max(selectionStart, selectionEnd), t)
                } else onPaste?.invoke(t)
                return true
            }
            android.R.id.copy, android.R.id.cut -> {
                val s = min(selectionStart, selectionEnd)
                val e = max(selectionStart, selectionEnd)
                if (s == e) return true
                cm.setPrimaryClip(ClipData.newPlainText("", clip(s, e)))
                if (id == android.R.id.cut) text.delete(s, e) else setSelection(e)
                return true
            }
        }
        return super.onTextContextMenuItem(id)
    }

    /** Whole blocks are copied as markdown, a phrase as plain text. */
    private fun clip(s: Int, e: Int): String {
        val plain = text.substring(s, e)
        if (!plain.trimEnd('\n').contains('\n') && !plain.contains(OBJ)) return plain.trimEnd('\n')
        val r = rich.read(text)
        val picked = r.blocks.filterIndexed { i, b -> r.starts[i] < e && r.starts[i] + b.text.length > s }.map { it.copy(origin = null) }.toMutableList()
        if (picked.isEmpty()) return plain
        fun crop(b: Block, a: Int, z: Int) = b.copy(
            text = b.text.substring(a, z),
            marks = b.marks.map { it.copy(start = (it.start - a).coerceIn(0, z - a), end = (it.end - a).coerceIn(0, z - a)) }.filter { it.end > it.start },
        )
        val i = r.starts.indexOfFirst { it + r.blocks[r.starts.indexOf(it)].text.length > s }
        val last = picked.size - 1
        if (!picked[last].kind.isObject) picked[last] = crop(picked[last], 0, (e - r.starts[i + last]).coerceIn(0, picked[last].text.length))
        if (!picked[0].kind.isObject) picked[0] = crop(picked[0], (s - r.starts[i]).coerceIn(0, picked[0].text.length), picked[0].text.length)
        return MarkdownWriter.write("", picked, "").md.trimEnd('\n')
    }

    companion object {
        private val SYNTAX = Regex("^(#{1,6} |[-*+] |\\d+\\. |> )|\\*\\*|]\\(|`|~~")
    }
}
