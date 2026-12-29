package work.nekow.particledrawing.animation.recipe

import work.nekow.particledrawing.i18n.LocalizedFailure
import work.nekow.particledrawing.i18n.LocalizedText
import work.nekow.particledrawing.i18n.translation

/** Shared cursor for compact command blocks; it keeps expressions intact for the recipe parser. */
internal open class ParticleBlockReader(
    private val input: String, private val label: String, private val tokens: TokenSink?,
) {
    enum class Token { KEYWORD, VALUE, NUMBER, FUNCTION, VARIABLE, OPERATOR, EXPRESSION }
    fun interface TokenSink {
        fun record(start: Int, end: Int, token: Token)
    }

    open class ParseFailure(message: String, val offset: Int) : IllegalArgumentException(message)

    private class LocalizedParseFailure(override val text: LocalizedText, offset: Int) :
        ParseFailure(text.resolve(), offset), LocalizedFailure

    fun failLocalized(key: String, offset: Int): Nothing = throw LocalizedParseFailure(translation(key), offset)

    private var cursor = 0

    fun drawFormula(terminators: Set<String>, suggesting: Boolean = false): String {
        val start = spaces()
        cursor = drawFormulaEnd(input, start, terminators, suggesting)
        record(start, cursor, Token.EXPRESSION)
        return input.substring(start, cursor).trim().also {
            if (it.isEmpty() || it.length > 2048) fail("invalid expression length")
        }
    }


    fun expression(): String {
        horizontal()
        val start = cursor
        var depth = 0
        while (cursor < input.length) {
            val ch = input[cursor]
            if (depth == 0 && ch in ";\n\r}") break
            when (ch) {
                '(', '[' -> depth++
                ')', ']' -> depth--
            }
            if (depth < 0 || ch == '{' || ch == '}') {
                record(start, cursor, Token.EXPRESSION)
                fail("unexpected '$ch' in expression")
            }
            cursor++
        }
        record(start, cursor, Token.EXPRESSION)
        if (depth != 0) fail("unclosed expression")
        return formulaSlice(start, cursor)
    }

    fun parenthesized(): String {
        expect("(")
        val start = cursor
        var depth = 1
        while (cursor < input.length) {
            when (input[cursor]) {
                '(' -> depth++
                ')' -> if (--depth == 0) {
                    val end = cursor++
                    record(start, end, Token.EXPRESSION)
                    record(end, cursor, Token.OPERATOR)
                    return formulaSlice(start, end)
                }
                '{', '}', ';' -> break
            }
            cursor++
        }
        record(start, cursor, Token.EXPRESSION)
        fail("unclosed parenthesized expression")
    }

    private fun formulaSlice(from: Int, to: Int): String = input.substring(from, to).trim().also {
        if (it.isEmpty() || it.length > 4096) fail("invalid expression length")
    }.replace(Regex("[\r\n]+"), " ")

    private fun horizontal() {
        while (cursor < input.length && input[cursor] in " \t") cursor++
    }

    private fun skipTrivia(): Int {
        var end = cursor
        while (end < input.length && (input[end].isWhitespace() || input[end] == ';')) end++
        return end
    }

    private fun spaces(): Int {
        val end = skipTrivia()
        if (tokens != null) {
            for (index in cursor until end) if (input[index] == ';') record(index, index + 1, Token.OPERATOR)
        }
        cursor = end
        return end
    }

    private fun wordEnd(start: Int): Int {
        if (start == input.length) return start
        if (input[start] in SYMBOLS) return start + 1
        var end = start + 1
        while (end < input.length && !input[end].isWhitespace() && input[end] !in ";$SYMBOLS") end++
        return end
    }

    fun peek(): String {
        val start = skipTrivia()
        return input.substring(start, wordEnd(start))
    }

    fun nextOffset(): Int = skipTrivia()

    fun word(token: Token = Token.KEYWORD): String {
        val start = spaces()
        cursor = wordEnd(start)
        if (start == cursor) return ""
        record(start, cursor, if (input[start] in SYMBOLS) Token.OPERATOR else token)
        return input.substring(start, cursor)
    }

    fun value(token: Token = Token.VALUE): String {
        val start = spaces()
        if (input.getOrNull(start) != '"') {
            while (cursor < input.length && !input[cursor].isWhitespace()) cursor++
            record(start, cursor, token)
            return input.substring(start, cursor)
        }
        cursor++
        val value = StringBuilder()
        while (cursor < input.length) {
            val ch = input[cursor++]
            if (ch == '"') {
                val next = input.getOrNull(cursor)
                if (next != null && !next.isWhitespace() && next !in ";}") fail("expected a separator after the quoted value")
                record(start, cursor, token)
                return value.toString()
            }
            value.append(if (ch == '\\') {
                if (cursor == input.length) fail("unclosed quoted value", start)
                when (val escaped = input[cursor++]) {
                    'n' -> '\n'
                    't' -> '\t'
                    '"', '\\' -> escaped
                    else -> fail("invalid escape '$escaped'")
                }
            } else ch)
        }
        fail("unclosed quoted value", start)
    }

    fun take(token: String): Boolean {
        if (peek() != token) return false
        word()
        return true
    }

    private fun record(start: Int, end: Int, token: Token) {
        if (start < end) tokens?.record(start, end, token)
    }

    fun expect(token: String) {
        if (!take(token)) fail("expected '$token', found '" + peek() + "'", skipTrivia())
    }

    fun endOfInput(): Boolean {
        spaces()
        return cursor == input.length
    }

    fun fail(message: String, offset: Int = cursor): Nothing =
        throw ParseFailure("$label: $message (character " + (cursor + 1) + ")", offset)

    companion object {
        /** Run the same grammar up to the cursor for both compose and emitter blocks. */
        fun complete(
            text: String, parse: ((Int, Collection<String>) -> Unit) -> Unit,
        ): Pair<Int, List<String>>? {
            var result: Pair<Int, List<String>>? = null
            try {
                parse { from, candidates ->
                    val prefix = text.substring(from)
                    val previous = text.getOrNull(from - 1)
                    if (previous != null && (previous.isWhitespace() || previous in "{;") &&
                        prefix.all { it.isLetterOrDigit() || it == '_' }) {
                        val options = candidates.filter { it.startsWith(prefix, ignoreCase = true) && it != prefix }
                        if (options.isNotEmpty()) result = from to options
                    }
                }
            } catch (_: IllegalArgumentException) {
                // The cursor can be at a missing or partially typed keyword.
            }
            return result
        }

        private const val SYMBOLS = "{}()=,"
        private val drawToken = Regex("""/\*[\s\S]*?(?:\*/|$)|//[^\r\n]*|"(?:\\[\s\S]|[^"\\])*(?:"|$)|[A-Za-z_]\w*|(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?|\S""")

        /** Locate the end of a bare or grouped draw formula before the following command clause. */
        fun drawFormulaEnd(input: String, start: Int, terminators: Set<String>, includePartialTerminator: Boolean = false): Int {
            var depth = 0
            var scanned = start
            var previous = ""
            for (match in drawToken.findAll(input, start)) {
                val at = match.range.first
                val token = match.value
                if (depth == 0) {
                    for (i in scanned until at) if (input[i] in "\r\n") return i
                    if (token == ";" || token == "}") return at
                    val last = previous.lastOrNull()
                    if (last != null &&
                        (last.isLetterOrDigit() || last in "_\")]") &&
                        (last == ')' || input.getOrNull(at - 1)?.isWhitespace() == true)
                    ) {
                        val partial = includePartialTerminator && match.range.last == input.lastIndex &&
                            terminators.any { it.startsWith(token) }
                        if (token in terminators || partial) return at
                    }
                }
                scanned = match.range.last + 1
                if (token.startsWith("//") || token.startsWith("/*")) continue
                when (token) {
                    "(", "[", "{" -> depth++
                    ")", "]", "}" -> depth--
                }
                previous = token
            }
            return input.length
        }
    }
}
