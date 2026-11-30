package work.nekow.particledrawing.command

import net.minecraft.commands.CommandSourceStack
import work.nekow.particledrawing.i18n.component
import work.nekow.particledrawing.i18n.reply
import work.nekow.particledrawing.i18n.translation

/** Whole-name, case-sensitive glob. All characters other than '*' and '?' are literal. */
internal class CommandNamePattern private constructor(val text: String) {
    val isWildcard = '*' in text || '?' in text

    fun select(names: Collection<String>): List<String> = if (isWildcard) names.filter(::matches) else listOf(text)

    fun report(source: CommandSourceStack, count: Int): Int {
        source.reply({ translation("command.v2.matches", text, count).component() })
        return count
    }

    fun matches(name: String): Boolean = work.nekow.particledrawing.runtime.NameGlob.matches(text, name)

    companion object {
        private val SYNTAX = Regex("[A-Za-z0-9_./:,*?-]{1,128}")

        fun parse(text: String): CommandNamePattern? =
            text.takeIf(SYNTAX::matches)?.let(::CommandNamePattern)
    }
}
