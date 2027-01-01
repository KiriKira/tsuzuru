package moe.kirikira.tsuzuru.edit

import android.text.Editable
import android.text.SpanWatcher
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.text.style.CharacterStyle
import android.text.style.ParagraphStyle

/**
 * Text whose layout does not start over for every style behind the caret.
 *
 * After each keystroke the platform reports every later span as changed, because its offsets moved,
 * and the layout answers each report by laying out that line twice. A span that only moved along
 * needs nothing, so those reports stop here. EmojiCompat wraps the same watchers for the same reason.
 */
class Page : SpannableStringBuilder() {
    private class Quiet(val raw: Any) : TextWatcher, SpanWatcher {
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = (raw as TextWatcher).beforeTextChanged(s, start, count, after)
        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = (raw as TextWatcher).onTextChanged(s, start, before, count)
        override fun afterTextChanged(s: Editable) = (raw as TextWatcher).afterTextChanged(s)
        override fun onSpanAdded(t: Spannable, what: Any, start: Int, end: Int) = (raw as SpanWatcher).onSpanAdded(t, what, start, end)
        override fun onSpanRemoved(t: Spannable, what: Any, start: Int, end: Int) = (raw as SpanWatcher).onSpanRemoved(t, what, start, end)
        override fun onSpanChanged(t: Spannable, what: Any, os: Int, oe: Int, ns: Int, ne: Int) {
            val moved = ns != os && ns - os == ne - oe
            if (moved && (what is CharacterStyle || what is ParagraphStyle)) return
            (raw as SpanWatcher).onSpanChanged(t, what, os, oe, ns, ne)
        }
    }

    private val quiet = ArrayList<Quiet>(4)

    private fun held(what: Any?): Any? {
        if (what is SpanWatcher) for (q in quiet) if (q.raw === what) return q
        return what
    }

    override fun setSpan(what: Any, start: Int, end: Int, flags: Int) {
        var w = held(what)
        if (w === what && isWatcher(what.javaClass)) w = Quiet(what).also { quiet += it }
        super.setSpan(w, start, end, flags)
    }

    override fun removeSpan(what: Any) {
        val w = held(what)
        super.removeSpan(w)
        if (w is Quiet) quiet -= w
    }

    override fun getSpanStart(what: Any) = super.getSpanStart(held(what))
    override fun getSpanEnd(what: Any) = super.getSpanEnd(held(what))
    override fun getSpanFlags(what: Any) = super.getSpanFlags(held(what))

    /** The layout and the text view look for their own watchers, to take them off again. */
    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> getSpans(start: Int, end: Int, kind: Class<T>?): Array<T> {
        if (kind == null || !isWatcher(kind)) return super.getSpans(start, end, kind)
        val found = super.getSpans(start, end, Quiet::class.java).filter { kind.isInstance(it.raw) }
        val out = java.lang.reflect.Array.newInstance(kind, found.size) as Array<T>
        for (i in found.indices) out[i] = found[i].raw as T
        return out
    }

    private fun isWatcher(c: Class<*>) = c.name == "android.text.DynamicLayout\$ChangeWatcher" || c.name == "android.widget.TextView\$ChangeWatcher"

    companion object {
        fun of(s: CharSequence) = s as? Page ?: Page().apply { append(s) }
    }
}
