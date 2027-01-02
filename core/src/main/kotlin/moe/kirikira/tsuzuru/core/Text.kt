package moe.kirikira.tsuzuru.core

/** A single replaced region: `old[start, start+removed.length)` becomes [inserted]. */
class Edit(val start: Int, val removed: String, val inserted: String) {
    fun apply(s: String) = s.replaceRange(start, start + removed.length, inserted)
    fun undo(s: String) = s.replaceRange(start, start + inserted.length, removed)

    companion object {
        fun between(a: String, b: String): Edit? {
            if (a == b) return null
            val max = minOf(a.length, b.length)
            var p = 0
            while (p < max && a[p] == b[p]) p++
            // Never cut a surrogate pair in half.
            if (p > 0 && a[p - 1].isHighSurrogate()) p--
            var q = 0
            while (q < max - p && a[a.length - 1 - q] == b[b.length - 1 - q]) q++
            if (q > 0 && a[a.length - q].isLowSurrogate()) q--
            return Edit(p, a.substring(p, a.length - q), b.substring(p, b.length - q))
        }
    }
}

object Words {
    private fun cjk(c: Int) = c in 0x3040..0x30FF || c in 0x3400..0x4DBF || c in 0x4E00..0x9FFF ||
        c in 0xAC00..0xD7AF || c in 0xF900..0xFAFF || c in 0x20000..0x3FFFF

    /** Han, kana and hangul count one each; runs of other letters and digits count as one word. */
    fun count(s: CharSequence): Int {
        var n = 0
        var inWord = false
        var i = 0
        while (i < s.length) {
            val c = Character.codePointAt(s, i)
            i += Character.charCount(c)
            if (cjk(c)) {
                n++
                inWord = false
            } else if (Character.isLetterOrDigit(c)) {
                if (!inWord) n++
                inWord = true
            } else if (c != '\''.code && c != '-'.code && c != '_'.code) inWord = false
        }
        return n
    }

    fun count(doc: RichDoc) = doc.blocks.sumOf { if (it.kind.isObject) 0 else count(it.text) }

    fun excerpt(doc: RichDoc, max: Int = 90): String {
        val sb = StringBuilder()
        for (b in doc.blocks) {
            if (b.kind.isObject || b.kind == Kind.CODE || b.kind == Kind.HEADING) continue
            val t = b.text.replace(OBJ.toString(), "").replace('\n', ' ').trim()
            if (t.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(t)
            if (sb.length >= max) break
        }
        return if (sb.length > max) sb.substring(0, max).trimEnd() + "…" else sb.toString()
    }
}

/** One-tap typesetting: only whitespace is touched, never words or punctuation. */
object Typeset {
    private val han = "\\u3040-\\u30ff\\u3400-\\u9fff\\uf900-\\ufaff"
    private val a = Regex("([$han])([A-Za-z0-9])")
    private val b = Regex("([A-Za-z0-9%])([$han])")

    fun spacing(s: String) = s.replace(a, "$1 $2").replace(b, "$1 $2")

    fun apply(doc: RichDoc): List<Block> = doc.blocks.map { block ->
        if (block.kind.isObject || block.kind == Kind.CODE) return@map block
        insertSpaces(block)
    }

    private fun insertSpaces(b: Block): Block {
        val t = b.text
        val at = ArrayList<Int>()
        fun protectedAt(i: Int) = b.marks.any {
            (it.mark is Mark.Code || it.mark is Mark.Verbatim) && it.start < i && it.end > i
        }
        for (i in 1 until t.length) {
            val pair = t.substring(i - 1, i + 1)
            if ((a.matches(pair) || this.b.matches(pair)) && !protectedAt(i)) at += i
        }
        if (at.isEmpty()) return b
        val sb = StringBuilder(t)
        for (i in at.asReversed()) sb.insert(i, ' ')
        fun start(p: Int) = p + at.count { it <= p }
        fun end(p: Int) = p + at.count { it < p }
        return b.copy(text = sb.toString(), marks = b.marks.map { it.copy(start = start(it.start), end = end(it.end)) })
    }
}

/** Carries a caret between a block's visible text and its markdown source. */
object CaretMap {
    private inline fun walk(src: String, text: String, stop: (i: Int, j: Int) -> Boolean): Pair<Int, Int> {
        var i = 0
        var j = 0
        while (i < src.length) {
            if (stop(i, j)) return i to j
            if (j >= text.length) {
                i++
                continue
            }
            val t = text[j]
            val s = src[i]
            if (t == OBJ) {
                // An object is `![…](…)` or `$…$` in the source.
                val end = if (s == '!') src.indexOf(')', i) else if (s == '$') src.indexOf('$', i + 1) else -1
                if (end >= 0) {
                    i = end + 1
                    j++
                } else i++
            } else if (s == t || (s == '\n' && t == ' ')) {
                i++
                j++
            } else i++
        }
        return src.length to j
    }

    private fun body(block: Block, src: String): Int = when (block.kind) {
        Kind.CODE -> src.indexOf('\n') + 1
        Kind.HEADING -> src.indexOfFirst { it != '#' && it != ' ' && it != '>' }.coerceAtLeast(0)
        Kind.SUMMARY -> src.indexOf("<summary>", ignoreCase = true).let { if (it < 0) 0 else it + 9 }
        Kind.BULLET, Kind.ORDERED, Kind.TASK ->
            Regex("^[\\s>]*(?:[-*+]|\\d+[.)])\\s*(?:\\[[ xX]]\\s*)?").find(src)?.range?.let { it.last + 1 } ?: 0
        else -> 0
    }

    fun toSource(block: Block, src: String, offset: Int): Int {
        if (block.kind.isObject) return if (offset > 0) src.length else 0
        val b = body(block, src)
        val rest = src.substring(b)
        if (offset <= 0) return b
        return b + walk(rest, block.text) { _, j -> j >= offset }.first
    }

    fun toText(block: Block, src: String, offset: Int): Int {
        if (block.kind.isObject) return if (offset > 0) 1 else 0
        val b = body(block, src)
        return walk(src.substring(b), block.text) { i, _ -> i >= offset - b }.second.coerceAtMost(block.text.length)
    }
}
