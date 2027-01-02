package moe.kirikira.tsuzuru.edit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.text.LineBreaker
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.Layout
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.SurroundingText
import android.widget.EditText
import moe.kirikira.tsuzuru.data.Prefs
import moe.kirikira.tsuzuru.ui.Palette
import kotlin.math.max
import kotlin.math.min

/**
 * What both editors share. It stays a real EditText, so input methods, handles, the magnifier,
 * stylus writing and accessibility all behave, but the caret and the selection are drawn here.
 */
abstract class BaseEdit(context: Context, var palette: Palette) : EditText(context) {
    protected var ready = false

    /** True while the program, not the writer, changes the text. */
    protected var internal = false
    private var dragging = false

    var onEdited: (() -> Unit)? = null

    /** Before the writer changes anything: [wipe] if characters only go, [apart] if it is to be undone on its own. */
    var onChanging: ((wipe: Boolean, apart: Boolean) -> Unit)? = null
    var onCaret: (() -> Unit)? = null
    var onUndo: ((redo: Boolean) -> Unit)? = null

    /** A finger on the keyboard carries the caret along, so many dp further, and is still [down] or not. */
    var onDrift: ((dx: Float, dy: Float, down: Boolean) -> Unit)? = null

    /** Search results, drawn under the text. */
    var hits: List<IntRange> = emptyList()
    var hit = -1

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    /** Where an automatically added closing bracket is waiting. */
    private var owed = -1

    /** Nothing has been typed between the brackets yet. */
    private var hollow = false

    init {
        setEditableFactory(object : Editable.Factory() {
            override fun newEditable(source: CharSequence) = Page.of(source)
        })
        background = null
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        includeFontPadding = false
        isFallbackLineSpacing = false
        isVerticalScrollBarEnabled = false
        highlightColor = 0
        setTextCursorDrawable(ColorDrawable(0))
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        addTextChangedListener(object : TextWatcher {
            private var at = 0
            private var n = 0
            private var was = 0
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
                if (!ready || internal) return
                onChanging?.invoke(count > 0 && after == 0 && !spelling && batches == 0, count > 0 && selectionStart != selectionEnd)
                before(text, start, count, after)
            }

            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                at = start
                was = before
                n = count
            }

            override fun afterTextChanged(s: Editable) {
                if (!ready || internal) return
                internally { after(s, at, was, n) }
                hits = emptyList()
                onEdited?.invoke()
            }
        })
    }

    /** No spelling marks in the article; the keyboard still makes its suggestions. */
    override fun isSuggestionsEnabled() = false

    protected inline fun <T> internally(f: () -> T): T {
        val was = internal
        internal = true
        try {
            return f()
        } finally {
            internal = was
        }
    }

    protected open fun before(s: Editable, start: Int, count: Int, after: Int) = Unit
    protected abstract fun after(s: Editable, start: Int, before: Int, count: Int)

    /** Returns true when the key was handled without deleting a character. */
    protected abstract fun backspace(): Boolean

    val composing: Boolean get() = BaseInputConnection.getComposingSpanStart(text).let { it >= 0 && it != BaseInputConnection.getComposingSpanEnd(text) }

    /** The keyboard is changing what is being spelled, such as pinyin. That is no deleting, even if nothing is left. */
    private var spelling = false
    private var batches = 0

    override fun onCreateInputConnection(info: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(info) ?: return null
        batches = 0
        // Undoing may change only how the text looks, which a keyboard cannot see. This tells it that the menu entry is enough.
        info.extras = (info.extras ?: Bundle()).apply {
            putBoolean("dev.typemore.ime.UNDO", true)
            putBoolean(DRIFT, true)
        }
        return object : InputConnectionWrapper(base, true) {
            private inline fun spell(f: () -> Boolean): Boolean {
                spelling = true
                try {
                    return f()
                } finally {
                    spelling = false
                }
            }

            override fun setComposingText(t: CharSequence?, at: Int) = spell { super.setComposingText(t, at) }
            override fun commitText(t: CharSequence?, at: Int) = if (composing) spell { super.commitText(t, at) } else super.commitText(t, at)
            override fun beginBatchEdit(): Boolean {
                batches++
                return super.beginBatchEdit()
            }

            override fun endBatchEdit(): Boolean {
                if (batches > 0) batches--
                return super.endBatchEdit()
            }

            override fun deleteSurroundingText(before: Int, after: Int): Boolean {
                if (before == 1 && after == 0 && !composing && selectionStart == selectionEnd && backspace()) return true
                return super.deleteSurroundingText(before, after)
            }

            override fun setSelection(start: Int, end: Int) = super.setSelection(start, end).also { keepInside() }

            // Keyboards look here whether there is anywhere left to go, and what there is to select.
            override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? = super.getTextAfterCursor(n, flags)?.let { visible(it, max(selectionStart, selectionEnd) + it.length) }
            override fun getExtractedText(r: ExtractedTextRequest?, flags: Int): ExtractedText? = super.getExtractedText(r, flags)?.apply { text = text?.let { visible(it, startOffset + it.length) } }

            @android.annotation.TargetApi(31)
            override fun getSurroundingText(before: Int, after: Int, flags: Int): SurroundingText? = super.getSurroundingText(before, after, flags)?.let {
                val t = visible(it.text, it.offset + it.text.length)
                if (t === it.text || it.offset < 0) it else SurroundingText(t, min(it.selectionStart, t.length), min(it.selectionEnd, t.length), it.offset)
            }

            private fun visible(t: CharSequence, end: Int) = if (closing > 0 && end > text.length - closing && t.isNotEmpty()) t.subSequence(0, t.length - 1) else t
        }
    }

    /** How many line breaks at the very end are not part of the article. The caret stays before them. */
    protected open val closing get() = 0

    private val inside = Runnable { keepInside() }

    private fun keepInside() {
        val last = text.length - closing
        if (closing > 0 && last >= 0 && selectionStart == selectionEnd && selectionEnd > last) setSelection(last)
    }

    override fun onPrivateIMECommand(action: String?, data: Bundle?): Boolean {
        if (action != DRIFT || data == null) return super.onPrivateIMECommand(action, data)
        onDrift?.invoke(data.getFloat("x"), data.getFloat("y"), data.getBoolean("down"))
        return true
    }

    /** Behind the last character of the article. */
    val end get() = max(0, text.length - closing)

    private fun Layout.lineNear(y: Float) = min(getLineForVertical((y - extendedPaddingTop).toInt()), getLineForOffset(end))

    /** The place between two characters that is nearest to a point of this view. */
    fun nearest(x: Float, y: Float): Int {
        val l = layout ?: return 0
        return l.getOffsetForHorizontal(l.lineNear(y), x - compoundPaddingLeft).coerceIn(0, end)
    }

    /** Where the text of the line at [y] begins and ends, as tall as a caret in it. */
    fun lineAt(y: Float): RectF? {
        val l = layout ?: return null
        val line = l.lineNear(y)
        val at = caretRect(l.getLineStart(line)) ?: return null
        return RectF(l.getLineLeft(line) + compoundPaddingLeft, at.top, l.getLineRight(line) + compoundPaddingLeft, at.bottom)
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (code == KeyEvent.KEYCODE_DEL && e.hasNoModifiers() && !composing && selectionStart == selectionEnd && backspace()) return true
        if (e.isCtrlPressed && code == KeyEvent.KEYCODE_Z) {
            onUndo?.invoke(e.isShiftPressed)
            return true
        }
        if (e.isCtrlPressed && code == KeyEvent.KEYCODE_Y) {
            onUndo?.invoke(true)
            return true
        }
        return super.onKeyDown(code, e).also { keepInside() }
    }

    override fun onTextContextMenuItem(id: Int): Boolean {
        if (id == android.R.id.undo || id == android.R.id.redo) {
            onUndo?.invoke(id == android.R.id.redo)
            return true
        }
        return super.onTextContextMenuItem(id)
    }

    override fun onSelectionChanged(s: Int, e: Int) {
        super.onSelectionChanged(s, e)
        if (!ready) return
        // A finger or a handle went there. Not right away: an edit that is going on passes through here as well.
        if (s == e && e > text.length - closing) {
            removeCallbacks(inside)
            post(inside)
        }
        onCaret?.invoke()
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, prev: Rect?) {
        super.onFocusChanged(focused, direction, prev)
        if (ready) onCaret?.invoke()
    }

    // The pane scrolls on its own terms, with an animation.
    override fun bringPointIntoView(offset: Int) = false
    override fun requestRectangleOnScreen(r: Rect?, immediate: Boolean) = false

    protected abstract fun sizeAt(offset: Int): Float

    /** The caret in this view's coordinates, as tall as the text around it rather than the line. */
    fun caretRect(offset: Int = selectionEnd): RectF? {
        val l = layout ?: return null
        val o = offset.coerceIn(0, text.length)
        val line = l.getLineForOffset(o)
        val size = sizeAt(o)
        val base = l.getLineBaseline(line) + extendedPaddingTop
        val x = l.getPrimaryHorizontal(o) + compoundPaddingLeft
        return RectF(x, base - size * 1.0f, x, base + size * .26f)
    }

    private fun ranges(c: Canvas, s: Int, e: Int, color: Int) {
        val l = layout ?: return
        fill.color = color
        val r = resources.displayMetrics.density * 3
        for (i in l.getLineForOffset(s)..l.getLineForOffset(e)) {
            val a = max(s, l.getLineStart(i))
            val b = min(e, l.getLineEnd(i))
            if (b <= a) continue
            val size = sizeAt(a)
            val base = l.getLineBaseline(i).toFloat()
            val end = if (b >= l.getLineVisibleEnd(i)) l.getLineRight(i) + (if (b > l.getLineVisibleEnd(i)) r * 2 else 0f) else l.getPrimaryHorizontal(b)
            rect.set(l.getPrimaryHorizontal(a), base - size * 1.08f, end, base + size * .36f)
            c.drawRoundRect(rect, r, r, fill)
        }
    }

    protected open fun drawBehind(c: Canvas, l: Layout, top: Int, bottom: Int) = Unit

    /** The stretch worth drawing. The pane moves it along, so a long article costs no more than a short one. */
    private var windowTop = 0
    private var windowBottom = Int.MAX_VALUE
    protected val windowSpan get() = if (windowBottom == Int.MAX_VALUE) height else windowBottom - windowTop

    fun window(top: Int, bottom: Int) {
        if (top == windowTop && bottom == windowBottom) return
        windowTop = top
        windowBottom = bottom
        invalidate()
    }

    /** Whether [top] to [bottom] is drawn already. */
    fun covers(top: Int, bottom: Int) = (top >= windowTop || windowTop <= 0) && (bottom <= windowBottom || windowBottom >= height)

    override fun onDraw(c: Canvas) = paint(c, 0f)

    /** Draws the text [by] pixels lower than it is, as far as the window goes. */
    protected fun paint(c: Canvas, by: Float) {
        val windowTop = windowTop - by.toInt()
        val windowBottom = if (windowBottom == Int.MAX_VALUE) windowBottom else windowBottom - by.toInt()
        c.translate(0f, by)
        c.clipRect(0, windowTop, width, windowBottom)
        val l = layout
        if (ready && l != null) {
            val n = c.save()
            c.translate(compoundPaddingLeft.toFloat(), extendedPaddingTop.toFloat())
            val t = extendedPaddingTop
            drawBehind(c, l, windowTop - t, if (windowBottom == Int.MAX_VALUE) windowBottom else windowBottom - t)
            for ((i, h) in hits.withIndex()) if (h.last < text.length) ranges(c, h.first, h.last + 1, if (i == hit) 0x80FFB300.toInt() else 0x40FFB300)
            val s = min(selectionStart, selectionEnd)
            val e = max(selectionStart, selectionEnd)
            if (s in 0 until e) ranges(c, s, e, palette.accentSoft)
            c.restoreToCount(n)
        }
        super.onDraw(c)
    }

    // ---- pairs ----

    protected fun isPair(open: Char, close: Char) = PAIRS[open] == close

    /** Closes a bracket just typed, or steps over one that is already there. */
    protected fun pair(s: Editable, start: Int, before: Int, count: Int, more: Map<Char, Char> = emptyMap()) {
        if (owed in 0 until start) owed = -1
        if (owed >= 0) owed += count - before
        val untouched = hollow
        hollow = false
        if (!Prefs.pairs || before != 0 || count != 1 || composing) return
        val c = s.getOrNull(start) ?: return
        val next = s.getOrNull(start + 1)
        if (next == c && owed == start + 1 && (c in PAIRS.values || more[c] == c)) {
            if (untouched && more[c] == c) {
                // ** opens as a pair of its own.
                s.insert(start + 1, c.toString())
                setSelection(start + 1)
                hollow = true
                return
            }
            s.delete(start + 1, start + 2)
            owed = if (s.getOrNull(start + 1) == c) start + 1 else -1
            return
        }
        val close = PAIRS[c] ?: more[c] ?: return
        if (next != null && !next.isWhitespace() && next !in CLOSERS) return
        if (close == c && s.getOrNull(start - 1)?.let { it.isLetterOrDigit() || it == c } == true) return
        s.insert(start + 1, close.toString())
        setSelection(start + 1)
        owed = start + 1
        hollow = true
    }

    protected fun unpair(): Boolean {
        val i = selectionStart
        if (!Prefs.pairs || i <= 0 || i >= text.length || !isPair(text[i - 1], text[i])) return false
        text.delete(i - 1, i + 1)
        return true
    }

    companion object {
        private const val DRIFT = "dev.typemore.ime.DRIFT"
        val PAIRS = mapOf('(' to ')', '[' to ']', '{' to '}', '（' to '）', '「' to '」', '『' to '』', '【' to '】', '《' to '》', '“' to '”', '‘' to '’')
        private const val CLOSERS = ")]}）」』】》”’，。、；：！？,.;:!?"
    }
}
