package com.dovgro.dovscratchpad.data

/** A piece of inline text with one style. [url] is set for links (bare http(s) addresses). */
data class Run(
    val text: String,
    val bold: Boolean = false, val italic: Boolean = false, val strike: Boolean = false,
    val underline: Boolean = false, val code: Boolean = false, val url: String? = null,
)

sealed interface Block {
    data class Heading(val level: Int, val runs: List<Run>) : Block
    /** One line of text; no runs means a blank line. */
    data class Para(val runs: List<Run>) : Block
    data class Bullet(val runs: List<Run>) : Block
    data class Numbered(val number: Int, val runs: List<Run>) : Block
    data class Pre(val text: String) : Block
}

/**
 * The small Markdown dialect of the messages (plain JVM, no android.*; the web page has the same rules in index.html):
 * `# headers`, `**bold**`, `*italic*` / `_italic_`, `~~strike~~`, `++underline++`, `- ` / `* ` / `+ ` lists, `1. ` lists,
 * `` `code` `` and fenced ``` blocks (also on one line). A backslash escapes a marker. Each line is its own paragraph.
 */
object Markdown {
    private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
    private val BULLET = Regex("^[-*+]\\s+(.*)$")
    private val NUMBERED = Regex("^(\\d{1,9})[.)]\\s+(.*)$")
    private val URL = Regex("https?://[^\\s<>\"']+")
    private const val ESCAPABLE = "\\`*_~+#-.>"

    fun parse(src: String): List<Block> {
        val lines = src.replace("\r\n", "\n").split('\n')
        val out = mutableListOf<Block>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val t = line.trim()
            if (t.startsWith("```")) {
                if (t.length >= 6 && t.endsWith("```")) { out += Block.Pre(t.substring(3, t.length - 3).trim()); i++; continue }
                val body = mutableListOf<String>()
                i++                                                   // the opening line may name a language: ignored
                while (i < lines.size && lines[i].trim() != "```") body += lines[i++]
                i++                                                   // the closing fence (or the end of the text)
                out += Block.Pre(body.joinToString("\n"))
                continue
            }
            val lead = line.trimStart()
            val h = HEADING.find(lead)
            val b = BULLET.find(lead)
            val n = NUMBERED.find(lead)
            out += when {
                h != null -> Block.Heading(h.groupValues[1].length, inline(h.groupValues[2]))
                b != null -> Block.Bullet(inline(b.groupValues[1]))
                n != null -> Block.Numbered(n.groupValues[1].toInt(), inline(n.groupValues[2]))
                t.isEmpty() -> Block.Para(emptyList())
                else -> Block.Para(inline(line))
            }
            i++
        }
        return out
    }

    /** True if the text uses any Markdown, i.e. if a rich copy would differ from the plain one. */
    fun hasFormatting(blocks: List<Block>) = blocks.any {
        when (it) {
            is Block.Para -> it.runs.any { r -> r.bold || r.italic || r.strike || r.underline || r.code || r.url != null }
            else -> true
        }
    }

    private data class Style(val bold: Boolean = false, val italic: Boolean = false, val strike: Boolean = false, val underline: Boolean = false) {
        fun with(d: String) = when (d) {
            "**" -> copy(bold = true); "~~" -> copy(strike = true); "++" -> copy(underline = true); else -> copy(italic = true)
        }
    }

    fun inline(s: String): List<Run> = mutableListOf<Run>().also { parseInto(s, Style(), it) }

    private fun parseInto(s: String, st: Style, out: MutableList<Run>) {
        val plain = StringBuilder()
        fun flush() {
            if (plain.isEmpty()) return
            val text = plain.toString(); plain.clear()
            var last = 0
            fun add(t: String, url: String?) { if (t.isNotEmpty()) out += Run(t, st.bold, st.italic, st.strike, st.underline, false, url) }
            for (m in URL.findAll(text)) { add(text.substring(last, m.range.first), null); add(m.value, m.value); last = m.range.last + 1 }
            add(text.substring(last), null)
        }
        var i = 0
        loop@ while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length && s[i + 1] in ESCAPABLE) { plain.append(s[i + 1]); i += 2; continue }
            if (c == '`') {
                val j = s.indexOf('`', i + 1)
                if (j > i + 1) {
                    flush(); out += Run(s.substring(i + 1, j), st.bold, st.italic, st.strike, st.underline, code = true)
                    i = j + 1; continue
                }
            }
            for (d in listOf("**", "~~", "++", "*", "_")) {
                if (!s.startsWith(d, i)) continue
                val j = close(s, d, i)
                if (j < 0) continue
                flush(); parseInto(s.substring(i + d.length, j), st.with(d), out)
                i = j + d.length; continue@loop
            }
            plain.append(c); i++
        }
        flush()
    }

    /** Index of the marker closing the [d] opened at [i], or -1. Markers need non-space text just inside them. */
    private fun close(s: String, d: String, i: Int): Int {
        val start = i + d.length
        if (start >= s.length || s[start].isWhitespace()) return -1
        if (d == "_" && i > 0 && s[i - 1].isLetterOrDigit()) return -1          // snake_case stays as it is
        var k = start + 1
        while (k <= s.length - d.length) {
            k = s.indexOf(d, k)
            if (k < 0) return -1
            if (s[k - 1] == '\\') { k++; continue }
            if (d == "*" && k + 1 < s.length && s[k + 1] == '*') { k += 2; continue }   // part of a bold marker
            val after = k + d.length
            if (!s[k - 1].isWhitespace() && k > start && (d != "_" || after >= s.length || !s[after].isLetterOrDigit())) return k
            k++
        }
        return -1
    }

    // ---------------------------------------------------------------- HTML for the clipboard

    private fun esc(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun html(runs: List<Run>) = buildString {
        for (r in runs) {
            var h = esc(r.text)
            if (r.code) h = "<code>$h</code>"
            if (r.bold) h = "<strong>$h</strong>"
            if (r.italic) h = "<em>$h</em>"
            if (r.strike) h = "<del>$h</del>"
            if (r.underline) h = "<u>$h</u>"
            if (r.url != null) h = "<a href=\"${esc(r.url)}\">$h</a>"
            append(h)
        }
    }

    fun toHtml(blocks: List<Block>): String = buildString {
        var i = 0
        while (i < blocks.size) {
            when (val b = blocks[i]) {
                is Block.Heading -> append("<h${b.level}>${html(b.runs)}</h${b.level}>")
                is Block.Para -> if (b.runs.isNotEmpty()) append("<p>${html(b.runs)}</p>")
                is Block.Pre -> append("<pre><code>${esc(b.text)}</code></pre>")
                is Block.Bullet -> {
                    append("<ul>")
                    while (i < blocks.size && blocks[i] is Block.Bullet) append("<li>${html((blocks[i++] as Block.Bullet).runs)}</li>")
                    append("</ul>"); continue
                }
                is Block.Numbered -> {
                    append("<ol start=\"${b.number}\">")
                    while (i < blocks.size && blocks[i] is Block.Numbered) append("<li>${html((blocks[i++] as Block.Numbered).runs)}</li>")
                    append("</ol>"); continue
                }
            }
            i++
        }
    }
}
