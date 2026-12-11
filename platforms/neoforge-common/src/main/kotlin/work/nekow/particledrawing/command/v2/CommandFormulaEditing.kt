package work.nekow.particledrawing.command.v2

import work.nekow.particledrawing.animation.recipe.RecipeExpressions
import work.nekow.particledrawing.animation.script.BuiltinRegistry
import work.nekow.particledrawing.api.EntityProp
import work.nekow.particledrawing.api.WorldProp
import work.nekow.particledrawing.command.CommandPreview.Kind
import work.nekow.particledrawing.command.CommandPreview.Span

internal object CommandFormulaEditing {
    private val constants = setOf("PI", "E", "TAU", "HALF_PI", "QUARTER_PI", "DEG2RAD", "RAD2DEG")
    private val variables = setOf("i", "n", "u", "t", "dt", "age", "life", "progress", "pos", "velocity",
        "acceleration", "color", "size", "this", "world", "entity")
    private val members = setOf("x", "y", "z", "w", "r", "g", "b", "a")
    private val mathConstants = setOf("pi", "e", "tau", "halfPi", "quarterPi", "deg2rad", "rad2deg")
    private val identifier = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val mathMember = Regex("""(?:^|[^\w.])math\s*\.$""")
    private val entityMember = Regex("""(?:^|[^\w.])entity\.[A-Za-z_][A-Za-z0-9_]*\.$""")
    private val tokens = Regex(
        """//[^\n]*|/\*[\s\S]*?(?:\*/|$)|"(?:\\[\s\S]|[^"\\])*+(?:"|$)|\{[A-Za-z0-9_.:-]+}|[A-Za-z_][A-Za-z0-9_]*|(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?|\S""",
    )

    // Keep a mapping back to the command since escaped quotes and newlines occupy two input characters.
    class Text(raw: String, val start: Int, quoted: Boolean) {
        private val offsets = mutableListOf<Int>()
        val value = buildString {
            var index = if (quoted) 1 else 0
            while (index < raw.length) {
                val char = raw[index]
                if (quoted && char == '"') break
                offsets += start + index++
                append(if (quoted && char == '\\' && index < raw.length) {
                    when (val escaped = raw[index++]) {
                        'n' -> '\n'
                        't' -> '\t'
                        else -> escaped
                    }
                } else char)
            }
            offsets += start + index
        }

        val closed = quoted && offset(value.length) < start + raw.length

        fun offset(index: Int): Int = offsets[index.coerceIn(0, value.length)]

        fun errorOffset(line: Int?, column: Int?): Int {
            var index = 0
            repeat(((line ?: 1) - 1).coerceAtLeast(0)) {
                val newline = value.indexOf('\n', index)
                if (newline < 0) return offset(value.length)
                index = newline + 1
            }
            return offset(index + (column ?: 1) - 1)
        }

        fun spans(extraFunctions: Set<String> = emptySet()): List<Span> = tokens.findAll(value).map { match ->
            val word = match.value
            val kind = when {
                word.startsWith('"') -> Kind.STRING
                word in constants || word.first().isDigit() || word.startsWith('.') && word.length > 1 -> Kind.NUMBER
                (word in BuiltinRegistry.names || word in extraFunctions) &&
                    value.substring(match.range.last + 1).trimStart().startsWith('(') -> Kind.FUNCTION
                identifier.matches(word) || word.startsWith('{') -> Kind.VARIABLE
                else -> Kind.OPERATOR
            }
            Span(offset(match.range.first), offset(match.range.last + 1), kind)
        }.toList()

        fun complete(
            names: Set<String>, handles: Set<String>, allowedVariables: Set<String>?,
            functions: Set<String> = BuiltinRegistry.names,
        ): Pair<Int, Map<String, Kind>>? {
            if (closed) return null
            val last = tokens.findAll(value).lastOrNull()
            if (last?.value?.let { it.startsWith('"') || it.startsWith("//") || it.startsWith("/*") } == true) return null
            val prefix = last?.takeIf { it.range.last == value.lastIndex && identifier.matches(it.value) }
            val from = prefix?.range?.first ?: value.length
            val before = value.substring(0, from).trimEnd()
            val candidates = when {
                mathMember.containsMatchIn(before) -> mathConstants.associateWith { Kind.NUMBER } +
                    RecipeExpressions.FUNCTIONS.associate { "$it(" to Kind.FUNCTION }
                before.endsWith("sample.") && allowedVariables?.contains("sample") == true ->
                    listOf("index", "count", "u").associateWith { Kind.VARIABLE }
                before.endsWith("world.") -> WorldProp.entries.associate { it.wire to Kind.VARIABLE }
                before.endsWith("entity.") -> handles.associateWith { Kind.VARIABLE }
                entityMember.containsMatchIn(before) ->
                    EntityProp.entries.associate { it.wire to Kind.VARIABLE }
                before.endsWith('.') -> members.associateWith { Kind.VARIABLE }
                before.isEmpty() || before.last() in "(,[=+-*/%^<>!&|?:;" ->
                    ((allowedVariables ?: (variables + names)) + "math").associateWith { Kind.VARIABLE } +
                        constants.associateWith { Kind.NUMBER } +
                        functions.associate { "$it(" to Kind.FUNCTION }
                else -> return null
            }
            return offset(from) to candidates.filterKeys { it.startsWith(prefix?.value.orEmpty(), ignoreCase = true) }
        }
    }
}
