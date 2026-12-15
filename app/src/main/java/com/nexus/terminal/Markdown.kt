package com.nexus.terminal

/** Convertitore Markdown semplice, per l'anteprima dei file .md. Il testo viene sempre escapato. */
object Markdown {

    private fun esc(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private val codeRe = Regex("""`([^`]+)`""")
    private val boldRe = Regex("""\*\*(.+?)\*\*""")
    private val italicRe = Regex("""\*(.+?)\*""")
    private val linkRe = Regex("""\[([^\]]+)\]\((https?://[^)\s]+)\)""")
    private val headingRe = Regex("""^(#{1,6})\s+(.*)$""")
    private val bulletRe = Regex("""^\s*[-*+]\s+(.*)$""")
    private val numberedRe = Regex("""^\s*\d+[.)]\s+(.*)$""")
    private val ruleRe = Regex("""^\s*([-*_])(\s*\1){2,}\s*$""")

    private fun inline(raw: String): String {
        var r = esc(raw)
        r = codeRe.replace(r) { "<code>" + it.groupValues[1] + "</code>" }
        r = boldRe.replace(r) { "<b>" + it.groupValues[1] + "</b>" }
        r = italicRe.replace(r) { "<i>" + it.groupValues[1] + "</i>" }
        r = linkRe.replace(r) {
            "<a href=\"" + it.groupValues[2] + "\">" + it.groupValues[1] + "</a>"
        }
        return r
    }

    fun toHtml(source: String): String {
        val out = StringBuilder()
        val paragraph = ArrayList<String>()
        var list: String? = null
        var inCode = false

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                out.append("<p>").append(inline(paragraph.joinToString(" "))).append("</p>\n")
                paragraph.clear()
            }
        }

        fun closeList() {
            list?.let { out.append("</").append(it).append(">\n") }
            list = null
        }

        fun openList(kind: String) {
            if (list != kind) {
                closeList()
                out.append("<").append(kind).append(">\n")
                list = kind
            }
        }

        for (line in source.lines()) {
            if (line.trimStart().startsWith("```")) {
                if (inCode) {
                    out.append("</code></pre>\n")
                    inCode = false
                } else {
                    flushParagraph()
                    closeList()
                    out.append("<pre><code>")
                    inCode = true
                }
                continue
            }
            if (inCode) {
                out.append(esc(line)).append('\n')
                continue
            }

            val heading = headingRe.find(line)
            val bullet = bulletRe.find(line)
            val numbered = numberedRe.find(line)

            when {
                line.isBlank() -> {
                    flushParagraph()
                    closeList()
                }

                heading != null -> {
                    flushParagraph()
                    closeList()
                    val level = heading.groupValues[1].length
                    out.append("<h").append(level).append('>')
                        .append(inline(heading.groupValues[2]))
                        .append("</h").append(level).append(">\n")
                }

                ruleRe.matches(line) -> {
                    flushParagraph()
                    closeList()
                    out.append("<hr>\n")
                }

                bullet != null -> {
                    flushParagraph()
                    openList("ul")
                    out.append("<li>").append(inline(bullet.groupValues[1])).append("</li>\n")
                }

                numbered != null -> {
                    flushParagraph()
                    openList("ol")
                    out.append("<li>").append(inline(numbered.groupValues[1])).append("</li>\n")
                }

                line.trimStart().startsWith(">") -> {
                    flushParagraph()
                    closeList()
                    out.append("<blockquote>")
                        .append(inline(line.trimStart().removePrefix(">").trim()))
                        .append("</blockquote>\n")
                }

                else -> {
                    closeList()
                    paragraph.add(line.trim())
                }
            }
        }

        if (inCode) out.append("</code></pre>\n")
        flushParagraph()
        closeList()

        return PAGE_HEAD + out.toString() + "</body></html>"
    }

    private const val PAGE_HEAD = "<!doctype html><html><head><meta charset=\"utf-8\">" +
        "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
        "<style>" +
        "body{font-family:sans-serif;line-height:1.55;padding:14px;color:#222;}" +
        "pre{background:#f3f3f3;padding:10px;border-radius:6px;overflow:auto;}" +
        "code{background:#f3f3f3;padding:1px 4px;border-radius:4px;font-family:monospace;}" +
        "pre code{padding:0;}" +
        "blockquote{border-left:4px solid #ccc;margin:8px 0;padding:2px 12px;color:#555;}" +
        "h1,h2{border-bottom:1px solid #ddd;padding-bottom:4px;}" +
        "</style></head><body>"
}
