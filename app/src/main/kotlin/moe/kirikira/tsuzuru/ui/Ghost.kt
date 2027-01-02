package moe.kirikira.tsuzuru.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.drawable.ColorDrawable
import android.view.View

/**
 * How a view looked before the layout changed. It lies over the new layout and fades, so text that
 * breaks into other lines turns into its new shape instead of jumping there.
 */
@SuppressLint("ViewConstructor")
class Ghost(v: View, private val color: Int) : View(v.context) {
    val w = v.width
    val h = v.height

    /** The paper goes on to the right and below, as far as the room does. */
    var spill = true
    private val paint = Paint().apply { color = this@Ghost.color }
    private val picture = Picture().also {
        val c = it.beginRecording(w, h)
        c.clipRect(0, 0, w, h)
        c.translate(-v.scrollX.toFloat(), -v.scrollY.toFloat())
        v.draw(c)
        it.endRecording()
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Takes its size in a room of [rw] by [rh]. */
    fun place(rw: Int, rh: Int) = if (spill) layout(0, 0, w + rw, h + rh) else layout(0, 0, w, h)

    override fun onDraw(c: Canvas) {
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        c.clipRect(0, 0, w, h)
        c.drawPicture(picture)
    }
}

/** A plain surface that goes on past the right edge of the window, for views that come sliding from the left. */
open class Spill(color: Int) : ColorDrawable(color) {
    private val paint = Paint()
    override fun draw(c: Canvas) {
        paint.color = color
        c.drawRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right + 4000f, bounds.bottom.toFloat(), paint)
    }
}
