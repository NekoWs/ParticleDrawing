package work.nekow.particledrawing.command

import com.mojang.brigadier.context.StringRange
import com.mojang.brigadier.suggestion.Suggestion

internal object CommandSuggestionRange {
    fun forInput(input: String, suggestion: Suggestion): Suggestion {
        val range = suggestion.range
        if (!range.isEmpty || range.end !in 1..input.length) return suggestion
        var start = range.start
        while (start > 0 && input[start - 1].let { it.isLetterOrDigit() || it == '_' }) start--
        if (start == range.start || !input[start].let { it.isLetter() || it == '_' }) return suggestion

        // A full identifier offered at the caret should replace the typed identifier prefix.
        val prefix = input.substring(start, range.start)
        if (!suggestion.text.startsWith(prefix, ignoreCase = true)) return suggestion
        return Suggestion(StringRange.between(start, range.end), suggestion.text, suggestion.tooltip)
    }
}
