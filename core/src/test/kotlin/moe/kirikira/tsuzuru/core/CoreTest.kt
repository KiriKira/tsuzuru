package moe.kirikira.tsuzuru.core

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class CoreTest {
    @Test fun frontMatterTouchesOnlyWhatChanged() {
        val raw = "---\ntitle: \"旧\"\ncustom: \"9\"\ntags:\n  - a\n  - 'b c'\nmusic:\n  title: x\n---\n"
        val f = FrontMatter(raw)
        assertEquals("旧", f["title"])
        assertEquals(listOf("a", "b c"), f.list("tags"))
        assertEquals(raw, f.render())
        f["title"] = "新 \"题\""
        f.setList("tags", listOf("x"))
        assertEquals("---\ntitle: \"新 \\\"题\\\"\"\ncustom: \"9\"\ntags: [\"x\"]\nmusic:\n  title: x\n---\n", f.render())
        assertEquals("新 \"题\"", FrontMatter(f.render())["title"])
        assertEquals("", FrontMatter("").render())
    }

    @Test fun frontMatterKeepsTheNamesAnArticleUses() {
        val f = FrontMatter("---\ncategories:\n  - a\n  - b\ndescription: x\npubDate: 2026-01-02\n---\n")
        assertEquals(listOf("a", "b"), f.categories)
        assertEquals("description", f.key(FrontMatter.EXCERPT))
        assertEquals("pubDate", f.key(FrontMatter.DATE))
        val none = FrontMatter("")
        assertEquals("date", none.key(FrontMatter.DATE))
        assertEquals(emptyList<String>(), none.categories)
        assertEquals(listOf("c"), FrontMatter("---\ncategory: \"c\"\n---\n").categories)
    }

    @Test fun edits() {
        val a = "你好😀世界"
        val b = "你好😁世界!"
        val e = Edit.between(a, b)!!
        assertEquals(b, e.apply(a))
        assertEquals(a, e.undo(b))
        assertNull(Edit.between(a, a))
        assertEquals("aaa", Edit.between("aa", "aaa")!!.apply("aa"))
    }

    @Test fun words() = assertEquals(6, Words.count("你好 hello-world 世界 2026"))

    @Test fun typesetKeepsMarksAndCode() {
        val d = MarkdownParser.parse("用**Kotlin写**的`a你b`工具v2版\n")
        val md = MarkdownWriter.write("", Typeset.apply(d)).md
        assertEquals("用 **Kotlin 写**的 `a你b` 工具 v2 版\n", md)
    }

    /** The worked example in Amazon's SigV4 documentation. */
    @Test fun sigV4() {
        val empty = Uploads.sha256(ByteArray(0))
        val h = SigV4.sign(
            "GET", "https://examplebucket.s3.amazonaws.com", "/test.txt", mapOf("Range" to "bytes=0-9"), empty,
            "us-east-1", "AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", Instant.parse("2013-05-24T00:00:00Z"),
        )
        assertTrue(h["authorization"]!!.endsWith("Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41"))
    }

    @Test fun uploadAnswers() {
        val see = ImageHost.Smms("t")
        assertEquals("https://i.s.ee/a.png", Uploads.result(see, null, 200, "{\"success\":true,\"data\":{\"url\":\"https:\\/\\/i.s.ee\\/a.png\"}}"))
        assertEquals("https://i.loli.net/a.png", Uploads.result(see, null, 200, "{\"success\":false,\"code\":\"image_repeated\",\"images\":\"https://i.loli.net/a.png\"}"))
        for ((status, retry) in listOf(401 to false, 503 to true, 429 to true)) {
            try {
                Uploads.result(see, null, status, "{\"message\":\"no\"}")
                fail()
            } catch (e: UploadException) {
                assertEquals(retry, e.retry)
            }
        }
        val s3 = ImageHost.S3("https://a.r2.cloudflarestorage.com/", "auto", "b", "k", "s", "https://media.example/", "")
        val (req, url) = Uploads.request(s3, byteArrayOf(1), "0123456789abcdef99", "webp", Instant.parse("2027-01-01T00:00:00Z"))
        assertEquals("https://media.example/2027/01/0123456789abcdef.webp", url)
        assertEquals("https://a.r2.cloudflarestorage.com/b/2027/01/0123456789abcdef.webp", req.url)
    }

    @Test fun syncDecisions() {
        fun l(h: String?, base: String?) = LocalEntry("i", h, base, base?.let { "v$it" })
        fun r(h: String?) = RemoteEntry("i", "v$h", h)
        assertEquals(SyncAction.DOWNLOAD, SyncPlanner.decide(null, r("a")))
        assertEquals(SyncAction.UPLOAD, SyncPlanner.decide(l("a", null), null))
        assertEquals(SyncAction.NONE, SyncPlanner.decide(l("a", "a"), r("a")))
        assertEquals(SyncAction.UPLOAD, SyncPlanner.decide(l("b", "a"), r("a")))
        assertEquals(SyncAction.DOWNLOAD, SyncPlanner.decide(l("a", "a"), r("b")))
        assertEquals(SyncAction.KEEP_BOTH, SyncPlanner.decide(l("b", "a"), r("c")))
        assertEquals(SyncAction.MARK_SYNCED, SyncPlanner.decide(l("b", "a"), r("b")))
        assertEquals(SyncAction.DELETE_REMOTE, SyncPlanner.decide(l(null, "a"), r("a")))
        assertEquals(SyncAction.DELETE_LOCAL, SyncPlanner.decide(l("a", "a"), r(null)))
        assertEquals(SyncAction.UPLOAD, SyncPlanner.decide(l("b", "a"), r(null)))
        assertEquals(SyncAction.DOWNLOAD, SyncPlanner.decide(l(null, "a"), r("b")))
        assertEquals(SyncAction.FORGET, SyncPlanner.decide(l(null, "a"), r(null)))
    }

    @Test fun sourceHighlightSurvivesEverything() {
        val md = "---\ntitle: x\n---\n# a **b**\n- [ ] `c` [l](u \"t\") <b>\n```py\ndef f(): # hi\n  \"\"\"x\n```\n*a **b** c* ~~d~~\n"
        var st = SourceHighlighter.TEXT
        md.split('\n').forEachIndexed { i, l ->
            val out = ArrayList<Token>()
            st = SourceHighlighter.line(l, i, st, out)
            out.forEach { assertTrue(it.start in 0..it.end && it.end <= l.length) }
        }
        assertEquals(SourceHighlighter.TEXT, st)
    }

    @Test fun caretMapping() {
        val md = "- 你**好**[世界](http://x)吗\n"
        val d = MarkdownParser.parse(md)
        val b = d.blocks[0]
        val src = b.origin!!.src
        assertEquals("你好世界吗", b.text)
        for (i in 0..5) assertEquals(i, CaretMap.toText(b, src, CaretMap.toSource(b, src, i)))
        assertEquals(2, CaretMap.toSource(b, src, 0))
    }
}
