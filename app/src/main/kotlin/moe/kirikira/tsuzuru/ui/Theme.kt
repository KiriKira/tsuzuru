package moe.kirikira.tsuzuru.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import moe.kirikira.tsuzuru.core.Tone
import moe.kirikira.tsuzuru.data.Prefs
import java.io.File

/** Colours of kirikira.moe (src/styles/global.css), plus two for the app's own chrome. */
class Palette(val dark: Boolean) {
    val desk = if (dark) 0xFF101315.toInt() else 0xFFF4F6F7.toInt()
    val page = if (dark) 0xFF15191C.toInt() else 0xFFFFFFFF.toInt()
    val raised = if (dark) 0xFF1E2428.toInt() else 0xFFFFFFFF.toInt()
    val muted = if (dark) 0xFF262D32.toInt() else 0xFFECEFF1.toInt()
    val text = if (dark) 0xFFDFE3E6.toInt() else 0xFF212121.toInt()
    val textMuted = if (dark) 0xFFA7B0B6.toInt() else 0xFF666666.toInt()
    val faint = if (dark) 0xFF7C878E.toInt() else 0xFF8A9499.toInt()
    val heading = if (dark) 0xFFEEF1F3.toInt() else 0xFF252525.toInt()
    val border = if (dark) 0x1FFFFFFF else 0x17000000
    val accent = if (dark) 0xFFEF5350.toInt() else 0xFFE53935.toInt()
    val accentSoft = if (dark) 0x40EF5350 else 0x26E53935
    val green = 0xFF4CAF50.toInt()
    val codeBg = if (dark) 0xFF101417.toInt() else 0xFFF6F8FA.toInt()
    val shadow = if (dark) 0x59000000 else 0x1C000000
    val scrim = if (dark) 0x99000000.toInt() else 0x52101315

    fun tone(t: Tone): Int = when (t) {
        Tone.SYNTAX -> if (dark) 0xFF65717A.toInt() else 0xFFA3ADB3.toInt()
        Tone.HEADING -> heading
        Tone.STRONG, Tone.EMPHASIS -> text
        Tone.STRIKE, Tone.QUOTE -> faint
        Tone.LINK, Tone.MARKER -> accent
        Tone.URL -> faint
        Tone.CODE -> if (dark) 0xFF9ECBFF.toInt() else 0xFF005CC5.toInt()
        Tone.KEYWORD -> if (dark) 0xFFF97583.toInt() else 0xFFD73A49.toInt()
        Tone.STRING -> if (dark) 0xFF9ECBFF.toInt() else 0xFF032F62.toInt()
        Tone.NUMBER, Tone.CONSTANT -> if (dark) 0xFF79B8FF.toInt() else 0xFF005CC5.toInt()
        Tone.COMMENT -> if (dark) 0xFF77828C.toInt() else 0xFF6A737D.toInt()
        Tone.FUNCTION -> if (dark) 0xFFB392F0.toInt() else 0xFF6F42C1.toInt()
        Tone.META -> if (dark) 0xFF85E89D.toInt() else 0xFF22863A.toInt()
    }

    companion object {
        val light = Palette(false)
        val dark = Palette(true)

        fun of(c: Context): Palette {
            val night = when (Prefs.theme) {
                1 -> false
                2 -> true
                else -> c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            }
            return if (night) dark else light
        }
    }
}

object Fonts {
    /** The site's faces for Latin, the phone's own for Chinese and Japanese. */
    lateinit var ui: Typeface
    lateinit var head: Typeface
    lateinit var mono: Typeface
    lateinit var display: Typeface
    lateinit var body: Typeface
    lateinit var bodyBold: Typeface

    fun load(c: Context) {
        fun face(asset: String, weight: Int, fallback: String = "sans-serif") = Typeface.CustomFallbackBuilder(
            FontFamily.Builder(Font.Builder(c.assets, "fonts/$asset").setWeight(weight).build()).build(),
        ).setStyle(FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT)).setSystemFallback(fallback).build()
        ui = face("raleway-500.ttf", 500)
        head = ui
        mono = face("jetbrains-mono.ttf", 400)
        display = face("poiret-one.ttf", 400)
        reloadBody(c)
    }

    fun custom(c: Context) = File(c.filesDir, "font.ttf")

    fun reloadBody(c: Context) {
        val f = custom(c)
        body = Typeface.DEFAULT
        if (f.exists()) {
            try {
                body = Typeface.CustomFallbackBuilder(FontFamily.Builder(Font.Builder(f).build()).build()).setSystemFallback("sans-serif").build()
            } catch (_: Exception) {
                f.delete()
            }
        }
        bodyBold = Typeface.create(body, 700, false)
    }
}

/** Everything the rich text needs to know to draw itself; export makes its own. */
class RichStyle(val palette: Palette, val density: Float, val size: Float, val lineHeight: Float, val wide: Boolean, val shadows: Boolean = true) {
    fun dp(v: Float) = v * density

    companion object {
        fun of(c: Context): RichStyle {
            val m = c.resources.displayMetrics
            val scaled = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, Prefs.fontSize.toFloat(), m)
            return RichStyle(Palette.of(c), m.density, scaled, Prefs.lineHeight / 100f, c.resources.configuration.screenWidthDp >= 640)
        }
    }
}
