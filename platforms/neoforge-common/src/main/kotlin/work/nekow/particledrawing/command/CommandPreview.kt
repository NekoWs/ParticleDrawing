package work.nekow.particledrawing.command

import com.mojang.brigadier.context.StringRange
import com.mojang.brigadier.suggestion.Suggestion
import com.mojang.brigadier.suggestion.Suggestions
import net.minecraft.network.chat.Component

internal data class CommandPreview(
    val spans: List<Span>,
    val errorStart: Int? = null,
    val message: Component? = null,
    val usageStart: Int? = null,
) {
    enum class Kind { KEYWORD, VALUE, NUMBER, STRING, FUNCTION, VARIABLE, OPERATOR }
    data class Span(val start: Int, val end: Int, val kind: Kind)

    /** Reuse unaffected colors while the editor waits for the new parse. */
    fun afterEdit(before: String, after: String): CommandPreview {
        val start = before.commonPrefixWith(after).length
        val suffix = before.commonSuffixWith(after).length.coerceAtMost(minOf(before.length, after.length) - start)
        val oldEnd = before.length - suffix
        val newEnd = after.length - suffix
        val delta = newEnd - oldEnd
        val extendsToken = oldEnd == start && newEnd > start && start > 0 &&
            before[start - 1].let { it.isLetterOrDigit() || it == '_' } &&
            after[start].let { it.isLetterOrDigit() || it == '_' }
        val updated = spans.mapNotNull { span ->
            when {
                span.end == start && extendsToken -> span.copy(end = newEnd)
                span.end <= start -> span
                span.start >= oldEnd -> span.copy(start = span.start + delta, end = span.end + delta)
                span.start <= start -> span.copy(end = if (span.end <= oldEnd) newEnd else span.end + delta)
                    .takeIf { it.start < it.end }
                span.end > oldEnd -> span.copy(start = newEnd, end = span.end + delta)
                else -> null
            }
        }
        return CommandPreview(updated, usageStart = usageStart?.let { after.length })
    }

    /** The vanilla packet carries one shared range, so the preview uses the candidates' range. */
    fun attach(suggestions: Suggestions, inputLength: Int): Suggestions {
        val range = if (suggestions.isEmpty) StringRange.at(inputLength) else suggestions.range
        val header = spans.joinToString(";", prefix = "$MARKER${errorStart ?: -1};") {
            "${it.start},${it.end},${it.kind.ordinal}"
        }
        val tooltip = Component.literal(if (usageStart == null) header else "$header;@$usageStart")
        message?.let(tooltip::append)
        return Suggestions(range, listOf(Suggestion(range, "", tooltip)) + suggestions.list)
    }

    companion object {
        private const val MARKER = "particledrawing:command_preview/"

        fun isMarker(suggestion: Suggestion): Boolean =
            (suggestion.tooltip as? Component)?.plainCopy()?.string?.startsWith(MARKER) == true

        fun decode(suggestion: Suggestion, length: Int): CommandPreview? {
            val tooltip = suggestion.tooltip as? Component ?: return null
            val header = tooltip.plainCopy().string
            if (!header.startsWith(MARKER)) return null
            val fields = header.removePrefix(MARKER).split(';')
            val errorStart = fields.first().toIntOrNull()?.takeIf { it in 0..length }
            val usageStart = fields.last().takeIf { it.startsWith('@') }?.substring(1)
                ?.toIntOrNull()?.takeIf { it in 0..length }
            val spans = fields.drop(1).mapNotNull { field ->
                val parts = field.split(',')
                if (parts.size != 3) return@mapNotNull null
                val start = parts[0].toIntOrNull() ?: return@mapNotNull null
                val end = parts[1].toIntOrNull() ?: return@mapNotNull null
                val kind = parts[2].toIntOrNull()?.let(Kind.entries::getOrNull) ?: return@mapNotNull null
                Span(start, end, kind).takeIf { start in 0 until end && end <= length }
            }
            return CommandPreview(spans, errorStart, tooltip.siblings.firstOrNull(), usageStart)
        }
    }
}
