package moe.kirikira.tsuzuru.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Canvas
import android.net.Uri
import android.provider.MediaStore
import android.text.InputType
import android.view.ContentInfo
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import moe.kirikira.tsuzuru.MainActivity
import moe.kirikira.tsuzuru.R
import moe.kirikira.tsuzuru.core.Block
import moe.kirikira.tsuzuru.core.CaretMap
import moe.kirikira.tsuzuru.core.Edit
import moe.kirikira.tsuzuru.core.FrontMatter
import moe.kirikira.tsuzuru.core.Kind
import moe.kirikira.tsuzuru.core.Mark
import moe.kirikira.tsuzuru.core.MarkdownParser
import moe.kirikira.tsuzuru.core.MarkdownWriter
import moe.kirikira.tsuzuru.core.OBJ
import moe.kirikira.tsuzuru.core.Placed
import moe.kirikira.tsuzuru.core.Typeset
import moe.kirikira.tsuzuru.core.Words
import moe.kirikira.tsuzuru.data.DocInfo
import moe.kirikira.tsuzuru.data.Images
import moe.kirikira.tsuzuru.data.Prefs
import moe.kirikira.tsuzuru.data.Store
import moe.kirikira.tsuzuru.data.Uploader
import moe.kirikira.tsuzuru.edit.BaseEdit
import moe.kirikira.tsuzuru.edit.Pane
import moe.kirikira.tsuzuru.edit.RichEdit
import moe.kirikira.tsuzuru.edit.RichText
import moe.kirikira.tsuzuru.edit.SourceEdit
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One open article. The markdown [body] is the single truth: both editors are views of it, undo is a
 * list of changes to it, and it is what gets saved.
 */
@SuppressLint("ViewConstructor")
class Editor(private val act: MainActivity, private val host: Host, info: DocInfo) : FrameLayout(act), Layer {
    val id = info.id
    private val p = host.palette
    override val view get() = this

    private var front: String
    var body: String
        private set
    private var tail = "\n"

    private val rich = RichEdit(act, RichStyle.of(act))
    private val source = SourceEdit(act, RichStyle.of(act))
    private val richPane = Pane(act, rich)
    private val sourcePane = Pane(act, source)
    private val split = Split()

    /** 0 writing, 1 markdown, 2 both. */
    var mode = info.mode
        private set
    private var active: BaseEdit = if (info.mode == 1) source else rich
    private val pane get() = if (active === rich) richPane else sourcePane
    private val other get() = if (active === rich) sourcePane else richPane

    private val title: EditText
    private val head: View
    private val segments: Segments
    private val bar: View
    private val tools = row(act)
    private val count = label(act, "", 12f, p.faint)
    private val thread = Thread()

    /** Keeps the clock readable when the top bar is away. */
    private val shade = View(act).apply { setBackgroundColor(p.page and 0xFFFFFF or (0xEB shl 24)) }
    private var find: FindBar? = null
    private lateinit var corner: ImageView
    private lateinit var undoIcon: View
    private lateinit var redoIcon: View

    private class Step(val edit: Edit, val before: Int, val after: Int)

    private val undo = ArrayDeque<Step>()
    private val redo = ArrayDeque<Step>()

    /** What is not recorded yet only takes characters away. */
    private var wiping = false

    /** When such a step was recorded last, 0 if anything else has happened since. */
    private var wiped = 0L
    private var caret = info.caret
    private var dirty = false
    private var firstEdit = 0L
    private var loading = true

    /** Blocks as shown in [rich], where each starts there, and where each sits in [body]. */
    private var blocks: List<Block> = emptyList()
    private var starts = IntArray(0)
    private var places: List<Placed> = emptyList()
    private var richStale = true
    private var sourceStale = true

    var locked = info.locked
    private var reading = info.locked || (Prefs.readFirst && info.words > 0)

    private val later = Runnable { settle() }
    private val imageWatcher: (String) -> Unit = { rich.imageChanged(it) }

    private val lit = ArrayList<Pair<ImageView, () -> Boolean>>()
    private var syncing = false
    private var arriving = false
    private val saver = Runnable { save() }
    private val counter = Executors.newSingleThreadExecutor()
    private val doubleTap = GestureDetector(act, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (!reading) return false
            if (locked) host.toast("这篇文章锁着", "解锁") { keepLocked(false) } else lock(false)
            return true
        }
    })
    private val importer = Executors.newSingleThreadExecutor()

    init {
        val md = Store.read(id)
        val end = MarkdownParser.frontMatterEnd(md)
        front = md.substring(0, end)
        body = md.substring(end)

        background = Spill(p.page)
        clipChildren = false
        isClickable = true
        // Holds the focus while nothing is being written, so the system never hands it to the text.
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = FOCUS_BEFORE_DESCENDANTS
        defaultFocusHighlightEnabled = false
        addView(split, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(thread, LayoutParams(dp(14), MATCH_PARENT))

        title = object : EditText(act) {
            override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
                if (code == KeyEvent.KEYCODE_DPAD_DOWN && selectionEnd == text.length) return intoBody()
                return super.onKeyDown(code, e)
            }
        }.apply {
            hint = "标题"
            background = null
            textSize = 27f
            typeface = Fonts.head
            fontFeatureSettings = "'lnum'"
            setTextColor(p.heading)
            setHintTextColor(p.faint)
            highlightColor = p.accentSoft
            includeFontPadding = false
            setLineSpacing(0f, 1.2f)
            textCursorDrawable = rounded(p.accent, act.d).apply { setSize(dp(2), 0) }
            // The second one tells keyboards that up and down lead somewhere, without making it a field for several lines.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE
            setOnFocusChangeListener { _, on -> if (on) pane.glide(0, true) }
            // Wraps on screen, yet Enter moves on to the article.
            setHorizontallyScrolling(false)
            maxLines = 6
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setOnEditorActionListener { _, _, _ -> intoBody() }
            setText(FrontMatter(front)["title"].orEmpty())
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable) {
                    meta { it["title"] = s.toString().replace('\n', ' ') }
                }
            })
        }

        segments = Segments(act, p, listOf(R.drawable.ic_rich, R.drawable.ic_source, if (side()) R.drawable.ic_splitside else R.drawable.ic_split), mode, listOf("写作", "Markdown", "分屏")) { switch(it) }
        addView(shade, LayoutParams(MATCH_PARENT, 0))
        head = topBar()
        addView(head, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        bar = toolbar()
        addView(bar, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        count.setPadding(dp(8), dp(2), dp(8), dp(2))
        addView(count, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))

        for (e in listOf(rich, source)) {
            val pn = if (e === rich) richPane else sourcePane
            e.onEdited = {
                pn.land()
                if (!loading) edited(e)
            }
            e.onChanging = { wipe, apart ->
                if (!loading && active === e) {
                    if (dirty && (apart || wipe != wiping)) commit()
                    wiping = wipe
                    // Undoing leads back to here, not to where something was written before.
                    if (!dirty) caret = caretInSource()
                }
            }
            e.onCaret = {
                if (!loading) {
                    if (e.hasFocus() && active !== e) activate(e)
                    pn.moveCaret()
                    if (e.hasFocus() && !arriving) pn.post { pn.follow() }
                    if (e === active) lights()
                }
            }
            e.onUndo = { if (it) redo() else undo() }
            e.onDrift = pn::drift
            pn.onScroll = { dy, user -> scrolled(pn, dy, user) }
            pn.setOnTouchListener(null)
            if (android.os.Build.VERSION.SDK_INT >= 31) e.setOnReceiveContentListener(arrayOf("image/*")) { _, c -> received(c) }
        }
        rich.onPaste = ::pasteMarkdown
        rich.onObject = ::objectTapped
        Images.watch(imageWatcher)
        Uploader.onUploaded = ::uploaded
        Uploader.openDoc = id

        arrange()
        refresh()
        loading = false
        lock(reading)
        count()
        lights()
        onLaidOut {
            // The place left last time counts, even with the caret somewhere else.
            arriving = true
            val at = min(info.anchor, body.length)
            if (at == 0) pane.scrollTo(0, 0) else pane.scrollToAnchor(toView(active, at), 0f)
            if (!hasFocus()) requestFocus()
            if (body.isBlank() && !reading) {
                if (title.text.isEmpty()) focus(title) else focusBody(body.length)
            } else active.setSelection(toView(active, min(info.caret, body.length)))
            if (body.isNotBlank()) grab(false)
            arriving = false
            thread.update()
        }
    }

    /** What this screen has to itself, which is less than the window when the list stands beside it. */
    private var span = 0

    private fun wide() = (if (span > 0) span / act.d else resources.configuration.screenWidthDp - act.host.editorLeft(mode) / act.d) >= 600

    /** Whether the two editors stand side by side rather than one above the other. */
    private fun side() = host.fold?.vertical ?: wide()

    private class Hold(val at: Int, val y: Float, val top: Boolean, val follow: Boolean)

    private var hold: Hold? = null

    /** True while [switch] looks after the place itself. */
    private var switching = false

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws)
        if (span > 0 && w != span && !loading) {
            grab()
            span = w
            post { reshape() }
        }
        span = w
        super.onMeasure(ws, hs)
    }

    /** The window became wider, narrower or half folded. Nothing is opened again, so nothing is lost. */
    fun reshape() {
        grab()
        segments.icon(2, if (side()) R.drawable.ic_splitside else R.drawable.ic_split)
        corner()
        val s = RichStyle.of(act)
        if (s.wide != rich.rich.style.wide) {
            commit()
            loading = true
            rich.apply(s)
            loading = false
        }
        split.requestLayout()
        covers()
    }

    private val keepPlace = ViewTreeObserver.OnPreDrawListener {
        settleAt()
        true
    }
    private val letGo = object : Runnable {
        override fun run() {
            // After a slow first frame this comes due before the layout that pictures asked for meanwhile.
            if (isLayoutRequested || pane.edit.isLayoutRequested) {
                postDelayed(this, 100)
                return
            }
            hold = null
            viewTreeObserver.removeOnPreDrawListener(keepPlace)
        }
    }

    /**
     * Remembers what is being read, before the text is laid out to a new width. Pictures, the list and
     * the bars each settle in their own time, so the place is kept on every frame until all have.
     */
    private fun grab(follow: Boolean = true) {
        if (switching || !isAttachedToWindow) return
        if (hold == null) {
            val at = pane.anchor().first
            hold = Hold(at, (pane.screenY(at) ?: return) - pane.coverTop, pane.scrollY == 0, follow)
            viewTreeObserver.addOnPreDrawListener(keepPlace)
        }
        removeCallbacks(letGo)
        postDelayed(letGo, 700)
    }

    private fun settleAt() {
        val h = hold ?: return
        if (pane.touching) {
            hold = null
            return
        }
        if (h.top) pane.scrollTo(0, 0) else pane.putAt(h.at, h.y + pane.coverTop)
        if (h.follow && active.hasFocus()) pane.follow(false)
        if (mode == 2) syncScroll(pane, other)
        thread.update()
    }

    /** What outlives this screen when it has to be built again. */
    class Kept internal constructor(internal val undo: List<Any>, internal val redo: List<Any>, internal val typing: Boolean)

    fun keep(): Kept {
        commit()
        return Kept(undo.toList(), redo.toList(), active.hasFocus())
    }

    fun resume(k: Kept) {
        k.undo.forEach { undo += it as Step }
        k.redo.forEach { redo += it as Step }
        lights()
        if (k.typing && !reading) post { focus(active) }
    }

    private fun onLaidOut(f: () -> Unit) {
        viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                // The observer found while detached is merged into the window's own later.
                this@Editor.viewTreeObserver.removeOnPreDrawListener(this)
                if (isAttachedToWindow) f()
                return true
            }
        })
    }

    // ---- bars ----

    private fun topBar() = row(act) {
        background = Spill(p.page)
        clipChildren = false
        isClickable = true
        corner = icon(act, R.drawable.ic_back, "返回", p) {
            if (act.host.listWidth() == 0) act.leave() else if (mode == 2) {
                act.host.begin()
                Prefs.sidebar = true
                switch(0)
            } else {
                act.host.begin()
                Prefs.sidebar = !Prefs.sidebar
                act.host.place()
            }
        }
        corner()
        addView(corner)
        addView(View(act), lp(0, 1, 1f))
        undoIcon = icon(act, R.drawable.ic_undo, "撤销", p, 40) { undo() }
        redoIcon = icon(act, R.drawable.ic_redo, "重做", p, 40) { redo() }
        addView(segments, lp(dp(138), dp(38)))
        addView(View(act), lp(0, 1, 1f))
        addView(undoIcon)
        addView(redoIcon)
        addView(icon(act, R.drawable.ic_more, "更多", p) { act.editorMenu(this@Editor) })
    }

    /** Beside the list there is nowhere to go back to, so the corner shows and hides the list instead. */
    private fun corner() {
        val beside = act.host.listWidth() > 0
        corner.setImageResource(if (beside) R.drawable.ic_sidebar else R.drawable.ic_back)
        corner.contentDescription = if (beside) "文章列表" else "返回"
        corner.tooltipText = corner.contentDescription
    }

    private fun tool(res: Int, name: String, on: () -> Boolean = { false }, f: () -> Unit) {
        val v = icon(act, res, name, p, 44) {
            performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            f()
            lights()
        }
        v.isFocusable = false
        lit += v to on
        tools.addView(v)
    }

    private fun toolbar(): View {
        fun kind(k: Kind, l: Int = 0) = active === rich && rich.block()?.let { it.kind == k && (l == 0 || it.level == l) } == true
        fun mark(m: Mark) = active === rich && m in rich.marks()
        fun wrap(m: Mark, s: String) = if (active === rich) rich.toggle(m) else source.wrap(s)
        fun line(k: Kind, l: Int, prefix: String, family: Regex) = if (active === rich) rich.setKind(k, l) else source.prefix(prefix, family)

        tool(R.drawable.ic_image, "插入图片") { pickImages() }
        tool(R.drawable.ic_bold, "加粗", { mark(Mark.Bold) }) { wrap(Mark.Bold, "**") }
        tool(R.drawable.ic_h2, "二级标题", { kind(Kind.HEADING, 2) }) { line(Kind.HEADING, 2, "## ", SourceEdit.HEAD) }
        tool(R.drawable.ic_h3, "三级标题", { kind(Kind.HEADING, 3) }) { line(Kind.HEADING, 3, "### ", SourceEdit.HEAD) }
        tool(R.drawable.ic_quote, "引用", { active === rich && (rich.block()?.quote ?: 0) > 0 }) { if (active === rich) rich.toggleQuote() else source.prefix("> ", SourceEdit.QUOTE) }
        tool(R.drawable.ic_bullet, "列表", { kind(Kind.BULLET) }) { line(Kind.BULLET, 0, "- ", SourceEdit.LIST) }
        tool(R.drawable.ic_ordered, "编号列表", { kind(Kind.ORDERED) }) { line(Kind.ORDERED, 0, "1. ", SourceEdit.LIST) }
        tool(R.drawable.ic_task, "待办", { kind(Kind.TASK) }) { line(Kind.TASK, 0, "- [ ] ", SourceEdit.LIST) }
        tool(R.drawable.ic_outdent, "减少缩进") { if (active === rich) rich.indent(-1) else source.prefix("", Regex("^ {1,2}")) }
        tool(R.drawable.ic_indent, "增加缩进") { if (active === rich) rich.indent(1) else source.prefix("  ", Regex("^(?!)")) }
        tool(R.drawable.ic_link, "链接", { active === rich && rich.linkAt() != null }) { link() }
        tool(R.drawable.ic_italic, "斜体", { mark(Mark.Italic) }) { wrap(Mark.Italic, "*") }
        tool(R.drawable.ic_strike, "删除线", { mark(Mark.Strike) }) { wrap(Mark.Strike, "~~") }
        tool(R.drawable.ic_code, "行内代码", { mark(Mark.Code) }) { wrap(Mark.Code, "`") }
        tool(R.drawable.ic_codeblock, "代码块", { kind(Kind.CODE) }) { if (active === rich) rich.setKind(Kind.CODE) else source.block("```\n\n```", 4) }
        tool(R.drawable.ic_table, "表格") { insertSource("| 列一 | 列二 | 列三 |\n| --- | --- | --- |\n|  |  |  |\n|  |  |  |", Kind.TABLE) }
        tool(R.drawable.ic_math, "公式") { insertSource("$$\n\n$$", Kind.MATH) }
        tool(R.drawable.ic_rule, "分隔线") { if (active === rich) rich.insert(listOf(Block(Kind.RULE, OBJ.toString()))) else source.block("---") }
        for (l in Prefs.snippets.lines()) {
            val name = l.substringBefore('=', "").trim()
            val text = l.substringAfter('=', "")
            if (name.isEmpty() || text.isEmpty()) continue
            tools.addView(label(act, name, 14f, p.textMuted) {
                gravity = Gravity.CENTER
                setPadding(dp(12), 0, dp(12), 0)
                press(p, dp(12).toFloat())
                tap { snippet(text) }
            }, lp(WRAP_CONTENT, dp(44)))
        }
        return row(act) {
            background = Edge()
            clipChildren = false
            isClickable = true
            setPadding(dp(6), dp(3), dp(6), dp(3))
            addView(HorizontalScrollView(act).apply {
                isHorizontalScrollBarEnabled = false
                isHorizontalFadingEdgeEnabled = true
                setFadingEdgeLength(dp(24))
                addView(tools)
            }, lp(0, WRAP_CONTENT, 1f))
            addView(icon(act, R.drawable.ic_keyboard, "收起键盘", p) { host.hideKeyboard() })
        }
    }

    /** Toolbar surface: the page colour with a hairline on top. */
    private inner class Edge : Spill(p.page) {
        private val line = android.graphics.Paint().apply { color = p.border }
        override fun draw(c: Canvas) {
            super.draw(c)
            c.drawRect(0f, 0f, bounds.right + 4000f, max(1f, act.d * .75f), line)
        }
    }

    private fun lights() {
        for ((v, on) in lit) {
            val o = on()
            if (v.isSelected != o) {
                v.isSelected = o
                v.imageTintList = android.content.res.ColorStateList.valueOf(if (o) p.accent else p.textMuted)
            }
        }
        undoIcon.alpha = if (undo.isEmpty() && !dirty) .3f else 1f
        redoIcon.alpha = if (redo.isEmpty()) .3f else 1f
    }

    // ---- layout ----

    private inner class Split : ViewGroup(act) {
        var ratio = .5f
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private var dragging = false

        init {
            setWillNotDraw(false)
            isChildrenDrawingOrderEnabled = true
        }

        override fun getChildDrawingOrder(n: Int, i: Int) = (0 until n).sortedBy { rank[getChildAt(it)] ?: 0 }[i]

        /** The first editor's share. The crease decides while the phone is half folded; typing gives the active one more. */
        private fun share(from: Int, room: Int): Float {
            val f = host.fold
            val lay = this@Editor.layoutParams as? MarginLayoutParams
            val typing = host.insets.ime > host.insets.bottom
            return when {
                f != null && f.vertical == side() && !(typing && !f.vertical) -> ((f.at - (if (f.vertical) lay?.leftMargin ?: 0 else 0) - from) / max(1f, room.toFloat())).coerceIn(.22f, .78f)
                !side() && typing && room < dp(440) -> if (active === rich) .64f else .36f
                else -> ratio
            }
        }

        override fun onMeasure(ws: Int, hs: Int) {
            val w = MeasureSpec.getSize(ws)
            val h = MeasureSpec.getSize(hs)
            setMeasuredDimension(w, h)
            val both = mode == 2
            val usable = h - if (both && !side()) max(host.insets.ime, host.insets.bottom) + (if (bar.visibility == VISIBLE) bar.measuredHeight else 0) + head.measuredHeight else 0
            val part = if (!both) 1f else if (side()) share(0, w) else share(head.measuredHeight, usable)
            for (v in listOf(richPane, sourcePane)) {
                if (v.visibility == GONE) continue
                val f = if (v === richPane) part else 1 - part
                val cw = if (both && side()) (w * f).toInt() else w
                val ch = if (both && !side()) (usable * f).toInt() else h
                val pad = max(dp(if (cw >= dp(420)) 32 else 20), (cw - dp(740)) / 2)
                if (v.edit.paddingLeft != pad) {
                    v.pad(pad)
                    if (title.parent === v.getChildAt(0)) title.setPadding(pad, dp(10), pad, 0)
                }
                v.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY))
            }
        }

        private val edge get() = if (side()) richPane.right else richPane.bottom

        override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val y0 = if (mode == 2 && !side()) head.measuredHeight else 0
            if (richPane.visibility != GONE) richPane.layout(0, y0, richPane.measuredWidth, y0 + richPane.measuredHeight)
            val x = if (mode == 2 && side()) richPane.measuredWidth else 0
            val y = if (mode == 2 && !side()) richPane.bottom else 0
            if (sourcePane.visibility != GONE) sourcePane.layout(x, y, x + sourcePane.measuredWidth, y + sourcePane.measuredHeight)
            for (s in shots) s.ghost.place(r - l, b - t)
        }

        override fun drawChild(c: Canvas, v: View, time: Long): Boolean {
            val n = c.save()
            c.translate(v.translationX, v.translationY)
            c.clipRect(v.left, v.top, v.right, v.bottom)
            c.translate(-v.translationX, -v.translationY)
            return super.drawChild(c, v, time).also { c.restoreToCount(n) }
        }

        override fun dispatchDraw(c: Canvas) {
            // What leaves or arrives on the left does so behind the list, not over it.
            c.clipRect(0f, 0f, width + abs(slip), height.toFloat())
            super.dispatchDraw(c)
            val parted = line
            if (mode != 2 && parted == null) return
            val across = if (parted != null) lineSide else side()
            paint.color = p.border
            val e = parted ?: edge.toFloat()
            val t = act.d
            if (across) c.drawRect(e, 0f, e + t, height.toFloat(), paint) else c.drawRect(-slip, e, width.toFloat(), e + t, paint)
            paint.color = p.faint
            val cx = if (across) e else width / 2f
            val cy = if (across) height / 2f else e
            val a = dp(14).toFloat()
            val k = dp(2).toFloat()
            if (across) c.drawRoundRect(cx - k, cy - a, cx + k, cy + a, k, k, paint) else c.drawRoundRect(cx - a, cy - k, cx + a, cy + k, k, k, paint)
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (mode != 2 || e.actionMasked != MotionEvent.ACTION_DOWN) return dragging
            val at = if (side()) e.x else e.y
            val mid = abs((if (side()) e.y - height / 2f else e.x - width / 2f)) < dp(60)
            dragging = mid && abs(at - edge) < dp(18)
            return dragging
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!dragging) return false
            val base = if (side()) 0 else richPane.top
            val full = if (side()) width else richPane.height + sourcePane.height
            ratio = (((if (side()) e.x else e.y) - base) / full).coerceIn(.22f, .78f)
            requestLayout()
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) dragging = false
            return true
        }
    }

    // ---- from one layout to the next ----

    /** A pane as it was before the layout changed, in the coordinates of the window. */
    private class Shot(val pane: Pane, val left: Float, val top: Float, val text: Float, val ghost: Ghost) {
        /** The pane that takes its place, null when it leaves. */
        var heir: Pane? = null
    }

    private var shots: List<Shot> = emptyList()
    private val rank = HashMap<View, Int>()
    private var wasMode = 0
    private var wasSide = false
    private var wasAt: Map<View, Float> = emptyMap()

    /** How far this whole screen is from its place. What should stand still goes the other way. */
    private var slip = 0f
    private var line: Float? = null
    private var lineSide = false

    private fun shown() = listOf(richPane, sourcePane).filter { it.visibility == VISIBLE }

    private fun pieces() = listOf(head, bar).flatMap { g -> (0 until (g as ViewGroup).childCount).map { g.getChildAt(it) } }

    /** Where [v] is, or with [moved] false will be, from the left edge of the window. */
    private fun x(v: View, moved: Boolean): Float {
        var at = 0f
        var n: View = v
        while (true) {
            at += n.left + if (moved) n.translationX else 0f
            if (n === this) return at
            n = n.parent as? View ?: return at
        }
    }

    /** Remembers what is on screen, before anything changes. */
    fun pose() {
        val now = if (width == 0) emptyList() else shown().filter { it.width > 0 }.map {
            val at = x(it, true)
            Shot(it, at, it.top + it.translationY, at + it.edit.paddingLeft, Ghost(it, if (it === sourcePane && mode == 2) p.desk else p.page))
        }
        val at = pieces().associateWith { x(it, true) }
        val across = side()
        arrive()
        wasMode = mode
        wasSide = across
        wasAt = at
        shots = now
        for (s in now) {
            s.ghost.visibility = INVISIBLE
            split.addView(s.ghost)
        }
    }

    /** The new layout is there. Finds out what became of each pane. */
    fun depart() {
        val here = shown()
        rank.clear()
        for (v in here) rank[v] = if (v === sourcePane) 2 else 0
        for (s in shots) {
            s.heir = if (s.pane in here) s.pane else if (wasMode != 2 && mode != 2) here.first() else null
            rank[s.ghost] = s.heir?.let { rank[it]!! + 1 } ?: 10
            // One that leaves to the left or to the top must not cover what it makes room for.
            s.ghost.spill = s.heir != null || s.pane === sourcePane
            s.ghost.place(split.width, split.height)
            s.ghost.visibility = VISIBLE
        }
        for (v in here) if (shots.none { it.heir === v }) rank[v] = 10
        split.invalidate()
    }

    /** Everything at [k] of its way, with this screen still [off] from its place. */
    fun travel(k: Float, off: Float) {
        slip = off
        translationX = off
        count.translationX = -dp(12) - off
        val across = side()
        val zero = left + off
        line = null
        // Its alpha is its own: it shows itself on scrolling and goes away again.
        if (wasMode == 2 && mode != 2) thread.transitionAlpha = k
        for (s in shots) {
            val g = s.ghost
            val v = s.heir
            if (v != null) {
                val text = x(v, false) + v.edit.paddingLeft
                val move = s.text + (text - s.text) * k
                // The text stays at its height when only the kind of editor changes.
                val down = if (wasMode == mode) (v.top - s.top) * k else 0f
                v.translationX = move - text - off
                v.translationY = if (wasMode == mode) s.top + down - v.top else 0f
                g.translationX = s.left + move - s.text - zero
                g.translationY = s.top + down
                g.alpha = max(0f, 1 - k * 1.6f)
                continue
            }
            val first = s.pane === richPane
            if (wasSide) {
                g.translationX = s.left + (if (first) left - s.left - g.w else host.width - s.left) * k - zero
                g.translationY = s.top
            } else {
                g.translationX = s.left - zero
                g.translationY = s.top + (if (first) -s.top - g.h else height - s.top) * k
            }
            lineSide = wasSide
            line = if (wasSide) g.translationX + (if (first) g.w else 0) else g.translationY + (if (first) g.h else 0)
        }
        for (v in shown()) {
            if (shots.isEmpty() || shots.any { it.heir === v }) continue
            val away = (if (v === richPane) -1 else 1) * (1 - k)
            v.translationX = (if (across) v.width * away else 0f) - off
            v.translationY = if (across) 0f else v.height * away
            lineSide = across
            line = if (across) v.left + v.translationX + (if (v === richPane) v.width else 0) else v.top + v.translationY + (if (v === richPane) v.height else 0)
        }
        if (mode == 2 && line == null) {
            lineSide = across
            line = if (across) sourcePane.left + sourcePane.translationX else richPane.bottom + richPane.translationY
        }
        for ((v, from) in wasAt) v.translationX = (from - x(v, false)) * (1 - k) - off
        split.invalidate()
    }

    /** Takes its place at once. */
    fun arrive() {
        slip = 0f
        translationX = 0f
        count.translationX = -dp(12).toFloat()
        for (s in shots) split.removeView(s.ghost)
        shots = emptyList()
        rank.clear()
        line = null
        thread.transitionAlpha = 1f
        for (v in listOf(richPane, sourcePane)) {
            v.translationX = 0f
            v.translationY = 0f
        }
        for (v in wasAt.keys) v.translationX = 0f
        wasAt = emptyMap()
        split.invalidate()
    }

    private fun arrange() {
        for (v in listOf(richPane, sourcePane)) if (v.parent == null) split.addView(v)
        richPane.visibility = if (mode == 1) GONE else VISIBLE
        sourcePane.visibility = if (mode == 0) GONE else VISIBLE
        richPane.setBackgroundColor(p.page)
        sourcePane.setBackgroundColor(if (mode == 2) p.desk else p.page)
        // The text runs on beneath the word count, so it sits on a scrap of the same paper.
        count.background = rounded((if (mode == 2) p.desk else p.page) and 0xFFFFFF or (0xEB shl 24), dp(10).toFloat())
        val first = if (mode == 1) sourcePane else richPane
        val column = first.getChildAt(0) as LinearLayout
        if (title.parent !== column) {
            (title.parent as? ViewGroup)?.removeView(title)
            first.header(title)
            title.setPadding(first.edit.paddingLeft, dp(10), first.edit.paddingLeft, 0)
        }
        thread.visibility = if (mode == 2) GONE else VISIBLE
        covers()
    }

    private var tight = false
    private val barHeight get() = if (bar.visibility == VISIBLE) bar.height else 0

    /** Called on every frame of the keyboard animation. */
    fun covers() {
        val i = host.insets
        val low = max(i.ime, i.bottom)
        val left = if ((layoutParams as? MarginLayoutParams)?.leftMargin ?: 0 > 0) 0 else i.left
        if (shade.layoutParams.height != i.top) {
            shade.layoutParams.height = i.top
            shade.requestLayout()
        }
        head.setPadding(dp(6) + left, i.top + dp(4), dp(6) + i.right, dp(4))
        val keys = i.ime > i.bottom && !reading
        val show = keys && !title.hasFocus()
        if ((bar.visibility == VISIBLE) != show) {
            bar.visibility = if (show) VISIBLE else GONE
            if (mode == 2) split.requestLayout()
        }
        bar.translationY = -low.toFloat()
        count.translationY = -low - dp(10).toFloat()
        count.translationX = -dp(12) - slip
        count.visibility = if (keys || find != null) GONE else VISIBLE
        find?.translationY = 0f
        // Unfolded and typing, little height is left: the top bar makes room and comes back on scrolling up.
        val short = keys && find == null && !(mode == 2 && !side()) && height > 0 && height - i.ime < dp(450)
        if (short != tight) {
            tight = short
            head.animate().translationY(if (short) -head.height.toFloat() else 0f).setDuration(180).setInterpolator(EASE).start()
        }
        val lid = if (short) i.top else (if (head.height > 0) head.height else dp(46) + i.top) + (find?.height ?: 0)
        val stacked = mode == 2 && !side()
        for (v in listOf(richPane, sourcePane)) {
            val ct = if (stacked) 0 else lid
            val cb = if (stacked) 0 else low + barHeight
            v.coverTop = ct
            v.coverBottom = cb
            val column = v.getChildAt(0)
            // Half a screen to spare, so the last line never has to sit at the bottom edge.
            val end = if (stacked) dp(60) else cb + (resources.displayMetrics.heightPixels * .35f).toInt()
            if (column.paddingTop != ct + dp(8)) column.setPadding(0, ct + dp(8), 0, 0)
            val topPad = if (title.parent === column) dp(18) else dp(4)
            if (v.edit.paddingTop != topPad || v.edit.paddingBottom < end || v.edit.paddingBottom > end + dp(400)) v.edit.setPadding(v.edit.paddingLeft, topPad, v.edit.paddingRight, end)
        }
        if (stacked) split.requestLayout()
        if (i.ime > 0) {
            pane.follow(false)
            // New padding throws the text's layout away, and the caret's place with it, until the next one.
            if (!seeking && (split.isLayoutRequested || bar.isLayoutRequested)) {
                seeking = true
                onLaidOut {
                    seeking = false
                    val cb = max(host.insets.ime, host.insets.bottom) + barHeight
                    if (!(mode == 2 && !side()) && pane.coverBottom != cb) covers()
                    pane.follow(false)
                }
            }
        }
    }

    private var seeking = false

    private fun scrolled(pn: Pane, dy: Int, user: Boolean) {
        if (mode != 2 || side()) {
            if (find == null && pn === pane) {
                val max = head.height.toFloat()
                head.translationY = if (pn.scrollY < head.height) 0f else if (user) (head.translationY - dy).coerceIn(-max, 0f) else head.translationY
            }
        }
        thread.update()
        if (mode == 2 && user && !syncing) syncScroll(pn, if (pn === richPane) sourcePane else richPane)
    }

    private fun blockTop(v: Pane, i: Int): Float {
        val e = v.edit
        val l = e.layout ?: return 0f
        val base = (e.parent as View).top + e.extendedPaddingTop
        if (i >= blocks.size) return base + l.height.toFloat()
        val o = if (e === rich) starts[i] else places[i].start
        return base + l.getLineTop(l.getLineForOffset(min(o, e.text.length))).toFloat()
    }

    /** Lines the two editors up block by block, not by percentage. */
    private fun syncScroll(from: Pane, to: Pane) {
        if (blocks.isEmpty() || dirty) return
        val y = from.scrollY + from.coverTop.toFloat() + from.height * .25f
        var lo = 0
        var hi = blocks.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (blockTop(from, mid) <= y) lo = mid else hi = mid - 1
        }
        val a = if (lo == 0 && blockTop(from, 0) > y) 0f else blockTop(from, lo)
        val b = if (a == 0f) blockTop(from, 0) else blockTop(from, lo + 1)
        val part = ((y - a) / max(1f, b - a)).coerceIn(0f, 1f)
        val ta = if (a == 0f) 0f else blockTop(to, lo)
        val tb = if (a == 0f) blockTop(to, 0) else blockTop(to, lo + 1)
        syncing = true
        to.scrollTo(0, (ta + part * (tb - ta) - to.coverTop - to.height * .25f).toInt())
        syncing = false
    }

    // ---- the document ----

    private fun lead() = if (front.isNotEmpty()) "\n" else ""

    private fun edited(e: BaseEdit) {
        if (active !== e) activate(e)
        val now = System.currentTimeMillis()
        if (!dirty) firstEdit = now
        dirty = true
        removeCallbacks(later)
        // A pause ends an undo step; while typing without one, work is still saved every two seconds.
        postDelayed(later, if (now - firstEdit > 2000) 0 else if (mode == 2) 140 else 380)
        lights()
    }

    /** Half-typed pinyin is not worth a save or an undo step, unless it stays that way. */
    private fun settle() {
        if (active.composing && System.currentTimeMillis() - firstEdit < 6000) postDelayed(later, 380) else commit()
    }

    /** Reads the active editor into [body], records the change and passes it on. */
    fun commit() {
        removeCallbacks(later)
        if (!dirty) return
        dirty = false
        val next = if (active === rich) readRich() else source.text.toString()
        val e = Edit.between(body, next)
        if (e == null) {
            lights()
            return
        }
        val was = body
        body = next
        if (active === source) map(MarkdownParser.parse(body).let { tail = it.tail; it.blocks }, false)
        val at = caretInSource()
        val now = System.currentTimeMillis()
        val last = undo.lastOrNull()
        // Deleting goes on key by key with pauses in between, and comes back in one.
        if (last != null && wiping && now - wiped < 8000 && e.start <= last.edit.start + last.edit.inserted.length && e.start + e.removed.length >= last.edit.start) {
            undo.removeLast()
            Edit.between(last.edit.undo(was), next)?.let { undo.addLast(Step(it, last.before, at)) }
        } else undo.addLast(Step(e, caret, at))
        wiped = if (wiping) now else 0
        if (undo.size > 500) undo.removeFirst()
        redo.clear()
        caret = at
        save()
        if (active === rich) {
            sourceStale = true
            if (mode == 2) showSource()
        } else {
            richStale = true
            if (mode == 2) showRich()
        }
        count()
        lights()
        thread.update()
    }

    private fun readRich(): String {
        val r = rich.read()
        val w = MarkdownWriter.write("", r.blocks, tail, lead())
        blocks = r.blocks
        starts = r.starts
        places = w.places
        return w.md
    }

    private fun map(list: List<Block>, shown: Boolean) {
        blocks = list
        places = MarkdownWriter.write("", list, tail, lead()).places
        if (shown) starts = rich.read().starts
    }

    private fun showRich() {
        val d = MarkdownParser.parse(body)
        tail = d.tail
        rich.show(d.blocks)
        richStale = false
        val r = rich.read()
        blocks = r.blocks
        starts = r.starts
        places = MarkdownWriter.write("", r.blocks, tail, lead()).places
    }

    private fun showSource() {
        source.show(body)
        sourceStale = false
    }

    private fun refresh() {
        // The rich side goes first: it also works out where every block is.
        if (mode != 1 && richStale) showRich() else if (mode == 1) map(MarkdownParser.parse(body).let { tail = it.tail; it.blocks }, false)
        if (mode != 0 && sourceStale) showSource()
    }

    private fun toView(e: BaseEdit, at: Int): Int {
        if (e === source) return at.coerceIn(0, source.text.length)
        if (blocks.isEmpty() || starts.size != blocks.size) return 0
        var i = places.indexOfLast { it.start <= at }
        if (i < 0) i = 0
        val s = body.substring(places[i].start, min(places[i].end, body.length))
        return (starts[i] + CaretMap.toText(blocks[i], s, at - places[i].start)).coerceIn(0, rich.text.length)
    }

    private fun toSource(offset: Int): Int {
        if (blocks.isEmpty() || starts.size != blocks.size) return body.length
        var i = starts.indexOfLast { it <= offset }
        if (i < 0) i = 0
        val s = body.substring(places[i].start, min(places[i].end, body.length))
        return places[i].start + CaretMap.toSource(blocks[i], s, offset - starts[i])
    }

    private fun caretInSource() = if (active === source) source.selectionEnd else toSource(rich.selectionEnd)

    private fun undo() {
        commit()
        wiped = 0
        val s = undo.removeLastOrNull() ?: return
        redo.addLast(s)
        become(s.edit.undo(body), s.before)
    }

    private fun redo() {
        commit()
        wiped = 0
        val s = redo.removeLastOrNull() ?: return
        undo.addLast(s)
        become(s.edit.apply(body), s.after)
    }

    private fun become(md: String, at: Int) {
        body = md
        richStale = true
        sourceStale = true
        refresh()
        caret = at.coerceIn(0, body.length)
        active.setSelection(toView(active, caret))
        save()
        count()
        lights()
        pane.post { pane.follow() }
    }

    /** One undoable change made by a command rather than by typing. */
    fun replaceBody(md: String, at: Int = caret) {
        commit()
        val e = Edit.between(body, md) ?: return
        wiped = 0
        undo.addLast(Step(e, caret, at))
        redo.clear()
        become(md, at)
    }

    private fun full() = front + body

    fun content(): String {
        commit()
        return full()
    }

    private fun save() = Store.save(id, full())

    fun meta(f: (FrontMatter) -> Unit) {
        val fm = FrontMatter(front)
        f(fm)
        val n = fm.render()
        if (n == front) return
        if (front.isEmpty() && !body.startsWith("\n")) body = "\n" + body
        front = n
        if (title.text.toString() != fm["title"].orEmpty() && !title.hasFocus()) title.setText(fm["title"].orEmpty())
        removeCallbacks(saver)
        postDelayed(saver, 400)
    }

    fun frontMatter() = FrontMatter(front)

    fun restore(md: String) {
        commit()
        Store.io.execute { Store.snapshot(id, full(), true) }
        val end = MarkdownParser.frontMatterEnd(md)
        front = md.substring(0, end)
        title.setText(FrontMatter(front)["title"].orEmpty())
        replaceBody(md.substring(end), 0)
        save()
    }

    fun typeset() {
        commit()
        val d = MarkdownParser.parse(body)
        val next = MarkdownWriter.write("", Typeset.apply(d), d.tail, lead()).md
        if (next == body) host.toast("已经很整齐了") else {
            replaceBody(next, min(caret, next.length))
            host.toast("中英文之间补上了空格", "撤销") { undo() }
        }
    }

    private fun count() {
        val list = blocks
        if (counter.isShutdown) return
        counter.execute {
            val n = list.sumOf { if (it.kind.isObject) 0 else Words.count(it.text) }
            post { count.text = "$n 字" }
        }
    }

    fun outline(): List<Triple<Int, String, Int>> {
        commit()
        return blocks.mapIndexedNotNull { i, b -> if (b.kind == Kind.HEADING) Triple(b.level, b.text, places[i].start) else null }
    }

    fun jump(at: Int) {
        val o = toView(active, at)
        if (active === rich) rich.reveal(o)
        active.setSelection(o)
        val r = active.caretRect(o) ?: return
        pane.glide((r.top + (active.parent as View).top - pane.coverTop - dp(40)).toInt().coerceAtLeast(0), true)
    }

    // ---- modes ----

    private fun activate(e: BaseEdit) {
        commit()
        active = e
        caret = caretInSource()
        if (mode == 2) split.requestLayout()
        lights()
    }

    fun switch(to: Int) {
        if (to == mode) return
        commit()
        val typing = active.hasFocus()
        val naming = title.hasFocus()
        // Of two editors the one that stays is the one to keep still, unless the other is being written in.
        val seen = if (mode == 2 && !typing) (if (to == 1) source else rich) else active
        val from = if (seen === rich) richPane else sourcePane
        val top = from.scrollY == 0
        // What the eye is on: the caret while typing, otherwise the top of the page.
        val own = if (typing) active.selectionEnd else from.anchor().first
        val at = if (seen === source) own else toSource(own)
        val y = from.screenY(own)?.plus(from.top) ?: 0f
        act.host.begin()
        mode = to
        switching = true
        act.host.place()
        if (segments.selected != to) segments.select(to)
        val next = if (to == 0) rich else if (to == 1) source else active
        refresh()
        if (!typing && !naming) requestFocus()
        active = next
        arrange()
        split.requestLayout()
        if (typing) next.requestFocus() else if (naming) title.requestFocus()
        next.setSelection(toView(next, if (typing) at else min(caret, body.length)))
        if (!tight) head.animate().translationY(0f).setDuration(160).start()
        onLaidOut {
            if (top && !typing) pane.scrollTo(0, 0) else pane.putAt(toView(next, at), y - pane.top)
            if (to == 2) syncScroll(pane, other)
            switching = false
            covers()
            thread.update()
        }
        Store.place(id, at, at, mode)
        lights()
    }

    // ---- reading and locking ----

    fun lock(on: Boolean) {
        reading = on
        for (e in listOf(rich, source, title)) {
            e.isFocusable = !on
            e.isFocusableInTouchMode = !on
            e.isCursorVisible = !on
            if (on) e.clearFocus()
        }
        if (on) host.hideKeyboard()
    }

    fun keepLocked(on: Boolean) {
        locked = on
        Store.flag(id, "locked", if (on) 1 else 0)
        lock(on)
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (reading) doubleTap.onTouchEvent(e)
        return super.dispatchTouchEvent(e)
    }

    private fun focus(v: EditText) {
        v.requestFocus()
        v.post { act.getSystemService(InputMethodManager::class.java).showSoftInput(v, 0) }
    }

    private fun focusBody(at: Int) {
        active.setSelection(toView(active, at))
        focus(active)
    }

    private fun intoBody(): Boolean {
        active.setSelection(0)
        focus(active)
        return true
    }

    // ---- inserting ----

    private fun insertSource(md: String, kind: Kind) {
        if (active === source) {
            source.block(md, if (kind == Kind.MATH) 3 else 2)
            return
        }
        objectSheet(md, kind) { if (it.isNotBlank()) rich.insert(MarkdownParser.parse(it + "\n").blocks.map { b -> b.copy(origin = null) }) }
    }

    private fun objectTapped(b: Block, offset: Int) {
        if (reading) return
        if (b.kind == Kind.IMAGE) return imageSheet(b, offset)
        objectSheet(b.data, b.kind) { md ->
            rich.replaceObject(offset, if (md.isBlank()) emptyList() else MarkdownParser.parse(md.trimEnd() + "\n").blocks.map { it.copy(origin = null) })
        }
    }

    private fun objectSheet(md: String, kind: Kind, done: (String) -> Unit) {
        val s = Sheet(host, when (kind) {
            Kind.TABLE -> "表格"
            Kind.MATH -> "公式"
            else -> "Markdown 原文"
        })
        val tex = kind == Kind.MATH
        val f = s.input(if (tex) "LaTeX" else "源码", if (tex) "E = mc^2" else "", if (tex) md.trim().removeSurrounding("$$").trim() else md, lines = 5, mono = true)
        val preview = ImageView(act)
        s.body.addView(preview, lp(MATCH_PARENT, WRAP_CONTENT).m(0, dp(16)))
        fun value() = f.text.toString().let { if (tex && it.isNotBlank()) "$$\n${it.trim()}\n$$" else it }
        fun draw() {
            val w = s.body.width - s.body.paddingLeft - s.body.paddingRight
            if (w <= 0) return
            val parsed = MarkdownParser.parse(value() + "\n").blocks
            val ok = parsed.size == 1 && parsed[0].kind.isObject
            preview.setImageBitmap(if (ok) snapshot(parsed, w) else null)
        }
        f.addTextChangedListener(After { draw() })
        s.buttons(
            button(act, if (md.isBlank() || md == "$$\n\n$$") "取消" else "删除", p) { s.close { if (md.isNotBlank() && md != "$$\n\n$$") done("") } },
            button(act, "完成", p, true) { s.close { done(value()) } },
        )
        s.open()
        s.post { draw() }
    }

    private fun snapshot(blocks: List<Block>, w: Int): android.graphics.Bitmap {
        val style = RichStyle.of(act)
        val rt = RichText(style, moe.kirikira.tsuzuru.edit.Frame(w, w), Images.screen)
        val t = rt.build(blocks)
        val l = android.text.StaticLayout.Builder.obtain(t, 0, t.length - 1, rich.paint, w).setIncludePad(false).build()
        val b = android.graphics.Bitmap.createBitmap(w, max(1, l.height), android.graphics.Bitmap.Config.ARGB_8888)
        l.draw(Canvas(b))
        return b
    }

    private fun imageSheet(b: Block, offset: Int) {
        val img = b.image!!
        val s = Sheet(host, "图片")
        val row = if (img.url.startsWith("local:")) Store.image(img.url.substring(6).substringBefore('.')) else null
        if (row != null && row.url == null) {
            s.note(if (Prefs.imageHost() == null) "还没有设置图床，图片先存在这台手机上。" else if (row.stuck) "图床拒绝了这张图片：${row.error}" else "还没有上传" + (row.error?.let { "（$it）" } ?: "") + "，有网络时会自动再试。", p.accent)
        }
        val alt = s.input("说明文字", "图片加载不出来时显示", img.alt)
        val cap = s.input("图注", "显示在图片下方", img.title.orEmpty())
        s.buttons(
            button(act, "删除", p) { s.close { rich.replaceObject(offset, emptyList()) } },
            button(act, "完成", p, true) {
                val n = img.copy(alt = alt.text.toString(), title = cap.text.toString().ifBlank { null })
                s.close { if (n != img) rich.replaceObject(offset, listOf(b.copy(image = n, origin = null))) }
            },
        )
        if (row != null && row.url == null) s.buttons(if (Prefs.imageHost() == null) button(act, "设置图床", p) { s.close { act.hostSettings() } } else button(act, "现在重试", p) { s.close { Uploader.kick(true) } })
        s.open()
    }

    private fun link() {
        val a = min(active.selectionStart, active.selectionEnd)
        val z = max(active.selectionStart, active.selectionEnd)
        val found = if (active === rich) rich.linkAt() else null
        val from = found?.second?.first ?: a
        val to = found?.second?.let { it.last + 1 } ?: z
        val s = Sheet(host, "链接")
        val clip = act.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.takeIf { found == null && it.itemCount > 0 }?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
        val url = s.input("网址", "https://", found?.first?.url ?: clip.takeIf { it.startsWith("http") && !it.contains(Regex("\\s")) }.orEmpty())
        url.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        val text = s.input("文字", "留空就显示网址", active.text.substring(from, to).replace("\n", " "))
        val cancel = if (found != null) button(act, "取消链接", p) { s.close { rich.setLink(from, to, rich.text.substring(from, to), "") } } else button(act, "取消", p) { s.close() }
        s.buttons(cancel, button(act, "完成", p, true) {
            val u = url.text.toString().trim()
            val t = text.text.toString().ifBlank { u }
            s.close {
                if (u.isNotEmpty()) {
                    if (active === rich) rich.setLink(from, to, t, u) else {
                        source.setSelection(from, to)
                        source.insert("[$t]($u)")
                    }
                }
                focus(active)
            }
        })
        s.open()
        focus(url)
    }

    private fun snippet(raw: String) {
        var t = raw.replace("\\n", "\n")
        val now = ZonedDateTime.now()
        // Android, unlike desktop Java, refuses a pattern with a bare closing brace.
        t = Regex("\\{([^{}|]+)\\}").replace(t) {
            try {
                now.format(DateTimeFormatter.ofPattern(it.groupValues[1], Locale.CHINA))
            } catch (_: RuntimeException) {
                // Not a pattern after all, or one that asks for something a moment does not have.
                it.value
            }
        }
        val at = t.indexOf("{|}")
        t = t.replace("{|}", "")
        if (active === source) source.insert(t, if (at < 0) t.length else at)
        else if (t.contains('\n')) {
            val b = MarkdownParser.parse(t).blocks.map { it.copy(origin = null) }
            if (b.firstOrNull()?.kind == Kind.SUMMARY && b.count { it.kind == Kind.SUMMARY } == 1) rich.insertFold(b) else pasteMarkdown(t)
        } else {
            val s = min(rich.selectionStart, rich.selectionEnd)
            rich.text.replace(s, max(rich.selectionStart, rich.selectionEnd), t)
            rich.setSelection(s + if (at < 0) t.length else at)
        }
    }

    /** Pasted markdown is spliced into the source, where it means exactly what it says. */
    private fun pasteMarkdown(t: String) {
        commit()
        val a = toSource(min(rich.selectionStart, rich.selectionEnd))
        val z = toSource(max(rich.selectionStart, rich.selectionEnd)).coerceAtLeast(a)
        val block = t.contains('\n')
        val pre = body.substring(0, a)
        val post = body.substring(z)
        val x = if (!block) t else
            (if (pre.isBlank() || pre.endsWith("\n\n")) "" else "\n\n") + t.trim('\n').replace("\r", "") + (if (post.isBlank() || post.startsWith("\n")) "" else "\n\n")
        replaceBody(pre + x + post, a + x.length)
    }

    private fun pickImages() {
        val i = if (android.os.Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*").putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, min(30, MediaStore.getPickImagesMaxLimit()))
        else Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        act.launch(i) { data ->
            val clip = data?.clipData
            val list = if (clip != null) List(clip.itemCount) { clip.getItemAt(it).uri } else listOfNotNull(data?.data)
            addImages(list)
        }
    }

    private fun received(c: ContentInfo): ContentInfo? {
        val items = List(c.clip.itemCount) { c.clip.getItemAt(it) }
        val rest = items.filter { it.uri == null }
        addImages(items.mapNotNull { it.uri })
        if (rest.size == items.size) return c
        if (rest.isEmpty()) return null
        val clip = android.content.ClipData(c.clip.description, rest[0]).apply { rest.drop(1).forEach { addItem(it) } }
        return ContentInfo.Builder(c).setClip(clip).build()
    }

    fun addImages(list: List<Uri>) {
        if (list.isEmpty()) return
        importer.execute {
            val rows = list.mapNotNull {
                try {
                    Images.import(it)
                } catch (e: Exception) {
                    null
                }
            }
            post {
                if (rows.size < list.size) host.toast("${list.size - rows.size} 张图片读不出来")
                if (rows.isEmpty()) return@post
                // Pictures picked together become one album.
                if (active === rich) rich.insert(rows.mapIndexed { i, r -> Block(Kind.IMAGE, OBJ.toString(), image = Mark.Image(r.url ?: r.local, ""), album = i > 0) })
                else source.block(rows.joinToString("\n") { "![](${it.url ?: it.local})" })
                if (rows.any { it.url == null }) {
                    for (r in rows) if (r.url == null) Images.badges.putIfAbsent(r.local, Images.Upload.WAITING)
                    Uploader.kick()
                }
            }
        }
    }

    private fun uploaded(local: String, url: String) {
        if (!body.contains(local) && !dirty) return
        if (active.composing) {
            postDelayed({ uploaded(local, url) }, 800)
            return
        }
        commit()
        if (!body.contains(local)) return
        val at = caret
        val next = body.replace(local, url)
        val shift = Regex(Regex.escape(local)).findAll(body.substring(0, min(at, body.length))).count() * (url.length - local.length)
        // The same picture is already on screen; only its address changes.
        rich.replaceUrl(local, url)
        wiped = 0
        undo.addLast(Step(Edit.between(body, next)!!, at, at + shift))
        body = next
        if (mode != 1) readRich() else map(MarkdownParser.parse(body).blocks, false)
        sourceStale = true
        if (mode != 0) showSource()
        if (mode == 1) richStale = true
        caret = at + shift
        save()
        lights()
    }

    // ---- find ----

    fun openFind() {
        if (find != null) return
        val f = FindBar(act, p, { active }, { o -> jumpTo(o) }, { closeFind() })
        find = f
        addView(f, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        head.translationY = 0f
        f.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> post { covers() } }
        post {
            f.y = head.height.toFloat()
            focus(f.query)
        }
    }

    private fun jumpTo(o: Int) {
        if (active === rich) rich.reveal(o)
        val r = active.caretRect(o) ?: return
        val y = r.top + (active.parent as View).top
        pane.glide((y - pane.coverTop - (pane.height - pane.coverTop - pane.coverBottom) * .3f).toInt().coerceAtLeast(0), true)
    }

    private fun closeFind() {
        find?.let { removeView(it) }
        find = null
        for (e in listOf(rich, source)) {
            e.hits = emptyList()
            e.invalidate()
        }
        host.hideKeyboard()
        covers()
    }

    // ---- life ----

    fun pause() {
        commit()
        removeCallbacks(saver)
        save()
        Store.place(id, caretInSource(), if (pane.scrollY == 0) 0 else pane.anchor().first.let { if (active === source) it else toSource(it) }, mode)
    }

    fun close() {
        pause()
        Images.unwatch(imageWatcher)
        Uploader.onUploaded = null
        Uploader.openDoc = null
        counter.shutdown()
        importer.shutdown()
    }

    /** An article nobody wrote anything in does not stay. */
    fun isBlank() = title.text.isBlank() && body.isBlank() && !dirty

    override fun back() {
        if (find != null) closeFind() else act.leave()
    }

    /** The binding thread in the margin: how far along you are, with a stitch hole at each heading. */
    private inner class Thread : View(act) {
        private val stitch = Stitch(p, act.d)
        private val knots = ArrayList<Float>()
        private var at = 0f
        private var total = 1f
        private var counted: List<Block>? = null
        private var tall = 0
        private val hide = Runnable { animate().alpha(.0f).setDuration(600).start() }

        init {
            alpha = 0f
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun update() {
            if (mode == 2 || loading) return
            val l = active.layout ?: return
            val column = pane.getChildAt(0)
            total = max(1f, (column.height - active.paddingBottom).toFloat())
            at = ((pane.scrollY + pane.coverTop) / max(1f, total - (pane.height - pane.coverTop - pane.coverBottom) * .5f)).coerceIn(0f, 1f)
            if (counted !== blocks || tall != column.height) {
                counted = blocks
                tall = column.height
                knots.clear()
                if (total > pane.height) for (i in blocks.indices) if (blocks[i].kind == Kind.HEADING && blocks[i].level <= 3) {
                    if (active === rich && i >= starts.size) break
                    knots += (blockTop(pane, i) / total).coerceIn(0f, 1f)
                }
            }
            removeCallbacks(hide)
            if (total > pane.height * 1.2f && l.height > 0) {
                animate().cancel()
                alpha = 1f
                postDelayed(hide, 1400)
            } else if (alpha > 0f) hide.run()
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            val x = dp(8).toFloat()
            val a = host.insets.top + dp(64).toFloat()
            val b = height - max(host.insets.ime, host.insets.bottom) - dp(64).toFloat()
            val y = a + (b - a) * at
            stitch.vertical(c, x, a, b, p.border)
            stitch.vertical(c, x, a, y, p.accent)
            for (k in knots) {
                val ky = a + (b - a) * k
                stitch.paint.color = p.page
                c.drawCircle(x, ky, act.d * 4.5f, stitch.paint)
                stitch.paint.color = if (ky <= y) p.accent else p.faint
                c.drawCircle(x, ky, act.d * 2.2f, stitch.paint)
            }
        }
    }
}

class After(private val f: () -> Unit) : android.text.TextWatcher {
    override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) = Unit
    override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) = Unit
    override fun afterTextChanged(s: android.text.Editable) = f()
}

@SuppressLint("ViewConstructor")
class FindBar(private val act: MainActivity, private val p: Palette, private val edit: () -> BaseEdit, private val go: (Int) -> Unit, close: () -> Unit) : LinearLayout(act) {
    val query = field(act, "查找", "", p)
    private val with = field(act, "替换为", "", p)
    private val state = label(act, "", 13f, p.faint)

    init {
        orientation = VERTICAL
        setBackgroundColor(p.page)
        isClickable = true
        setPadding(dp(16), 0, dp(6), dp(8))
        addView(row(act) {
            addView(query, lp(0, WRAP_CONTENT, 1f))
            addView(state, lp(WRAP_CONTENT, WRAP_CONTENT).m(dp(10), 0, dp(2), 0))
            addView(icon(act, R.drawable.ic_up, "上一个", p, 40) { step(-1) })
            addView(icon(act, R.drawable.ic_down, "下一个", p, 40) { step(1) })
            addView(icon(act, R.drawable.ic_close, "关闭", p, 40) { close() })
        })
        addView(row(act) {
            addView(with, lp(0, WRAP_CONTENT, 1f))
            fun b(s: String, f: () -> Unit) = addView(label(act, s, 14f, p.accent) {
                gravity = Gravity.CENTER
                setPadding(dp(12), 0, dp(12), 0)
                press(p, dp(10).toFloat())
                tap(f)
            }, lp(WRAP_CONTENT, dp(44)))
            b("替换") { one() }
            b("全部替换") { all() }
        }, lp().m(0, dp(8)))
        query.addTextChangedListener(After { search() })
        query.imeOptions = EditorInfo.IME_ACTION_SEARCH
        query.setOnEditorActionListener { _, _, _ -> step(1).let { true } }
    }

    private fun search(near: Int = edit().selectionEnd) {
        val e = edit()
        val q = query.text.toString()
        val t = e.text.toString()
        val out = ArrayList<IntRange>()
        if (q.isNotEmpty()) {
            var i = t.indexOf(q, 0, true)
            while (i >= 0) {
                out += i until i + q.length
                i = t.indexOf(q, i + q.length, true)
            }
        }
        e.hits = out
        e.hit = out.indexOfFirst { it.first >= near }.let { if (it < 0 && out.isNotEmpty()) 0 else it }
        show()
    }

    private fun show() {
        val e = edit()
        state.text = if (query.text.isEmpty()) "" else if (e.hits.isEmpty()) "没有" else "${e.hit + 1}/${e.hits.size}"
        e.invalidate()
        e.hits.getOrNull(e.hit)?.let { go(it.first) }
    }

    private fun step(by: Int) {
        val e = edit()
        if (e.hits.isEmpty()) return search()
        e.hit = (e.hit + by + e.hits.size) % e.hits.size
        show()
    }

    private fun one() {
        val e = edit()
        val h = e.hits.getOrNull(e.hit) ?: return
        e.text.replace(h.first, h.last + 1, with.text.toString())
        search(h.first + with.length())
    }

    private fun all() {
        val e = edit()
        val list = e.hits
        if (list.isEmpty()) return
        val w = with.text.toString()
        for (h in list.asReversed()) e.text.replace(h.first, h.last + 1, w)
        act.host.toast("替换了 ${list.size} 处")
        search()
    }
}
