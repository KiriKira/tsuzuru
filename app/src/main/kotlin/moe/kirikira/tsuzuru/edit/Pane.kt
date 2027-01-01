package moe.kirikira.tsuzuru.edit

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import moe.kirikira.tsuzuru.data.Prefs
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max

/** The caret: a small view that glides to its place, so moving it never redraws text. */
private class Caret(context: Context) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glide = PathInterpolator(.2f, 0f, 0f, 1f)
    private var breath: ValueAnimator? = null
    private val rest = Runnable { breathe() }
    var color = 0
        set(v) {
            field = v
            p.color = v
            invalidate()
        }

    override fun onDraw(c: Canvas) {
        val r = width / 2f
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
    }

    fun place(x: Float, y: Float, h: Float, jump: Boolean) {
        pivotY = 0f
        val k = h / max(1, height)
        animate().cancel()
        if (jump || visibility != VISIBLE) {
            translationX = x
            translationY = y
            scaleY = k
        } else animate().translationX(x).translationY(y).scaleY(k).setDuration(110).setInterpolator(glide).start()
        visibility = VISIBLE
        awake()
    }

    fun hide() {
        visibility = INVISIBLE
        still()
    }

    private fun still() {
        removeCallbacks(rest)
        breath?.cancel()
        breath = null
        alpha = 1f
    }

    private fun awake() {
        still()
        if (ValueAnimator.areAnimatorsEnabled()) postDelayed(rest, 550)
    }

    private fun breathe() {
        breath = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200
            // Half a minute, then it waits quietly and the screen can idle.
            repeatCount = 24
            interpolator = null
            val soft = Prefs.breathing
            addUpdateListener {
                val t = it.animatedFraction
                alpha = if (soft) .56f + .44f * cos(2 * PI * t).toFloat() else if (t < .5f) 1f else 0f
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    alpha = 1f
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        still()
        super.onDetachedFromWindow()
    }
}

/**
 * Scrolls one editor. The editor is laid out at full height and recorded once, so a fling only moves
 * a picture the GPU already has.
 */
class Pane(context: Context, val edit: BaseEdit) : ScrollView(context) {
    private val caret = Caret(context)
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val holder = FrameLayout(context)
    private val d = resources.displayMetrics.density
    private var mover: ValueAnimator? = null
    private var placed = -1

    /** Space covered by bars and the keyboard. */
    var coverTop = 0
    var coverBottom = 0
    var onScroll: ((dy: Int, byUser: Boolean) -> Unit)? = null
    var touching = false
        private set
    private var flinging = false

    init {
        isVerticalScrollBarEnabled = false
        isFillViewport = true
        clipToPadding = false
        holder.addView(edit, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        holder.addView(caret, FrameLayout.LayoutParams((2 * d).toInt().coerceAtLeast(2), (20 * d).toInt()))
        caret.visibility = INVISIBLE
        caret.color = edit.palette.accent
        column.addView(holder, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        edit.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (l != ol || t != ot || r != or || b != ob) post { moveCaret(true) } }
    }

    fun header(v: View) = column.addView(v, 0, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    fun recolour() {
        caret.color = edit.palette.accent
    }

    /** The padding lives on the editor, so a tap anywhere in the blank end starts writing. */
    fun pad(side: Int) = edit.setPadding(side, edit.paddingTop, side, edit.paddingBottom)

    fun moveCaret(jump: Boolean = false) {
        val show = edit.hasFocus() && edit.selectionStart == edit.selectionEnd && edit.isCursorVisible && edit.isEnabled
        val r = if (show) edit.caretRect() else null
        if (r == null) {
            caret.hide()
            placed = -1
            return
        }
        caret.place(r.left - caret.width / 2f, r.top, r.height(), jump || placed < 0)
        placed = edit.selectionEnd
    }

    /** Keeps the caret in the visible part, or at a fixed height in typewriter mode. */
    fun follow(animate: Boolean = true) {
        if (touching || !edit.hasFocus()) return
        val r = edit.caretRect() ?: return
        val top = holder.top + r.top
        val bottom = holder.top + r.bottom
        val from = scrollY + coverTop
        val to = scrollY + height - coverBottom
        val gap = 28 * d
        val target = when {
            to <= from -> return
            Prefs.typewriter -> top - coverTop - (to - from) * .4f
            // On the first line the title above it is wanted back whole.
            top - gap < from -> if (r.top <= edit.extendedPaddingTop + r.height() * 2 && bottom + gap <= height - coverBottom) 0f else top - gap - coverTop
            bottom + gap > to -> bottom + gap - height + coverBottom
            else -> return
        }.toInt().coerceIn(0, max(0, column.height - height))
        glide(target, animate)
    }

    fun glide(target: Int, animate: Boolean) {
        mover?.cancel()
        if (abs(target - scrollY) < 2) return
        if (!animate) {
            scrollTo(0, target)
            return
        }
        mover = ValueAnimator.ofInt(scrollY, target).apply {
            duration = 220
            interpolator = PathInterpolator(.2f, 0f, 0f, 1f)
            addUpdateListener { scrollTo(0, it.animatedValue as Int) }
            start()
        }
    }

    /** Text offset at the top of the visible area and how far into its line that is. */
    fun anchor(): Pair<Int, Float> {
        val l = edit.layout ?: return 0 to 0f
        val y = scrollY + coverTop - holder.top - edit.extendedPaddingTop
        if (y <= 0) return 0 to (y.toFloat())
        val line = l.getLineForVertical(y)
        val a = l.getLineStart(line)
        return a to (y - l.getLineTop(line)) / max(1, l.getLineBottom(line) - l.getLineTop(line)).toFloat()
    }

    fun scrollToAnchor(offset: Int, part: Float) {
        val l = edit.layout ?: return
        if (offset <= 0 && part <= 0) {
            scrollTo(0, max(0, (part + holder.top + edit.extendedPaddingTop - coverTop).toInt()))
            return
        }
        val line = l.getLineForOffset(offset.coerceIn(0, edit.text.length))
        val y = l.getLineTop(line) + part * (l.getLineBottom(line) - l.getLineTop(line))
        scrollTo(0, (y + holder.top + edit.extendedPaddingTop - coverTop).toInt())
    }

    /** Where an offset currently is on screen, and the way back. */
    fun screenY(offset: Int): Float? = edit.caretRect(offset)?.let { it.bottom + holder.top - scrollY }
    fun putAt(offset: Int, y: Float) {
        val now = screenY(offset) ?: return
        scrollBy(0, (now - y).toInt())
    }

    override fun fling(v: Int) {
        flinging = true
        super.fling(v)
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                flinging = false
                mover?.cancel()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
        }
        return super.dispatchTouchEvent(e)
    }

    override fun onScrollChanged(l: Int, t: Int, ol: Int, ot: Int) {
        super.onScrollChanged(l, t, ol, ot)
        val top = t - holder.top
        if (!edit.covers(top - height / 2, top + height * 3 / 2)) show()
        onScroll?.invoke(t - ot, touching || flinging)
    }

    /** A screen more than is visible on either side, so a fling finds the next stretch ready. */
    private fun show() = edit.window(scrollY - holder.top - height, scrollY - holder.top + height * 2)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        show()
    }

    // ScrollView would jump to whatever gains focus; follow() does that smoothly.
    override fun requestChildRectangleOnScreen(child: View, r: android.graphics.Rect, immediate: Boolean) = false
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: android.graphics.Rect?) = 0
}
