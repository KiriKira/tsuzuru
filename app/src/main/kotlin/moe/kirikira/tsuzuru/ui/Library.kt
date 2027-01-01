package moe.kirikira.tsuzuru.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ListView
import moe.kirikira.tsuzuru.MainActivity
import moe.kirikira.tsuzuru.R
import moe.kirikira.tsuzuru.data.DocInfo
import moe.kirikira.tsuzuru.data.Store
import kotlin.math.max

/** All articles, strung on one thread, newest first. */
@SuppressLint("ViewConstructor")
class Library(private val act: MainActivity, private val p: Palette) : FrameLayout(act) {
    private val list = ListView(act)
    private val query: EditText
    private val chips = row(act)
    private val header: View
    private val add: View
    private val empty: View
    private val blank = label(act, "还没有文章", 18f, p.text)
    private val hint = label(act, "点右下角，写下第一行。", 14f, p.faint)
    private var all: List<DocInfo> = emptyList()
    private var shown: List<DocInfo> = emptyList()
    private var category: String? = null
    private val reload: () -> Unit = { load() }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = shown[i].id.hashCode().toLong()
        override fun hasStableIds() = true
        override fun getView(i: Int, v: View?, parent: ViewGroup): View {
            val item = v as? Item ?: Item()
            val d = shown[i]
            item.bind(d, i == 0, i == shown.size - 1)
            item.setOnClickListener { act.open(d.id) }
            item.setOnLongClickListener {
                menu(d)
                true
            }
            return item
        }
    }

    init {
        setBackgroundColor(p.desk)
        query = field(act, "搜索标题和正文", "", p)
        query.background = rounded(p.raised, dp(12).toFloat(), p.border, max(1, dp(.75f)))
        query.addTextChangedListener(After { load() })
        header = column(act) {
            addView(row(act) {
                addView(label(act, "tsuzuru", 38f, p.heading) { typeface = Fonts.display }, lp(0, WRAP_CONTENT, 1f))
                addView(icon(act, R.drawable.ic_settings, "设置", p) { act.settings() })
            }, lp().m(dp(24), dp(22), dp(12), dp(16)))
            addView(query, lp().m(dp(20), 0, dp(20), 0))
            addView(HorizontalScrollView(act).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
                setPadding(dp(16), 0, dp(16), 0)
                addView(chips)
            }, lp().m(0, dp(10), 0, dp(4)))
        }
        list.divider = null
        list.isVerticalScrollBarEnabled = false
        list.selector = android.graphics.drawable.ColorDrawable(0)
        list.clipToPadding = false
        list.addHeaderView(header, null, false)
        list.adapter = adapter
        addView(list, LayoutParams(MATCH_PARENT, MATCH_PARENT))

        empty = column(act) {
            gravity = Gravity.CENTER
            addView(blank, lp(WRAP_CONTENT, WRAP_CONTENT))
            addView(hint, lp(WRAP_CONTENT, WRAP_CONTENT).m(0, dp(10)))
        }
        addView(empty, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))

        add = icon(act, R.drawable.ic_plus, "写新文章", p, 60, -1) { act.create() }.apply {
            press(p, dp(20).toFloat(), rounded(p.accent, dp(20).toFloat()))
            elevation = dp(6).toFloat()
            outlineSpotShadowColor = p.accent
        }
        addView(add, LayoutParams(dp(60), dp(60), Gravity.BOTTOM or Gravity.END))
        Store.watch(reload)
        load()
    }

    fun release() = Store.unwatch(reload)

    /** The article open beside the list. */
    var current: String? = null
        set(v) {
            if (field == v) return
            field = v
            for (k in 0 until list.childCount) list.getChildAt(k).invalidate()
        }

    fun covers(i: Insets) {
        val side = max(0, (width - dp(760)) / 2)
        list.setPadding(side + i.left, i.top, side + i.right, max(i.bottom, i.ime) + dp(110))
        (add.layoutParams as LayoutParams).let {
            val r = side + dp(22)
            val b = i.bottom + dp(22)
            if (it.rightMargin != r || it.bottomMargin != b) {
                it.rightMargin = r
                it.bottomMargin = b
                add.requestLayout()
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        post { covers(act.host.insets) }
    }

    private fun load() {
        val q = query.text.toString().trim()
        Store.io.execute {
            val a = Store.list(false)
            val s = if (q.isEmpty()) a else Store.search(q)
            post {
                all = a
                val cats = a.map { it.category }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
                if (category !in cats) category = null
                chips(cats)
                shown = s.filter { category == null || it.category == category }
                adapter.notifyDataSetChanged()
                empty.visibility = if (shown.isEmpty()) VISIBLE else GONE
                blank.text = if (a.isEmpty()) "还没有文章" else "没有找到"
                hint.text = if (a.isEmpty()) "点右下角，写下第一行。" else "换个词试试。"
            }
        }
    }

    private fun chips(cats: List<String>) {
        chips.removeAllViews()
        if (cats.size < 2) return
        for (c in listOf<String?>(null) + cats) {
            val on = c == category
            chips.addView(label(act, c ?: "全部", 14f, if (on) p.accent else p.textMuted) {
                gravity = Gravity.CENTER
                setPadding(dp(10), 0, dp(10), 0)
                press(p, dp(10).toFloat())
                tap {
                    category = c
                    load()
                }
            }, lp(WRAP_CONTENT, dp(40)))
        }
    }

    private fun ago(t: Long): String {
        val m = (System.currentTimeMillis() - t) / 60_000
        val zone = java.time.ZoneId.systemDefault()
        val day = java.time.Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        val today = java.time.LocalDate.now(zone)
        return when {
            m < 1 -> "刚刚"
            m < 60 -> "$m 分钟前"
            day == today -> "${m / 60} 小时前"
            day == today.minusDays(1) -> "昨天"
            day.year == today.year -> "${day.monthValue} 月 ${day.dayOfMonth} 日"
            else -> "${day.year} 年 ${day.monthValue} 月 ${day.dayOfMonth} 日"
        }
    }

    private fun menu(d: DocInfo) {
        val s = Sheet(act.host, d.title.ifBlank { "无标题" })
        s.action(R.drawable.ic_pin, if (d.pinned) "取消置顶" else "置顶") { s.close { Store.flag(d.id, "pinned", if (d.pinned) 0 else 1) } }
        s.action(if (d.locked) R.drawable.ic_unlock else R.drawable.ic_lock, if (d.locked) "解锁" else "锁定，防止误改") { s.close { Store.flag(d.id, "locked", if (d.locked) 0 else 1) } }
        s.action(R.drawable.ic_share, "导出") { s.close { act.export(Store.read(d.id)) } }
        s.action(R.drawable.ic_trash, "移到回收站", color = p.accent) { s.close { act.trash(d.id) } }
        s.open()
    }

    /** Draws itself: one view and three text layouts per row keeps flings at full frame rate. */
    private inner class Item : View(act) {
        private val head = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = sp(18f)
            color = p.heading
            typeface = Fonts.head
            fontFeatureSettings = "'lnum'"
        }
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = sp(14f)
            color = p.textMuted
            typeface = Fonts.body
        }
        private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = sp(12f)
            color = p.faint
            typeface = Fonts.ui
            fontFeatureSettings = "'lnum'"
        }
        private val stitch = Stitch(p, act.d)
        private lateinit var doc: DocInfo
        private var first = false
        private var last = false
        private var a: StaticLayout? = null
        private var b: StaticLayout? = null
        private var made = 0

        init {
            press(p, 0f)
        }

        private fun sp(v: Float) = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

        fun bind(d: DocInfo, first: Boolean, last: Boolean) {
            doc = d
            this.first = first
            this.last = last
            made = 0
            contentDescription = d.title.ifBlank { "无标题" } + "，" + d.excerpt
            requestLayout()
            invalidate()
        }

        private fun layout(s: String, t: TextPaint, w: Int, lines: Int, k: Float) = StaticLayout.Builder.obtain(s, 0, s.length, t, max(1, w))
            .setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(0f, k).setIncludePad(false).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()

        override fun onMeasure(ws: Int, hs: Int) {
            val w = MeasureSpec.getSize(ws)
            if (made != w) {
                made = w
                val room = w - dp(48) - dp(24)
                head.color = if (doc.title.isBlank()) p.faint else p.heading
                a = layout(doc.title.ifBlank { "无标题" }, head, room, 2, 1.2f)
                b = if (doc.excerpt.isBlank()) null else layout(doc.excerpt, text, room, 2, 1.5f)
            }
            setMeasuredDimension(w, dp(18) + a!!.height + (b?.let { it.height + dp(7) } ?: 0) + dp(9) + small.textSize.toInt() + dp(18))
        }

        override fun onDraw(c: Canvas) {
            if (doc.id == current) {
                stitch.paint.color = p.raised
                c.drawRoundRect(dp(40).toFloat(), dp(6).toFloat(), width - dp(10).toFloat(), height - dp(6).toFloat(), dp(12).toFloat(), dp(12).toFloat(), stitch.paint)
            }
            val x = dp(27).toFloat()
            val knot = dp(18) + head.textSize * .62f
            stitch.vertical(c, x, if (first) knot else 0f, if (last) knot else height.toFloat(), p.border)
            stitch.paint.color = p.desk
            c.drawCircle(x, knot, dp(7).toFloat(), stitch.paint)
            stitch.paint.color = if (doc.pinned || doc.id == current) p.accent else p.faint
            c.drawCircle(x, knot, dp(if (doc.pinned || doc.id == current) 4 else 3).toFloat(), stitch.paint)
            c.translate(dp(48).toFloat(), dp(18).toFloat())
            a!!.draw(c)
            c.translate(0f, a!!.height.toFloat())
            b?.let {
                c.translate(0f, dp(7).toFloat())
                it.draw(c)
                c.translate(0f, it.height.toFloat())
            }
            val t = listOfNotNull(
                ago(doc.updated),
                "${doc.words} 字", doc.category.takeIf { it.isNotEmpty() && it != "未分类" }, if (doc.locked) "已锁定" else null,
            ).joinToString("   ")
            c.drawText(t, 0f, dp(9) + small.textSize * .9f, small)
        }
    }
}
