package moe.kirikira.tsuzuru

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import moe.kirikira.tsuzuru.core.FrontMatter
import moe.kirikira.tsuzuru.core.MarkdownParser
import moe.kirikira.tsuzuru.data.Prefs
import moe.kirikira.tsuzuru.data.Store
import moe.kirikira.tsuzuru.data.Uploader
import moe.kirikira.tsuzuru.ui.*
import kotlin.math.max

class MainActivity : Activity() {
    lateinit var host: Root
        private set
    private lateinit var library: Library
    var editor: Editor? = null
        private set
    private val results = HashMap<Int, (Intent?) -> Unit>()
    private var nextCode = 10
    private var cover: View? = null
    private var leftAt = 0L
    private var shown = Configuration()
    private var unhinge: () -> Unit = {}

    inner class Root : Host(this@MainActivity) {
        override var palette = Palette.of(context)
        val layers = ArrayList<Layer>()

        /** Shown beside the list while no article is open. */
        private val nothing = column(context)

        override var fold: Fold? = null
            set(v) {
                if (field == v) return
                begin()
                field = v
                place()
                editor?.reshape()
                layers.forEach { it.view.requestLayout() }
            }

        /** Width of the list when there is room for an article next to it, otherwise 0. The crease, if any, parts the two. */
        fun listWidth(): Int {
            fold?.let { if (it.vertical && it.at > dp(280)) return it.at }
            return if (resources.configuration.screenWidthDp >= 800) dp(320) else 0
        }

        fun editorLeft(mode: Int = editor?.mode ?: 0) = if (Prefs.sidebar && mode != 2) listWidth() else 0

        fun place() {
            val w = listWidth()
            fun put(v: View, left: Int, width: Int) {
                val lp = v.layoutParams as? LayoutParams ?: return
                if (lp.leftMargin == left && lp.width == width) return
                if (!waiting) finish()
                lp.leftMargin = left
                lp.width = width
                v.layoutParams = lp
            }
            put(library, 0, if (w > 0) w else MATCH_PARENT)
            editor?.let { put(it, editorLeft(), MATCH_PARENT) }
            put(nothing, w, MATCH_PARENT)
            nothing.visibility = if (w > 0) View.VISIBLE else View.GONE
            if (!waiting && run == null) {
                library.animate().cancel()
                library.translationX = rest()
            }
        }

        // ---- from one layout to the next ----

        /** Where the list waits: in its place when it can be seen, a little aside when an article covers it. */
        private fun rest() = if (editor == null || editorLeft() > 0) 0f else -width * .08f

        private var waiting = false
        private var run: ValueAnimator? = null
        private var old: Ghost? = null

        /** True from [begin] until everything has arrived. */
        val moving get() = waiting || run != null

        /**
         * Call before anything that moves the list or the editors. The layout itself changes at once and
         * only once; what was on screen is remembered here, and the next frame sets out from there.
         */
        fun begin() {
            if (waiting) return
            if (!isLaidOut || !isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) return finish()
            val e = editor
            val edge = e?.let { it.left + it.translationX } ?: 0f
            val from = library.translationX
            val seen = e == null || edge > 0
            val lw = library.width
            val empty = nothing.visibility == View.VISIBLE
            e?.animate()?.cancel()
            e?.alpha = 1f
            library.animate().cancel()
            e?.pose()
            val look = if (seen && lw > 0) Ghost(library, palette.desk) else null
            val r = run
            clear()
            r?.cancel()
            waiting = true
            viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    this@Root.viewTreeObserver.removeOnPreDrawListener(this)
                    if (waiting) start(e, edge, from, look.takeIf { lw != library.width }, empty)
                    return true
                }
            })
            invalidate()
        }

        private fun start(e: Editor?, edge: Float, from: Float, look: Ghost?, empty: Boolean) {
            waiting = false
            if (e !== editor) return finish()
            if (look != null) {
                old = look
                // Above the list, below everything else. It measures nothing, so no layout is needed for it.
                overlay(look)
            }
            e?.depart()
            fun at(k: Float) {
                library.translationX = from + (rest() - from) * k
                look?.alpha = max(0f, 1 - k * 1.6f)
                if (e != null) e.travel(k, (edge - e.left) * (1 - k))
                else if (!empty && nothing.visibility == View.VISIBLE) nothing.translationX = nothing.width * (1 - k)
            }
            at(0f)
            run = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 340
                interpolator = EASE
                addUpdateListener { at(it.animatedValue as Float) }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        if (run === a) finish()
                    }
                })
                start()
            }
        }

        private fun overlay(g: Ghost) {
            library.overlay.add(g)
            g.place(max(width, library.width), height)
        }

        private fun clear() {
            run = null
            old?.let { library.overlay.remove(it) }
            old = null
            nothing.translationX = 0f
        }

        /** Everything takes its place at once. */
        fun finish() {
            waiting = false
            val r = run
            clear()
            r?.cancel()
            editor?.arrive()
            library.translationX = rest()
        }

        fun furnish() {
            nothing.removeAllViews()
            nothing.gravity = Gravity.CENTER
            nothing.setBackgroundColor(palette.page)
            nothing.addView(label(context, "綴る", 30f, palette.faint), lp(WRAP_CONTENT, WRAP_CONTENT))
            nothing.addView(label(context, "选一篇接着写，或者写新的。", 14f, palette.faint), lp(WRAP_CONTENT, WRAP_CONTENT).m(0, dp(12)))
            addView(nothing, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            place()
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            super.onSizeChanged(w, h, ow, oh)
            post { place() }
        }

        init {
            // While the list comes and goes, the editor reaches past its own edges.
            clipChildren = false
            setOnApplyWindowInsetsListener { _, w ->
                if (!animating) take(w)
                w
            }
            setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_STOP) {
                override fun onPrepare(a: WindowInsetsAnimation) {
                    if (a.typeMask and WindowInsets.Type.ime() != 0) animating = true
                }

                override fun onProgress(w: WindowInsets, running: MutableList<WindowInsetsAnimation>): WindowInsets {
                    if (animating) take(w)
                    return w
                }

                override fun onEnd(a: WindowInsetsAnimation) {
                    if (a.typeMask and WindowInsets.Type.ime() != 0) {
                        animating = false
                        rootWindowInsets?.let { take(it) }
                    }
                }
            })
        }

        private var animating = false

        private fun take(w: WindowInsets) {
            val b = w.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            insets = Insets(b.top, b.bottom, w.getInsets(WindowInsets.Type.ime()).bottom, b.left, b.right)
            spread()
        }

        fun spread() {
            library.covers(insets)
            editor?.covers()
            layers.forEach { it.view.requestLayout() }
        }

        override fun push(l: Layer) {
            layers += l
            addView(l.view, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            handleBack()
        }

        override fun pop(l: Layer) {
            layers -= l
            removeView(l.view)
            handleBack()
        }

        override fun hideKeyboard() {
            context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        }

        private var toast: View? = null

        override fun toast(s: String, action: String?, f: (() -> Unit)?) {
            toast?.let { removeView(it) }
            val v = row(context) {
                background = rounded(if (palette.dark) 0xFF2C3A41.toInt() else 0xFF263238.toInt(), dp(14).toFloat())
                setPadding(dp(18), dp(4), dp(if (action == null) 18 else 6), dp(4))
                minimumHeight = dp(48)
                addView(label(context, s, 14f, 0xFFECEFF1.toInt()) { setLineSpacing(0f, 1.25f) }, lp(WRAP_CONTENT, WRAP_CONTENT))
                if (action != null) addView(label(context, action, 14f, 0xFFFF8A80.toInt()) {
                    gravity = Gravity.CENTER
                    setPadding(dp(14), 0, dp(14), 0)
                    press(Palette.dark, dp(10).toFloat())
                    tap {
                        toast?.let { removeView(it) }
                        toast = null
                        f?.invoke()
                    }
                }, lp(WRAP_CONTENT, dp(44)))
            }
            toast = v
            addView(v, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { setMargins(dp(20), 0, dp(20), max(insets.bottom, insets.ime) + dp(72)) })
            v.translationY = dp(24).toFloat()
            v.alpha = 0f
            v.animate().translationY(0f).alpha(1f).setDuration(220).setInterpolator(EASE).start()
            v.postDelayed({
                if (toast === v) {
                    toast = null
                    v.animate().alpha(0f).setDuration(200).withEndAction { removeView(v) }.start()
                }
            }, if (action == null) 2600 else 5000)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.setDecorFitsSystemWindows(false)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        host = Root()
        library = Library(this, host.palette)
        setContentView(host)
        host.addView(library, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        host.furnish()
        bars()
        shown = Configuration(resources.configuration)
        unhinge = Hinge.watch(this) { host.fold = it }
        if (Prefs.lock) guard()
        if (b != null) b.getString("open")?.let { open(it, false) }
        else if (intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_VIEW) take(intent)
        else if (Prefs.last.isNotEmpty() && Store.get(Prefs.last)?.trashed == 0L) open(Prefs.last, false)
    }

    private fun bars() {
        val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (host.palette.dark) 0 else light, light)
        window.decorView.setBackgroundColor(host.palette.desk)
    }

    /** Builds everything again in the new colours, sizes or shape, keeping what is open. */
    fun rebuild() {
        host.finish()
        val open = editor?.id
        val kept = editor?.keep()
        editor?.close()
        Store.flush()
        host.layers.toList().forEach { host.pop(it) }
        editor = null
        library.release()
        host.removeAllViews()
        host.palette = Palette.of(this)
        library = Library(this, host.palette)
        host.addView(library, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        host.furnish()
        bars()
        open?.let { open(it, false) }
        kept?.let { editor?.resume(it) }
        host.spread()
        cover?.let { host.addView(it) }
    }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        val what = c.diff(shown)
        val night = c.uiMode and Configuration.UI_MODE_NIGHT_MASK != shown.uiMode and Configuration.UI_MODE_NIGHT_MASK
        shown = Configuration(c)
        // Folding, turning or resizing only moves things; whatever is open stays as it is.
        if (night || what and (ActivityInfo.CONFIG_DENSITY or ActivityInfo.CONFIG_FONT_SCALE or ActivityInfo.CONFIG_LOCALE or ActivityInfo.CONFIG_LAYOUT_DIRECTION) != 0) rebuild() else {
            host.begin()
            host.place()
            editor?.reshape()
            host.spread()
        }
    }

    override fun onDestroy() {
        unhinge()
        super.onDestroy()
    }

    override fun onSaveInstanceState(o: Bundle) {
        super.onSaveInstanceState(o)
        editor?.let { o.putString("open", it.id) }
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        take(i)
    }

    override fun onPause() {
        super.onPause()
        editor?.pause()
        // The process may be killed as soon as this returns.
        Store.flush()
        leftAt = SystemClock.elapsedRealtime()
    }

    override fun onResume() {
        super.onResume()
        Uploader.kick()
        if (Prefs.lock && cover == null && leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > 15_000) guard()
    }

    // ---- articles ----

    fun open(id: String, animate: Boolean = true) {
        if (editor != null) leave(false)
        if (host.moving) host.finish()
        val from = library.translationX
        val info = Store.get(id) ?: return
        val e = Editor(this, host, info)
        editor = e
        Prefs.last = id
        host.hideKeyboard()
        host.push(e)
        host.place()
        e.covers()
        library.current = id
        if (!animate) return
        if (host.editorLeft() > 0) {
            e.alpha = 0f
            e.animate().alpha(1f).setDuration(160).setInterpolator(EASE).start()
            return
        }
        e.translationX = host.width * .22f
        e.alpha = 0f
        e.animate().translationX(0f).alpha(1f).setDuration(280).setInterpolator(EASE).withLayer().start()
        library.translationX = from
        library.animate().translationX(-host.width * .08f).setDuration(280).setInterpolator(EASE).start()
    }

    fun create() = Store.create(Store.newArticle()) { open(it) }

    fun leave(animate: Boolean = true) {
        val e = editor ?: return
        if (host.moving) host.finish()
        editor = null
        Prefs.last = ""
        host.hideKeyboard()
        e.close()
        if (e.isBlank()) Store.purge(e.id)
        library.current = null
        if (!animate) {
            library.animate().cancel()
            library.translationX = 0f
            host.pop(e)
            return
        }
        library.animate().translationX(0f).setDuration(240).setInterpolator(EASE).start()
        host.layers -= e
        handleBack()
        e.animate().translationX(host.width * .3f).alpha(0f).setDuration(220).setInterpolator(EASE).withLayer().withEndAction { host.removeView(e) }.start()
    }

    fun trash(id: String) {
        if (editor?.id == id) leave()
        Store.flag(id, "trashed", System.currentTimeMillis())
        host.toast("已移到回收站", "撤销") { Store.flag(id, "trashed", 0) }
    }

    fun settings() = Panels(this).settings()
    fun hostSettings() = Panels(this).imageHost()
    fun editorMenu(e: Editor) = Panels(this).menu(e)
    fun export(md: String) = Panels(this).export(md)

    /** Text or files sent here from other apps. */
    private fun take(i: Intent?) {
        val uri: Uri? = when (i?.action) {
            Intent.ACTION_VIEW -> i.data
            Intent.ACTION_SEND -> {
                i.getStringExtra(Intent.EXTRA_TEXT)?.let {
                    Store.create(Store.newArticle(i.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty(), it + "\n")) { id -> open(id) }
                    return
                }
                @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            else -> return
        }
        import(listOf(uri ?: return))
    }

    fun import(list: List<Uri>) {
        Store.io.execute {
            var n = 0
            for (u in list) {
                try {
                    val text = contentResolver.openInputStream(u)!!.use { it.readNBytes(8 * 1024 * 1024) }.toString(Charsets.UTF_8).removePrefix("\uFEFF").replace("\r\n", "\n")
                    val name = contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                    val end = MarkdownParser.frontMatterEnd(text)
                    val md = if (end > 0) text else Store.newArticle(name.orEmpty().substringBeforeLast('.'), text)
                    n++
                    runOnUiThread { Store.create(if (FrontMatter(md.substring(0, MarkdownParser.frontMatterEnd(md)))["title"] == null) Store.newArticle(name.orEmpty().substringBeforeLast('.'), text.substring(end)) else md) { id -> if (list.size == 1) open(id) } }
                } catch (_: Exception) {
                }
            }
            runOnUiThread { if (n < list.size) host.toast("${list.size - n} 个文件打不开") else if (n > 1) host.toast("导入了 $n 篇文章") }
        }
    }

    // ---- results ----

    fun launch(i: Intent, f: (Intent?) -> Unit) {
        val code = nextCode++
        results[code] = f
        try {
            @Suppress("DEPRECATION") startActivityForResult(i, code)
        } catch (_: android.content.ActivityNotFoundException) {
            results.remove(code)
            host.toast("这台手机上没有能做这件事的应用")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val f = results.remove(code) ?: return
        if (result == RESULT_OK) f(data)
    }

    // ---- back ----

    private var registered: Any? = null

    /** With nothing to close, back belongs to the system, which previews the home screen. */
    private fun handleBack() {
        if (Build.VERSION.SDK_INT < 33) return
        val need = host.layers.isNotEmpty()
        if (need == (registered != null)) return
        if (!need) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(registered as android.window.OnBackInvokedCallback)
            registered = null
            return
        }
        val cb: android.window.OnBackInvokedCallback = if (Build.VERSION.SDK_INT >= 34) object : OnBackAnimationCallback {
            override fun onBackProgressed(e: BackEvent) = progress(e.progress)
            override fun onBackCancelled() = progress(-1f)
            override fun onBackInvoked() = goBack()
        } else android.window.OnBackInvokedCallback { goBack() }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        registered = cb
    }

    private fun progress(f: Float) {
        val l = host.layers.lastOrNull() ?: return
        if (l !is Editor) return l.backProgress(f)
        if (host.moving) host.finish()
        if (f < 0) l.animate().translationX(0f).setDuration(180).setInterpolator(EASE).start()
        else l.translationX = f * host.width * .16f
    }

    private fun goBack() {
        host.layers.lastOrNull()?.back()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (host.layers.isNotEmpty()) goBack() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // ---- lock ----

    private fun guard() {
        if (cover != null) return
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val p = host.palette
        val v = column(this) {
            gravity = Gravity.CENTER
            setBackgroundColor(p.desk)
            isClickable = true
            addView(label(this@MainActivity, "tsuzuru", 38f, p.heading) { typeface = Fonts.display }, lp(WRAP_CONTENT, WRAP_CONTENT))
            addView(button(this@MainActivity, "解锁", p, true) { ask() }, lp(dp(160), WRAP_CONTENT).m(0, dp(36)))
        }
        cover = v
        host.hideKeyboard()
        host.addView(v, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        ask()
    }

    private fun ask() = authenticate {
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val v = cover ?: return@authenticate
        cover = null
        ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 200
            addUpdateListener { v.alpha = it.animatedValue as Float }
            start()
        }
        v.postDelayed({ host.removeView(v) }, 220)
    }

    fun authenticate(ok: () -> Unit) {
        try {
            BiometricPrompt.Builder(this).setTitle("解锁綴る").setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL).build()
                .authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) = ok()
                    override fun onAuthenticationError(code: Int, s: CharSequence) {
                        if (code == BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL) ok()
                    }
                })
        } catch (_: IllegalArgumentException) {
            ok()
        }
    }
}
