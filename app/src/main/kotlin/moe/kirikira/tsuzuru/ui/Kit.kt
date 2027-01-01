package moe.kirikira.tsuzuru.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

val Context.d get() = resources.displayMetrics.density
fun Context.dp(v: Number) = (v.toFloat() * d + .5f).toInt()
fun View.dp(v: Number) = context.dp(v)

/** One curve for everything that moves: quick to leave, slow to land. */
val EASE = PathInterpolator(.2f, 0f, 0f, 1f)

fun lp(w: Int = MATCH_PARENT, h: Int = WRAP_CONTENT, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
fun LinearLayout.LayoutParams.m(l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) = apply { setMargins(l, t, r, b) }

fun column(c: Context, f: LinearLayout.() -> Unit = {}) = LinearLayout(c).apply {
    orientation = LinearLayout.VERTICAL
    f()
}

fun row(c: Context, f: LinearLayout.() -> Unit = {}) = LinearLayout(c).apply {
    gravity = Gravity.CENTER_VERTICAL
    f()
}

fun label(c: Context, s: CharSequence, size: Float, color: Int, f: TextView.() -> Unit = {}) = TextView(c).apply {
    text = s
    textSize = size
    setTextColor(color)
    typeface = Fonts.ui
    fontFeatureSettings = "'lnum'"
    includeFontPadding = false
    f()
}

fun rounded(color: Int, r: Float, stroke: Int = 0, width: Int = 0) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = r
    if (width > 0) setStroke(width, stroke)
}

fun View.press(p: Palette, r: Float, base: android.graphics.drawable.Drawable? = null) {
    background = RippleDrawable(ColorStateList.valueOf(p.border), base, rounded(-1, r))
}

fun View.tap(f: () -> Unit) = setOnClickListener { f() }

fun icon(c: Context, res: Int, name: String, p: Palette, size: Int = 44, tint: Int = p.textMuted, f: () -> Unit) = ImageView(c).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(tint)
    scaleType = ImageView.ScaleType.CENTER
    contentDescription = name
    tooltipText = name
    press(p, c.d * size / 2)
    layoutParams = LinearLayout.LayoutParams(c.dp(size), c.dp(size))
    tap(f)
}

fun button(c: Context, s: String, p: Palette, primary: Boolean = false, f: () -> Unit) = label(c, s, 15f, if (primary) -1 else p.text) {
    gravity = Gravity.CENTER
    minHeight = c.dp(48)
    setPadding(c.dp(20), c.dp(8), c.dp(20), c.dp(8))
    press(p, c.d * 12, rounded(if (primary) p.accent else p.muted, c.d * 12))
    tap(f)
}

fun field(c: Context, hint: String, value: String, p: Palette, secret: Boolean = false, lines: Int = 1, mono: Boolean = false) = EditText(c).apply {
    this.hint = hint
    setText(value)
    textSize = if (mono) 14f else 16f
    typeface = if (mono) Fonts.mono else Fonts.body
    setTextColor(p.text)
    setHintTextColor(p.faint)
    highlightColor = p.accentSoft
    background = rounded(p.muted, c.d * 10)
    setPadding(c.dp(14), c.dp(13), c.dp(14), c.dp(13))
    inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    else InputType.TYPE_CLASS_TEXT or (if (lines > 1) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0) or (if (mono) InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else 0)
    if (secret) typeface = Fonts.mono
    if (lines > 1) {
        minLines = lines
        maxLines = 14
        gravity = Gravity.TOP
    }
    if (android.os.Build.VERSION.SDK_INT >= 29) textCursorDrawable = rounded(p.accent, c.d).apply { setSize(c.dp(2), 0) }
}

/** The running stitch the app is named for: dashes along a line, solid where you are. */
class Stitch(val p: Palette, private val d: Float) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2 * d
    }

    fun vertical(c: Canvas, x: Float, from: Float, to: Float, color: Int, phase: Float = 0f) {
        paint.color = color
        val dash = 7 * d
        val gap = 6 * d
        var y = from - phase % (dash + gap)
        while (y < to) {
            val a = max(y, from)
            val b = min(y + dash, to)
            if (b > a) c.drawLine(x, a, x, b, paint)
            y += dash + gap
        }
    }
}

class Switch(c: Context, val p: Palette, var on: Boolean) : View(c) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var t = if (on) 1f else 0f

    fun set(v: Boolean) {
        on = v
        ValueAnimator.ofFloat(t, if (v) 1f else 0f).apply {
            duration = 180
            interpolator = EASE
            addUpdateListener {
                t = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(dp(42), dp(24))
    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        paint.color = android.animation.ArgbEvaluator().evaluate(t, p.muted, p.accent) as Int
        c.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2, h / 2, paint)
        paint.color = android.animation.ArgbEvaluator().evaluate(t, p.faint, -1) as Int
        c.drawCircle(h / 2 + t * (width - h), h / 2, h / 2 - dp(4), paint)
    }
}

/** A few exclusive choices with a marker that slides between them. */
class Segments(c: Context, val p: Palette, private val items: List<Any>, selected: Int, private val names: List<String>, private val onPick: (Int) -> Unit) : FrameLayout(c) {
    private val marker = View(c).apply { background = rounded(if (p.dark) 0xFF3A444A.toInt() else p.raised, c.d * 9) }
    private val cells = row(c)
    var selected = selected
        private set

    init {
        background = rounded(p.muted, c.d * 11)
        setPadding(dp(3), dp(3), dp(3), dp(3))
        marker.elevation = c.d * 1.5f
        addView(marker, LayoutParams(0, MATCH_PARENT))
        cells.elevation = c.d * 2
        addView(cells, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        items.forEachIndexed { i, it ->
            val v: View = if (it is Int) ImageView(c).apply {
                setImageResource(it)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(0, dp(7), 0, dp(7))
            } else label(c, it as String, 14f, p.textMuted) { gravity = Gravity.CENTER }
            v.contentDescription = names[i]
            v.tooltipText = names[i]
            v.tap {
                if (this.selected != i) {
                    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    select(i)
                    onPick(i)
                }
            }
            cells.addView(v, lp(0, MATCH_PARENT, 1f))
        }
        tint()
    }

    /** Other pictures for the same choices. */
    fun icon(i: Int, res: Int) = (cells.getChildAt(i) as ImageView).setImageResource(res)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        post { marker.translationX = selected * marker.width.toFloat() }
    }

    fun select(i: Int) {
        selected = i
        tint()
        marker.animate().translationX(i * marker.width.toFloat()).setDuration(240).setInterpolator(EASE).start()
    }

    private fun tint() {
        for (i in 0 until cells.childCount) {
            val color = if (i == selected) p.text else p.faint
            when (val v = cells.getChildAt(i)) {
                is ImageView -> v.imageTintList = ColorStateList.valueOf(color)
                is TextView -> v.setTextColor(color)
            }
            cells.getChildAt(i).isSelected = i == selected
        }
    }

    override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(ch, l, t, r, b)
        val w = (r - l - paddingLeft - paddingRight) / items.size
        marker.layout(paddingLeft, paddingTop, paddingLeft + w, b - t - paddingBottom)
        if (ch) marker.translationX = selected * w.toFloat()
    }
}

/** Something that can cover the screen and be dismissed with back. */
interface Layer {
    val view: View
    fun back()

    /** 0..1 while a back gesture is under way, -1 when it is abandoned. */
    fun backProgress(f: Float) = Unit
}

/** Bottom sheet; centred card on wide screens. */
@SuppressLint("ViewConstructor")
class Sheet(private val host: Host, title: String?, private val p: Palette = host.palette) : FrameLayout(host.context), Layer {
    val body = column(context)
    private val panel = column(context)
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        addView(body)
    }
    private val scrim = ColorDrawable(p.scrim)
    var onClosed: (() -> Unit)? = null
    private var closing = false
    override val view get() = this

    init {
        foreground = null
        background = scrim
        scrim.alpha = 0
        isClickable = true
        tap { close() }
        panel.isClickable = true
        panel.background = rounded(p.raised, dp(22).toFloat())
        panel.clipToOutline = true
        panel.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height + (if (card()) 0 else dp(30)), dp(22).toFloat())
        }
        val grip = View(context).apply { background = rounded(p.border, dp(2).toFloat()) }
        panel.addView(grip, lp(dp(36), dp(4)).m(0, dp(10), 0, dp(6)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        if (title != null) panel.addView(label(context, title, 20f, p.heading) { setPadding(dp(24), dp(10), dp(24), dp(12)) })
        panel.addView(scroll, lp())
        body.setPadding(dp(24), 0, dp(24), dp(20))
        addView(panel)
        place()
    }

    private fun wide() = resources.configuration.screenWidthDp >= 640

    /** A card in the middle; otherwise a sheet at the bottom, also on the lower half of a phone standing like a laptop. */
    private fun card() = wide() && host.fold?.vertical != false

    private fun place() {
        // Half folded, a card keeps to one side of the crease.
        val f = host.fold?.takeIf { it.vertical && wide() }
        val room = host.width - (f?.at ?: 0)
        val w = if (f != null) min(dp(520), room - dp(32)) else dp(520)
        panel.layoutParams = LayoutParams(if (wide()) w else MATCH_PARENT, WRAP_CONTENT, if (f != null) Gravity.CENTER_VERTICAL or Gravity.LEFT else if (card()) Gravity.CENTER else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            if (f != null) leftMargin = f.at + (room - w) / 2
        }
    }

    override fun onMeasure(w: Int, h: Int) {
        place()
        val inset = host.insets
        val bottom = max(inset.ime, inset.bottom)
        val lp = panel.layoutParams as LayoutParams
        lp.topMargin = max(inset.top + dp(24), host.fold?.takeIf { !it.vertical && inset.ime == 0 }?.let { it.at + dp(8) } ?: 0)
        lp.bottomMargin = if (card()) bottom else 0
        panel.setPadding(0, 0, 0, if (card()) 0 else bottom)
        super.onMeasure(w, h)
    }

    fun open(): Sheet {
        host.push(this)
        scrim.alpha = 0
        panel.alpha = 0f
        post {
            panel.alpha = 1f
            panel.translationY = (height - panel.top).toFloat()
            panel.animate().translationY(0f).setDuration(320).setInterpolator(EASE).setUpdateListener { shade() }.start()
        }
        return this
    }

    private fun shade() {
        val run = max(1, height - panel.top)
        scrim.alpha = (255 * (1 - panel.translationY / run).coerceIn(0f, 1f) * (p.scrim ushr 24) / 255).toInt()
    }

    fun close(then: (() -> Unit)? = null) {
        if (closing) return
        closing = true
        host.hideKeyboard()
        panel.animate().translationY((height - panel.top).toFloat()).setDuration(220).setInterpolator(PathInterpolator(.4f, 0f, 1f, 1f)).setUpdateListener { shade() }
            .withEndAction {
                host.pop(this)
                onClosed?.invoke()
                then?.invoke()
            }.start()
    }

    override fun back() = close()
    override fun backProgress(f: Float) {
        panel.animate().cancel()
        panel.translationY = if (f < 0) 0f else f * dp(90)
    }

    // ---- drag down to dismiss ----
    private var y0 = 0f
    private var drag = false
    private var vt: VelocityTracker? = null

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            y0 = e.y
            drag = false
        }
        if (e.actionMasked == MotionEvent.ACTION_MOVE && !drag && e.y - y0 > ViewConfiguration.get(context).scaledTouchSlop && y0 > panel.top && !scroll.canScrollVertically(-1)) {
            drag = true
            y0 = e.y
            vt = VelocityTracker.obtain()
            return true
        }
        return drag
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!drag) return super.onTouchEvent(e)
        vt?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                panel.translationY = max(0f, e.y - y0)
                shade()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.computeCurrentVelocity(1000)
                val v = vt?.yVelocity ?: 0f
                vt?.recycle()
                vt = null
                drag = false
                if (v > dp(900) || panel.translationY > panel.height * .4f) close()
                else panel.animate().translationY(0f).setDuration(240).setInterpolator(EASE).setUpdateListener { shade() }.start()
            }
        }
        return true
    }

    // ---- rows ----

    fun action(res: Int, title: String, note: String? = null, color: Int = p.text, f: () -> Unit): View = row(context) {
        setPadding(dp(4), dp(13), dp(4), dp(13))
        press(p, dp(12).toFloat())
        addView(ImageView(context).apply {
            setImageResource(res)
            imageTintList = ColorStateList.valueOf(if (color == p.text) p.textMuted else color)
        }, lp(dp(22), dp(22)).m(dp(4), 0, dp(18), 0))
        addView(column(context) {
            addView(label(context, title, 16f, color))
            if (note != null) addView(label(context, note, 13f, p.faint) { setLineSpacing(0f, 1.25f) }, lp().m(0, dp(5)))
        }, lp(0, WRAP_CONTENT, 1f))
        tap(f)
        this@Sheet.body.addView(this, lp())
    }

    fun toggle(title: String, note: String?, on: Boolean, f: (Boolean) -> Unit): View = row(context) {
        setPadding(0, dp(13), 0, dp(13))
        val s = Switch(context, p, on)
        addView(column(context) {
            addView(label(context, title, 16f, p.text))
            if (note != null) addView(label(context, note, 13f, p.faint) { setLineSpacing(0f, 1.25f) }, lp().m(0, dp(5)))
        }, lp(0, WRAP_CONTENT, 1f).m(0, 0, dp(16), 0))
        addView(s)
        tap {
            s.set(!s.on)
            f(s.on)
        }
        this@Sheet.body.addView(this, lp())
    }

    fun head(s: String) = body.addView(label(context, s, 13f, p.faint), lp().m(0, dp(18), 0, dp(8)))
    fun note(s: CharSequence, color: Int = p.textMuted) = label(context, s, 14f, color) { setLineSpacing(0f, 1.4f) }.also { body.addView(it, lp().m(0, dp(4), 0, dp(12))) }

    fun input(name: String, hint: String, value: String, secret: Boolean = false, lines: Int = 1, mono: Boolean = false): EditText {
        body.addView(label(context, name, 13f, p.textMuted), lp().m(dp(2), dp(12), 0, dp(7)))
        return field(context, hint, value, p, secret, lines, mono).also { body.addView(it, lp()) }
    }

    fun buttons(vararg b: TextView) = body.addView(row(context) {
        b.forEachIndexed { i, v -> addView(v, lp(0, WRAP_CONTENT, 1f).m(if (i > 0) dp(10) else 0)) }
    }, lp().m(0, dp(20), 0, 0))
}

class Insets(val top: Int = 0, val bottom: Int = 0, val ime: Int = 0, val left: Int = 0, val right: Int = 0)

/** What screens and sheets need from the activity. */
abstract class Host(context: Context) : FrameLayout(context) {
    abstract val palette: Palette
    var insets = Insets()
        protected set

    /** Set while the phone stands half folded. */
    open var fold: Fold? = null
    abstract fun push(l: Layer)
    abstract fun pop(l: Layer)
    abstract fun hideKeyboard()
    abstract fun toast(s: String, action: String? = null, f: (() -> Unit)? = null)
}

fun TextView.oneLine() {
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
}

fun ViewGroup.each(f: (View) -> Unit) {
    for (i in 0 until childCount) f(getChildAt(i))
}
