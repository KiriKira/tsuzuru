package moe.kirikira.tsuzuru.ui

import android.app.Activity
import android.graphics.Rect
import java.util.function.Consumer

/** A half-folded screen: [at] is where the crease runs, in window pixels from the left or from the top. */
data class Fold(val at: Int, val vertical: Boolean)

/**
 * Tells how far the phone is folded. This is the system library that Jetpack WindowManager wraps;
 * it is looked up by name because only foldables have it, and without it nothing happens.
 */
object Hinge {
    private const val PKG = "androidx.window.extensions"
    private const val HALF_OPENED = 2

    /** Returns what ends the watching. */
    fun watch(a: Activity, f: (Fold?) -> Unit): () -> Unit = try {
        val ext = Class.forName("$PKG.WindowExtensionsProvider").getMethod("getWindowExtensions").invoke(null)
        val part = Class.forName("$PKG.WindowExtensions").getMethod("getWindowLayoutComponent").invoke(ext)
        val type = Class.forName("$PKG.layout.WindowLayoutComponent")
        val heard = Consumer<Any> { info ->
            val fold = runCatching { read(info) }.getOrNull()
            a.runOnUiThread { f(fold) }
        }
        type.getMethod("addWindowLayoutInfoListener", Activity::class.java, Consumer::class.java).invoke(part, a, heard)
        val stop = type.getMethod("removeWindowLayoutInfoListener", Consumer::class.java);
        { runCatching { stop.invoke(part, heard) } }
    } catch (_: ReflectiveOperationException) {
        {}
    } catch (_: LinkageError) {
        {}
    } catch (_: RuntimeException) {
        {}
    }

    private fun read(info: Any): Fold? {
        val folding = Class.forName("$PKG.layout.FoldingFeature")
        val list = Class.forName("$PKG.layout.WindowLayoutInfo").getMethod("getDisplayFeatures").invoke(info) as List<*>
        for (x in list) {
            if (!folding.isInstance(x) || folding.getMethod("getState").invoke(x) != HALF_OPENED) continue
            val b = folding.getMethod("getBounds").invoke(x) as Rect
            return if (b.height() >= b.width()) Fold(b.centerX(), true) else Fold(b.centerY(), false)
        }
        return null
    }
}
