package work.nekow.particledrawing.animation.recipe

/** Shared cursor for compact command blocks; it keeps expressions intact for the recipe parser. */
internal open class ParticleBlockReader(private val input: String, private val label: String) {
    protected var cursor = 0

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
                '{', '}' -> fail("unexpected '$ch' in expression")
            }
            if (depth < 0) fail("unexpected '$ch' in expression")
            cursor++
        }
        if (depth != 0) fail("unclosed expression")
        return formulaSlice(start, cursor)
    }

    fun parenthesized(): String {
        expect("(")
        val start = cursor
        var depth = 1
        while (cursor < input.length) {
            when (input[cursor++]) {
                '(' -> depth++
                ')' -> if (--depth == 0) return formulaSlice(start, cursor - 1)
                '{', '}', ';' -> fail("unclosed parenthesized expression")
            }
        }
        fail("unclosed parenthesized expression")
    }

    private fun formulaSlice(from: Int, to: Int): String = input.substring(from, to).trim().also {
        if (it.isEmpty() || it.length > 4096) fail("invalid expression length")
    }.replace(Regex("[\r\n]+"), " ")

    private fun horizontal() {
        while (cursor < input.length && input[cursor] in " \t") cursor++
    }

    fun spaces() {
        while (cursor < input.length && (input[cursor].isWhitespace() || input[cursor] == ';')) cursor++
    }

    fun peek(): String {
        val here = cursor
        return word().also { cursor = here }
    }

    fun word(): String {
        spaces()
        if (cursor >= input.length) return ""
        val start = cursor
        if (input[cursor] in "{}()=,") return input[cursor++].toString()
        while (cursor < input.length && !input[cursor].isWhitespace() && input[cursor] !in ";{}()=,") cursor++
        return input.substring(start, cursor)
    }

    fun take(token: String): Boolean {
        val here = cursor
        if (word() == token) return true
        cursor = here
        return false
    }

    fun expect(token: String) {
        if (!take(token)) fail("expected '$token', found '" + peek() + "'")
    }

    fun endOfInput(): Boolean {
        spaces()
        return cursor == input.length
    }

    fun fail(message: String): Nothing =
        throw IllegalArgumentException("$label: $message (character " + (cursor + 1) + ")")
}
