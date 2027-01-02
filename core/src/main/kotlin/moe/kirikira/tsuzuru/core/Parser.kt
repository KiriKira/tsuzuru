package moe.kirikira.tsuzuru.core

import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.*
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser
import org.commonmark.parser.delimiter.DelimiterProcessor
import org.commonmark.parser.delimiter.DelimiterRun

class TildeNode(val double: Boolean) : CustomNode()

/** `~x~` is subscript and `~~x~~` is strikethrough. */
private object TildeProcessor : DelimiterProcessor {
    override fun getOpeningCharacter() = '~'
    override fun getClosingCharacter() = '~'
    override fun getMinLength() = 1
    override fun process(opening: DelimiterRun, closing: DelimiterRun): Int {
        val n = opening.length()
        if (n != closing.length() || n > 2) return 0
        val wrap = TildeNode(n == 2)
        val opener = opening.opener
        var node = opener.next
        while (node != null && node !== closing.closer) {
            val next = node.next
            wrap.appendChild(node)
            node = next
        }
        opener.insertAfter(wrap)
        return n
    }
}

object MarkdownParser {
    private val parser: Parser = Parser.builder()
        .extensions(listOf(TablesExtension.create(), AutolinkExtension.create()))
        .customDelimiterProcessor(TildeProcessor)
        .includeSourceSpans(IncludeSourceSpans.BLOCKS)
        .build()

    private val frontRe = Regex("\\A---[ \\t]*\\n(?:[\\s\\S]*?\\n)?---[ \\t]*(?:\\n|\\z)")

    fun frontMatterEnd(md: String): Int = frontRe.find(md)?.range?.let { it.last + 1 } ?: 0

    fun parse(source: String): RichDoc {
        val md = source.replace("\r\n", "\n").replace('\r', '\n')
        val fe = frontMatterEnd(md)
        val front = md.substring(0, fe)
        val body = md.substring(fe)
        if (body.isBlank()) return RichDoc(front, emptyList(), body)
        return BodyParser(body).run(front)
    }

    fun parseInline(text: String): Block = parse(text).blocks.firstOrNull() ?: Block(Kind.PARAGRAPH)

    private class Leaf(val first: Int, val last: Int, val block: Block)

    private class Unsupported : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    private class BodyParser(val body: String) {
        val starts = ArrayList<Int>().apply {
            add(0)
            for (i in body.indices) if (body[i] == '\n') add(i + 1)
        }

        fun lineStart(l: Int) = starts[l]
        fun lineEnd(l: Int) = if (l + 1 < starts.size) starts[l + 1] - 1 else body.length
        fun lines(a: Int, b: Int) = body.substring(lineStart(a), lineEnd(b))

        fun run(front: String): RichDoc {
            val root = parser.parse(body)
            val leaves = ArrayList<Leaf>()
            val nodes = ArrayList<Node>()
            children(root) { nodes += it }
            var i = 0
            while (i < nodes.size) {
                val close = closing(nodes, i)
                if (close < 0) {
                    top(nodes[i++], leaves)
                    continue
                }
                val m = detailsRe.matchEntire((nodes[i] as HtmlBlock).literal)!!
                val (a, b) = range(nodes[i])!!
                leaves += Leaf(a, b, Block(Kind.SUMMARY, unescape(m.groupValues[2].trim()), data = m.groupValues[1].trim(), fold = true))
                val inside = leaves.size
                for (k in i + 1 until close) top(nodes[k], leaves)
                for (k in inside until leaves.size) leaves[k] = Leaf(leaves[k].first, leaves[k].last, leaves[k].block.copy(fold = true))
                folds += b + 1 until range(nodes[close])!!.first
                closers += range(nodes[close])!!.let { it.first..it.second }
                i = close + 1
            }
            return assemble(front, withGaps(leaves))
        }

        /** Lines inside each `<details>`, and those that end one, which belong to no block. */
        private val folds = ArrayList<IntRange>()
        private val closers = ArrayList<IntRange>()

        /** Which node ends the `<details>` that starts at [i]; -1 if there is none that can be edited as a fold. */
        private fun closing(nodes: List<Node>, i: Int): Int {
            val n = nodes[i] as? HtmlBlock ?: return -1
            if (range(n) == null || !detailsRe.matches(n.literal)) return -1
            for (k in i + 1 until nodes.size) {
                val s = (nodes[k] as? HtmlBlock)?.literal ?: continue
                if (s.trim().equals("</details>", true)) return if (range(nodes[k]) == null) -1 else k
                // One inside another: the outer one stays as it is written.
                if (s.contains("<details", true) || s.contains("</details", true)) return -1
            }
            return -1
        }

        fun top(node: Node, out: MutableList<Leaf>) {
            val mark = out.size
            val floor = if (mark > 0) out[mark - 1].last else -1
            try {
                leaves(node, 0, 0, null, out)
                var prev = floor
                for (i in mark until out.size) {
                    if (out[i].first <= prev) throw Unsupported()
                    prev = out[i].last
                }
            } catch (_: Unsupported) {
                while (out.size > mark) out.removeAt(out.size - 1)
                val (a, b) = range(node) ?: return
                out += Leaf(a, b, Block(Kind.RAW, OBJ.toString(), data = lines(a, b)))
            }
        }

        fun range(n: Node): Pair<Int, Int>? {
            val s = n.sourceSpans
            if (s.isEmpty()) return null
            return s.first().lineIndex to s.last().lineIndex
        }

        /** Anything between leaves that is not blank (link definitions, say) becomes a RAW block. */
        fun withGaps(leaves: List<Leaf>): List<Leaf> {
            val out = ArrayList<Leaf>()
            var next = 0
            fun fill(until: Int) {
                var l = next
                while (l < until) {
                    if (closers.any { l in it }) {
                        l++
                        continue
                    }
                    if (lines(l, l).any { !it.isWhitespace() && it != '>' }) {
                        var e = l
                        while (e + 1 < until && closers.none { e + 1 in it } && lines(e + 1, e + 1).any { !it.isWhitespace() && it != '>' }) e++
                        out += Leaf(l, e, Block(Kind.RAW, OBJ.toString(), data = lines(l, e), fold = folds.any { l in it }))
                        l = e + 1
                    } else l++
                }
            }
            for (leaf in leaves) {
                fill(leaf.first)
                out += leaf
                next = leaf.last + 1
            }
            fill(starts.size)
            return out
        }

        fun assemble(front: String, leaves: List<Leaf>): RichDoc {
            val blocks = ArrayList<Block>(leaves.size)
            var pos = 0
            for ((i, leaf) in leaves.withIndex()) {
                val s = lineStart(leaf.first)
                val e = lineEnd(leaf.last)
                val gap = body.substring(pos, s)
                val album = leaf.block.kind == Kind.IMAGE && blocks.lastOrNull()?.kind == Kind.IMAGE && gap == "\n"
                val b = leaf.block.copy(album = album)
                blocks += b.copy(origin = Origin(body.substring(s, e), gap, i, "", b.kind, b.fold))
                pos = e
            }
            val prints = MarkdownWriter.canonical(blocks)
            for (i in blocks.indices) {
                val o = blocks[i].origin!!
                blocks[i] = blocks[i].copy(origin = Origin(o.src, o.gap, o.index, prints[i], o.kind, o.fold))
            }
            return RichDoc(front, blocks, body.substring(pos))
        }

        class Item(val kind: Kind, val number: Int, val checked: Boolean)

        fun leaves(node: Node, quote: Int, indent: Int, item: Item?, out: MutableList<Leaf>) {
            when (node) {
                is BlockQuote -> {
                    if (item != null || indent > 0) throw Unsupported()
                    children(node) { leaves(it, quote + 1, 0, null, out) }
                }
                is ListBlock -> {
                    if (item != null) throw Unsupported()
                    var num = (node as? OrderedList)?.markerStartNumber ?: 1
                    children(node) { li ->
                        val first = li.firstChild
                        val (a, _) = range(li) ?: throw Unsupported()
                        if (first == null) {
                            out += Leaf(a, a, Block(if (node is OrderedList) Kind.ORDERED else Kind.BULLET, quote = quote, indent = indent, number = num))
                        } else {
                            if (first !is Paragraph) throw Unsupported()
                            var kind = if (node is OrderedList) Kind.ORDERED else Kind.BULLET
                            var checked = false
                            var skip = 0
                            val t = first.firstChild as? Text
                            if (kind == Kind.BULLET && t != null) {
                                val m = taskRe.find(t.literal)
                                if (m != null) {
                                    kind = Kind.TASK
                                    checked = m.groupValues[1] != " "
                                    skip = m.value.length
                                }
                            }
                            if (skip > 0) t!!.literal = t.literal.substring(skip)
                            val (pa, pb) = range(first) ?: throw Unsupported()
                            out += Leaf(pa, pb, inline(first, Kind.PARAGRAPH).copy(kind = kind, checked = checked, quote = quote, indent = indent, number = num))
                            var c = first.next
                            while (c != null) {
                                leaves(c, quote, indent + 1, null, out)
                                c = c.next
                            }
                        }
                        num++
                    }
                }
                is Paragraph -> paragraph(node, quote, indent, out)
                is Heading -> {
                    val (a, b) = range(node) ?: throw Unsupported()
                    if (indent > 0) throw Unsupported()
                    val h = inline(node, Kind.HEADING)
                    if (h.text.contains('\n') || h.marks.any { it.mark is Mark.SoftBreak }) throw Unsupported()
                    out += Leaf(a, b, h.copy(kind = Kind.HEADING, level = node.level, quote = quote))
                }
                is ThematicBreak -> leaf(node, out) { Block(Kind.RULE, OBJ.toString(), quote = quote, indent = indent) }
                is FencedCodeBlock -> leaf(node, out) {
                    Block(Kind.CODE, node.literal.removeSuffix("\n"), quote = quote, indent = indent, data = node.info.orEmpty().trim())
                }
                is IndentedCodeBlock -> leaf(node, out) {
                    Block(Kind.CODE, node.literal.removeSuffix("\n"), quote = quote, indent = indent)
                }
                is TableBlock -> verbatim(node, Kind.TABLE, quote, indent, out)
                is HtmlBlock -> verbatim(node, Kind.RAW, quote, indent, out)
                // Link definitions have no visible form; withGaps() keeps their source.
                is LinkReferenceDefinition -> Unit
                else -> throw Unsupported()
            }
        }

        fun verbatim(node: Node, kind: Kind, quote: Int, indent: Int, out: MutableList<Leaf>) {
            if (quote > 0 || indent > 0) throw Unsupported()
            val (a, b) = range(node) ?: throw Unsupported()
            out += Leaf(a, b, Block(kind, OBJ.toString(), data = lines(a, b)))
        }

        inline fun leaf(node: Node, out: MutableList<Leaf>, make: () -> Block) {
            val (a, b) = range(node) ?: throw Unsupported()
            out += Leaf(a, b, make())
        }

        fun paragraph(node: Paragraph, quote: Int, indent: Int, out: MutableList<Leaf>) {
            val (a, b) = range(node) ?: throw Unsupported()
            if (quote == 0 && indent == 0) {
                val src = lines(a, b).trim()
                if (src.length > 4 && src.startsWith("$$") && src.endsWith("$$") && src.indexOf("$$", 2) == src.length - 2) {
                    out += Leaf(a, b, Block(Kind.MATH, OBJ.toString(), data = lines(a, b)))
                    return
                }
            }
            val block = inline(node, Kind.PARAGRAPH)
            // One picture per source line: each becomes a block of its own.
            val rows = block.text.split(' ', '\n')
            val pics = block.marks.filter { it.mark is Mark.Image }
            val others = block.marks.any { it.mark !is Mark.Image && it.mark !is Mark.SoftBreak }
            val breaks = block.marks.count { it.mark is Mark.SoftBreak } + block.text.count { it == '\n' }
            if (!others && pics.isNotEmpty() && rows.all { it == OBJ.toString() } && breaks == pics.size - 1 && b - a == breaks) {
                pics.forEachIndexed { i, p ->
                    out += Leaf(a + i, a + i, Block(Kind.IMAGE, OBJ.toString(), quote = quote, indent = indent, image = p.mark as Mark.Image))
                }
                return
            }
            out += Leaf(a, b, block.copy(quote = quote, indent = indent))
        }

        inline fun children(n: Node, f: (Node) -> Unit) {
            var c = n.firstChild
            while (c != null) {
                val next = c.next
                f(c)
                c = next
            }
        }

        fun inline(node: Node, kind: Kind): Block {
            val sb = StringBuilder()
            val marks = ArrayList<MarkRange>()
            walk(node, sb, marks)
            return Block(kind, sb.toString(), merge(marks))
        }

        fun walk(parent: Node, sb: StringBuilder, marks: MutableList<MarkRange>) {
            val open = ArrayList<Pair<Mark, Int>>()
            fun wrap(n: Node, m: Mark) {
                val s = sb.length
                walk(n, sb, marks)
                if (sb.length > s) marks += MarkRange(s, sb.length, m)
            }
            children(parent) { n ->
                when (n) {
                    is Text -> text(n.literal, sb, marks)
                    is StrongEmphasis -> wrap(n, Mark.Bold)
                    is Emphasis -> wrap(n, Mark.Italic)
                    is TildeNode -> wrap(n, if (n.double) Mark.Strike else Mark.Sub)
                    is Code -> {
                        val s = sb.length
                        sb.append(n.literal)
                        marks += MarkRange(s, sb.length, Mark.Code)
                    }
                    is Link -> {
                        // A link around a picture has no editable equivalent here.
                        if (n.firstChild is Image) throw Unsupported()
                        wrap(n, Mark.Link(n.destination, n.title))
                    }
                    is Image -> {
                        val alt = StringBuilder()
                        walk(n, alt, ArrayList())
                        marks += MarkRange(sb.length, sb.length + 1, Mark.Image(n.destination, alt.toString(), n.title))
                        sb.append(OBJ)
                    }
                    is SoftLineBreak -> {
                        marks += MarkRange(sb.length, sb.length + 1, Mark.SoftBreak)
                        sb.append(' ')
                    }
                    is HardLineBreak -> sb.append('\n')
                    is HtmlInline -> {
                        val tag = htmlTag.matchEntire(n.literal)
                        val mark = tag?.let { htmlMarks[it.groupValues[2].lowercase()] }
                        val i = open.indexOfLast { it.first == mark }
                        when {
                            mark != null && tag.groupValues[1].isEmpty() && closes(n, tag.groupValues[2]) -> open += mark to sb.length
                            mark != null && tag.groupValues[1] == "/" && i >= 0 -> {
                                val (m, s) = open.removeAt(i)
                                if (sb.length > s) marks += MarkRange(s, sb.length, m)
                            }
                            else -> {
                                val s = sb.length
                                sb.append(n.literal.replace('\n', ' '))
                                marks += MarkRange(s, sb.length, Mark.Verbatim)
                            }
                        }
                    }
                    else -> throw Unsupported()
                }
            }
        }

        fun closes(n: Node, tag: String): Boolean {
            var c = n.next
            while (c != null) {
                if (c is HtmlInline && c.literal.equals("</$tag>", true)) return true
                c = c.next
            }
            return false
        }

        fun text(s: String, sb: StringBuilder, marks: MutableList<MarkRange>) {
            var pos = 0
            for (m in inlineMath.findAll(s)) {
                sb.append(s, pos, m.range.first)
                marks += MarkRange(sb.length, sb.length + 1, Mark.Math(m.groupValues[1]))
                sb.append(OBJ)
                pos = m.range.last + 1
            }
            sb.append(s, pos, s.length)
        }
    }

    /** `<details>` with nothing but a plain summary before the first blank line. */
    private val detailsRe = Regex("\\s*<details((?:\\s[^<>]*)?)>\\s*<summary>([^<>\\n]*)</summary>\\s*", RegexOption.IGNORE_CASE)

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")

    private val taskRe = Regex("^\\[([ xX])](?: |$)")
    private val htmlTag = Regex("<(/?)([A-Za-z]+)>")
    private val htmlMarks = mapOf(
        "strong" to Mark.Bold, "b" to Mark.Bold, "em" to Mark.Italic, "i" to Mark.Italic,
        "del" to Mark.Strike, "s" to Mark.Strike, "sub" to Mark.Sub,
    )

    /** Pandoc's rule, so that "$5 and $6" stays text. */
    val inlineMath = Regex("(?<![\\\\$\\w])\\$(?![\\s$])([^$\\n]*[^\\s$\\\\])\\$(?![\\d$])")

    /** Joins touching ranges of the same mark. */
    fun merge(marks: List<MarkRange>): List<MarkRange> {
        val out = ArrayList<MarkRange>()
        for ((mark, list) in marks.filter { it.end > it.start }.groupBy { it.mark }) {
            if (mark.isObject || mark is Mark.SoftBreak) {
                out += list
                continue
            }
            var cur: MarkRange? = null
            for (r in list.sortedBy { it.start }) {
                cur = if (cur != null && r.start <= cur.end) cur.copy(end = maxOf(cur.end, r.end)) else {
                    cur?.let(out::add)
                    r
                }
            }
            cur?.let(out::add)
        }
        return out.sortedWith(compareBy({ it.start }, { it.end }, { it.mark.toString() }))
    }
}
