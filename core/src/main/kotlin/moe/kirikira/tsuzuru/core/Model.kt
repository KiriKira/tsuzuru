package moe.kirikira.tsuzuru.core

enum class Kind {
    PARAGRAPH, HEADING, BULLET, ORDERED, TASK, CODE,

    /** The line of a `<details>` that always shows. What it opens follows, each block with [Block.fold] set. */
    SUMMARY,

    /** Object blocks: a single [OBJ] character on a line of its own. */
    IMAGE, RULE, TABLE, MATH, RAW;

    val isObject get() = this >= IMAGE
    val isList get() = this == BULLET || this == ORDERED || this == TASK
}

const val OBJ = '\uFFFC'

sealed interface Mark {
    data object Bold : Mark
    data object Italic : Mark
    data object Strike : Mark
    data object Sub : Mark
    data object Code : Mark
    data class Link(val url: String, val title: String? = null) : Mark

    /** Inline HTML or anything else that has to be written back verbatim. */
    data object Verbatim : Mark

    /** Sits on a single [OBJ] character. */
    data class Image(val url: String, val alt: String, val title: String? = null) : Mark

    /** Sits on a single [OBJ] character; `tex` excludes the dollar signs. */
    data class Math(val tex: String) : Mark

    /** A newline inside a paragraph's source. Shown as a space, kept as a newline. */
    data object SoftBreak : Mark
}

val Mark.isObject get() = this is Mark.Image || this is Mark.Math

data class MarkRange(val start: Int, val end: Int, val mark: Mark)

/**
 * One block of the rich document. [text] never contains markdown syntax; for paragraphs a `\n`
 * is a hard line break, for code it separates lines.
 */
data class Block(
    val kind: Kind,
    val text: String = "",
    val marks: List<MarkRange> = emptyList(),
    /** Heading level, 1..6. */
    val level: Int = 0,
    /** Number of enclosing block quotes. */
    val quote: Int = 0,
    /** List nesting: a top-level item is 0; a paragraph that belongs to that item is 1. */
    val indent: Int = 0,
    val number: Int = 1,
    val checked: Boolean = false,
    /** Code language, the verbatim source of TABLE / MATH / RAW, or the attributes of the `<details>` of a SUMMARY. */
    val data: String = "",
    val image: Mark.Image? = null,
    /** Keeps this image on the line right after the previous one, which makes an album. */
    val album: Boolean = false,
    /** Inside the `<details>` whose SUMMARY comes before; set on the SUMMARY too. */
    val fold: Boolean = false,
    val origin: Origin? = null,
) {
    /** Canonical source without list markers and quote prefixes; cached because saving asks for it constantly. */
    internal val content: String by lazy(LazyThreadSafetyMode.PUBLICATION) { MarkdownWriter.content(this) }
}

/**
 * Where a block came from. As long as its canonical form still equals [print] the original [src] is
 * written back untouched, so opening and saving a post never reformats what was not edited.
 */
class Origin(val src: String, val gap: String, val index: Int, val print: String, val kind: Kind, val fold: Boolean = false)

class RichDoc(val front: String, val blocks: List<Block>, val tail: String)
