package work.nekow.particledrawing.command

import net.minecraft.network.chat.Component
import work.nekow.particledrawing.api.ParticleBloomMode
import work.nekow.particledrawing.i18n.component
import work.nekow.particledrawing.i18n.translation

internal object CommandTooltips {
    private val describedFunctions = setOf("hypot", "length", "distance", "hsv", "bezier", "rgb", "mix")
    private val described = """
        animation particle runtime help camera texture
        draw emitter group pointset program template use start burst stop clear delete bind unbind
        list inspect edit apply remove_selected motion define copy transform combine filter sort shuffle
        dot line beam circle disc triangle hexagram rect sphere cuboid curve text image mesh formula
        as at group_pivot from to radius width height depth count density spacing size facing also
        look color expr gradient glow additive billboard style light light_intensity light_falloff
        emission bloom
        life rate interval max stagger enter dryrun then ease ticks duration
        sample adaptive live max_gap limit let spawn move both update set orbit kill window until for all param arg
        with without variable state select change environment probe on follow
        if else end repeat call delay fade_in fade_out fade_out_keep destroy_after retire
        morph slots target space world local expression entity
        standard instanced gpu synced true false
    """.trim().split(Regex("\\s+")).toSet()

    fun keyword(candidate: String, fallback: Boolean = true): Component? {
        val word = candidate.substringBefore(' ')
        return when {
            word in described -> translation("command.suggest.keyword.$word").component()
            !fallback -> null
            else -> translation("command.suggest.keyword", word).component()
        }
    }

    /** “custom” 也可指运行时自定义事件。仅在外观参数中解释泛光方式。 */
    fun lookKeyword(word: String): Component? = if (word in ParticleBloomMode.keys) {
        translation("command.suggest.keyword.$word").component()
    } else keyword(word)

    fun selector(candidate: String): Component =
        translation(if (candidate.startsWith("@a")) "command.suggest.one_player" else "command.suggest.one_entity").component()

    fun formula(candidate: String, kind: CommandPreview.Kind): Component {
        val name = candidate.removeSuffix("(")
        if (kind == CommandPreview.Kind.FUNCTION && name in describedFunctions) {
            return translation("command.suggest.formula.function.$name").component()
        }
        val key = when (kind) {
            CommandPreview.Kind.FUNCTION -> "function"
            CommandPreview.Kind.NUMBER -> "constant"
            else -> "variable"
        }
        return translation("command.suggest.formula.$key", name).component()
    }
}
