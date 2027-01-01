package moe.kirikira.tsuzuru.ui

import android.content.ContentValues
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.text.format.DateUtils
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.TextView
import moe.kirikira.tsuzuru.MainActivity
import moe.kirikira.tsuzuru.R
import moe.kirikira.tsuzuru.core.FrontMatter
import moe.kirikira.tsuzuru.core.ImageHost
import moe.kirikira.tsuzuru.core.MarkdownParser
import moe.kirikira.tsuzuru.core.Words
import moe.kirikira.tsuzuru.data.Export
import moe.kirikira.tsuzuru.data.Images
import moe.kirikira.tsuzuru.data.Prefs
import moe.kirikira.tsuzuru.data.Secrets
import moe.kirikira.tsuzuru.data.ShareProvider
import moe.kirikira.tsuzuru.data.Store
import moe.kirikira.tsuzuru.data.Uploader
import moe.kirikira.tsuzuru.edit.Frame
import moe.kirikira.tsuzuru.edit.RichText
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max

/** Every sheet that is not part of typing. */
class Panels(private val act: MainActivity) {
    private val host = act.host
    private val p = host.palette
    private fun dp(v: Number) = act.dp(v)

    // ---- article ----

    fun menu(e: Editor) {
        val s = Sheet(host, null)
        s.action(R.drawable.ic_share, "导出", "Markdown、长图、PDF") { s.close { export(e.content()) } }
        s.action(R.drawable.ic_info, "文章信息", "分类、标签、日期、摘要") { s.close { info(e) } }
        s.action(R.drawable.ic_bullet, "目录") { s.close { outline(e) } }
        s.action(R.drawable.ic_find, "查找和替换") { s.close { e.openFind() } }
        s.action(R.drawable.ic_typeset, "一键排版", "在中文和英文、数字之间补空格") { s.close { e.typeset() } }
        s.action(R.drawable.ic_history, "历史版本") { s.close { history(e) } }
        s.action(if (e.locked) R.drawable.ic_unlock else R.drawable.ic_lock, if (e.locked) "解锁" else "锁定，防止误改") { s.close { e.keepLocked(!e.locked) } }
        s.action(R.drawable.ic_trash, "移到回收站", color = p.accent) { s.close { act.trash(e.id) } }
        s.open()
    }

    private fun info(e: Editor) {
        val f = e.frontMatter()
        val s = Sheet(host, "文章信息")
        val catKey = f.key(FrontMatter.CATEGORY)
        val dateKey = f.key(FrontMatter.DATE)
        val exKey = f.key(FrontMatter.EXCERPT)
        fun split(t: CharSequence) = t.split(',', '，', '、').map { it.trim() }.filter { it.isNotEmpty() }
        val cat = s.input("分类", "可以不填", f.categories.joinToString("，"))
        val tags = s.input("标签", "用逗号隔开", f.list("tags").joinToString("，"))
        val date = s.input("日期", "2027-01-01", f[dateKey].orEmpty())
        val ex = s.input("摘要", "可以不填", f[exKey].orEmpty(), lines = 2)
        s.body.addView(View(act), lp(MATCH_PARENT, dp(8)))
        val wasDraft = f["draft"] == "true"
        var draft = wasDraft
        s.toggle("草稿", "在文章里标上 draft，多数网站生成器会跳过它", draft) { draft = it }
        s.buttons(button(act, "取消", p) { s.close() }, button(act, "完成", p, true) {
            val d = date.text.toString().trim()
            if (d.isNotEmpty() && d != f[dateKey] && Export.date(d) == null) {
                host.toast("日期要写成 2027-01-01 或 2027-01-01T08:00:00Z")
                return@button
            }
            e.meta {
                // Only what was changed here is written, in the article's own terms.
                val c = split(cat.text)
                if (c != split(f.categories.joinToString(","))) when {
                    c.isEmpty() -> it[catKey] = null
                    catKey == "categories" -> it.setList(catKey, c)
                    else -> it[catKey] = cat.text.toString().trim()
                }
                val t = split(tags.text)
                if (t != split(f.list("tags").joinToString(","))) if (t.isEmpty()) it["tags"] = null else it.setList("tags", t)
                if (d != f[dateKey].orEmpty()) if (d.isEmpty()) it[dateKey] = null else it.setRaw(dateKey, d)
                val x = ex.text.toString().replace('\n', ' ').trim()
                if (x != f[exKey].orEmpty().trim()) it[exKey] = x.ifEmpty { null }
                if (draft != wasDraft) it.setRaw("draft", draft.toString())
            }
            s.close()
        })
        s.open()
    }

    private fun outline(e: Editor) {
        val list = e.outline()
        val s = Sheet(host, "目录")
        if (list.isEmpty()) s.note("这篇文章还没有标题。", p.faint)
        val low = list.minOfOrNull { it.first } ?: 1
        for ((level, text, at) in list) s.body.addView(label(act, text.ifBlank { "（空标题）" }, if (level == low) 16f else 15f, if (level == low) p.text else p.textMuted) {
            oneLine()
            setPadding(dp((level - low) * 18), dp(13), 0, dp(13))
            press(p, dp(10).toFloat())
            tap { s.close { e.jump(at) } }
        }, lp())
        s.open()
    }

    private fun history(e: Editor) {
        val now = e.content()
        Store.flush()
        val list = Store.history(e.id)
        val s = Sheet(host, "历史版本")
        if (list.isEmpty()) s.note("写作时每五分钟留一个版本，会出现在这里。", p.faint)
        for (v in list) s.action(R.drawable.ic_history, DateUtils.formatDateTime(act, v.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH), "${v.words} 字") {
            s.close { version(e, v.file, now) }
        }
        s.open()
    }

    private fun version(e: Editor, f: File, now: String) {
        val md = Store.text(f)
        val s = Sheet(host, if (md == now) "和现在一样" else "恢复到这个版本？")
        val t = RichTextView(act, md)
        s.body.addView(t, lp())
        s.buttons(button(act, "返回", p) { s.close { history(e) } }, button(act, "恢复", p, true) {
            s.close {
                e.restore(md)
                host.toast("已恢复，原来的内容也留了一个版本")
            }
        })
        s.open()
    }

    /** Read-only rendering of an article. */
    private class RichTextView(c: MainActivity, md: String) : View(c) {
        private val look = RichStyle.of(c)
        private val blocks = MarkdownParser.parse(md.substring(MarkdownParser.frontMatterEnd(md))).blocks
        private val paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = look.size
            color = look.palette.text
            typeface = Fonts.body
        }
        private var rich: RichText? = null
        private var l: android.text.StaticLayout? = null
        private val w = Images::watch
        private val seen: (String) -> Unit = { l = null; requestLayout(); invalidate() }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            w(seen)
        }

        override fun onDetachedFromWindow() {
            Images.unwatch(seen)
            super.onDetachedFromWindow()
        }

        override fun onMeasure(ws: Int, hs: Int) {
            val width = MeasureSpec.getSize(ws)
            if (l == null || l!!.width != width) {
                val r = RichText(look, Frame(width, width * 2), Images.screen)
                val t = r.build(blocks)
                rich = r
                l = android.text.StaticLayout.Builder.obtain(t, 0, max(0, t.length - 1), paint, width).setIncludePad(false).build()
            }
            setMeasuredDimension(width, l!!.height)
        }

        override fun onDraw(c: Canvas) {
            val x = l ?: return
            rich!!.drawBehind(c, x.text as android.text.Spanned, x, x.width)
            x.draw(c)
        }
    }

    // ---- export ----

    fun export(md: String) {
        val s = Sheet(host, "导出")
        var save = false
        s.body.addView(Segments(act, p, listOf("分享", "存到手机"), 0, listOf("分享", "存到手机")) { save = it == 1 }, lp(MATCH_PARENT, dp(44)).m(0, 0, 0, dp(14)))

        val now = Store.resolve(md)
        val left = Store.localImages(now).filter { it.url == null }
        if (left.isNotEmpty()) {
            val why = if (Prefs.imageHost() == null) "还没有设置图床。" else left.firstNotNullOfOrNull { it.error }?.let { "原因：$it。" } ?: "正在等网络。"
            val box = column(act) {
                background = rounded(p.accentSoft, dp(14).toFloat())
                setPadding(dp(16), dp(14), dp(16), dp(6))
                addView(label(act, "${left.size} 张图片还没有上传", 15f, p.text))
                addView(label(act, why + "导出的 Markdown 在别处会看不到这些图片；长图和 PDF 不受影响。", 13f, p.textMuted) { setLineSpacing(0f, 1.35f) }, lp().m(0, dp(6)))
                addView(label(act, if (Prefs.imageHost() == null) "设置图床" else "现在上传", 14f, p.accent) {
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    tap {
                        if (Prefs.imageHost() == null) s.close { imageHost() } else {
                            text = "正在上传…"
                            Uploader.kick(true) { s.close { export(md) } }
                        }
                    }
                }, lp(WRAP_CONTENT, dp(44)))
            }
            s.body.addView(box, lp().m(0, 0, 0, dp(8)))
        }

        fun go(busy: TextView?, make: () -> List<File>) {
            busy?.text = "正在生成…"
            work.execute {
                val r = runCatching {
                    Export.clean(act)
                    make()
                }
                act.runOnUiThread {
                    r.onSuccess { files -> s.close { if (save) keep(files) else send(files) } }
                        .onFailure {
                            android.util.Log.e("tsuzuru", "export", it)
                            s.close { host.toast("没有导出成功：${it.message ?: it.javaClass.simpleName}") }
                        }
                }
            }
        }

        fun item(res: Int, name: String, note: String, make: () -> List<File>) {
            lateinit var v: View
            v = s.action(res, name, note) {
                val texts = (v as android.view.ViewGroup).getChildAt(1) as android.view.ViewGroup
                go(texts.getChildAt(1) as? TextView, make)
            }
        }
        item(R.drawable.ic_md, "Markdown", "带 front matter，适合静态网站") { listOf(Export.markdown(act, now)) }
        if (left.isNotEmpty()) item(R.drawable.ic_zip, "Markdown 和图片", "压缩包，没上传的图片放在 images 文件夹") { listOf(Export.bundle(act, now)) }
        item(R.drawable.ic_longimg, "长图", if (p.dark) "深色，和现在看到的一样" else "默认样式的排版") { Export.picture(act, now, p.dark) }
        item(R.drawable.ic_pdf, "PDF", "A4，文字可以选中和搜索") { listOf(Export.pdf(act, now)) }
        s.open()
    }

    private fun mime(f: File) = when (f.extension) {
        "png" -> "image/png"
        "jpg" -> "image/jpeg"
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        else -> "text/markdown"
    }

    private fun send(files: List<File>) {
        val uris = ArrayList(files.map(ShareProvider::uri))
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        i.type = mime(files[0])
        i.clipData = android.content.ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        act.startActivity(Intent.createChooser(i, null))
    }

    private fun keep(files: List<File>) {
        if (mime(files[0]).startsWith("image/")) {
            work.execute {
                val ok = files.all { f ->
                    val v = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime(f))
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/綴る")
                    }
                    val u = act.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
                    u != null && runCatching { act.contentResolver.openOutputStream(u)!!.use { o -> f.inputStream().use { it.copyTo(o) } } }.isSuccess
                }
                act.runOnUiThread { host.toast(if (ok) "已存到相册的「綴る」" else "没有存成功") }
            }
            return
        }
        val f = files[0]
        act.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime(f)).putExtra(Intent.EXTRA_TITLE, f.name)) { d ->
            val u = d?.data ?: return@launch
            work.execute {
                val ok = runCatching { act.contentResolver.openOutputStream(u, "wt")!!.use { o -> f.inputStream().use { it.copyTo(o) } } }.isSuccess
                act.runOnUiThread { host.toast(if (ok) "已保存" else "没有存成功") }
            }
        }
    }

    // ---- settings ----

    fun settings() {
        val s = Sheet(host, "设置")
        s.action(R.drawable.ic_cloudup, "图床", when (Prefs.host) {
            1 -> "S3 / R2：${Prefs.s3Bucket}"
            2 -> "S.EE"
            3 -> "SM.MS"
            else -> "没有设置，图片先存在手机上"
        }) { s.close { imageHost() } }
        s.action(R.drawable.ic_rich, "外观", "主题、字号、行距、字体") { s.close { look() } }
        s.action(R.drawable.ic_sliders, "写作", "打字机模式、光标、快捷输入") { s.close { writing() } }
        s.action(R.drawable.ic_stats, "写作统计") { s.close { stats() } }
        s.action(R.drawable.ic_imports, "导入 Markdown 文件") {
            s.close {
                act.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/octet-stream")).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)) { d ->
                    val c = d?.clipData
                    act.import(if (c != null) List(c.itemCount) { c.getItemAt(it).uri } else listOfNotNull(d?.data))
                }
            }
        }
        s.action(R.drawable.ic_trash, "回收站") { s.close { trash() } }
        s.toggle("应用锁", "离开 15 秒后，要用指纹或锁屏密码打开", Prefs.lock) { on ->
            if (on) act.authenticate { Prefs.lock = true } else Prefs.lock = false
        }
        s.open()
    }

    fun imageHost() {
        val s = Sheet(host, "图床")
        s.body.addView(Segments(act, p, listOf("不用", "R2 / S3", "S.EE", "SM.MS"), Prefs.host, listOf("不用图床", "R2 或 S3", "S.EE", "SM.MS")) { i ->
            Prefs.host = i
            s.close { imageHost() }
        }, lp(MATCH_PARENT, dp(44)).m(0, 0, 0, dp(6)))
        val save = ArrayList<() -> Unit>()
        fun bind(name: String, hint: String, v: String, secret: Boolean = false, put: (String) -> Unit) {
            val f = s.input(name, if (secret && v.isNotEmpty()) "已保存，重新填写会替换" else hint, if (secret) "" else v, secret)
            if (!secret) f.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            save += { f.text.toString().trim().let { if (!secret || it.isNotEmpty()) put(it) } }
        }
        when (Prefs.host) {
            1 -> {
                bind("接口地址", "https://<账户 ID>.r2.cloudflarestorage.com", Prefs.s3Endpoint) {
                    Prefs.s3Endpoint = when {
                        it.isEmpty() || it.startsWith("https://") -> it.trimEnd('/')
                        it.matches(Regex("[0-9a-f]{32}")) -> ImageHost.r2(it)
                        else -> "https://" + it.removePrefix("http://").trimEnd('/')
                    }
                }
                bind("存储桶", "images", Prefs.s3Bucket) { Prefs.s3Bucket = it }
                bind("区域", "R2 填 auto", Prefs.s3Region) { Prefs.s3Region = it }
                bind("Access Key ID", "", Secrets["s3Key"], true) { Secrets["s3Key"] = it }
                bind("Secret Access Key", "", Secrets["s3Secret"], true) { Secrets["s3Secret"] = it }
                bind("图片的公开地址", "https://img.example.com", Prefs.s3Public) { Prefs.s3Public = if (it.isEmpty() || it.startsWith("http")) it.trimEnd('/') else "https://" + it.trimEnd('/') }
                bind("路径", ImageHost.DEFAULT_PATH, Prefs.s3Path) { Prefs.s3Path = it }
            }
            2 -> {
                s.note("SM.MS 的后继。在 s.ee 的 Tools 里生成 API Token。")
                bind("API Token", "", Secrets["see"], true) { Secrets["see"] = it }
            }
            3 -> bind("API Token", "", Secrets["smms"], true) { Secrets["smms"] = it }
            else -> s.note("图片会存在这台手机上，随时可以再设置图床，之前插入的图片会自动补传。")
        }
        s.toggle("压缩图片", "转成 WebP，长边不超过 2400；拍摄地点也会一并去掉", Prefs.shrink) { Prefs.shrink = it }
        s.toggle("只用 Wi-Fi 上传", null, Prefs.wifiOnly) { Prefs.wifiOnly = it }
        if (Prefs.host != 0) {
            val state = s.note("", p.textMuted)
            s.buttons(button(act, "测试上传", p) {
                save.forEach { it() }
                test(state)
            }, button(act, "保存", p, true) {
                save.forEach { it() }
                if (Prefs.imageHost() == null) {
                    state.setTextColor(p.accent)
                    state.text = "还有没填完的项目。"
                } else s.close { Uploader.kick(true) }
            })
        }
        s.open()
    }

    /** Uploads a small picture for real; nothing less proves the keys and the bucket's rules. */
    private fun test(out: TextView) {
        val h = Prefs.imageHost()
        if (h == null) {
            out.setTextColor(p.accent)
            out.text = "还有没填完的项目。"
            return
        }
        out.setTextColor(p.textMuted)
        out.text = "正在上传一张测试图片…"
        work.execute {
            val r = runCatching { Uploader.test(h) }
            act.runOnUiThread {
                out.setTextColor(if (r.isSuccess) p.green else p.accent)
                out.text = r.fold({ "成功：$it" }, { "失败：" + (if (it is java.net.UnknownHostException) "找不到服务器，检查地址和网络" else it.message ?: it.javaClass.simpleName) })
            }
        }
    }

    private fun stepper(s: Sheet, name: String, value: Int, range: IntProgression, show: (Int) -> String, f: (Int) -> Unit) {
        var v = value
        val t = label(act, show(v), 16f, p.text) { gravity = android.view.Gravity.CENTER }
        fun go(by: Int) {
            v = (v + by * range.step).coerceIn(range.first, range.last)
            t.text = show(v)
            f(v)
        }
        s.body.addView(row(act) {
            addView(label(act, name, 16f, p.text), lp(0, WRAP_CONTENT, 1f))
            addView(icon(act, R.drawable.ic_rule, "$name 减小", p) { go(-1) })
            addView(t, lp(dp(56), WRAP_CONTENT))
            addView(icon(act, R.drawable.ic_plus, "$name 增大", p) { go(1) })
        }, lp().m(0, dp(4)))
    }

    private fun look() {
        val s = Sheet(host, "外观")
        var changed = false
        s.body.addView(Segments(act, p, listOf("跟随系统", "浅色", "深色"), Prefs.theme, listOf("跟随系统", "浅色", "深色")) {
            Prefs.theme = it
            changed = true
        }, lp(MATCH_PARENT, dp(44)).m(0, 0, 0, dp(14)))
        stepper(s, "字号", Prefs.fontSize, 12..24 step 1, { "$it" }) {
            Prefs.fontSize = it
            changed = true
        }
        stepper(s, "行距", Prefs.lineHeight, 140..240 step 5, { "%.2f".format(it / 100f) }) {
            Prefs.lineHeight = it
            changed = true
        }
        s.note("默认是字号 15、行距 1.85。导出的长图始终用默认排版。", p.faint)
        val own = Fonts.custom(act).exists()
        s.action(R.drawable.ic_rich, if (own) "换一个正文字体" else "使用自己的正文字体", "选一个 TTF 或 OTF 文件") {
            s.close {
                act.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")) { d ->
                    val u = d?.data ?: return@launch
                    act.contentResolver.openInputStream(u)!!.use { i -> Fonts.custom(act).outputStream().use { i.copyTo(it) } }
                    Fonts.reloadBody(act)
                    if (Fonts.custom(act).exists()) act.rebuild() else host.toast("这个文件不是能用的字体")
                }
            }
        }
        if (own) s.action(R.drawable.ic_close, "恢复默认字体") {
            Fonts.custom(act).delete()
            Fonts.reloadBody(act)
            changed = true
            s.close()
        }
        s.onClosed = { if (changed) act.rebuild() }
        s.open()
    }

    private fun writing() {
        val s = Sheet(host, "写作")
        s.toggle("打字机模式", "正在写的一行保持在屏幕中上部", Prefs.typewriter) { Prefs.typewriter = it }
        s.toggle("自动补全括号", "输入「 自动补 」，删除时成对删除", Prefs.pairs) { Prefs.pairs = it }
        s.toggle("呼吸光标", null, Prefs.breathing) { Prefs.breathing = it }
        s.toggle("先阅读，双击再编辑", "避免打开文章时误触", Prefs.readFirst) { Prefs.readFirst = it }
        val f = s.input("快捷输入", "", Prefs.snippets, lines = 4, mono = true)
        s.note("每行一个，写成“名称=内容”，显示在工具栏末尾。{|} 是光标位置，\\n 是换行，{yyyy-MM-dd} 这样的写法会换成当前时间。", p.faint)
        s.buttons(button(act, "完成", p, true) { s.close() })
        s.onClosed = { Prefs.snippets = f.text.toString() }
        s.open()
    }

    private fun stats() {
        Store.flush()
        val days = Store.stats(14)
        val s = Sheet(host, "写作统计")
        val today = days.last().second
        s.body.addView(label(act, "$today", 44f, p.heading) { typeface = Fonts.display })
        s.note("今天写下的字", p.faint)
        s.body.addView(Bars(act, p, days.map { it.first.dayOfMonth to it.second }), lp(MATCH_PARENT, dp(150)))
        s.note("最近 14 天共 ${days.sumOf { it.second }} 字，文章库里一共 ${Store.list(false).sumOf { it.words }} 字。")
        s.open()
    }

    private class Bars(c: MainActivity, private val p: Palette, private val v: List<Pair<Int, Int>>) : View(c) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = c.d * 11
            textAlign = Paint.Align.CENTER
            typeface = Fonts.ui
        }

        init {
            contentDescription = v.joinToString("，") { "${it.first} 日 ${it.second} 字" }
        }

        override fun onDraw(c: Canvas) {
            val top = max(1, v.maxOf { it.second })
            val w = width / v.size.toFloat()
            val floor = height - dp(22).toFloat()
            v.forEachIndexed { i, (day, n) ->
                val x = w * i + w / 2
                val h = (floor - dp(18)) * n / top
                paint.color = if (i == v.size - 1) p.accent else p.faint
                val r = dp(3).toFloat()
                if (n > 0) c.drawRoundRect(x - w * .28f, floor - max(h, dp(3).toFloat()), x + w * .28f, floor, r, r, paint) else c.drawCircle(x, floor - dp(2), dp(1.5f).toFloat(), paint)
                if (n == top && n > 0) c.drawText("$n", x, floor - h - dp(6), paint)
                paint.color = p.faint
                c.drawText("$day", x, height - dp(4).toFloat(), paint)
            }
        }
    }

    private fun trash() {
        val s = Sheet(host, "回收站")
        val list = Store.list(true)
        if (list.isEmpty()) s.note("空的。", p.faint)
        for (d in list) s.action(R.drawable.ic_restore, d.title.ifBlank { "无标题" }, "${d.words} 字，点一下恢复") {
            s.close {
                Store.flag(d.id, "trashed", 0)
                host.toast("已恢复")
            }
        }
        if (list.isNotEmpty()) s.action(R.drawable.ic_trash, "清空回收站", "连同历史版本一起删除，不能恢复", p.accent) {
            s.close {
                val c = Sheet(host, "彻底删除 ${list.size} 篇文章？")
                c.note("历史版本也会一起删除，不能恢复。")
                c.buttons(button(act, "取消", p) { c.close() }, button(act, "彻底删除", p, true) { c.close { list.forEach { Store.purge(it.id) } } })
                c.open()
            }
        }
        s.open()
    }

    companion object {
        private val work = Executors.newSingleThreadExecutor()
    }
}
