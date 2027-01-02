package moe.kirikira.tsuzuru.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RoundTripTest {
    private fun rewrite(md: String): String = MarkdownParser.parse(md).let { MarkdownWriter.write(it.front, it.blocks, it.tail).md }

    private fun strip(b: Block) = b.copy(origin = null, data = b.data.trim())

    /** Same document after throwing the original source away and writing everything afresh. */
    private fun canonicalStable(name: String, md: String) {
        val a = MarkdownParser.parse(md).blocks.map(::strip)
        val fresh = MarkdownWriter.write("", a).md
        val b = MarkdownParser.parse(fresh).blocks.map(::strip)
        for (i in 0 until minOf(a.size, b.size)) assertEquals("$name block $i", a[i], b[i])
        assertEquals("$name size\n$fresh", a.size, b.size)
    }

    private val samples = listOf(
        "---\ntitle: \"x\"\n---\n\n你好 **世界** *斜* `c` ~~删~~ H~2~O\n",
        "# 标题\n正文紧跟\n第二行\n\n## Two ##\n",
        "- a\n- b\n  - c\n    续行\n  - d\n\n    子段落\n- e\n\n1. x\n2. y\n   ```kotlin\n   val a = 1\n\n   b\n   ```\n",
        "- [ ] todo\n- [x] done\n",
        "> 引用\n> 第二行\n>\n> - 列表\n>\n> > 套娃\n\n后文\n",
        "![a](http://x/1.png)\n![b](http://x/2.png \"图注\")\n\n![c](http://x/3.png)\n",
        "文字 ![](i.png) 文字\n",
        "| a | b |\n|---|--:|\n| 1 | 2 |\n\n$$\nE = mc^2\n$$\n\n行内 \$a+b\$ 花了 \$5 和 \$6\n",
        "<details>\n<summary>s</summary>\n\nhi\n\n</details>\n",
        "前\n\n<details open class=\"x\">\n  <summary> 配置 &lt;1&gt; &amp; 2 </summary>\n\n```json\n{}\n```\n</details>\n\n后\n",
        "<details><summary>a</summary>\n\n- 一\n- 二\n\n</details>\n\n<details><summary>b</summary>\n\n> 引\n\n[r]: http://e.com\n\n</details>\n\n- 三\n",
        "<details>\n<summary>外</summary>\n\n<details>\n<summary>里</summary>\n\n字\n\n</details>\n\n</details>\n",
        "<details>\n<summary>没有空行</summary>\n文字\n</details>\n\n<details>\n<summary>没有结尾</summary>\n\n文字\n",
        "<details>\n<summary></summary>\n\n</details>\n\n<details>\n<summary><b>粗</b></summary>\n\n字\n\n</details>\n",
        "[ref]: http://e.com\n\n看 [ref] 和 <https://a.com/x_y> 以及 https://b.com/z\n",
        "硬换行  \n第二行\\\n第三行\n\n***\n\n    indented code\n",
        "- - nested same line\n- # heading in item\n",
        "a\\*b\\* 1 * 2 snake_case_name &amp; &copy;\n\n1\\. 不是列表\n\n\\# 不是标题\n",
        "***粗斜*** **粗*里斜*** *a **b***\n",
    )

    @Test fun untouchedSourceIsLossless() = samples.forEach { assertEquals(it, rewrite(it)) }

    @Test fun canonicalFormParsesBack() = samples.forEachIndexed { i, s -> canonicalStable("sample $i", s) }

    private fun folds(md: String) = MarkdownParser.parse(md).blocks.map { "${it.kind} ${it.fold} ${if (it.kind.isObject) "" else it.text}".trim() }

    @Test fun detailsAreFolds() {
        assertEquals(listOf("PARAGRAPH false 前", "SUMMARY true 配置 <1> & 2", "CODE true {}", "PARAGRAPH false 后"), folds(samples.first { it.startsWith("前") }))
        assertEquals(listOf("SUMMARY true a", "BULLET true 一", "BULLET true 二", "SUMMARY true b", "PARAGRAPH true 引", "RAW true", "BULLET false 三"), folds(samples.first { it.contains("[r]:") }))
        assertEquals(listOf("RAW false", "SUMMARY true 里", "PARAGRAPH true 字", "RAW false"), folds(samples.first { it.contains("外") }))
    }

    @Test fun editsAroundAFold() {
        val md = "前\n\n<details open>\n<summary>s</summary>\n\n*  一\n\n二\n</details>\n\n后\n"
        val d = MarkdownParser.parse(md)
        fun write(f: (MutableList<Block>) -> Unit) = MarkdownWriter.write("", d.blocks.toMutableList().also(f), d.tail).md
        assertEquals(md.replace("s</", "t&amp;</"), write { it[1] = it[1].copy(text = "t&") })
        assertEquals(md.replace("二\n<", "二!\n\n<"), write { it[3] = it[3].copy(text = "二!") })
        assertEquals("the last one leaves", md.replace("二\n</details>", "</details>\n\n二"), write { it[3] = it[3].copy(fold = false) })
        assertEquals("the one after enters", md.replace("二\n</details>\n\n后", "二\n\n后\n\n</details>"), write { it[4] = it[4].copy(fold = true) })
        assertEquals("without its summary", "前\n\n*  一\n\n二\n\n后\n", write { it.removeAt(1) })
        assertEquals("nothing after it", "前\n\n<details open>\n<summary>s</summary>\n\n*  一\n\n二\n\n</details>\n", write { it.removeAt(4) })
        val last = "<details>\n<summary>s</summary>\n\n一\n</details>\n"
        val e = MarkdownParser.parse(last)
        assertEquals("something after it", "<details>\n<summary>s</summary>\n\n一\n\n</details>\n\n后\n", MarkdownWriter.write("", e.blocks + Block(Kind.PARAGRAPH, "后"), e.tail).md)
        assertEquals("all gone", "", MarkdownWriter.write("", emptyList(), e.tail).md)
        val b = e.blocks[0]
        assertEquals(20 + 0, CaretMap.toSource(b, "<details>\n<summary>s</summary>", 1))
        assertEquals(1, CaretMap.toText(b, "<details>\n<summary>s</summary>", 25))
    }

    @Test fun editingOneBlockLeavesTheRestAlone() {
        val md = "Title\n=====\n\n*  odd   bullet\n*  two\n\n__bold__ text\n"
        val d = MarkdownParser.parse(md)
        val blocks = d.blocks.toMutableList()
        blocks[3] = blocks[3].copy(text = blocks[3].text + "!")
        assertEquals("Title\n=====\n\n*  odd   bullet\n*  two\n\n**bold** text!\n", MarkdownWriter.write("", blocks, d.tail).md)
    }

    @Test fun cjkPunctuationFallsBackToHtml() {
        val b = Block(Kind.PARAGRAPH, "他说“你好”世界", listOf(MarkRange(2, 6, Mark.Bold)))
        val md = MarkdownWriter.write("", listOf(b)).md
        assertEquals("他说<strong>“你好”</strong>世界\n", md)
        assertEquals(b, strip(MarkdownParser.parse(md).blocks.single()))
    }

    @Test fun marksNeverTouchInnerSpaces() {
        val b = Block(Kind.PARAGRAPH, "a bold b", listOf(MarkRange(1, 7, Mark.Bold)))
        assertEquals("a **bold** b\n", MarkdownWriter.write("", listOf(b)).md)
    }

    @Test fun overlappingMarks() {
        val b = Block(Kind.PARAGRAPH, "一二三四五六", listOf(MarkRange(0, 4, Mark.Bold), MarkRange(2, 6, Mark.Italic)))
        canonicalStable("overlap", MarkdownWriter.write("", listOf(b)).md)
        val back = MarkdownParser.parse(MarkdownWriter.write("", listOf(b)).md).blocks.single()
        assertEquals(b.text, back.text)
        assertEquals(b.marks.toSet(), back.marks.toSet())
    }

    /** Set TSUZURU_CORPUS to a folder of real posts to check them all. */
    @Test fun corpus() {
        val dir = File(System.getenv("TSUZURU_CORPUS") ?: return)
        val files = dir.walk().filter { it.extension == "md" }.toList()
        assertTrue(files.isNotEmpty())
        val problems = ArrayList<String>()
        for (f in files) {
            val md = f.readText().replace("\r\n", "\n")
            if (rewrite(md) != md) problems += "${f.name}: not lossless"
            try {
                canonicalStable(f.name, md)
            } catch (e: AssertionError) {
                problems += e.message!!.take(900)
            }
        }
        assertTrue("${problems.size} problems in ${files.size} files\n" + problems.joinToString("\n\n"), problems.isEmpty())
    }
}
