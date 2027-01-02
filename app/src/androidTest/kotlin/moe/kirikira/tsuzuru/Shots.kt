package moe.kirikira.tsuzuru

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import moe.kirikira.tsuzuru.ui.Library
import moe.kirikira.tsuzuru.core.Kind
import moe.kirikira.tsuzuru.core.Mark
import moe.kirikira.tsuzuru.data.Export
import moe.kirikira.tsuzuru.data.Images
import moe.kirikira.tsuzuru.data.Prefs
import moe.kirikira.tsuzuru.data.Store
import moe.kirikira.tsuzuru.edit.BaseEdit
import moe.kirikira.tsuzuru.edit.BlockSpan
import moe.kirikira.tsuzuru.edit.Pane
import moe.kirikira.tsuzuru.edit.RichEdit
import moe.kirikira.tsuzuru.edit.SourceEdit
import java.io.File
import kotlin.math.max

/** Drives the real app on a device: checks editing behaviour and takes the pictures used for review. */
class Shots : Instrumentation() {
    private lateinit var act: MainActivity
    private lateinit var out: File
    private val report = StringBuilder()
    private var failed = 0
    private var only: String? = null

    override fun onCreate(args: Bundle?) {
        super.onCreate(args)
        only = args?.getString("only")
        start()
    }

    private fun say(s: String) {
        Log.i("shots", s)
        report.append(s).append('\n')
    }

    private fun check(name: String, want: Any?, got: Any?) {
        if (want == got) say("ok   $name") else {
            failed++
            say("FAIL $name\n  want: $want\n  got:  $got")
        }
    }

    /** The emulator's own "isn't responding" window takes the focus, and without it nothing can be pasted. */
    private fun clear() {
        for (i in 0 until 5) {
            if (act.hasWindowFocus()) return
            sh("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")
            SystemClock.sleep(600)
        }
        say("  another window has the focus")
    }

    private fun step(name: String, f: () -> Unit) {
        clear()
        try {
            f()
        } catch (t: Throwable) {
            failed++
            say("FAIL $name threw\n" + Log.getStackTraceString(t).lines().take(14).joinToString("\n"))
        }
    }

    private fun <T> ui(f: () -> T): T {
        var r: Result<T>? = null
        runOnMainSync { r = runCatching(f) }
        return r!!.getOrThrow()
    }

    /** The emulator's keyboard is slow to come back after the screen changes, and sometimes misses the first call. */
    private fun keys() {
        val ime = android.view.WindowInsets.Type.ime()
        var up = false
        for (i in 0 until 12) {
            SystemClock.sleep(1000)
            ui { up = act.window.decorView.rootWindowInsets.isVisible(ime) }
            if (up) break
            ui { act.window.insetsController!!.show(ime) }
        }
        check("keyboard is up", true, up)
        rest(1500)
        find<RichEdit>()!!.let { x ->
            check("caret stays above the keyboard", true, ui {
                val at = IntArray(2)
                x.getLocationInWindow(at)
                val r = x.caretRect()
                val low = act.window.decorView.run { height - rootWindowInsets.getInsets(ime).bottom }
                r != null && at[1] + r.top > 0 && at[1] + r.bottom < low - 40 * act.resources.displayMetrics.density
            })
        }
    }

    private fun rest(ms: Long = 700) {
        SystemClock.sleep(ms)
        waitForIdleSync()
    }

    private fun shot(name: String) {
        val b = uiAutomation.takeScreenshot() ?: return say("no screenshot $name")
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        preview(name, b)
    }

    /** A small copy that fits in the build log, for reviewing without downloading the artifact. */
    private fun preview(name: String, b: Bitmap) {
        val soft = b.copy(Bitmap.Config.ARGB_8888, false)
        val w = if (b.width > 1500) 1000 else 540
        val s = Bitmap.createScaledBitmap(soft, w, b.height * w / b.width, true)
        File(out, "small").mkdirs()
        File(out, "small/$name.webp").outputStream().use { s.compress(Bitmap.CompressFormat.WEBP_LOSSY, 72, it) }
    }

    private fun look(v: View, c: Class<*>): View? {
        if (c.isInstance(v) && v.isShown) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) look(v.getChildAt(i), c)?.let { return it }
        return null
    }

    private inline fun <reified T : View> find(): T? = ui { look(act.window.decorView, T::class.java) as T? }

    private fun sh(cmd: String): String = uiAutomation.executeShellCommand(cmd).let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { i -> String(i.readBytes()) } }

    private fun photo(w: Int, h: Int, a: Int, b: Int): String {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), a, b, Shader.TileMode.CLAMP)
        c.drawPaint(p)
        p.shader = null
        p.color = 0x66FFFFFF
        c.drawCircle(w * .72f, h * .32f, h * .12f, p)
        p.color = 0x55203040
        for (i in 0..4) c.drawOval(w * (.1f + i * .2f) - w * .25f, h * (.72f + i % 2 * .06f), w * (.1f + i * .2f) + w * .25f, h * 1.4f, p)
        val f = File(targetContext.cacheDir, "p$w.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Images.import(Uri.fromFile(f)).local
    }

    private fun open(md: String): String {
        var id: String? = null
        ui { Store.create(md) { id = it } }
        while (id == null) SystemClock.sleep(20)
        ui { act.open(id!!) }
        rest()
        return id!!
    }

    private class Ime(val c: InputConnection)

    private fun ime(e: BaseEdit) = ui {
        e.requestFocus()
        Ime(e.onCreateInputConnection(EditorInfo())!!)
    }

    private fun body() = ui { act.editor!!.content().substringAfter("\n---\n").trim('\n') }

    /** Types the way a Chinese keyboard does: letters being composed, then replaced with the word. */
    private fun Ime.pinyin(letters: String, word: String) {
        // In one go: the system's own keyboard shares this text and would end a composition it didn't start.
        ui {
            for (i in 1..letters.length) c.setComposingText(letters.take(i), 1)
            c.commitText(word, 1)
        }
    }

    private fun Ime.type(s: String) = s.forEach { ch -> ui { c.commitText(ch.toString(), 1) } }
    private fun Ime.del() = ui { c.deleteSurroundingText(1, 0) }

    override fun onStart() {
        super.onStart()
        out = File(targetContext.getExternalFilesDir(null), "shots").apply {
            deleteRecursively()
            mkdirs()
        }
        launch()
        rest(1500)
        if (only == "fold") step("fold", ::fold) else if (only == "buttons") {
            step("patterns", ::patterns)
            step("toolbar", ::toolbar)
            step("sheets", ::sheets)
            step("list", ::list)
        } else {
            step("empty") { shot("00-empty") }
            step("returning", ::returning)
            // The real keyboard would answer the edits made here with some of its own.
            val keyboard = sh("settings get secure default_input_method").trim()
            sh("ime disable $keyboard")
            rest()
            step("typing", ::typing)
            step("composing", ::composing)
            step("structure", ::structure)
            step("folds", ::folds)
            step("sourceTyping", ::sourceTyping)
            step("undo", ::undoing)
            step("fuzz", ::fuzz)
            sh("ime enable $keyboard")
            sh("ime set $keyboard")
            rest()
            step("gallery", ::gallery)
        }
        File(out, "report.txt").writeText(report.toString())
        finish(if (failed == 0) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("stream", "\n$report\n${if (failed == 0) "OK" else "FAILURES: $failed"}\n")
        })
    }

    private fun launch() {
        act = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    }

    private fun again() {
        ui { act.finish() }
        rest(1200)
        launch()
        rest(1800)
    }

    /** Closed and opened again, the app is where it was. */
    private fun returning() {
        val pic = photo(1600, 1000, 0xFF7FA7C4.toInt(), 0xFFF2C9A5.toInt())
        val id = open(Store.newArticle("return", (1..40).joinToString("\n\n") { if (it % 9 == 4) "![]($pic)" else "第 $it 段，" + "慢慢写下去。".repeat(12) } + "\n"))
        fun place() = find<Pane>()!!.let { p -> ui { p.anchor().first.let { a -> p.edit.text.substring(a, a + 12) } } }
        find<Pane>()!!.edit.let { e -> ui { e.requestFocus(); e.setSelection(e.text.indexOf("第 3 段") + 5) } }
        rest()
        for (mode in listOf(0, 1)) {
            ui { act.editor!!.switch(mode) }
            rest(900)
            find<Pane>()!!.let { ui { it.scrollTo(0, it.height * 3) } }
            rest()
            val was = place()
            again()
            check("same article in mode $mode", id to mode, ui { act.editor?.let { it.id to it.mode } })
            check("same place in mode $mode", was, place())
            val caret = find<Pane>()!!.edit.let { e -> ui { e.text.substring(0, e.selectionStart).takeLast(5) } }
            check("same caret in mode $mode", "第 3 段", caret)
        }
        ui { act.leave(false) }
        again()
        check("list stays the list", true, ui { act.editor == null })
        open(Store.newArticle("gone", "x\n"))
        ui { act.trash(act.editor!!.id) }
        rest()
        again()
        check("not back to the bin", true, ui { act.editor == null })
    }

    private fun typing() {
        open(Store.newArticle("t"))
        val e = find<RichEdit>()!!
        val k = ime(e)
        k.pinyin("nihao", "你好")
        ui { e.toggle(Mark.Bold) }
        k.pinyin("shijie", "世界")
        ui { e.toggle(Mark.Bold) }
        k.pinyin("ma", "吗")
        check("bold while composing", "你好**世界**吗", body())
        k.type("\n")
        k.type("# ")
        k.pinyin("biaoti", "标题")
        k.type("\n")
        k.pinyin("zhengwen", "正文")
        check("heading shortcut, then plain", "你好**世界**吗\n\n# 标题\n\n正文", body())
        k.type("\n- ")
        k.type("a\nb\n\n")
        k.type("end")
        check("list, left with a blank item", "你好**世界**吗\n\n# 标题\n\n正文\n\n- a\n- b\n\nend", body())
        k.type("\n1. ")
        k.type("x\ny")
        check("ordered", "1. x\n2. y", body().substringAfter("end\n\n"))
        ui { e.indent(1) }
        check("indent", "1. x\n   1. y", body().substringAfter("end\n\n"))
        ui { act.leave(false) }
        rest()
    }

    /** Letter by letter with frames in between, to see who else ends a composition. */
    private fun composing() {
        open(Store.newArticle("c"))
        val e = find<RichEdit>()!!
        val k = ime(e)
        rest(1500)
        var told = 0
        // Composing text may only end when the keyboard says so. Anyone else ending it is reported.
        ui {
            e.text.setSpan(object : android.text.SpanWatcher {
                override fun onSpanAdded(t: android.text.Spannable, what: Any, a: Int, b: Int) = Unit
                override fun onSpanChanged(t: android.text.Spannable, what: Any, a: Int, b: Int, c: Int, d: Int) = Unit
                override fun onSpanRemoved(t: android.text.Spannable, what: Any, a: Int, b: Int) {
                    val st = Throwable().stackTrace.drop(1)
                    if (what.javaClass.name.contains("ComposingText") && st.none { it.className.contains("Shots") }) if (told++ < 2) say("  composing ended by\n" + st.take(16).joinToString("\n") { "    $it" })
                }
            }, 0, e.text.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
        for (w in listOf("nihao", "shijie")) {
            for (i in 1..w.length) {
                ui { k.c.setComposingText(w.take(i), 1) }
                SystemClock.sleep(120)
            }
            ui { k.c.commitText("字", 1) }
        }
        say("  letter by letter: ${body()}; served by ${sh("settings get secure default_input_method").trim()}")
        ui { act.leave(false) }
        rest()
    }

    private fun structure() {
        open("---\ntitle: \"s\"\n---\n\n## 标题\n\n> 引用\n\n```kotlin\nval a = 1\n```\n\n- [ ] 待办\n")
        val e = find<RichEdit>()!!
        val k = ime(e)
        fun at(s: String, d: Int = 0) = ui { e.setSelection(e.text.indexOf(s) + d) }
        at("标题")
        k.del()
        check("backspace turns a heading into text", "标题", body().lines().first())
        at("引用", 2)
        k.type("\n")
        k.type("又")
        check("quote continues", "> 引用\n>\n> 又", body().substringAfter("标题\n\n").substringBefore("\n\n```"))
        at("= 1", 3)
        k.type("\nval b")
        check("code grows", "```kotlin\nval a = 1\nval b\n```", "```" + body().substringAfter("```").substringBeforeLast("```") + "```")
        at("待办", 2)
        k.type("\n\n")
        ui { e.insert(listOf(moe.kirikira.tsuzuru.core.Block(Kind.RULE, "\uFFFC"))) }
        k.type("后")
        check("text after a rule", "- [ ] 待办\n\n---\n\n后", body().substringAfter("```\n\n").substringAfterLast("```\n\n"))
        at("后")
        k.del()
        check("backspace removes the rule", "- [ ] 待办\n\n后", body().substringAfterLast("```\n\n"))
        ui { e.setSelection(0, e.text.length) }
        ui { e.onTextContextMenuItem(android.R.id.cut) }
        check("cut everything", "", body())
        clear()
        ui { e.onTextContextMenuItem(android.R.id.paste) }
        rest(300)
        check("paste it back", "标题\n\n> 引用\n>\n> 又\n\n```kotlin\nval a = 1\nval b\n```\n\n- [ ] 待办\n\n后", body())
        ui { act.leave(false) }
        rest()
    }

    private fun folds() {
        val blank = moe.kirikira.tsuzuru.core.MarkdownParser.parse("<details>\n<summary></summary>\n\n</details>\n").blocks.map { it.copy(origin = null) }
        open(Store.newArticle("折叠"))
        val e = find<RichEdit>()!!
        val k = ime(e)
        k.type("前面\n")
        ui { e.insertFold(blank) }
        k.pinyin("biaoti", "标题 <1>")
        k.type("\n内容一\n- a\nb\n\n内容二\n\n后面")
        val whole = "前面\n\n<details>\n<summary>标题 &lt;1&gt;</summary>\n\n内容一\n\n- a\n- b\n\n内容二\n\n</details>\n\n后面"
        check("writing in a fold", whole, body())
        rest()
        shot("30-fold-open")
        val tall = ui { e.layout.height }
        fun at(s: String) = e.text.indexOf(s)
        ui { e.setSelection(at("内容一") + 1); e.toggleFold(at("标题")) }
        rest(900)
        check("closing takes the room away", true, ui { e.layout.height } < tall - 100)
        check("the caret waits on the summary", at("标题") + 6, ui { e.selectionEnd })
        check("closing changes nothing", whole, body())
        shot("31-fold-closed")
        ui { e.setSelection(at("内容二") + 1) }
        rest(500)
        check("the caret opens what hides it", tall, ui { e.layout.height })
        // Halfway, slowed down.
        sh("settings put global animator_duration_scale 10")
        rest(500)
        ui { e.toggleFold(at("标题")) }
        SystemClock.sleep(300)
        shot("32-fold-closing")
        rest(3200)
        ui { e.toggleFold(at("标题")) }
        SystemClock.sleep(300)
        shot("33-fold-opening")
        rest(3200)
        sh("settings put global animator_duration_scale 1")
        rest(500)
        check("open again", tall, ui { e.layout.height })
        // Taken apart, and back.
        ui { e.setSelection(at("标题")) }
        k.del()
        check("delete before the summary takes it apart", "前面\n\n标题 <1>\n\n内容一\n\n- a\n- b\n\n内容二\n\n后面", body())
        ui { e.onUndo!!(false) }
        check("undo puts it together", whole, body())
        rest()
        ui { e.setSelection(at("内容一")) }
        k.del()
        check("content stays out of the summary", whole, body())
        // Without its summary the rest is ordinary text.
        ui { e.text.delete(at("标题"), at("内容一") + 1) }
        check("no summary, no fold", "前面\n\n容一\n\n- a\n- b\n\n内容二\n\n后面", body())
        ui { e.onUndo!!(false) }
        check("undo again", whole, body())
        // Chosen lines go into a new one.
        open(Store.newArticle("折叠二", "一\n\n二\n\n三\n"))
        val x = find<RichEdit>()!!
        ui { x.setSelection(x.text.indexOf("二"), x.text.indexOf("三") + 1); x.insertFold(blank) }
        ime(x).type("题")
        check("lines go into a fold", "一\n\n<details>\n<summary>题</summary>\n\n二\n\n三\n\n</details>", body())
        // As found in an article: closed unless it says otherwise, and written back as it was.
        val pic = photo(900, 500, 0xFF7FA7C4.toInt(), 0xFFF2C9A5.toInt())
        val md = "开头\n\n<details markdown=\"1\"><summary>config.json</summary>\n\n```json\n{\n  \"port\": 8080\n}\n```\n</details>\n\n<details open>\n<summary>开着的</summary>\n\n> 引用 `code`\n\n```kotlin\nval a = 1\n```\n\n![图]($pic)\n\n| a | b |\n| - | - |\n| 1 | 2 |\n\n</details>\n\n结尾"
        open(Store.newArticle("已有的折叠", md + "\n"))
        rest(1000)
        check("nothing rewritten", md, body())
        shot("34-fold-found")
        val y = find<RichEdit>()!!
        check("closed and open", listOf(false, true), ui { y.rich.summaries(y.text).map { it.open } })
        // With a finger on the arrow.
        ui {
            val l = y.layout
            val r = y.caretRect(y.text.indexOf("config"))!!
            val now = SystemClock.uptimeMillis()
            for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(now, now, a, y.compoundPaddingLeft + 20f, r.centerY(), 0).let { y.onTouchEvent(it); it.recycle() }
            l.height
        }
        rest(900)
        check("the arrow opens it", listOf(true, true), ui { y.rich.summaries(y.text).map { it.open } })
        shot("35-fold-tapped")
        ui { act.editor!!.switch(1) }
        rest(600)
        ui { act.editor!!.switch(0) }
        rest(900)
        check("still open after a look at the source", listOf(true, true), ui { y.rich.summaries(y.text).map { it.open } })
        check("still nothing rewritten", md, body())
        for ((i, f) in moe.kirikira.tsuzuru.data.Export.picture(targetContext, ui { act.editor!!.content() }, false).withIndex()) preview("36-fold-exported-$i", android.graphics.BitmapFactory.decodeFile(f.path))
        ui { act.leave(false) }
    }

    private fun sourceTyping() {
        open("---\ntitle: \"m\"\n---\n\n- 一")
        ui { act.editor!!.switch(1) }
        rest()
        val e = find<SourceEdit>()!!
        val k = ime(e)
        ui { e.setSelection(e.text.length) }
        k.type("\n")
        k.type("二\n")
        k.type("\n")
        k.type("**粗")
        check("list continues, brackets pair", "- 一\n- 二\n**粗**", body())
        ui { act.editor!!.switch(0) }
        rest()
        val r = find<RichEdit>()!!
        check("rich follows", true, ui { r.text.toString().contains("粗") && !r.text.contains("*") })
        ui { act.leave(false) }
        rest()
    }

    /** Edits at random and checks after every step that nothing is lost or left without a style. */
    private fun fuzz() {
        open("---\ntitle: \"f\"\n---\n\n## 一\n\n二**三**四\n\n- 五\n  - 六\n\n> 七\n\n```\na\nb\n```\n")
        val e = find<RichEdit>()!!
        val k = ime(e)
        val rnd = java.util.Random(7)
        val words = listOf("字", "a", " ", "\n", "# ", "- ", "1. ", "> ", "（", "）", "*", "```\n", "好的")
        var bad = 0
        ui {
            for (i in 1..1500) {
                val n = e.text.length
                val was = state1(e)
                val op = rnd.nextInt(12)
                var what = ""
                try {
                    when (op) {
                        0, 1 -> rnd.nextInt(n).let { what = "caret $it"; e.setSelection(it) }
                        2 -> {
                            val a = rnd.nextInt(n)
                            val b = (a + rnd.nextInt(6)).coerceAtMost(n - 1)
                            what = "select $a..$b"
                            e.setSelection(a, b)
                        }
                        3, 4 -> { what = "delete"; k.c.deleteSurroundingText(1, 0) }
                        5 -> { what = "bold"; e.toggle(Mark.Bold) }
                        6 -> { what = "indent"; e.indent(if (rnd.nextBoolean()) 1 else -1) }
                        7 -> { what = "heading"; e.setKind(Kind.HEADING, 2) }
                        else -> words[rnd.nextInt(words.size)].let { w ->
                            what = "type ${w.replace("\n", "$")}"
                            if (w == "好的") {
                                k.c.setComposingText("h", 1)
                                k.c.setComposingText("hao", 1)
                                k.c.commitText(w, 1)
                            } else for (ch in w) k.c.commitText(ch.toString(), 1)
                        }
                    }
                    val now = state1(e)
                    val wrong = if (e.text.last() != '\n') "no newline at the end" else if (!now.second) "a line without exactly one style" else {
                        val quick = e.rich.read(e.text).blocks.joinToString("|") { it.kind.name + it.text }
                        for (b in e.text.getSpans(0, e.text.length, BlockSpan::class.java)) b.cache = null
                        val slow = e.rich.read(e.text).blocks.joinToString("|") { it.kind.name + it.text }
                        if (quick != slow) "stale: $quick / $slow" else null
                    }
                    if (wrong != null && bad++ < 4) say("FAIL fuzz $i $what: $wrong\n  from ${was.first}\n  to   ${now.first}")
                } catch (t: Throwable) {
                    if (bad++ < 4) say("FAIL fuzz $i $what threw ${Log.getStackTraceString(t).lines().take(9).joinToString("\n")}\n  from ${was.first}")
                }
                if (e.text.length > 600) e.setSelection(0, 300).also { k.c.commitText("", 1) }
            }
        }
        if (bad > 0) failed++ else say("ok   1500 random edits")
        ui { act.leave(false) }
        rest()
    }

    private fun state1(e: RichEdit): Pair<String, Boolean> {
        val t = e.text
        var fine = true
        var s = 0
        val out = StringBuilder("caret ${e.selectionStart}..${e.selectionEnd} ")
        while (s < t.length) {
            val n = t.indexOf('\n', s).let { if (it < 0) t.length else it + 1 }
            val b = t.getSpans(s, n, BlockSpan::class.java).filter { t.getSpanStart(it) < n && t.getSpanEnd(it) > s }
            if (b.size != 1 || t.getSpanStart(b[0]) != s || t.getSpanEnd(b[0]) != n) fine = false
            out.append(b.joinToString("+") { it.kind.name + "@${t.getSpanStart(it) - s}..${t.getSpanEnd(it) - n}" }).append(':').append(t.substring(s, n).replace("\n", "$ "))
            s = n
        }
        return out.toString() to fine
    }

    /** What the main thread is busy with while [f] runs. */
    private fun profile(name: String, f: () -> Unit) {
        val main = android.os.Looper.getMainLooper().thread
        val hits = HashMap<String, Int>()
        var n = 0
        val stop = java.util.concurrent.atomic.AtomicBoolean()
        val t = kotlin.concurrent.thread {
            while (!stop.get()) {
                val st = main.stackTrace
                if (st.isNotEmpty() && st.none { it.methodName == "nativePollOnce" }) {
                    n++
                    st.map { it.className.substringAfterLast('.') + "." + it.methodName }.distinct().forEach { hits.merge(it, 1, Int::plus) }
                }
                SystemClock.sleep(2)
            }
        }
        f()
        stop.set(true)
        t.join()
        say("$name: $n busy samples\n" + hits.entries.filter { it.value < n * .97 || n < 5 }.sortedByDescending { it.value }.take(60).joinToString("\n") { "    ${it.value * 100 / max(1, n)}% ${it.key}" })
    }

    private fun undoing() {
        open("---\ntitle: \"u\"\n---\n\n一\n\n二\n")
        val e = find<RichEdit>()!!
        val k = ime(e)
        ui { e.setSelection(1) }
        k.type("甲")
        body()
        k.type("乙")
        check("before undo", "一甲乙\n\n二", body())
        ui { e.onTextContextMenuItem(android.R.id.undo) }
        check("undo one", "一甲\n\n二", body())
        ui { act.editor!!.switch(1) }
        rest()
        val s = find<SourceEdit>()!!
        ui { s.onTextContextMenuItem(android.R.id.undo) }
        check("undo across modes", "一\n\n二", body())
        ui { s.onTextContextMenuItem(android.R.id.redo) }
        check("redo", "一甲\n\n二", body())
        ui { act.leave(false) }
        rest()
    }

    private fun fling(up: Boolean, from: Float = .72f, to: Float = .2f) {
        val m = act.resources.displayMetrics
        val x = m.widthPixels * .5f
        val a = act.window.decorView.height * (if (up) from else to)
        val b = act.window.decorView.height * (if (up) to else from)
        val t0 = SystemClock.uptimeMillis()
        fun ev(k: Int, y: Float) = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), k, x, y, 0).also {
            it.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            uiAutomation.injectInputEvent(it, true)
        }
        ev(MotionEvent.ACTION_DOWN, a)
        for (i in 1..8) {
            SystemClock.sleep(8)
            ev(MotionEvent.ACTION_MOVE, a + (b - a) * i / 8)
        }
        ev(MotionEvent.ACTION_UP, b)
    }

    private fun gallery() {
        val sea = photo(1600, 1000, 0xFF7FA7C4.toInt(), 0xFFF2C9A5.toInt())
        val tall = photo(900, 1300, 0xFF31475E.toInt(), 0xFFB5838D.toInt())
        open("---\ntitle: \"给阳台的番茄搭一个自动浇水的小装置\"\ndate: 2026-03-01T10:00:00Z\ncategory: \"折腾\"\ntags: []\ndraft: false\n---\n\n一个水泵、一块开发板和一段不到一百行的程序，出门一周也不用担心。\n")
        ui { act.leave(false) }
        rest()
        open("---\ntitle: \"读书笔记：慢下来的夏天\"\ndate: 2026-02-27T15:40:00Z\ncategory: \"读书\"\ntags: []\ndraft: false\n---\n\n今年读了一些书，走了一些路，也终于把拖了三年的那本厚书读完了。\n")
        ui { act.leave(false) }
        rest()
        val id = open(SAMPLE.replace("SEA", sea).replace("TALL", tall))
        rest(1200)
        shot("10-rich-top")
        val pane = find<Pane>()!!
        for ((i, k) in listOf(.9f, 1.9f, 2.9f, 3.9f).withIndex()) {
            ui { pane.scrollTo(0, (pane.height * k).toInt()) }
            rest(500)
            shot("1${i + 1}-rich")
        }
        ui { pane.scrollTo(0, (pane.height * .9f).toInt()) }
        rest(300)
        ui { act.editor!!.switch(1) }
        rest(500)
        shot("20-source-same-place")
        say("source scrolled to ${find<Pane>()!!.let { "${it.scrollY} of ${it.getChildAt(0).height - it.height}" }}")
        ui { act.editor!!.switch(2) }
        rest(900)
        shot("21-split")
        fling(true, .42f, .2f)
        rest(1800)
        shot("22-split-synced")
        ui { act.editor!!.switch(0) }
        rest(700)
        find<Pane>()!!.let { ui { it.scrollTo(0, 0) } }
        rest(300)
        val e = find<RichEdit>()!!
        ui {
            e.requestFocus()
            e.setSelection(e.text.indexOf("清晨") + 2)
            act.window.insetsController!!.show(android.view.WindowInsets.Type.ime())
        }
        rest(2500)
        shot("30-keyboard")
        ui { e.setSelection(e.text.indexOf("海边"), e.text.indexOf("海边") + 9) }
        rest(700)
        shot("31-selection")
        ui {
            e.setSelection(e.text.indexOf("海边"))
            act.host.hideKeyboard()
        }
        rest(900)
        ui { act.editorMenu(act.editor!!) }
        rest(900)
        shot("40-menu")
        ui { act.host.layers.last().back() }
        rest()
        ui { act.export(act.editor!!.content()) }
        rest(900)
        shot("41-export")
        ui { act.host.layers.last().back() }
        rest()
        ui { act.hostSettings() }
        rest(900)
        shot("42-host")
        ui { act.host.layers.last().back() }
        rest()

        step("export") {
            val md = Store.read(id)
            var t = SystemClock.uptimeMillis()
            val pictures = Export.picture(targetContext, md, false)
            say("long picture ${SystemClock.uptimeMillis() - t} ms")
            t = SystemClock.uptimeMillis()
            val pdf = Export.pdf(targetContext, md)
            say("pdf ${SystemClock.uptimeMillis() - t} ms")
            for ((i, f) in pictures.withIndex()) {
                f.copyTo(File(out, "export-${f.name}"), true)
                preview("45-picture-$i", android.graphics.BitmapFactory.decodeFile(f.path))
            }
            pdf.copyTo(File(out, "export.pdf"), true)
            android.graphics.pdf.PdfRenderer(android.os.ParcelFileDescriptor.open(pdf, android.os.ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
                say("pdf pages: ${r.pageCount}")
                for (i in 0 until r.pageCount) r.openPage(i).use { p ->
                    val b = Bitmap.createBitmap(p.width * 2, p.height * 2, Bitmap.Config.ARGB_8888)
                    b.eraseColor(-1)
                    p.render(b, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    preview("46-pdf-$i", b)
                }
            }
            Export.bundle(targetContext, md).copyTo(File(out, "export.zip"), true)
        }

        ui { act.leave() }
        rest(900)
        shot("50-library")

        step("speed", ::speed)

        ui {
            Prefs.theme = 2
            act.rebuild()
        }
        rest(900)
        shot("51-library-dark")
        ui { act.open(id, false) }
        rest(1200)
        shot("52-rich-dark")
        find<Pane>()!!.let { ui { it.scrollTo(0, (it.height * 1.9f).toInt()) } }
        rest(600)
        shot("53-rich-dark")
        ui { act.editor!!.switch(1) }
        rest(600)
        shot("54-source-dark")
        ui {
            act.leave(false)
            Prefs.theme = 1
        }
        sh("wm size 2076x2152")
        sh("wm density 390")
        rest(3500)
        ui { act.open(id, false) }
        rest(1500)
        ui { act.editor!!.switch(2) }
        rest(1200)
        shot("60-unfolded-split")
        ui { act.editor!!.switch(0) }
        rest(900)
        shot("61-unfolded")
        sh("wm size reset")
        sh("wm density reset")
        rest(1500)
    }

    /** Folding and unfolding with an article open, on an emulated foldable. */
    private fun fold() {
        val states = sh("cmd device_state print-states")
        say(states.trim().lines().joinToString("\n") { "  $it" }.take(900))
        fun id(vararg names: String) = names.firstNotNullOfOrNull { n -> Regex("identifier=(\\d+), name='$n'").find(states)?.groupValues?.get(1) }
        val closed = id("CLOSED")
        val half = id("HALF_OPENED", "HALF_CLOSED")
        val open = id("OPENED", "OPEN")
        say("  closed $closed, half $half, open $open")
        fun state(n: String?) {
            sh("cmd device_state state $n")
            sh("input keyevent KEYCODE_WAKEUP")
            sh("wm dismiss-keyguard")
            rest(3500)
        }
        fun size() = ui { act.window.decorView.let { "${it.width}x${it.height}, ${act.resources.configuration.screenWidthDp}x${act.resources.configuration.screenHeightDp} dp" } }
        fun top() = ui { look(act.window.decorView, Pane::class.java).let { it as Pane }.let { p -> p.edit.text.substring(p.anchor().first).take(8).replace('\n', ' ') } }

        state(open)
        say("  unfolded: ${size()}")
        val sea = photo(1600, 1000, 0xFF7FA7C4.toInt(), 0xFFF2C9A5.toInt())
        val tall = photo(900, 1300, 0xFF31475E.toInt(), 0xFFB5838D.toInt())
        for (t in listOf("给阳台的番茄搭一个自动浇水的小装置" to "一个水泵、一块开发板和一段不到一百行的程序，出门一周也不用担心。", "读书笔记：慢下来的夏天" to "今年读了一些书，走了一些路，也终于把拖了三年的那本厚书读完了。")) {
            open(Store.newArticle(t.first, t.second + "\n"))
            ui { act.leave(false) }
            rest()
        }
        shot("70-unfolded-library")
        open(SAMPLE.replace("SEA", sea).replace("TALL", tall))
        rest(1200)
        shot("71-unfolded-article")
        val same = ui { act.editor }
        val e = find<RichEdit>()!!
        val k = ime(e)
        ui { e.setSelection(e.text.indexOf("清晨")) }
        k.type("叠")
        ui { act.host.hideKeyboard() }
        ui { act.window.decorView.clearFocus() }
        rest()
        find<Pane>()!!.let { ui { it.scrollTo(0, (it.height * 1.1f).toInt()) } }
        rest()
        val was = top()
        state(closed)
        say("  folded: ${size()}")
        shot("72-folded-article")
        check("same place after folding", was, top())
        check("same screen after folding", true, ui { act.editor === same })
        state(open)
        shot("73-unfolded-again")
        check("same place after unfolding", was, top())
        ui { e.onTextContextMenuItem(android.R.id.undo) }
        check("undo survives folding", true, body().startsWith("清晨"))

        if (half != null) {
            state(half)
            say("  half folded: ${ui { act.host.fold }}")
            check("crease is known", true, ui { act.host.fold != null })
            shot("74-half-list")
            ui { act.editor!!.switch(2) }
            rest(1000)
            shot("75-half-split")
            ui { act.export(act.editor!!.content()) }
            rest(1000)
            shot("76-half-sheet")
            ui { act.host.layers.last().back() }
            rest()
            ui { act.editor!!.switch(0) }
            rest()
            state(open)
        }

        // Opened on the cover, then unfolded: the list has to come back from where the article pushed it.
        ui { act.editor!!.id.let { act.leave(false); act.open(it, false) } }
        state(closed)
        ui { act.editor!!.id.let { act.leave(false); act.open(it) } }
        rest(1200)
        check("list waits aside under the article", true, ui { look(act.window.decorView, Library::class.java)!!.translationX < 0 })
        state(open)
        settled("after unfolding")
        shot("77-unfolded-from-cover")

        // Galaxy Z Fold8, unfolded.
        sh("wm size 2448x1848")
        sh("wm density 420")
        rest(3500)
        say("  Fold8 inner: ${size()}")
        moves()
        find<Pane>()!!.let { ui { it.scrollTo(0, 0) } }
        rest()
        // Whatever the emulator itself is complaining about goes away first.
        sh("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")
        rest(1500)
        shot("80-fold8-article")
        // The ring on a picture stands still while it waits and turns while it is sent.
        val before = HashMap(Images.badges)
        fun state(s: Images.Upload) {
            for (k in before.keys) Images.badges[k] = s
            find<RichEdit>()!!.let { x -> ui { x.invalidate() } }
            rest(400)
        }
        fun still(): Boolean {
            fun look() = uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false).let { Bitmap.createBitmap(it, it.width * 8 / 10, it.height * 32 / 100, it.width * 15 / 100, it.height / 10) }
            val a = look()
            SystemClock.sleep(150)
            return a.sameAs(look())
        }
        check("ring waits", true, before.isNotEmpty() && still())
        state(Images.Upload.SENDING)
        say("  animators ${android.animation.ValueAnimator.areAnimatorsEnabled()}, scale ${sh("settings get global animator_duration_scale").trim()}, states ${Images.badges.values}")
        // A slow emulator may miss one pair of pictures.
        check("ring turns", true, (0 until 5).any { !still() })
        say("  states ${Images.badges.values}")
        state(Images.Upload.FAILED)
        shot("80-fold8-failed")
        Images.badges.putAll(before)
        find<RichEdit>()!!.let { x -> ui { x.invalidate() } }
        rest(300)
        ui {
            val x = act.editor!!
            x.switch(2)
        }
        rest(1000)
        shot("81-fold8-split")
        ui { act.editor!!.switch(0) }
        rest(1000)
        find<RichEdit>()!!.let { x ->
            ui {
                x.requestFocus()
                x.setSelection(x.text.indexOf("灵感") + 2)
                act.window.insetsController!!.show(android.view.WindowInsets.Type.ime())
            }
        }
        keys()
        shot("82-fold8-keyboard")
        ui { act.host.hideKeyboard() }
        rest(1000)
        ui { act.hostSettings() }
        rest(900)
        shot("83-fold8-sheet")
        // Standing like a laptop: the crease runs across.
        sh("wm size 1848x2448")
        rest(3500)
        check("sheet stays open when turned", true, ui { act.host.layers.size == 2 })
        ui { act.host.layers.last().back() }
        rest()
        ui { act.editor!!.switch(2) }
        ui { act.host.fold = moe.kirikira.tsuzuru.ui.Fold(1224, false) }
        rest(1200)
        shot("84-fold8-laptop")
        ui { act.host.fold = null }
        // Its cover.
        sh("wm size 1248x1972")
        rest(3500)
        say("  Fold8 cover: ${size()}")
        shot("85-fold8-cover-split")
        ui { act.editor!!.switch(0) }
        rest(1000)
        find<RichEdit>()!!.let { x ->
            ui {
                x.requestFocus()
                x.setSelection(x.text.indexOf("灵感") + 2)
                act.window.insetsController!!.show(android.view.WindowInsets.Type.ime())
            }
        }
        keys()
        shot("86-fold8-cover-keyboard")
        // Half of the inner screen, next to another app.
        sh("wm size 1214x1848")
        rest(3500)
        say("  half a Fold8: ${size()}")
        shot("87-fold8-half-window")
        sh("wm size reset")
        sh("wm density reset")
        sh("cmd device_state state reset")
        rest(1000)
    }

    /** Every pattern written in the code, as [.github/device.sh] found them. */
    private fun patterns() {
        val all = sh("cat /data/local/tmp/patterns.txt").lines().filter { it.length > 2 }.map { l ->
            l.substring(1, l.length - 1).replace(Regex("(?<!\\\\)\\$[a-z]+"), "x")
                .replace(Regex("\\\\(.)")) { m -> when (val c = m.groupValues[1]) { "n" -> "\n"; "t" -> "\t"; else -> c } }
        }
        say("  ${all.size} patterns; a bare closing brace: ${runCatching { Regex("\\{a}") }.exceptionOrNull()?.toString()?.lines()?.first()}")
        check("patterns were found", true, all.size > 20)
        check("Android takes every pattern", "", all.filter { runCatching { Regex(it) }.isFailure }.joinToString("\n"))
    }

    private fun called(v: View): String = v.contentDescription?.toString() ?: (v as? android.widget.TextView)?.text?.toString()
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).map { called(g.getChildAt(it)) }.firstOrNull { it.isNotEmpty() } }.orEmpty()

    private fun pressable(v: View, out: ArrayList<View> = ArrayList()): List<View> {
        if (v.visibility != View.VISIBLE) return out
        if (v.hasOnClickListeners()) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) pressable(v.getChildAt(i), out)
        return out
    }

    private fun sheet() = ui { act.host.layers.lastOrNull()?.takeIf { it !is moe.kirikira.tsuzuru.ui.Editor } }

    private fun away() {
        for (i in 0 until 6) {
            val s = sheet() ?: return
            ui { s.back() }
            rest(320)
        }
        check("sheets close", null, sheet())
    }

    private var pressed = 0

    /** Presses a button and keeps going if that throws, so one run finds all of them. */
    private fun press(where: String, v: View): String {
        val n = ui { called(v) }.ifEmpty { v.javaClass.simpleName }
        Log.i("shots", "press $where / $n")
        pressed++
        try {
            ui { v.performClick() }
        } catch (t: Throwable) {
            failed++
            say("FAIL $where / $n\n" + Log.getStackTraceString(t).lines().take(8).joinToString("\n"))
        }
        return n
    }

    /** Other apps are not opened: whatever is asked of them comes back empty. */
    private val outside = object : ActivityMonitor() {
        override fun onStartActivity(i: Intent): ActivityResult? = if (i.component?.packageName == targetContext.packageName) null else ActivityResult(Activity.RESULT_CANCELED, null)
    }

    /** Every button of the toolbar, in an empty and a full article, in each kind of editor. */
    private fun toolbar() {
        addMonitor(outside)
        fun tools() = ui {
            // The bar hides with the keyboard, which an emulator may not show; its buttons work all the same.
            fun seek(v: View): View? = if (v.contentDescription == "插入图片") v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { seek(g.getChildAt(it)) } }
            (seek(act.editor!!)!!.parent as ViewGroup).let { g -> List(g.childCount) { g.getChildAt(it) } }
        }
        val full = "第一段文字，有 **粗体** 和 [链接](https://example.com)。\n\n- 一\n- 二\n\n> 引用\n\n```kotlin\nval a = 1\n```\n\n| a | b |\n| - | - |\n| 1 | 2 |\n\n最后一段。\n"
        for ((name, text) in listOf("empty" to "", "full" to full)) for (way in listOf("writing", "markdown", "split, writing", "split, markdown")) {
            open(Store.newArticle("按钮", text))
            val mode = if (way == "writing") 0 else if (way == "markdown") 1 else 2
            ui { act.editor!!.switch(mode) }
            rest(500)
            val edit: BaseEdit = if (way.endsWith("markdown")) find<moe.kirikira.tsuzuru.edit.SourceEdit>()!! else find<RichEdit>()!!
            for (i in tools().indices) {
                // At the end, and for every other one with a few characters selected.
                ui {
                    edit.requestFocus()
                    val n = edit.length()
                    if (i % 2 == 0 || n < 6) edit.setSelection((n - 1).coerceAtLeast(0)) else edit.setSelection(1, 4)
                }
                // Once for each thing the sheet offers, if one opens.
                var k = 0
                while (true) {
                    val n = press("$name, $way", tools()[i])
                    rest(120)
                    val s = sheet() ?: break
                    rest(300)
                    val b = ui { pressable(s.view).filter { called(it).isNotEmpty() } }
                    if (k < b.size) press("$name, $way / $n", b[k])
                    rest(350)
                    away()
                    if (++k >= b.size) break
                }
            }
            ui { act.editor!!.content() }
            ui { repeat(40) { edit.onUndo!!(false) } }
            ui { repeat(40) { edit.onUndo!!(true) } }
            rest(200)
            ui { act.leave(false) }
        }
        // What the ones with words on them write.
        fun write(button: String, mode: Int): String {
            open(Store.newArticle("快捷输入", ""))
            ui { act.editor!!.switch(mode) }
            rest(400)
            val e: BaseEdit = if (mode == 1) find<moe.kirikira.tsuzuru.edit.SourceEdit>()!! else find<RichEdit>()!!
            ui { e.requestFocus() }
            press("writes", tools().first { ui { called(it) } == button })
            rest(300)
            if (button != "折叠") ui { e.text.insert(e.selectionEnd, "x") }
            if (button == "折叠") shot("90-details-$mode")
            return body().also { ui { act.leave(false) } }
        }
        for (mode in 0..1) {
            val x = "x"
            check("date, $mode", java.time.LocalDate.now().toString() + x, write("日期", mode))
            check("time, $mode", true, write("时间", mode).matches(Regex("\\d\\d:\\d\\d.")))
            check("brackets, $mode", "「$x」", write("「」", mode))
            check("details, $mode", "<details>\n<summary></summary>", write("折叠", mode).lines().take(2).joinToString("\n"))
        }
        say("  pressed $pressed")
    }

    /** Opens a sheet and presses everything in it, and in the sheets that come after. */
    private fun sweep(name: String, path: List<Int> = emptyList(), open: () -> Unit) {
        var i = 0
        while (true) {
            away()
            open()
            rest(380)
            for (p in path) {
                val s = sheet() ?: return say("  $name: gone on the way")
                ui { pressable(s.view)[p].performClick() }
                rest(380)
            }
            val s = sheet() ?: return
            val all = ui { pressable(s.view) }
            if (i >= all.size) return away()
            val n = press(name, all[i])
            rest(380)
            // Making files takes a while, and the sheet says when it is done.
            if (name.endsWith("导出")) rest(1800)
            val next = sheet()
            if (next != null && next !== s && path.size < 2) sweep("$name / $n", path + i, open)
            i++
        }
    }

    private fun sheets() {
        val md = Store.newArticle("每个按钮", "# 一\n\n文字 ABC 和中文ABC。\n\n![图](${photo(600, 400, -0x8899, -0x112233)})\n\n| a | b |\n| - | - |\n| 1 | 2 |\n\n$$\nx^2\n$$\n\n<div>原文</div>\n\n## 二\n\n结尾\n")
        fun article() {
            if (act.editor == null) open(md)
            ui { act.editor!!.let { if (it.locked) it.keepLocked(false) } }
        }
        sweep("更多") {
            article()
            ui { act.editorMenu(act.editor!!) }
        }
        article()
        // Each thing that opens when it is touched.
        val kinds = find<RichEdit>()!!.let { e -> ui { e.rich.read(e.text).blocks.map { it.kind } } }
        for (k in kinds.indices) if (kinds[k].isObject) {
            sweep("${kinds[k]}") {
                ui { act.leave(false) }
                open(md)
                val e = find<RichEdit>()!!
                ui { e.rich.read(e.text).let { r -> e.onObject!!(r.blocks[k], r.starts[k]) } }
            }
        }
        article()
        ui { act.editor!!.openFind() }
        rest(400)
        val bar = find<moe.kirikira.tsuzuru.ui.FindBar>()!!
        for (q in listOf("", "没有的词", "ABC", "A")) {
            ui { bar.query.setText(q) }
            for (b in ui { pressable(bar) }.filter { ui { called(it) } != "关闭" }) {
                press("find '$q'", b)
                rest(80)
            }
        }
        for (b in ui { pressable(bar) }.filter { ui { called(it) } == "关闭" }) press("find", b)
        rest(400)
        // The bar at the top.
        for (n in listOf("写作", "Markdown", "分屏", "撤销", "重做", "更多", "返回")) {
            val out = ArrayList<View>()
            ui { act.editor!!.findViewsWithText(out, n, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION) }
            check("there is a button $n", true, out.isNotEmpty())
            out.firstOrNull()?.let { press("top", it) }
            rest(500)
            away()
        }
        check("back leads to the list", null, ui { act.editor })
        sweep("设置") { ui { act.settings() } }
        ui {
            Prefs.lock = false
            Prefs.theme = 0
            Prefs.fontSize = 15
            Prefs.lineHeight = 185
            Prefs.host = 0
            Prefs.readFirst = false
            Prefs.typewriter = false
            act.rebuild()
        }
        rest(800)
        say("  pressed $pressed")
    }

    private fun list() {
        open(Store.newArticle("列表里的文章", "文字"))
        ui { act.leave(false) }
        rest(600)
        fun library() = find<Library>()!!
        fun rows(v: View, out: ArrayList<View> = ArrayList()): List<View> {
            if (v is android.widget.AbsListView) for (i in 0 until v.childCount) out += v.getChildAt(i)
            else if (v is ViewGroup) for (i in 0 until v.childCount) rows(v.getChildAt(i), out)
            return out
        }
        sweep("长按文章") {
            val l = library()
            if (ui { rows(l).none { it.hasOnLongClickListeners() } }) open(Store.newArticle("又一篇", "文字"))
            ui { act.editor?.let { act.leave(false) } }
            rest(400)
            ui { rows(l).first { it.hasOnLongClickListeners() }.performLongClick() }
        }
        val n = library().let { l -> ui { pressable(l).size } }
        for (i in 0 until n) {
            val v = library().let { l -> ui { pressable(l).getOrNull(i) } } ?: break
            press("list", v)
            rest(500)
            away()
            ui { act.editor?.let { act.leave(false) } }
            rest(400)
        }
        say("  pressed $pressed")
    }

    private fun settled(at: String) {
        check("everything in its place $at", "list 0, editor 0 at ${ui { act.host.editorLeft() }}, still", ui {
            val l = look(act.window.decorView, Library::class.java)!!
            val e = act.editor!!
            val x = IntArray(2).also { e.getLocationInWindow(it) }[0]
            "list ${(if (act.host.editorLeft() > 0) l.translationX else 0f).toInt()}, editor ${e.translationX.toInt()} at $x, ${if (act.host.moving) "moving" else "still"}"
        })
    }

    /** Showing and hiding the list and changing the editor go from one layout to the next without a jump. */
    private fun moves() {
        fun toggle() = ui {
            val out = ArrayList<View>()
            act.editor!!.findViewsWithText(out, "文章列表", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            out.first().performClick()
        }
        // Where the editor's edge is on each frame.
        val edges = ArrayList<Float>()
        val watch = android.view.ViewTreeObserver.OnDrawListener { act.editor?.let { edges += it.left + it.translationX } }
        ui { act.window.decorView.viewTreeObserver.addOnDrawListener(watch) }
        for (way in listOf("hiding", "showing")) {
            ui { edges.clear() }
            toggle()
            rest(1500)
            val all = ui { edges.toList() }
            say("  $way: ${all.map { it.toInt() }.distinct().take(40)}")
            val sorted = if (way == "hiding") all.sortedDescending() else all.sorted()
            check("the edge glides while $way the list", true, all == sorted && all.distinct().size >= 4)
            settled("after $way the list")
        }
        // Changed one's mind on the way, several times.
        for (i in 0 until 5) {
            toggle()
            SystemClock.sleep(90)
        }
        rest(1500)
        settled("after five quick taps")
        toggle()
        rest(1500)
        settled("with the list back")
        ui { act.window.decorView.viewTreeObserver.removeOnDrawListener(watch) }
        // Slowed down enough to be looked at.
        sh("settings put global animator_duration_scale 10")
        rest(600)
        fun midway(name: String, f: () -> Unit) {
            f()
            SystemClock.sleep(450)
            shot("$name-a")
            SystemClock.sleep(300)
            shot("$name-b")
            for (i in 0 until 40) if (ui { act.host.moving }) SystemClock.sleep(200)
            rest(300)
            settled("after $name")
        }
        midway("78-hide", ::toggle)
        midway("78-show", ::toggle)
        midway("79-split") { ui { act.editor!!.switch(2) } }
        midway("79-source") { ui { act.editor!!.switch(1) } }
        midway("79-split-again") { ui { act.editor!!.switch(2) } }
        midway("79-writing") { ui { act.editor!!.switch(0) } }
        // Closing and opening as far as the size of the window goes.
        midway("79-fold") { sh("wm size 1248x1972") }
        midway("79-unfold") { sh("wm size 2448x1848") }
        sh("settings put global animator_duration_scale 1")
        // The line that tells how far along one is shows on scrolling only.
        fun line() = ui { act.editor!!.getChildAt(1).let { if (it.width > 20 * act.resources.displayMetrics.density) "not the line" else "${it.alpha}" } }
        rest(3500)
        check("no line in the margin of a long article", "0.0", line())
        val long = ui { act.editor!!.id }
        open(Store.newArticle("只有标题", ""))
        sh("wm size 1248x1972")
        rest(3000)
        check("no line in an empty article, folded", "0.0", line())
        sh("wm size 2448x1848")
        rest(3000)
        check("no line in an empty article, unfolded", "0.0", line())
        for (i in 0 until 2) {
            toggle()
            rest(2500)
            check("no line in an empty article, list toggled ${i + 1}", "0.0", line())
            if (i == 0) shot("79-empty")
        }
        ui { act.open(long, false) }
        rest(1000)
    }

    /** A long article: how long opening, a keystroke and a fling take. */
    private fun speed() {
        val one = SAMPLE.substringAfter("---\n\n").replace("![夜里的港口](TALL)\n", "").replace("![清晨的海](SEA \"六点十分，第一班船还没有来\")\n", "")
        val md = Store.newArticle("长文", one.repeat(25))
        say("long article: ${md.length} characters")
        var id: String? = null
        ui { Store.create(md) { id = it } }
        while (id == null) SystemClock.sleep(20)
        rest()
        val t = SystemClock.uptimeMillis()
        profile("opening") { ui { act.open(id!!, false) } }
        say("open: ${SystemClock.uptimeMillis() - t} ms")
        rest(1500)
        val e = find<RichEdit>()!!
        val k = ime(e)
        ui { e.setSelection(e.text.indexOf("清晨", e.text.length / 2) + 2) }
        rest()
        // The edit itself, and then the frame that shows it.
        var times = emptyList<Double>()
        var frames = emptyList<Double>()
        fun keys() {
            val a = ArrayList<Double>()
            val b = ArrayList<Double>()
            repeat(40) {
                val t0 = System.nanoTime()
                ui {
                    val t1 = System.nanoTime()
                    k.c.commitText("字", 1)
                    a += (System.nanoTime() - t1) / 1e6
                }
                val shown = java.util.concurrent.CountDownLatch(1)
                ui { android.view.Choreographer.getInstance().postFrameCallback { act.window.decorView.post { shown.countDown() } } }
                shown.await()
                b += (System.nanoTime() - t0) / 1e6
                SystemClock.sleep(60)
            }
            times = a.sorted()
            frames = b.sorted()
        }
        keys()
        say("keystroke: median %.1f ms, worst %.1f ms; on screen after %.1f ms, worst %.1f ms".format(times[20], times.last(), frames[20], frames.last()))
        profile("typing") { keys() }
        ui { k.c.commitText("字", 1) }
        val reads = (1..9).map {
            ui { k.c.commitText("字", 1) }
            ui {
                val c = System.nanoTime()
                act.editor!!.content()
                (System.nanoTime() - c) / 1e6
            }
        }.sorted()
        say("read back and save: median %.1f ms, worst %.1f ms".format(reads[4], reads.last()))
        profile("reading") {
            repeat(10) {
                ui { k.c.commitText("字", 1) }
                ui { act.editor!!.content() }
            }
        }
        sh("dumpsys gfxinfo moe.kirikira.tsuzuru reset")
        repeat(4) {
            fling(true)
            SystemClock.sleep(900)
        }
        val g = sh("dumpsys gfxinfo moe.kirikira.tsuzuru")
        say(g.lines().filter { it.contains("frames", true) || it.contains("percentile") }.take(10).joinToString("\n"))
        val s = System.nanoTime()
        ui { act.editor!!.switch(1) }
        say("switch mode: %.1f ms".format((System.nanoTime() - s) / 1e6))
        rest()
        ui { act.leave(false) }
        rest()
    }

    companion object {
        private val SAMPLE = """
---
title: "在海边写完这一年"
date: 2026-12-31T22:10:00Z
category: "生活"
tags: ["随笔"]
draft: true
---

清晨的海边只有**风的声音**。我把电脑留在旅馆，只带了一台手机，想试试能不能*就这样*写完一整篇文章。

![清晨的海](SEA "六点十分，第一班船还没有来")

## 先把想法记下来

灵感来的时候，最怕的是工具挡在前面。打开、写、合上，它应该像一张[纸](https://example.com)，而不是一间`控制室`。

> 好的工具会消失在手里，留下的只有正在做的事。

- 想到什么就写什么
- 图片直接插进来
  - 没有网络也不要紧
  - 有网了自己会传
- 回家以后再慢慢改

### 今天的安排

- [x] 看日出
- [ ] 写完年终总结
- [ ] 买回程的票

## 顺便改了一段代码

```kotlin
// 只重排改动过的那一行
fun onEdit(line: Int) {
    val span = spans[line] ?: return
    layout.reflow(span.start, span.end)
}
```

行高从 1.6 改成 1.85 以后，长文章终于不挤了：

| 项目 | 之前 | 现在 |
| --- | --- | ---: |
| 行高 | 1.6 | 1.85 |
| 打开时间 | 420 ms | 90 ms |

$$
x = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}
$$

![夜里的港口](TALL)

1. 第一件事是睡觉
2. 第二件事是把这篇发出去

---

明年也请多指教。
""".trimStart()
    }
}
