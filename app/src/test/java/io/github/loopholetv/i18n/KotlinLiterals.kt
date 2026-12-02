package io.github.loopholetv.i18n

/**
 * A string literal in Kotlin source: the [line] it starts on, its [text] with `$x` and `${…}`
 * templates removed (escapes as written), and the whole [rawLine] it starts on. [shape] is the
 * text with each template left as a single `$`; [joined] marks a literal inside a template that
 * is joined to the surrounding text by a space (`"$n ${if (n == 1) "episode" else "episodes"}"`).
 */
data class Literal(val line: Int, val text: String, val rawLine: String, val shape: String = text, val joined: Boolean = false)

/** A small Kotlin lexer: finds the string literals of a source, skipping comments and KDoc. */
object KotlinLiterals {
    fun scan(source: String): List<Literal> = Scanner(source).run().sortedBy { it.line }

    private class Scanner(private val s: String) {
        private val lines = s.lines()
        private val out = mutableListOf<Literal>()
        private var i = 0
        private var line = 1

        fun run(): List<Literal> {
            code(untilBrace = false)
            return out
        }

        /** Code, up to the `}` that closes a template when [untilBrace]. */
        private fun code(untilBrace: Boolean) {
            var depth = 0
            while (i < s.length) {
                when {
                    s.startsWith("//", i) -> while (i < s.length && s[i] != '\n') i++
                    s.startsWith("/*", i) -> blockComment()
                    s.startsWith("\"\"\"", i) -> string(raw = true)
                    s[i] == '"' -> string(raw = false)
                    s[i] == '\'' -> charLiteral()
                    s[i] == '{' -> { depth++; i++ }
                    s[i] == '}' -> {
                        i++
                        if (untilBrace && depth == 0) return
                        depth--
                    }
                    else -> advance()
                }
            }
        }

        private fun advance() {
            if (s[i] == '\n') line++
            i++
        }

        /** Kotlin block comments nest. */
        private fun blockComment() {
            i += 2
            var depth = 1
            while (i < s.length && depth > 0) {
                when {
                    s.startsWith("/*", i) -> { depth++; i += 2 }
                    s.startsWith("*/", i) -> { depth--; i += 2 }
                    else -> advance()
                }
            }
        }

        private fun charLiteral() {
            i++
            if (i < s.length && s[i] == '\\') i += 2
            while (i < s.length && s[i] != '\'' && s[i] != '\n') i++
            if (i < s.length && s[i] == '\'') i++
        }

        private fun string(raw: Boolean) {
            val startLine = line
            val firstNested = out.size
            i += if (raw) 3 else 1
            val text = StringBuilder()
            val shape = StringBuilder()
            while (i < s.length) {
                val c = s[i]
                if (raw && s.startsWith("\"\"\"", i)) {
                    // Quotes beyond the closing three belong to the text.
                    var end = i
                    while (end < s.length && s[end] == '"') end++
                    repeat(end - i - 3) { text.append('"'); shape.append('"') }
                    i = end
                    break
                }
                if (!raw && (c == '"' || c == '\n')) { i++; break }
                if (!raw && c == '\\') {
                    text.append(s, i, minOf(i + 2, s.length))
                    shape.append(s, i, minOf(i + 2, s.length))
                    i += 2
                    continue
                }
                if (c == '$' && i + 1 < s.length) {
                    val next = s[i + 1]
                    if (next == '{') {
                        i += 2
                        shape.append('$')
                        code(untilBrace = true)
                        continue
                    }
                    if (next.isLetter() || next == '_') {
                        i++
                        shape.append('$')
                        while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                        continue
                    }
                }
                text.append(c)
                shape.append(c)
                advance()
            }
            if (numberBesideSpace.containsMatchIn(shape)) {
                for (n in firstNested until out.size) out[n] = out[n].copy(joined = true)
            }
            out += Literal(startLine, text.toString(), lines.getOrElse(startLine - 1) { "" }, shape.toString())
        }
    }
}

private val twoLetterWord = Regex("""\p{L}{2,}""")
private val spaceBetweenWords = Regex("""\p{L}\S*\s+\S*\p{L}""")
private val leadingCapitalWord = Regex("""^\p{Lu}\p{Ll}+""")
/** A number or a template beside a word: "$days days", "1 day", "$browser on $os". */
/** One word, as a template joined to text yields ("episodes"). */
private val word = Regex("""^\p{L}{2,}$""")
private val numberBesideSpace = Regex("""[$\d]\s|\s[$\d]""")
/** A short capitalised or upper-case label: "OK", "EPG", "TVs". */
private val shortLabel = Regex("""^\p{Lu}[\p{L}\d]{1,5}$""")
/** An acronym's plural ("TVs"): never an identifier. */
private val acronymPlural = Regex("""^\p{Lu}{2,}s$""")
/** Where a short label is shown: a UI call, a label or title argument, a label constant, a `when` result or a default. */
private val uiCallSite = Regex(
    """\b(Text|PillButton|SectionItem|ActionRow|ChoiceRow|ToggleRow|ValueRow|OptionItem|InfoRow|Button|TextButton)\s*\(|""" +
        """\b(label|title|text|contentDescription)\s*=|\bconst val \w*_(LABEL|TITLE|TEXT)\b|->\s*"|\?:\s*"""",
)
/** `putExtra` with a key that is not shown (a prompt or title extra is). */
private val hiddenExtra = Regex("""\bputExtra\s*\((?!\s*[\w.]*EXTRA_(PROMPT|TITLE)\b)""")

/** Calls whose string arguments are never shown. */
private val nonUiCalls = Regex(
    """\bLog\.\w+\s*\(|\btestTag\s*\(|\b(require|check|error|requireNotNull|checkNotNull)\s*[({]|""" +
        """\w*PreferencesKey\s*\(|\bheader\s*\(|\bRegex\s*\(|\btoRegex\s*\(|\bofPattern\s*\(|\bIntent\s*\(""",
)
private val url = Regex("""^[a-z][a-z0-9+.-]*://.*""")
private val mime = Regex("""^(application|audio|image|text|video|multipart|font|\*)/[\w.+*-]+(\s*;.*)?$""")
private val key = Regex("""^[a-z0-9_.:/-]+$""")
/** camelCase, or PascalCase of two words or more ("NewApi", "HmacSHA256"). */
private val camelCase = Regex("""^([a-z][a-z0-9]*|[A-Z][a-z0-9]+)([A-Z][A-Za-z0-9]*)+$""")
private val screamingCase = Regex("""^[A-Z][A-Z0-9_-]*$""")
private val sql = Regex("""\b(SELECT|INSERT|UPDATE|DELETE|CREATE|DROP|ALTER|PRAGMA|FROM|WHERE|JOIN|LIKE|ORDER BY|GROUP BY|VALUES)\b""")
private val httpToken = Regex("""^(#?EXT[A-Z0-9-]*:?.*|HTTP/\S+.*|(GET|POST|PUT|HEAD|DELETE|OPTIONS) \S+.*|[A-Z][A-Za-z0-9]*(-[A-Z][A-Za-z0-9]*)+:?\s*)$""")

/**
 * Whether [lit] reads as text a person sees: a word of two letters or more, plus a space between
 * words, a number or template beside a word, a leading capitalised word, or an ellipsis; or a short
 * label ("OK", "EPG", "TVs") where labels are shown. Not a log line, check message, hidden extra,
 * key, URL, MIME type, identifier, SQL, HTTP or HLS token, or a line marked `// not UI text`.
 */
fun isUserFacing(lit: Literal): Boolean {
    val t = lit.text.trim()
    if (!twoLetterWord.containsMatchIn(t)) return false
    val raw = lit.rawLine
    if (raw.trimEnd().endsWith("// not UI text")) return false
    if (nonUiCalls.containsMatchIn(raw) || hiddenExtra.containsMatchIn(raw) || "override fun toString()" in raw) return false
    if (acronymPlural.matches(t) || (shortLabel.matches(t) && uiCallSite.containsMatchIn(raw))) return true
    if (lit.joined && word.matches(t)) return true
    val prose = spaceBetweenWords.containsMatchIn(t) || leadingCapitalWord.containsMatchIn(t) || '…' in t ||
        numberBesideSpace.containsMatchIn(lit.shape)
    if (!prose) return false
    // Checked with templates in place, so "$days days" is not mistaken for the key "days".
    val shaped = lit.shape.trim()
    return listOf(url, mime, key, camelCase, screamingCase, httpToken).none { it.matches(shaped) } && !sql.containsMatchIn(t)
}
