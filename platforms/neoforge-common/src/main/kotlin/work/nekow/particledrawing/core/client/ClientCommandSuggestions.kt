package work.nekow.particledrawing.core.client

import com.mojang.brigadier.suggestion.Suggestions
import com.mojang.brigadier.suggestion.Suggestion
import com.mojang.brigadier.ParseResults
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.tree.ArgumentCommandNode
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.util.FormattedCharSequence
import work.nekow.particledrawing.api.ParticleTextures
import work.nekow.particledrawing.command.CommandPreview
import work.nekow.particledrawing.command.CommandSuggestionCatalog
import work.nekow.particledrawing.command.CommandSuggestionRange
import work.nekow.particledrawing.command.CommandTooltips
import work.nekow.particledrawing.platform.toMinecraft

/** 只有本地资源管理器能看到玩家当前启用的资源包。 */
internal object ClientCommandSuggestions {
    private val index = mutableMapOf<CommandSuggestionCatalog, List<String>>()
    private val previews = linkedMapOf<String, CommandPreview>()
    private var connection: Any? = null
    private val literalPrefixes = setOf("", "pdraw", "pdraw particle", "pdraw animation", "pdraw camera", "pdraw texture")
    private val colors = mapOf(
        CommandPreview.Kind.KEYWORD to ChatFormatting.GRAY,
        CommandPreview.Kind.VALUE to ChatFormatting.AQUA,
        CommandPreview.Kind.NUMBER to ChatFormatting.YELLOW,
        CommandPreview.Kind.STRING to ChatFormatting.GREEN,
        CommandPreview.Kind.FUNCTION to ChatFormatting.LIGHT_PURPLE,
        CommandPreview.Kind.VARIABLE to ChatFormatting.AQUA,
        CommandPreview.Kind.OPERATOR to ChatFormatting.WHITE,
    )

    fun invalidate() = index.clear()

    @JvmStatic
    fun expand(input: String, suggestions: Suggestions): Suggestions {
        val marker = suggestions.list.firstOrNull(CommandPreview::isMarker)
            ?: return CommandSuggestionCatalog.expand(input, suggestions, ::choices)
        resetPreviewsOnConnectionChange()
        CommandPreview.decode(marker, input.length)?.let { rememberPreview(input, it) }
        val regular = Suggestions.create(input, suggestions.list.filterNot(CommandPreview::isMarker))
        return CommandSuggestionCatalog.expand(input, regular, ::choices)
    }

    private fun resetPreviewsOnConnectionChange() {
        val current = Minecraft.getInstance().connection
        if (current !== connection) {
            connection = current
            previews.clear()
        }
    }

    private fun rememberPreview(input: String, preview: CommandPreview) {
        previews.remove(input)
        previews[input] = preview
        if (previews.size > 8) previews.remove(previews.keys.first())
    }

    @JvmStatic
    fun retainEditedColors(before: String, after: String): Boolean {
        if (before == after) return false
        resetPreviewsOnConnectionChange()
        val previous = previews[before] ?: previews.entries.filter { before.startsWith(it.key) }.maxByOrNull { it.key.length }?.value
            ?: return false
        val start = previous.spans.firstOrNull()?.start ?: return false
        if (!after.startsWith(before.substring(0, start))) return false
        if (after !in previews) rememberPreview(after, previous.afterEdit(before, after))
        return true
    }

    @JvmStatic
    fun <S> refreshFullPreview(parse: ParseResults<S>) {
        // The preview response feeds the formatter without replacing the caret's suggestion list.
        parse.context.dispatcher.getCompletionSuggestions(parse)
    }

    @JvmStatic
    fun hasPreviewArgument(parse: ParseResults<*>): Boolean {
        val nodes = parse.context.lastChild.nodes
        val argument = nodes.lastOrNull()?.node as? ArgumentCommandNode<*, *> ?: return false
        if ((argument.type as? StringArgumentType)?.type != StringArgumentType.StringType.GREEDY_PHRASE) return false
        return nodes.first().node.name == "pdraw" &&
            (argument.name == "declaration" || nodes.getOrNull(1)?.node?.name == "runtime")
    }

    @JvmStatic
    fun prepareForInput(input: String, suggestions: List<Suggestion>): List<Suggestion> = suggestions.map { candidate ->
        val suggestion = if (input.removePrefix("/").startsWith("pdraw ")) CommandSuggestionRange.forInput(input, candidate)
            else candidate
        if (suggestion.tooltip != null) return@map suggestion
        val prefix = input.substring(0, suggestion.range.start).removePrefix("/").trimEnd()
        if (prefix !in literalPrefixes || prefix.isEmpty() && suggestion.text != "pdraw") return@map suggestion
        val tip = if (suggestion.text == "pdraw") CommandTooltips.keyword("particle")
            else CommandTooltips.keyword(suggestion.text, fallback = false)
        tip?.let { Suggestion(suggestion.range, suggestion.text, it) } ?: suggestion
    }

    @JvmStatic
    fun diagnostic(input: String): Component? {
        resetPreviewsOnConnectionChange()
        val preview = previews[input] ?: return null
        val message = preview.message ?: return null
        return message.copy().withStyle(if (preview.errorStart == null) ChatFormatting.GRAY else ChatFormatting.RED)
    }

    @JvmStatic
    fun usageStart(input: String): Int? {
        resetPreviewsOnConnectionChange()
        return previews[input]?.usageStart
    }

    @JvmStatic
    fun format(input: String, text: String, offset: Int): FormattedCharSequence? {
        resetPreviewsOnConnectionChange()
        val preview = previews[input] ?: return null
        if (text.isEmpty()) return FormattedCharSequence.EMPTY
        val styles = Array(text.length) { ChatFormatting.GRAY }
        for ((start, end, kind) in preview.spans) {
            val from = (start - offset).coerceIn(0, text.length)
            val until = (end - offset).coerceIn(0, text.length)
            styles.fill(colors.getValue(kind), from, until)
        }
        preview.errorStart?.let { if (it < input.length) styles.fill(ChatFormatting.RED, (it - offset).coerceIn(0, text.length)) }
        val parts = mutableListOf<FormattedCharSequence>()
        var start = 0
        for (end in 1..styles.size) {
            if (end == styles.size || styles[start] != styles[end]) {
                parts += FormattedCharSequence.forward(text.substring(start, end), Style.EMPTY.withColor(styles[start]))
                start = end
            }
        }
        return FormattedCharSequence.composite(parts)
    }

    private fun choices(kind: CommandSuggestionCatalog, prefix: String): Iterable<String> {
        if (kind == CommandSuggestionCatalog.CAMERA) return ClientAnimationManager.listCameras()
        val resources = Minecraft.getInstance().resourceManager
        val values = index.getOrPut(kind) {
            when (kind) {
                CommandSuggestionCatalog.TEXTURE ->
                    references(resources, "particles", ".json", "particle:") +
                        references(resources, "particle_sheets", ".json", "sheet:")
                CommandSuggestionCatalog.MODEL -> CommandSuggestionCatalog.resources(
                    resources, listOf("particle_models", "particle_meshes", "models", "meshes"), ".obj",
                )
                CommandSuggestionCatalog.KEYFRAMES -> references(resources, "particle_keyframes", ".pdg.gz")
                CommandSuggestionCatalog.CAMERA -> emptyList()
            }
        }
        if (kind != CommandSuggestionCatalog.TEXTURE) return values
        val framePrefix = prefix.removePrefix("\"")
        val modifier = framePrefix.indexOfFirst { it == '#' || it == '@' }
        if (modifier < 0) return values
        val reference = runCatching { ParticleTextures.parse(framePrefix.substring(0, modifier)) }.getOrNull()
            ?: return emptyList()
        val base = ParticleTextures.of(reference.particle.toString())
        if (base !in values) return emptyList()
        if (framePrefix[modifier] == '@') return listOf(8, 12, 20, 30, 60).map { "$base@$it" }
        val count = runCatching {
            ParticleTextures.resolveFrames(reference) { id -> resources.openAsReader(id.toMinecraft()).use { it.readText() } }.size
        }.getOrDefault(0)
        return (0 until count).map { "$base#$it" }
    }

    private fun references(
        resources: ResourceManager, directory: String, suffix: String, prefix: String = "",
    ): List<String> = resources.listResources(directory) { it.path.endsWith(suffix) }.keys.mapNotNull { id ->
        val name = "$prefix${id.namespace}:${id.path.removePrefix("$directory/").removeSuffix(suffix)}"
        name.takeIf { it.length <= 240 }
    }
}
