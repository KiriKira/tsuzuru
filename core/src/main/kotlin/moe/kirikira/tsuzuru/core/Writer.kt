package moe.kirikira.tsuzuru.core

/** A block's place in the markdown source. */
class Placed(val start: Int, val end: Int)

class Written(val md: String, val places: List<Placed>)

object MarkdownWriter {
    fun write(front: String, blocks: List<Block>, tail: String = "\n", lead: String = ""): Written {
        val prints = canonical(blocks)
        val sb = StringBuilder(front)
        val places = ArrayList<Placed>(blocks.size)
        val fold = folds(blocks)
        for (i in blocks.indices) {
            val b = blocks[i]
            val o = b.origin
            val same = o != null && o.print == prints[i] && o.kind == b.kind
            val prev = blocks.getOrNull(i - 1)
            val po = prev?.origin
            val prevSame = o?.fold == fold[i] && if (i == 0) o.index == 0 else po != null && po.print == prints[i - 1] && po.index == o.index - 1 && po.fold == fold[i - 1]
            sb.append(if (same && prevSame) o.gap else if (i == 0) lead else if (ends(blocks, fold, i - 1)) "\n\n$CLOSE\n\n" else gap(prev!!, b))
            val s = sb.length
            sb.append(if (same) o.src else prints[i])
            places += Placed(s, sb.length)
        }
        if (blocks.isEmpty()) {
            if (tail.isNotBlank() && !tail.contains(CLOSE)) sb.append(tail)
        } else {
            // The end of the last fold is part of the tail.
            val own = tail.lastIndexOf(CLOSE)
            val rest = if (own < 0) tail else tail.substring(own + CLOSE.length)
            if (fold.last()) sb.append(if (own < 0) "\n\n$CLOSE" else tail.substring(0, own) + CLOSE)
            sb.append(if (rest.isBlank() && rest.isNotEmpty()) rest else "\n")
        }
        return Written(sb.toString(), places)
    }

    private const val CLOSE = "</details>"

    /** Which blocks really are in a fold: one without a summary before it is not. */
    fun folds(blocks: List<Block>): BooleanArray {
        var open = false
        return BooleanArray(blocks.size) { i ->
            open = blocks[i].kind == Kind.SUMMARY || (open && blocks[i].fold)
            open
        }
    }

    private fun ends(blocks: List<Block>, fold: BooleanArray, i: Int) = fold[i] && (i + 1 == blocks.size || !fold[i + 1] || blocks[i + 1].kind == Kind.SUMMARY)

    private fun gap(a: Block, b: Block): String {
        if (b.kind == Kind.IMAGE && a.kind == Kind.IMAGE && b.album) return "\n"
        val tight = a.quote == b.quote && a.fold == b.fold && (
            (a.kind.isList && b.kind.isList && (a.kind == b.kind || a.indent != b.indent)))
        if (tight) return "\n"
        val q = minOf(a.quote, b.quote)
        return if (q > 0) "\n" + ">".repeat(q) + "\n" else "\n\n"
    }

    /** Canonical source of every block, in the context of its neighbours (list nesting depends on it). */
    fun canonical(blocks: List<Block>): List<String> {
        val widths = ArrayList<Int>()
        var quote = -1
        var fold = false
        return blocks.map { b ->
            if (b.quote != quote || b.fold != fold) {
                widths.clear()
                quote = b.quote
                fold = b.fold
            }
            val depth = minOf(b.indent, widths.size)
            while (widths.size > depth) widths.removeAt(widths.size - 1)
            val pad = " ".repeat(widths.sum())
            val marker = when (b.kind) {
                Kind.BULLET -> "- "
                Kind.ORDERED -> "${b.number}. "
                Kind.TASK -> if (b.checked) "- [x] " else "- [ ] "
                else -> ""
            }
            if (b.kind.isList) widths += if (b.kind == Kind.ORDERED) marker.length else 2
            val hang = if (b.kind.isList) pad + " ".repeat(widths.last()) else pad
            val lines = b.content.split('\n')
            val q = "> ".repeat(b.quote)
            lines.withIndex().joinToString("\n") { (i, l) ->
                (q + (if (i == 0) pad + marker else hang) + l).let { if (l.isEmpty() && i > 0) it.trimEnd() else it }
            }.let { if (b.kind.isList && b.text.isEmpty()) it.trimEnd() else it }
        }
    }

    internal fun content(b: Block): String = when (b.kind) {
        Kind.HEADING -> "#".repeat(b.level.coerceIn(1, 6)) + " " + inline(b.text.replace('\n', ' '), b.marks, false).replace('\n', ' ')
        Kind.CODE -> {
            var fence = "```"
            while (b.text.contains(fence)) fence += "`"
            "$fence${b.data}\n${b.text}${if (b.text.isEmpty()) "" else "\n"}$fence"
        }
        Kind.SUMMARY -> "<details${if (b.data.isEmpty()) "" else " " + b.data}>\n<summary>${b.text.replace('\n', ' ').replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")}</summary>"
        Kind.RULE -> "---"
        Kind.IMAGE -> image(b.image!!)
        Kind.TABLE, Kind.MATH, Kind.RAW -> b.data.trim('\n')
        else -> inline(b.text, b.marks, !b.kind.isList)
    }

    fun image(m: Mark.Image): String {
        val alt = m.alt.replace(OBJ.toString(), "").replace("\n", " ").replace("]", "\\]").replace("[", "\\[")
        return "![$alt](${dest(m.url)}${title(m.title)})"
    }

    private fun title(t: String?) = if (t.isNullOrEmpty()) "" else " \"" + t.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun dest(url: String): String {
        var d = 0
        val bad = url.any { c ->
            if (c == '(') d++ else if (c == ')') d--
            c.isWhitespace() || c == '<' || c == '>' || d < 0
        } || d != 0
        return if (bad) "<" + url.replace("<", "%3C").replace(">", "%3E").replace("\n", "") + ">" else url
    }

    // ---- inline ----

    /** Outermost first. */
    private fun order(m: Mark) = when (m) {
        is Mark.Link -> 0
        Mark.Bold -> 1
        Mark.Italic -> 2
        Mark.Strike -> 3
        Mark.Sub -> 4
        else -> 5
    }

    private class Tok(val text: String, val delim: Mark?, val open: Boolean, val id: Int)

    fun inline(text: String, marks: List<MarkRange>, blockStart: Boolean): String {
        if (text.isEmpty()) return ""
        val html = HashSet<Int>()
        repeat(4) {
            val toks = tokens(text, marks, html, blockStart)
            val bad = flankingFailures(toks)
            if (bad.isEmpty()) return toks.joinToString("") { t -> t.text }
            html += bad
        }
        return tokens(text, marks, html, blockStart).joinToString("") { it.text }
    }

    private fun tokens(text: String, marks: List<MarkRange>, html: Set<Int>, blockStart: Boolean): List<Tok> {
        // Delimiters may not touch whitespace on the inside.
        val wraps = marks.filter { order(it.mark) < 5 }.mapNotNull { r ->
            var s = r.start.coerceIn(0, text.length)
            var e = r.end.coerceIn(0, text.length)
            while (s < e && text[s].isWhitespace()) s++
            while (e > s && text[e - 1].isWhitespace()) e--
            if (e > s) MarkRange(s, e, r.mark) else null
        }
        val inner = marks.filter { order(it.mark) == 5 }
        val cuts = sortedSetOf(0, text.length)
        for (r in wraps + inner) {
            cuts += r.start.coerceIn(0, text.length)
            cuts += r.end.coerceIn(0, text.length)
        }
        text.forEachIndexed { i, c ->
            if (c == '\n') {
                cuts += i
                cuts += i + 1
            }
        }
        val points = cuts.toList()
        val out = ArrayList<Tok>()
        val open = ArrayList<Tok>()
        var id = 0
        val afterSoft = inner.filter { it.mark is Mark.SoftBreak }.map { it.end }.toSet()
        val tildes = text.count { it == '~' } > 1
        fun close() {
            val t = open.removeAt(open.size - 1)
            out += Tok(closer(t.delim!!, t.id in html), t.delim, false, t.id)
        }
        for (k in 0 until points.size - 1) {
            val s = points[k]
            val e = points[k + 1]
            val active = wraps.filter { it.start <= s && it.end >= e }.map { it.mark }.distinct().sortedBy(::order)
            var keep = 0
            while (keep < open.size && keep < active.size && open[keep].delim == active[keep]) keep++
            while (open.size > keep) close()
            val own = inner.firstOrNull { it.start <= s && it.end >= e }?.mark
            val seg = text.substring(s, e)
            val link = active.firstOrNull() as? Mark.Link
            if (link != null && own == null && link.title == null && active.size == 1 && keep == 0 &&
                wraps.any { it.mark == link && it.start == s && it.end == e } && seg == link.url && autoUrl.matches(seg)
            ) {
                out += Tok("<$seg>", null, false, -1)
                continue
            }
            for (i in keep until active.size) {
                val t = Tok(opener(active[i], id in html), active[i], true, id++)
                out += t
                open += t
            }
            out += Tok(
                when (own) {
                    Mark.Code -> code(seg)
                    Mark.Verbatim -> seg
                    Mark.SoftBreak -> if (seg == " ") "\n" else escape(seg, tildes, false, link != null)
                    is Mark.Image -> image(own)
                    is Mark.Math -> "$" + own.tex + "$"
                    else -> if (seg == "\n") "  \n" else escape(seg, tildes, if (s == 0) blockStart else text[s - 1] == '\n' || s in afterSoft, link != null)
                },
                null, false, -1,
            )
        }
        while (open.isNotEmpty()) close()
        return out
    }

    private val autoUrl = Regex("https?://[^\\s<>]+")

    private fun opener(m: Mark, html: Boolean) = when (m) {
        is Mark.Link -> "["
        Mark.Bold -> if (html) "<strong>" else "**"
        Mark.Italic -> if (html) "<em>" else "*"
        Mark.Strike -> if (html) "<del>" else "~~"
        Mark.Sub -> if (html) "<sub>" else "~"
        else -> ""
    }

    private fun closer(m: Mark, html: Boolean) = when (m) {
        is Mark.Link -> "](${dest(m.url)}${title(m.title)})"
        Mark.Bold -> if (html) "</strong>" else "**"
        Mark.Italic -> if (html) "</em>" else "*"
        Mark.Strike -> if (html) "</del>" else "~~"
        Mark.Sub -> if (html) "</sub>" else "~"
        else -> ""
    }

    /**
     * CommonMark does not close `**“你好”**世界`: the closing run follows punctuation and precedes a
     * letter. Those marks are written as HTML tags instead, which always work.
     */
    private fun flankingFailures(toks: List<Tok>): Set<Int> {
        val s = StringBuilder()
        val at = IntArray(toks.size)
        toks.forEachIndexed { i, t ->
            at[i] = s.length
            s.append(t.text)
        }
        val bad = HashSet<Int>()
        // Touching runs of the same character ("***") are ambiguous unless one of them is HTML.
        toks.forEachIndexed { i, t ->
            if (t.delim == null || t.delim is Mark.Link || t.text.startsWith("<")) return@forEachIndexed
            val c = t.text[0]
            var a = at[i]
            var b = at[i] + t.text.length
            while (a > 0 && s[a - 1] == c && !escaped(s, a - 1)) a--
            while (b < s.length && s[b] == c) b++
            val before = if (a == 0) '\n' else s[a - 1]
            val after = if (b == s.length) '\n' else s[b]
            val left = !after.isWhitespace() && (!punct(after) || before.isWhitespace() || punct(before))
            val right = !before.isWhitespace() && (!punct(before) || after.isWhitespace() || punct(after))
            if (if (t.open) !left || (right && b - a != t.text.length) else !right || (left && b - a != t.text.length)) bad += t.id
            if (c == '~' && b - a != t.text.length) bad += t.id
        }
        return bad
    }

    private fun escaped(s: CharSequence, i: Int): Boolean {
        var n = 0
        var k = i - 1
        while (k >= 0 && s[k] == '\\') {
            n++
            k--
        }
        return n % 2 == 1
    }

    private fun punct(c: Char): Boolean = when (Character.getType(c).toByte()) {
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
        Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
        Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
        Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> true
        else -> false
    }

    private fun code(s: String): String {
        var fence = "`"
        while (s.contains(fence)) fence += "`"
        val pad = if (s.startsWith("`") || s.endsWith("`") || (s.startsWith(" ") && s.endsWith(" ") && s.isNotBlank())) " " else ""
        return fence + pad + s + pad + fence
    }

    private val entity = Regex("&(?:#\\d{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{1,31});")
    private val lineLead = Regex("^( *)(#{1,6}(?=\\s|$)|[-+](?=\\s|$)|>|={1,}(?=\\s*$)|-{2,}(?=[-\\s]*$)|:?-+:?(?=\\s*\\|)|(\\d{1,9})([.)])(?=\\s|$))")

    private fun escape(s: String, tildes: Boolean, lineStart: Boolean, inLink: Boolean): String {
        val sb = StringBuilder(s.length + 8)
        val math = MarkdownParser.inlineMath.findAll(s).map { it.range.first }.toSet()
        val ent = if (s.contains('&')) entity.findAll(s).map { it.range.first }.toSet() else emptySet()
        for (i in s.indices) {
            val c = s[i]
            val n = s.getOrNull(i + 1)
            val p = s.getOrNull(i - 1)
            val esc = when (c) {
                '\\' -> n == null || n in "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"
                '`' -> true
                '*' -> !(p?.isWhitespace() != false && n?.isWhitespace() == true)
                '_' -> !(p?.isLetterOrDigit() == true && n?.isLetterOrDigit() == true)
                '[' -> inLink || (n != '^' && s.indexOf(']', i) >= 0)
                ']' -> inLink
                '<' -> n == null || n.isLetter() || n in "/!?"
                '~' -> tildes
                '$' -> i in math
                '&' -> i in ent
                else -> false
            }
            if (c == OBJ) continue
            if (esc) sb.append('\\')
            sb.append(c)
        }
        if (!lineStart) return sb.toString()
        val m = lineLead.find(sb) ?: return sb.toString()
        val num = m.groupValues[3]
        val at = m.groupValues[1].length + num.length
        return sb.insert(at, '\\').toString()
    }
}
