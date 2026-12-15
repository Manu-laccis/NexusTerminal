package com.nexus.terminal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

private val KeywordColor = Color(0xFFFF6B6B)
private val StringColor = Color(0xFF7EE787)
private val NumberColor = Color(0xFFFFB86B)
private val CommentColor = Color(0xFF6A737D)
private val TagColor = Color(0xFF79C0FF)

private const val MAX_HIGHLIGHT_CHARS = 30_000
private const val TRIPLE_QUOTE = "\"\"\""
private const val DQ = "\""

private class Rule(val regex: Regex, val color: Color)

private fun words(vararg w: String) =
    Regex("""\b(?:${w.joinToString("|")})\b""")

private val jsRules = listOf(
    Rule(Regex("""//.*|/\*[\s\S]*?\*/"""), CommentColor),
    Rule(
        Regex(
            DQ + """(?:\\.|[^"\\\n])*""" + DQ +
                """|'(?:\\.|[^'\\\n])*'|`(?:\\.|[^`\\])*`"""
        ),
        StringColor
    ),
    Rule(
        words(
            "const", "let", "var", "function", "return", "if", "else", "for", "while",
            "do", "switch", "case", "break", "continue", "new", "class", "extends",
            "import", "export", "from", "default", "try", "catch", "finally", "throw",
            "async", "await", "typeof", "instanceof", "in", "of", "this", "null",
            "undefined", "true", "false"
        ),
        KeywordColor
    ),
    Rule(Regex("""\b\d+(?:\.\d+)?\b"""), NumberColor)
)

private val pyRules = listOf(
    Rule(Regex("""#.*"""), CommentColor),
    Rule(
        Regex(
            TRIPLE_QUOTE + """[\s\S]*?""" + TRIPLE_QUOTE +
                """|'''[\s\S]*?'''|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'"""
        ),
        StringColor
    ),
    Rule(
        words(
            "def", "class", "return", "if", "elif", "else", "for", "while", "break",
            "continue", "pass", "import", "from", "as", "try", "except", "finally",
            "raise", "with", "lambda", "yield", "global", "nonlocal", "and", "or",
            "not", "in", "is", "None", "True", "False", "async", "await", "print"
        ),
        KeywordColor
    ),
    Rule(Regex("""\b\d+(?:\.\d+)?\b"""), NumberColor)
)

private val htmlRules = listOf(
    Rule(Regex("""<!--[\s\S]*?-->"""), CommentColor),
    Rule(Regex(""""[^"]*"|'[^']*'"""), StringColor),
    Rule(Regex("""</?[a-zA-Z][\w-]*|/?>|<!doctype"""), TagColor),
    Rule(Regex("""\b[a-zA-Z-]+(?==)"""), KeywordColor)
)

private val cssRules = listOf(
    Rule(Regex("""/\*[\s\S]*?\*/"""), CommentColor),
    Rule(Regex(""""[^"]*"|'[^']*'"""), StringColor),
    Rule(Regex("""[a-zA-Z-]+(?=\s*:)"""), KeywordColor),
    Rule(Regex("""#[0-9a-fA-F]{3,8}\b|\b\d+(?:\.\d+)?(?:px|em|rem|vh|vw|ms|s|%)?"""), NumberColor),
    Rule(Regex("""[.#]?[a-zA-Z][\w-]*(?=\s*\{)"""), TagColor)
)

private val jsonRules = listOf(
    Rule(Regex(""""(?:\\.|[^"\\])*"(?=\s*:)"""), TagColor),
    Rule(Regex(DQ + """(?:\\.|[^"\\])*""" + DQ), StringColor),
    Rule(Regex("""\b(?:true|false|null)\b"""), KeywordColor),
    Rule(Regex("""-?\b\d+(?:\.\d+)?(?:[eE][+-]?\d+)?\b"""), NumberColor)
)

private val mdRules = listOf(
    Rule(Regex("""^#{1,6} .*""", RegexOption.MULTILINE), KeywordColor),
    Rule(Regex("""`[^`\n]+`"""), StringColor),
    Rule(Regex("""\*\*[^*\n]+\*\*"""), NumberColor),
    Rule(Regex("""\[[^\]\n]+\]\([^)\n]+\)"""), TagColor)
)

private fun rulesFor(ext: String): List<Rule> = when (ext) {
    "js", "mjs" -> jsRules
    "py" -> pyRules
    "html", "htm" -> htmlRules
    "css" -> cssRules
    "json" -> jsonRules
    "md", "markdown" -> mdRules
    else -> emptyList()
}

/**
 * Colora il codice mentre si scrive. Le regole sono in ordine di priorità:
 * un pezzo già colorato (ad esempio una stringa) non viene ricolorato.
 */
class CodeHighlighter(ext: String) : VisualTransformation {
    private val rules = rulesFor(ext)

    override fun filter(text: AnnotatedString): TransformedText {
        val source = text.text
        if (rules.isEmpty() || source.length > MAX_HIGHLIGHT_CHARS) {
            return TransformedText(text, OffsetMapping.Identity)
        }

        val taken = BooleanArray(source.length)
        val styled = AnnotatedString.Builder(source)

        for (rule in rules) {
            for (match in rule.regex.findAll(source)) {
                val start = match.range.first
                val end = match.range.last + 1
                if (end <= start) continue
                var free = true
                for (i in start until end) {
                    if (taken[i]) {
                        free = false
                        break
                    }
                }
                if (!free) continue
                for (i in start until end) taken[i] = true
                styled.addStyle(SpanStyle(color = rule.color), start, end)
            }
        }

        return TransformedText(styled.toAnnotatedString(), OffsetMapping.Identity)
    }
}
