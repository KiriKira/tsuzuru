package moe.kirikira.tsuzuru.core

enum class Tone { SYNTAX, HEADING, STRONG, EMPHASIS, STRIKE, CODE, LINK, URL, QUOTE, MARKER, KEYWORD, STRING, NUMBER, COMMENT, FUNCTION, CONSTANT, META }

class Token(val start: Int, val end: Int, val tone: Tone)

/** Colours for the markdown source view. Works line by line so an edit only rescans what it touched. */
object SourceHighlighter {
    /** State at the start of a line: 0 = text, 1 = front matter, otherwise an open fence (char, length, language). */
    data class State(val mode: Int = 0, val fence: Char = ' ', val len: Int = 0, val lang: String = "", val code: Int = 0)

    val TEXT = State()

    private val fenceRe = Regex("^ {0,3}(?:> ?)*(?: *(?:[-*+]|\\d+[.)]) +)?\\s*(`{3,}|~{3,})\\s*([^`]*)$")
    private val closeRe = Regex("^\\s*(?:> ?)*\\s*(`{3,}|~{3,})\\s*$")
    private val lead = Regex("^(\\s*)((?:> ?)*)(\\s*)(?:(#{1,6})(?=\\s|$)|([-*+]|\\d{1,9}[.)])(?=\\s|$)(\\s+\\[[ xX]](?=\\s))?)?")
    private val rule = Regex("^ {0,3}([-*_])(?:\\s*\\1){2,}\\s*$")
    private val inline = Regex(
        "(\\\\[!-/:-@\\[-`{-~])" + // 1 escape
            "|(`+)(?:(?!\\2).)*?[^`]\\2(?!`)" + // 2 code
            "|(!?\\[)((?:[^\\[\\]]|\\[[^\\[\\]]*])*)(]\\()([^)\\s]*(?:\\([^)\\s]*\\)[^)\\s]*)*)(\\s+\"[^\"]*\")?(\\))" + // 3-8 link, image
            "|(\\*\\*\\*|\\*\\*|\\*|~~|~)(?=\\S)((?:(?!\\9).)+?)(?<=\\S)\\9" + // 9,10 emphasis
            "|(?<![\\w])(__|_)(?=\\S)(.+?)(?<=\\S)\\11(?!\\w)" + // 11,12
            "|(<https?://[^>\\s]+>|https?://[^\\s<>）」】，。]+)" + // 13 url
            "|(</?[A-Za-z][^>]*>)" + // 14 html
            "|(?<![\\\\$\\w])(\\$(?![\\s$])[^$\\n]*[^\\s$\\\\]\\$)(?![\\d$])", // 15 math
    )

    fun line(s: String, index: Int, st: State, out: MutableList<Token>): State {
        if (index == 0 && s.trimEnd() == "---") {
            out += Token(0, s.length, Tone.META)
            return State(1)
        }
        if (st.mode == 1) {
            val colon = s.indexOf(':')
            if (s.trimEnd() == "---") {
                out += Token(0, s.length, Tone.META)
                return TEXT
            }
            out += Token(0, if (colon > 0) colon + 1 else s.length, Tone.META)
            return st
        }
        if (st.mode == 2) {
            val m = closeRe.find(s)
            if (m != null && m.groupValues[1][0] == st.fence && m.groupValues[1].length >= st.len) {
                out += Token(0, s.length, Tone.SYNTAX)
                return TEXT
            }
            val code = CodeHighlighter.line(s, st.lang, st.code, out)
            return if (code == st.code) st else st.copy(code = code)
        }
        fenceRe.find(s)?.let { m ->
            out += Token(0, s.length, Tone.SYNTAX)
            val f = m.groupValues[1]
            return State(2, f[0], f.length, m.groupValues[2].trim().substringBefore(' ').lowercase())
        }
        if (rule.matches(s)) {
            out += Token(0, s.length, Tone.SYNTAX)
            return TEXT
        }
        var from = 0
        lead.find(s)?.let { m ->
            m.groups[2]?.range?.let { if (!it.isEmpty()) out += Token(it.first, it.last + 1, Tone.QUOTE) }
            m.groups[4]?.range?.let {
                out += Token(0, s.length, Tone.HEADING)
                out += Token(it.first, it.last + 1, Tone.SYNTAX)
            }
            m.groups[5]?.range?.let { out += Token(it.first, it.last + 1, Tone.MARKER) }
            m.groups[6]?.range?.let { out += Token(it.first, it.last + 1, Tone.MARKER) }
            from = m.range.last + 1
        }
        inline(s, from, s.length, out, 0)
        return TEXT
    }

    private fun inline(s: String, from: Int, to: Int, out: MutableList<Token>, depth: Int) {
        var pos = from
        while (pos < to) {
            val m = inline.find(s, pos) ?: return
            val a = m.range.first
            val b = m.range.last + 1
            if (b > to || b <= a) return
            fun g(i: Int) = m.groups[i]?.range
            fun tok(r: IntRange?, t: Tone) {
                if (r != null && !r.isEmpty()) out += Token(r.first, r.last + 1, t)
            }
            when {
                g(1) != null -> out += Token(a, a + 1, Tone.SYNTAX)
                g(2) != null -> {
                    val n = g(2)!!.count()
                    out += Token(a, b, Tone.CODE)
                    out += Token(a, a + n, Tone.SYNTAX)
                    out += Token(b - n, b, Tone.SYNTAX)
                }
                g(3) != null -> {
                    tok(g(3), Tone.SYNTAX)
                    tok(g(4), Tone.LINK)
                    tok(g(5), Tone.SYNTAX)
                    tok(g(6), Tone.URL)
                    tok(g(7), Tone.URL)
                    tok(g(8), Tone.SYNTAX)
                }
                g(9) != null || g(11) != null -> {
                    val d = g(9) ?: g(11)!!
                    val body = g(10) ?: g(12)!!
                    val mark = s.substring(d.first, d.last + 1)
                    if (mark[0] == '~') {
                        if (mark.length == 2) tok(body, Tone.STRIKE)
                    } else {
                        if (mark.length >= 2) tok(body, Tone.STRONG)
                        if (mark.length != 2) tok(body, Tone.EMPHASIS)
                    }
                    tok(d, Tone.SYNTAX)
                    out += Token(b - mark.length, b, Tone.SYNTAX)
                    if (depth < 3) inline(s, body.first, body.last + 1, out, depth + 1)
                }
                g(13) != null -> out += Token(a, b, Tone.URL)
                g(14) != null -> out += Token(a, b, Tone.SYNTAX)
                else -> out += Token(a, b, Tone.CODE)
            }
            pos = b
        }
    }
}

/** Small scanner for code blocks: comments, strings, numbers, keywords, calls. Close to github-light. */
object CodeHighlighter {
    private fun words(s: String) = s.split(' ').toHashSet()

    private val cLike = words("abstract as async await break case catch class const constructor continue crate data default defer delete do else enum export extends extern final finally fn for from fun func function go goto if impl implements import in inline instanceof interface internal is let loop match mod move mut namespace new object open operator override package private protected pub public range readonly ref return sealed select sizeof static struct super suspend switch template this throw throws trait try type typealias typedef typeof union unsafe use using val var virtual void volatile when where while with yield int long float double char bool boolean byte short unsigned signed string auto")
    private val py = words("and as assert async await break class continue def del elif else except finally for from global if import in is lambda nonlocal not or pass raise return try while with yield self")
    private val sh = words("if then else elif fi for while until do done case esac function in return export local echo sudo cd source set unset alias exit apt yum pacman systemctl docker git curl wget chmod mkdir rm cp mv cat grep sed awk")
    private val sql = words("select from where insert into values update set delete create table drop alter join left right inner outer on group by order limit having distinct and or not null primary key index as")
    private val constants = words("true false null nil none None True False undefined NaN self this super")

    private val hash = words("python py bash sh shell zsh yaml yml ymal toml ini conf ruby rb perl dockerfile makefile make r nginx code cmd")
    private val dash = words("sql lua haskell hs")

    /** [state]: 0 normal, 1 inside a block comment, 2/3 inside a triple-quoted string. Returns the next state. */
    fun line(s: String, lang: String, state: Int, out: MutableList<Token>): Int {
        if (lang == "text" || lang == "txt" || lang == "plain") return 0
        var i = 0
        val n = s.length
        if (state != 0) {
            val end = if (state == 1) "*/" else if (state == 2) "\"\"\"" else "'''"
            val k = s.indexOf(end)
            val e = if (k < 0) n else k + 3.coerceAtMost(end.length)
            if (e > 0) out += Token(0, e, if (state == 1) Tone.COMMENT else Tone.STRING)
            if (k < 0) return state
            i = e
        }
        if (lang == "diff") {
            when (s.firstOrNull()) {
                '+' -> out += Token(0, n, Tone.STRING)
                '-' -> out += Token(0, n, Tone.KEYWORD)
                '@' -> out += Token(0, n, Tone.FUNCTION)
            }
            return 0
        }
        val isHash = lang in hash || lang.isEmpty()
        val kw = when (lang) {
            "python", "py" -> py
            "bash", "sh", "shell", "zsh", "dockerfile", "" -> sh
            "sql" -> sql
            "json", "yaml", "yml", "ymal", "toml", "ini", "html", "xml", "css", "nginx", "conf", "code", "cmd" -> emptySet()
            else -> cLike
        }
        val markup = lang == "html" || lang == "xml" || lang == "vue" || lang == "svg"
        while (i < n) {
            val c = s[i]
            val p = if (i == 0) ' ' else s[i - 1]
            when {
                markup && s.startsWith("<!--", i) -> {
                    val k = s.indexOf("-->", i)
                    val e = if (k < 0) n else k + 3
                    out += Token(i, e, Tone.COMMENT)
                    i = e
                }
                isHash && c == '#' && (p.isWhitespace()) -> {
                    out += Token(i, n, Tone.COMMENT)
                    return 0
                }
                (lang in dash && s.startsWith("--", i)) || (!isHash && !markup && lang != "json" && lang !in dash && s.startsWith("//", i) && p != ':') -> {
                    out += Token(i, n, Tone.COMMENT)
                    return 0
                }
                !isHash && !markup && s.startsWith("/*", i) -> {
                    val k = s.indexOf("*/", i + 2)
                    out += Token(i, if (k < 0) n else k + 2, Tone.COMMENT)
                    if (k < 0) return 1
                    i = k + 2
                }
                (c == '"' || c == '\'') && s.startsWith("$c$c$c", i) -> {
                    val k = s.indexOf("$c$c$c", i + 3)
                    out += Token(i, if (k < 0) n else k + 3, Tone.STRING)
                    if (k < 0) return if (c == '"') 2 else 3
                    i = k + 3
                }
                (c == '"' || c == '`' || (c == '\'' && !p.isLetterOrDigit())) && !(lang == "rust" && c == '\'') -> {
                    var k = i + 1
                    while (k < n && s[k] != c) k += if (s[k] == '\\') 2 else 1
                    val e = minOf(k + 1, n)
                    val key = lang == "json" && s.drop(e).trimStart().startsWith(":")
                    out += Token(i, e, if (key) Tone.CONSTANT else Tone.STRING)
                    i = e
                }
                c.isDigit() && !p.isLetterOrDigit() && p != '_' -> {
                    var k = i + 1
                    while (k < n && (s[k].isLetterOrDigit() || s[k] == '.' || s[k] == '_')) k++
                    out += Token(i, k, Tone.NUMBER)
                    i = k
                }
                c.isLetter() || c == '_' || c == '$' && !isHash -> {
                    var k = i + 1
                    while (k < n && (s[k].isLetterOrDigit() || s[k] == '_')) k++
                    val w = s.substring(i, k)
                    val next = s.getOrNull(k)
                    when {
                        markup && (p == '<' || p == '/') -> out += Token(i, k, Tone.META)
                        markup && next == '=' -> out += Token(i, k, Tone.FUNCTION)
                        w in constants -> out += Token(i, k, Tone.NUMBER)
                        w in kw || (lang == "sql" && w.lowercase() in kw) -> out += Token(i, k, Tone.KEYWORD)
                        next == '(' -> out += Token(i, k, Tone.FUNCTION)
                        next == ':' && (lang == "yaml" || lang == "yml" || lang == "ymal") -> out += Token(i, k, Tone.META)
                    }
                    i = k
                }
                else -> i++
            }
        }
        return 0
    }
}
