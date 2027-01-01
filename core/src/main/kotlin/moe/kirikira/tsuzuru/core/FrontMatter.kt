package moe.kirikira.tsuzuru.core

/**
 * The few front matter fields the app edits. Only the lines of changed fields are rewritten; unknown
 * keys, comments and order stay as they are. Site generators name the same thing differently, so each
 * field goes by the name the article already uses.
 */
class FrontMatter(raw: String) {
    private val lines: MutableList<String> = raw.trimEnd('\n').split('\n').let {
        if (it.size >= 2) it.subList(1, it.size - 1).toMutableList() else mutableListOf()
    }

    /** The name this article uses for a field, or the usual one when it has none. */
    fun key(names: List<String>) = names.firstOrNull { at(it) >= 0 } ?: names[0]

    val categories get() = list(key(CATEGORY))

    private fun at(key: String) = lines.indexOfFirst { it.startsWith("$key:") }

    /** Continuation lines of a block value (`tags:` followed by `  - a`). */
    private fun extent(i: Int): Int {
        var e = i + 1
        while (e < lines.size && (lines[e].startsWith(" ") || lines[e].startsWith("\t") || lines[e].startsWith("- "))) e++
        return e
    }

    operator fun get(key: String): String? {
        val i = at(key)
        if (i < 0) return null
        return unquote(lines[i].substring(key.length + 1).trim()).takeIf { it.isNotEmpty() && it != "null" }
    }

    fun list(key: String): List<String> {
        val i = at(key)
        if (i < 0) return emptyList()
        val inline = lines[i].substring(key.length + 1).trim()
        if (inline.startsWith("[")) return splitFlow(inline.removePrefix("[").removeSuffix("]"))
        if (inline.isNotEmpty()) return listOf(unquote(inline))
        return lines.subList(i + 1, extent(i)).map { unquote(it.trim().removePrefix("-").trim()) }.filter { it.isNotEmpty() }
    }

    private fun splitFlow(s: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var q = 0.toChar()
        for (c in s) {
            if (q != 0.toChar()) {
                cur.append(c)
                if (c == q) q = 0.toChar()
            } else if (c == ',') {
                out += unquote(cur.toString().trim())
                cur.clear()
            } else {
                if (c == '"' || c == '\'') q = c
                cur.append(c)
            }
        }
        out += unquote(cur.toString().trim())
        return out.filter { it.isNotEmpty() }
    }

    operator fun set(key: String, value: String?) = put(key, value?.let(::quote))
    fun setRaw(key: String, value: String) = put(key, value)
    fun setList(key: String, value: List<String>) = put(key, value.joinToString(", ", "[", "]") { quote(it) })

    private fun put(key: String, value: String?) {
        val i = at(key)
        val line = value?.let { "$key: $it" }
        if (i < 0) {
            if (line != null) lines += line
            return
        }
        for (k in extent(i) - 1 downTo i + 1) lines.removeAt(k)
        if (line == null) lines.removeAt(i) else lines[i] = line
    }

    fun render(): String = if (lines.isEmpty()) "" else lines.joinToString("\n", "---\n", "\n---\n")

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    private fun unquote(s: String): String = when {
        s.length >= 2 && s.startsWith('"') && s.endsWith('"') -> {
            val b = StringBuilder()
            var i = 1
            while (i < s.length - 1) {
                if (s[i] == '\\' && i + 1 < s.length - 1) {
                    i++
                    b.append(if (s[i] == 'n') '\n' else s[i])
                } else b.append(s[i])
                i++
            }
            b.toString()
        }
        s.length >= 2 && s.startsWith('\'') && s.endsWith('\'') -> s.substring(1, s.length - 1).replace("''", "'")
        else -> s
    }

    companion object {
        val CATEGORY = listOf("category", "categories")
        val EXCERPT = listOf("excerpt", "description", "summary")
        val DATE = listOf("date", "pubDate", "pubDatetime", "publishDate")
    }
}
