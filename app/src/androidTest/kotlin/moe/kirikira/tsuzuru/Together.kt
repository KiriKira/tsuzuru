package moe.kirikira.tsuzuru

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import moe.kirikira.tsuzuru.core.Mark
import moe.kirikira.tsuzuru.data.Store
import moe.kirikira.tsuzuru.edit.BaseEdit
import moe.kirikira.tsuzuru.edit.Pane
import moe.kirikira.tsuzuru.edit.RichEdit
import moe.kirikira.tsuzuru.edit.SourceEdit
import java.io.File
import kotlin.math.abs

/**
 * The editor and the keyboard Typemore together, both as they are on a phone: every touch goes to the
 * keyboard's own window, and what arrives in the article is looked at here.
 */
class Together : Instrumentation() {
    private lateinit var act: MainActivity
    private lateinit var out: File
    private val report = StringBuilder()
    private var failed = 0
    private var phase = ""
    private val d get() = targetContext.resources.displayMetrics.density

    override fun onCreate(args: Bundle?) {
        super.onCreate(args)
        phase = args?.getString("phase").orEmpty()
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

    private fun step(name: String, f: () -> Unit) {
        say("-- $name")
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

    private fun rest(ms: Long = 400) = SystemClock.sleep(ms)

    private fun shot(name: String) {
        val b = uiAutomation.takeScreenshot()?.copy(Bitmap.Config.ARGB_8888, false) ?: return say("no screenshot $name")
        val s = Bitmap.createScaledBitmap(b, 900, b.height * 900 / b.width, true)
        File(out, "small").mkdirs()
        File(out, "small/$name.webp").outputStream().use { s.compress(Bitmap.CompressFormat.WEBP_LOSSY, 72, it) }
    }

    private fun look(v: View, c: Class<*>): View? {
        if (c.isInstance(v) && v.isShown) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) look(v.getChildAt(i), c)?.let { return it }
        return null
    }

    private inline fun <reified T : View> find(): T? = ui { look(act.window.decorView, T::class.java) as T? }

    private fun open(md: String): String {
        var id: String? = null
        ui { Store.create(md) { id = it } }
        while (id == null) rest(20)
        ui { act.open(id!!) }
        rest(900)
        return id!!
    }

    private fun body() = ui { act.editor!!.content().substringAfter("\n---\n").trim('\n') }

    // ---- fingers ----

    private var t0 = 0L

    private fun finger(what: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (what == MotionEvent.ACTION_DOWN) t0 = now
        val e = MotionEvent.obtain(t0, now, what, x, y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        // Without waiting for the app: two taps must not drift apart when the emulator is slow.
        uiAutomation.injectInputEvent(e, false)
    }

    private fun tap(x: Float, y: Float, then: Long = 120) {
        finger(MotionEvent.ACTION_DOWN, x, y)
        rest(20)
        finger(MotionEvent.ACTION_UP, x, y)
        rest(then)
    }

    private fun drag(x: Float, y: Float, tx: Float, ty: Float, ms: Long, hold: Long = 0) {
        finger(MotionEvent.ACTION_DOWN, x, y)
        val n = (ms / 12).toInt().coerceAtLeast(2)
        for (i in 1..n) {
            rest(12)
            finger(MotionEvent.ACTION_MOVE, x + (tx - x) * i / n, y + (ty - y) * i / n)
        }
        rest(hold)
        finger(MotionEvent.ACTION_UP, tx, ty)
    }

    private fun keyboardTop() = act.window.decorView.height - ui { act.host.insets.ime }

    /** Something in the keyboard's window, by what it calls itself. */
    private fun inKeyboard(names: Set<String>): Rect? {
        fun walk(n: AccessibilityNodeInfo?): Rect? {
            if (n == null) return null
            if (n.contentDescription?.toString() in names) return Rect().also { n.getBoundsInScreen(it) }
            for (i in 0 until n.childCount) walk(n.getChild(i))?.let { return it }
            return null
        }
        for (w in uiAutomation.windows) if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) walk(w.root)?.let { return it }
        return null
    }

    private val padNames = setOf("Cursor touchpad", "光标触摸板")
    private var pad = Rect()

    /** Two taps between the halves of the keyboard open its touchpad. */
    private fun openPad(): Boolean {
        inKeyboard(padNames)?.let { pad = it; return true }
        val x = act.window.decorView.width / 2f
        val y = keyboardTop() + d * 120
        tap(x, y, 90)
        tap(x, y, 900)
        // It takes its place with an animation.
        for (i in 1..20) {
            val r = inKeyboard(padNames) ?: return false
            if (r == pad) return true
            pad = r
            rest(200)
        }
        return false
    }

    /** One tap at a place of the touchpad, as parts of its size. */
    private fun poke(x: Float, y: Float, then: Long = 600) = tap(pad.left + pad.width() * x, pad.top + pad.height() * y, then)
    private fun twice(x: Float, y: Float) {
        poke(x, y, 50)
        poke(x, y, 900)
    }

    /** The emulator may be a second behind. */
    private fun until(ok: () -> Boolean) {
        for (i in 1..60) if (ok()) return else rest(50)
    }

    /** One tap, and the time it takes until the caret or the focus has moved. */
    private fun go(e: BaseEdit, x: Float, y: Float) {
        val was = sel(e) to ui { act.currentFocus }
        poke(x, y, 0)
        until { sel(e) to ui { act.currentFocus } != was }
        rest(300)
    }

    /** The same from [from], where it should lead to [want]. A slow emulator may pull the two taps apart, so it gets three tries. */
    private fun leap(name: String, e: BaseEdit, from: Int, x: Float, y: Float, want: Int) {
        for (i in 1..3) {
            put(e, from)
            poke(x, y, 50)
            poke(x, y, 0)
            until { sel(e).second == want }
            rest(500)
            if (sel(e).second == want) break
            say("   $name: ${sel(e)} at try $i")
        }
        check(name, want, sel(e).second)
    }

    /** Pulls from the middle by [dx], [dy] dp and stays there for [ms]. */
    private fun pull(dx: Int, dy: Int, ms: Long) {
        drag(pad.exactCenterX(), pad.exactCenterY(), pad.exactCenterX() + dx * d, pad.exactCenterY() + dy * d, 60, ms)
        rest(500)
    }

    // ---- what the article shows ----

    private fun sel(e: BaseEdit) = ui { e.selectionStart to e.selectionEnd }
    private fun line(e: BaseEdit) = ui { e.layout.getLineForOffset(e.selectionEnd) }
    private fun put(e: BaseEdit, at: Int) {
        ui { e.setSelection(at) }
        rest(300)
    }

    private class Frame(val t: Long, val at: Int, val x: Float, val y: Float, val scroll: Int)

    /** Where the caret was on every frame while [f] ran. */
    private fun watch(e: BaseEdit, f: () -> Unit): List<Frame> {
        val v = ArrayList<Frame>()
        val pane = ui { var p = e.parent; while (p !is Pane) p = p.parent; p }
        val caret = ui { (e.parent as ViewGroup).let { it.getChildAt(it.childCount - 1) } }
        var on = true
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(t: Long) {
                if (!on) return
                v += Frame(t / 1_000_000, e.selectionEnd, caret.translationX, caret.translationY, pane.scrollY)
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
        ui { Choreographer.getInstance().postFrameCallback(cb) }
        f()
        ui { on = false }
        return v
    }

    private fun trace(name: String, v: List<Frame>) {
        if (v.isEmpty()) return
        val b = StringBuilder()
        var last: Frame? = null
        for (f in v) {
            if (last == null || f.at != last.at || f.scroll != last.scroll) b.append(" ${f.t - v[0].t}:${f.at}@${f.x.toInt()},${f.y.toInt()}/${f.scroll}")
            last = f
        }
        say("   $name ${v.size} frames$b".take(1800))
    }

    override fun onStart() {
        super.onStart()
        out = File(targetContext.getExternalFilesDir(null), "shots").apply {
            deleteRecursively()
            mkdirs()
        }
        uiAutomation.serviceInfo = uiAutomation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS }
        act = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        rest(1500)
        when (phase) {
            "notes" -> step("notes", ::notes)
            "writing", "markdown", "split", "typing", "notes" -> step("hunt", ::hunt)
            "typing-" -> step("typing", ::typing)
            "markdown" -> step("markdown") { roam(1) }
            "split" -> step("split") { roam(2) }
            else -> step("writing") { roam(0) }
        }
        finish(if (failed == 0) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("stream", "\n$report\n${if (failed == 0) "OK" else "FAILURES: $failed"}\n")
        })
    }

    private val long = "春天的风从河面上吹过来，带着一点潮湿的泥土气味。我们沿着堤岸慢慢走，谁也没有说话。对岸的灯一盏一盏亮起来！"
    private val article = "---\ntitle: \"联动\"\n---\n\n## 小标题\n\n第一段 with English words，然后结束。这是**第二句**话！第三句？\n\n- 列表一\n- 列表二\n  - 缩进\n\n> 引用一段\n\n```kotlin\nval a = 1\nfun b() = 2\n```\n\n${long.repeat(5)}\n\n---\n\n| 一 | 二 |\n| --- | --- |\n| 三 | 四 |\n\n${long.repeat(3)}\n\n最后一段。\n"

    private fun show(e: BaseEdit) {
        ui {
            e.requestFocus()
            act.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(e, 0)
        }
        rest(1500)
    }

    private fun roam(mode: Int) {
        open(article)
        if (mode > 0) ui { act.editor!!.switch(mode) }
        rest(700)
        val e: BaseEdit = if (mode == 1) find<SourceEdit>()!! else find<RichEdit>()!!
        show(e)
        val n = "m$mode"
        shot("$n-keyboard")
        if (!openPad()) {
            failed++
            shot("$n-nopad")
            return say("FAIL no touchpad; keyboard at ${keyboardTop()}")
        }
        say("   touchpad $pad, keyboard from ${keyboardTop()}")
        shot("$n-pad")
        val text = ui { e.text.toString() }
        /** In writing mode the text ends with a line break that is not part of the article. */
        val end = if (mode == 1) text.length else text.length - 1

        val mid = text.indexOf("慢慢走") + 120
        put(e, mid)
        go(e, .93f, .5f)
        check("$n right", mid + 1, sel(e).second)
        go(e, .07f, .5f)
        go(e, .07f, .5f)
        check("$n left twice", mid - 1, sel(e).second)
        val l = line(e)
        go(e, .5f, .08f)
        check("$n up", l - 1, line(e))
        go(e, .5f, .92f)
        go(e, .5f, .92f)
        check("$n down twice", l + 1, line(e))

        put(e, mid)
        var v = watch(e) { pull(-60, 0, 900) }
        trace("slide left", v)
        check("$n slide left only goes left", true, v.zipWithNext().all { (a, b) -> b.at <= a.at } && v.last().at < mid - 2)
        v = watch(e) { pull(0, 70, 1200) }
        trace("slide down", v)
        check("$n slide down only goes down", true, v.zipWithNext().all { (a, b) -> b.at >= a.at } && v.last().at > v.first().at)

        // The finger carries the caret: it is somewhere else on almost every frame, and comes down at a letter.
        put(e, mid)
        val px = pad.exactCenterX()
        val py = pad.exactCenterY()
        v = watch(e) { drag(px, py, px + 70 * d, py, 700) }
        val moving = v.zipWithNext().count { (a, b) -> b.x != a.x }
        val most = v.zipWithNext().maxOf { (a, b) -> abs(b.x - a.x) }
        say("   carried right: moved on $moving of ${v.size} frames, at most ${most.toInt()} px at once, to ${sel(e)}")
        check("$n stays on its line when carried along it", true, v.all { it.y > v[0].y - d * 4 && it.y < v[0].y + d * 4 })
        rest(600)
        finger(MotionEvent.ACTION_DOWN, px, py)
        for (i in 1..20) {
            rest(12)
            finger(MotionEvent.ACTION_MOVE, px - 2 * d * i, py - 1.5f * d * i)
        }
        rest(200)
        shot("$n-afloat")
        finger(MotionEvent.ACTION_UP, px - 40 * d, py - 30 * d)
        rest(600)
        shot("$n-landed")

        put(e, mid)
        for (i in 1..12) if (sel(e).second < end) pull(0, 95, 1600)
        check("$n down to the end", end, sel(e).second)
        pull(0, 95, 600)
        pull(95, 0, 600)
        check("$n stays at the end", end, sel(e).second)
        check("$n keeps the focus at the end", true, ui { e.hasFocus() })
        shot("$n-end")
        // It stays below the finger on the first line, and goes to the very start when pulled there.
        for (i in 1..14) if (line(e) > 0) pull(0, -95, 1600)
        check("$n up to the first line", 0, line(e))
        for (i in 1..3) if (sel(e).second > 0) pull(-95, 0, 600)
        check("$n left to the start", 0, sel(e).second)
        pull(-95, 0, 600)
        rest(900)
        check("$n keeps the focus at the start", true, ui { e.hasFocus() })
        shot("$n-start")

        v = watch(e) { pull(95, 0, 2500) }
        trace("slide right over everything", v)
        check("$n slide right only goes right", true, v.zipWithNext().all { (a, b) -> b.at >= a.at })

        leap("$n leap to the start", e, mid, .07f, .07f, 0)
        leap("$n leap to the end", e, mid, .93f, .93f, end)
        put(e, mid)
        val k = line(e)
        leap("$n start of the line", e, mid, .04f, .5f, ui { e.layout.getLineStart(k) })
        // The last place that is still on this line.
        leap("$n end of the line", e, mid, .96f, .5f, ui { e.layout.getLineEnd(k) } - 1)

        ui {
            e.setOnKeyListener { _, code, k ->
                if (k.action == android.view.KeyEvent.ACTION_DOWN) say("   key $code at ${e.selectionStart},${e.selectionEnd}, window ${e.hasWindowFocus()}")
                false
            }
        }
        val s = text.indexOf("我们沿着")
        put(e, s + 3)
        twice(.5f, .5f)
        until { sel(e).first != sel(e).second }
        check("$n sentence", "我们沿着堤岸慢慢走，谁也没有说话。", ui { e.text.substring(e.selectionStart, e.selectionEnd) })
        shot("$n-sentence")
        go(e, .07f, .5f)
        check("$n a step leaves the selection", s to s, sel(e))

        // Over the edge: into the title and back.
        put(e, 0)
        go(e, .5f, .08f)
        say("   up from the start: focus in ${ui { act.currentFocus?.javaClass?.simpleName + " " + (act.currentFocus === e) }}")
        shot("$n-title")
        if (ui { act.currentFocus !== e }) {
            if (openPad()) {
                go(e, .5f, .92f)
                go(e, .5f, .92f)
                check("$n down from the title", true, ui { e.hasFocus() })
            } else say("   no touchpad in the title")
        }
        check("$n nothing was changed", article.substringAfter("\n---\n").trim('\n'), body())
        ui { act.leave(false) }
        rest(900)
    }

    // ---- keys ----

    /** Where the keys of the split keyboard are, on a picture of the screen that is 666.7 by 740. */
    private val keys = buildMap {
        "qwertyuiop".toList().zip(listOf(38, 87, 137, 186, 235, 431, 480, 530, 580, 629)) { c, x -> put("$c", x to 526) }
        "asdfghjkl".toList().zip(listOf(51, 98, 145, 191, 237, 430, 476, 523, 569)) { c, x -> put("$c", x to 573) }
        "zxcvbnm".toList().zip(listOf(98, 145, 191, 236, 430, 476, 523)) { c, x -> put("$c", x to 622) }
        put("del", 622 to 622)
        put(" ", 356 to 667)
        put("enter", 622 to 667)
        put("undo", 74 to 479)
        put("redo", 197 to 479)
        // Comes up after deleting.
        put("back", 601 to 480)
    }

    private fun at(k: String) = keys.getValue(k).let { (x, y) -> act.window.decorView.width * x / 666.7f to act.window.decorView.height * y / 740f }
    private fun key(k: String, then: Long = 150) = at(k).let { (x, y) -> tap(x, y, then) }
    private fun type(s: String) {
        for (c in s) key("$c")
        rest(700)
    }

    /**
     * A key, and the time until it has done what it should. The keyboard works on one thread and may be seconds behind
     * here, and what is typed in the meantime calls off an undo that still waits there.
     */
    private fun press(k: String, done: () -> Boolean) {
        val t = SystemClock.uptimeMillis()
        key(k, 0)
        var i = 0
        while (!done() && i++ < 100) rest(80)
        say("   $k: ${if (i > 100) "nothing" else "done"} after ${SystemClock.uptimeMillis() - t} ms")
        // Should it do more than that, it does so now.
        rest(700)
    }

    private fun press(k: String, want: String) = press(k) { body() == want }

    /** Deletes, whatever that changes. */
    private fun delete() {
        val was = body()
        press("del") { body() != was }
    }

    private fun typing() {
        open("---\ntitle: \"打字\"\n---\n\n## 标题\n\n- 一\n\n第一段文字在这里。\n\n最后。\n")
        val e = find<RichEdit>()!!
        show(e)
        shot("t-keyboard")
        fun find(s: String) = ui { e.text.indexOf(s) }
        fun said(name: String, want: String) {
            until { body() == want }
            check(name, want, body())
        }

        put(e, find("最后。") + 3)
        type("nihao ")
        said("pinyin", "## 标题\n\n- 一\n\n第一段文字在这里。\n\n最后。你好")
        shot("t-pinyin")
        put(e, find("一") + 1)
        key("enter", 500)
        type("shijie ")
        said("enter in a list", "## 标题\n\n- 一\n- 世界\n\n第一段文字在这里。\n\n最后。你好")
        shot("t-list")
        for (i in 1..3) delete()
        say("   three deletions: ${body()}")
        key("undo", 700)
        say("   undone once: ${body()}")
        key("undo", 700)
        say("   undone twice: ${body()}")
        key("undo", 700)
        say("   undone three times: ${body()}")

        // What only changes how it looks: the keyboard cannot see that it was undone.
        open("---\ntitle: \"样式\"\n---\n\n开头。\n\n## 标题\n\n第一段文字在这里。\n\n最后。\n")
        val b = find<RichEdit>()!!
        show(b)
        put(b, ui { b.text.indexOf("最后。") } + 3)
        type("nihao ")
        until { "你好" in body() }
        val typed = body()
        rest(1500)
        ui {
            b.setSelection(b.text.indexOf("文字"), b.text.indexOf("文字") + 2)
            b.toggle(Mark.Bold)
        }
        rest(500)
        val bold = body()
        say("   ${bold.replace("\n\n", " / ")}")
        // While something is selected the keyboard offers what can be done with it where the tools were.
        shot("t-selected")
        put(b, ui { b.selectionEnd })
        rest(600)
        shot("t-bold")
        press("undo", typed)
        check("undo takes only the bold back", typed, body())
        check("and stays there", ui { b.text.indexOf("文字") } + 2, sel(b).second)
        press("redo", bold)
        check("redo makes it bold again", bold, body())
        press("undo", typed)
        check("undo once more", typed, body())
        put(b, ui { b.text.indexOf("标题") })
        delete()
        say("   deleted at the start of the heading: ${body().replace("\n\n", " / ")}")
        shot("t-heading")
        press("undo", typed)
        check("undo makes it a heading again", typed, body())
        put(b, ui { b.text.indexOf("标题") })
        delete()
        press("back", typed)
        check("so does the button to take it back", typed, body())

        // The space bar moves the caret, the delete key deletes as far as it is pulled.
        put(b, ui { b.text.indexOf("在这里") })
        val from = sel(b).second
        val (sx, sy) = at(" ")
        var v = watch(b) { drag(sx, sy, sx - 60 * d, sy, 300, 100) }
        trace("space bar", v)
        rest(400)
        put(b, 2)
        v = watch(b) { drag(sx, sy, sx - 20 * d, sy, 100); }
        rest(300)
        v = watch(b) {
            finger(MotionEvent.ACTION_DOWN, sx, sy)
            for (i in 1..30) {
                rest(12)
                finger(MotionEvent.ACTION_MOVE, sx + minOf(i * 3, 20) * d, sy - maxOf(0, i - 8) * 3 * d)
            }
            for (i in 1..30) {
                rest(12)
                finger(MotionEvent.ACTION_MOVE, sx + 20 * d, sy - (66 - i * 4) * d)
            }
            finger(MotionEvent.ACTION_UP, sx + 20 * d, sy + 54 * d)
        }
        trace("space bar down the page", v)
        rest(400)
        say("   from 2 to ${sel(b)}")
        put(b, from)
        drag(sx, sy, sx - 60 * d, sy, 300, 100)
        until { sel(b).second < from }
        rest(400)
        check("the space bar moves the caret to the left", true, sel(b).let { it.first == it.second && it.second < from })
        check("and types nothing", typed, body())
        put(b, ui { b.text.indexOf("在这里") })
        val (dx, dy) = at("del")
        v = watch(b) { drag(dx, dy, dx - 70 * d, dy, 400, 200) }
        trace("delete key", v)
        until { body() != typed }
        rest(600)
        say("   pulled the delete key: ${body().replace("\n\n", " / ")}")
        shot("t-deleted")
        check("the delete key deletes", true, body().length < typed.length)
        press("undo", typed)
        check("undo brings it back", typed, body())
        press("redo") { body() != typed }
        press("undo", typed)
        ui {
            b.setSelection(b.text.indexOf("文字"), b.text.indexOf("文字") + 2)
            b.toggle(Mark.Bold)
        }
        rest(500)
        put(b, ui { b.text.indexOf("在这里") })
        rest(600)
        drag(dx, dy, dx - 70 * d, dy, 400, 200)
        until { body() != bold }
        rest(900)
        say("   pulled over bold letters: ${body().replace("\n\n", " / ")}")
        press("back", bold)
        check("the button brings them back in bold", bold, body())
        // Key by key, with pauses.
        put(b, ui { b.text.indexOf("在这里") })
        for (i in 1..3) delete()
        say("   three deleted: ${body().replace("\n\n", " / ")}")
        press("back", bold)
        check("the button brings back what was deleted in a row", bold, body())
        ui { act.leave(false) }
        rest(500)
    }

    /** For a while: undo of bold over and over, to catch the one that does not come. */
    private fun hunt() {
        val began = SystemClock.uptimeMillis()
        fun now() = SystemClock.uptimeMillis() - began
        for (n in 1..14) {
            open("---\ntitle: \"样式\"\n---\n\n开头。\n\n## 标题\n\n第一段文字在这里。\n\n最后。\n")
            val b = find<RichEdit>()!!
            show(b)
            put(b, ui { b.text.indexOf("最后。") } + 3)
            type("nihao ")
            val typed = body()
            rest(1500)
            val log = java.util.Collections.synchronizedList(ArrayList<String>())
            ui {
                val undo = b.onUndo
                b.onUndo = {
                    log += "${now()} app ${if (it) "redo" else "undo"}"
                    undo?.invoke(it)
                }
                val edited = b.onEdited
                b.onEdited = {
                    log += "${now()} app edited"
                    edited?.invoke()
                }
                b.setSelection(b.text.indexOf("文字"), b.text.indexOf("文字") + 2)
                b.toggle(Mark.Bold)
            }
            rest(500)
            val bold = body()
            put(b, ui { b.selectionEnd })
            if (n % 2 == 0) rest(600)
            var bad = typed == bold
            for ((k, want) in listOf("undo" to typed, "redo" to bold, "undo" to typed)) {
                log += "${now()} tap $k"
                key(k, 0)
                var i = 0
                // Looking commits what is open, which might be what hides it.
                if (n % 4 < 2) rest(900)
                while (body() != want && i++ < 40) rest(60)
                if (n % 4 < 2 && i > 0) bad = true
                log += "${now()} ${if (i > 40) "NOTHING" else "done"}"
                if (i > 40 || i > 11) bad = true
                if (i > 40) shot("h$n-$k-${log.size}")
                rest(300)
            }
            say("${if (bad) "FAIL" else "ok  "} round $n, sel ${sel(b)}, typed ${typed.takeLast(6).replace("\n", "/")}")
            if (bad) for (l in log.toList()) say("     $l")
        }
        if ("FAIL round" in report) failed++
    }

    private fun notes() {
        open("---\ntitle: \"键\"\n---\n\n第一段文字在这里。\n\n第二段。\n")
        val e = find<RichEdit>()!!
        show(e)
        shot("notes-keyboard")
        say("   key bar ${inKeyboard(setOf("Keys for this app", "当前应用的按键"))}, keyboard from ${keyboardTop()}")
        ui {
            e.setSelection(0, 3)
            e.toggle(Mark.Bold)
        }
        rest(900)
        shot("notes-bold")
        say("   ${body()}")
        ui { act.leave(false) }
    }
}
