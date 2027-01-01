package moe.kirikira.tsuzuru

import android.app.Application
import moe.kirikira.tsuzuru.data.Images
import moe.kirikira.tsuzuru.data.Prefs
import moe.kirikira.tsuzuru.data.Secrets
import moe.kirikira.tsuzuru.data.Store
import moe.kirikira.tsuzuru.data.Uploader
import moe.kirikira.tsuzuru.ui.Fonts
import ru.noties.jlatexmath.JLatexMathAndroid

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Secrets.init(this)
        Store.init(this)
        Images.init(this)
        Fonts.load(this)
        JLatexMathAndroid.init(this)
        Uploader.init(this)
    }
}
