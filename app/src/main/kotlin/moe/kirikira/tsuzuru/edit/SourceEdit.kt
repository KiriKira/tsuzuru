package moe.kirikira.tsuzuru.edit

import android.content.Context
import android.text.Editable
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.util.TypedValue
import moe.kirikira.tsuzuru.core.Edit
import moe.kirikira.tsuzuru.core.SourceHighlighter
import moe.kirikira.tsuzuru.core.Token
import moe.kirikira.tsuzuru.core.Tone
import moe.kirikira.tsuzuru.ui.Fonts
import moe.kirikira.tsuzuru.ui.Palette
import moe.kirikira.tsuzuru.ui.RichStyle

/** Changes only colour and weight, never width, so highlighting does not lay text out again. */
private class SourceSpan(val color: Int, val tone: Tone) : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(p: TextPaint) {
        if (tone != Tone.STRONG && tone != Tone.EMPHASIS) p.color = color
        when (tone) {
            Tone.HEADING, Tone.STRONG -> p.isFakeBoldText = true
            Tone.STRIKE -> p.isStrikeThruText = true
            else -> Unit
        }
    }
}

/** Remembers the scanner state at the end of a line. */
private class LineState(val end: SourceHighlighter.State)

class SourceEdit(context: Context, style: RichStyle) : BaseEdit(context, style.palette) {
    init {
        ready = true
        apply(style)
    }

    fun apply(style: RichStyle) {
        palette = style.palette
        typeface = Fonts.mono
        setTextColor(palette.text)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, style.size * .96f)
        setLineSpacing(0f, 1.55f)
        internally { highlight(text, 0, text.length, true) }
    }

    override fun sizeAt(offset: Int) = textSize

    /** Makes the text [md], touching only what differs. */
    fun show(md: String) {
        val e = Edit.between(text.toString(), md) ?: return
        internally {
            if (text.isEmpty()) setText(md) else text.replace(e.start, e.start + e.removed.length, e.inserted)
            highlight(text, e.start, e.start + e.inserted.length, false)
        }
    }

    private fun highlight(t: Editable, from: Int, to: Int, all: Boolean) {
        var s = t.lineStart(from)
        var st = if (s == 0) SourceHighlighter.TEXT else t.getSpans(s - 1, s, LineState::class.java).lastOrNull()?.end ?: SourceHighlighter.TEXT
        val out = ArrayList<Token>()
        while (true) {
            val e = t.lineEnd(s)
            val old = t.getSpans(s, e, LineState::class.java).filter { t.getSpanStart(it) >= s }
            for (x in t.getSpans(s, e, SourceSpan::class.java)) t.removeSpan(x)
            for (x in old) t.removeSpan(x)
            out.clear()
            // The body never starts with front matter here, so the index is always past the first line.
            st = SourceHighlighter.line(t.substring(s, if (e > s && t[e - 1] == '\n') e - 1 else e), 1, st, out)
            for (k in out) if (k.end > k.start) t.setSpan(SourceSpan(palette.tone(k.tone), k.tone), s + k.start, s + k.end, SPAN_EXCLUSIVE_EXCLUSIVE)
            if (e > s) t.setSpan(LineState(st), e - 1, e, SPAN_EXCLUSIVE_EXCLUSIVE)
            s = e
            if (s >= t.length) break
            // Past the edit, stop as soon as the next line starts from the same state as before.
            if (!all && s > to && old.size == 1 && old[0].end == st) break
        }
    }

    private val listRe = Regex("^(\\s*(?:> ?)*)(?:([-*+])(\\s+\\[[ xX]])?|(\\d{1,9})([.)]))?(\\s+)?")

    override fun after(s: Editable, start: Int, before: Int, count: Int) {
        var end = start + count
        if (count == 1 && before == 0 && s[start] == '\n') end += continueList(s, start)
        else pair(s, start, before, count, MARKS)
        highlight(s, start, end.coerceAtMost(s.length), false)
    }

    /** Enter repeats the list or quote marker, or removes it from an empty item. */
    private fun continueList(s: Editable, at: Int): Int {
        val ls = s.lineStart(at)
        val line = s.substring(ls, at)
        val m = listRe.find(line) ?: return 0
        val (pre, bullet, task, num, dot) = m.destructured
        if (bullet.isEmpty() && num.isEmpty() && !pre.contains('>')) return 0
        if ((bullet.isNotEmpty() || num.isNotEmpty()) && m.groupValues[6].isEmpty()) return 0
        if (line.length == m.value.length) {
            s.delete(ls, at + 1)
            return 0
        }
        val next = pre + when {
            bullet.isNotEmpty() -> bullet + (if (task.isNotEmpty()) " [ ]" else "") + " "
            num.isNotEmpty() -> "${num.toLong() + 1}$dot "
            else -> ""
        }
        s.insert(at + 1, next)
        return next.length
    }

    override fun backspace(): Boolean {
        val i = selectionStart
        if (i in 1 until text.length && text[i - 1] == text[i] && text[i] in MARKS) {
            text.delete(i - 1, i + 1)
            return true
        }
        return unpair()
    }

    // ---- toolbar ----

    fun wrap(a: String, b: String = a) {
        val s = selectionStart.coerceAtMost(selectionEnd)
        val e = selectionStart.coerceAtLeast(selectionEnd)
        val t = text
        if (s >= a.length && t.substring(s - a.length, s) == a && t.startsWith(b, e)) {
            t.delete(e, e + b.length)
            t.delete(s - a.length, s)
            return
        }
        t.replace(s, e, a + t.substring(s, e) + b)
        setSelection(s + a.length, e + a.length)
    }

    fun insert(x: String, caret: Int = x.length) {
        val s = selectionStart.coerceAtMost(selectionEnd)
        text.replace(s, selectionStart.coerceAtLeast(selectionEnd), x)
        setSelection((s + caret).coerceAtMost(text.length))
    }

    /** Sets or clears a line prefix such as `## ` on every selected line. */
    fun prefix(p: String, family: Regex) {
        val a = selectionStart.coerceAtMost(selectionEnd)
        var s = text.lineStart(a)
        var end = text.lineEnd(selectionStart.coerceAtLeast(selectionEnd))
        var n = 1
        while (true) {
            val e = text.lineEnd(s).let { if (it > s && text[it - 1] == '\n') it - 1 else it }
            val old = family.find(text.substring(s, e))?.value.orEmpty()
            val want = if (p == "1. ") "${n++}. " else p
            val new = if (old == want) "" else want
            text.replace(s, s + old.length, new)
            end += new.length - old.length
            s = text.lineEnd(s)
            if (s >= end || s >= text.length) break
        }
    }

    /** Puts [md] in paragraphs of its own. */
    fun block(md: String, caret: Int = md.length) {
        val e = selectionEnd
        val before = text.substring(0, e)
        val pre = if (before.isEmpty() || before.endsWith("\n\n")) "" else if (before.endsWith("\n")) "\n" else "\n\n"
        val post = if (text.startsWith("\n\n", e)) "" else if (text.startsWith("\n", e)) "\n" else "\n\n"
        text.insert(e, pre + md + post)
        setSelection((e + pre.length + caret).coerceAtMost(text.length))
    }

    companion object {
        private val MARKS = mapOf('*' to '*', '`' to '`', '~' to '~', '"' to '"')
        val HEAD = Regex("^#{1,6} +")
        val LIST = Regex("^\\s*(?:[-*+] \\[[ xX]] |[-*+] |\\d+[.)] )")
        val QUOTE = Regex("^> ?")
    }
}
