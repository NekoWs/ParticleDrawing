package work.nekow.particledrawing.command

import com.mojang.brigadier.StringReader
import com.mojang.brigadier.arguments.ArgumentType
import com.mojang.brigadier.builder.RequiredArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.suggestion.SuggestionProvider
import com.mojang.brigadier.suggestion.Suggestions
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import net.minecraft.commands.CommandPermissionLevels
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.ExecutionCommandSource
import net.minecraft.commands.ParseContext
import net.minecraft.commands.arguments.DoubleArgument
import net.minecraft.commands.arguments.EntityArgument
import net.minecraft.commands.arguments.FloatArgument
import net.minecraft.commands.arguments.SerializableArgument
import net.minecraft.commands.arguments.StringArgument
import net.minecraft.commands.arguments.coordinates.LocalCoordinates
import net.minecraft.commands.arguments.selector.EntitySelector
import net.minecraft.commands.arguments.selector.EntitySelectorParser
import net.minecraft.commands.suggestions.SuggestionContext
import net.minecraft.commands.suggestions.SuggestionProviders
import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.server.ServerFunctionManager
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import java.util.concurrent.CompletableFuture
import java.util.function.Predicate
import java.util.stream.Stream

internal object CommandPlatform {
    fun gamemastersOnly() = Commands.hasPermission<CommandSourceStack>(CommandPermissionLevels.LEVEL_GAMEMASTERS)

    fun string(): ArgumentType<String> = StringArgument.string()
    fun greedyString(): ArgumentType<String> = StringArgument.greedyString()
    fun float(min: Float, max: Float): ArgumentType<Float> = FloatArgument.floatArg(min, max)
    fun double(min: Double, max: Double): ArgumentType<Double> = DoubleArgument.doubleArg(min, max)

    fun isGreedyString(type: ArgumentType<*>) =
        (type as? SerializableArgument.BrigadierWrapper<*>)?.argument() is StringArgument.Greedy

    fun suggest(values: Iterable<String>, builder: SuggestionsBuilder) = SuggestionContext.suggest(values, builder)

    fun execute(command: String, source: CommandSourceStack): Int =
        source.server.commands.parseBox().parse(command, ParseContext.of(source)).unpack()
            .executeAll(source, ExecutionCommandSource.resultConsumer())

    fun hasFunctionTag(functions: ServerFunctionManager, tag: Identifier) =
        functions.getTag(tag).orElse(emptyList()).isNotEmpty()

    fun runFunctionTag(functions: ServerFunctionManager, tag: Identifier, source: CommandSourceStack) {
        for (function in functions.getTag(tag).orElse(emptyList())) ServerFunctionManager.execute(function, source)
    }

    fun suggestions(command: String, source: CommandSourceStack) =
        source.server.commands.suggestionBox().parse(command, StackSuggestions(source)).computeSuggestions()

    fun localCoordinates(left: Double, up: Double, forwards: Double): LocalCoordinates =
        LocalCoordinates.XYZ(left, up, forwards)

    fun parseEntity(reader: StringReader, single: Boolean = true): EntitySelector {
        // Selector resolution checks permissions against the executing source.
        val selector = EntitySelectorParser(reader, true).parse()
        if (single && selector.maxResults > 1) {
            reader.cursor = 0
            throw EntityArgument.ERROR_NOT_SINGLE_ENTITY.createWithContext(reader)
        }
        return selector
    }

    fun suggestEntity(context: CommandContext<CommandSourceStack>, builder: SuggestionsBuilder) =
        EntityArgument(true, false).listSuggestions(context.withSource(StackSuggestions(context.source)), builder)
}

internal fun <T> RequiredArgumentBuilder<CommandSourceStack, T>.suggestsOnServer(
    provider: SuggestionProvider<CommandSourceStack>,
): RequiredArgumentBuilder<CommandSourceStack, T> =
    suggests(SuggestionProviders.serverOnly { server, context, builder ->
        val suggestion = context.source
        val source = if (suggestion is StackSuggestions) suggestion.source else {
            val entity = suggestion.entity()
            val base = (entity as? ServerPlayer)?.createCommandSourceStack()
                ?: requireNotNull(server.createCommandSourceStack())
            val located = (suggestion.level() as? ServerLevel)?.let(base::withLevel) ?: base
            val actor = entity?.let(located::withEntity) ?: located
            actor.withPosition(suggestion.position()).withPermission(suggestion.permissions())
        }
        provider.getSuggestions(context.withSource(source), builder)
    })

@Suppress("UNCHECKED_CAST")
// The suggestion handlers read the replaced source plus input, node names and arguments.
private fun <T> CommandContext<*>.withSource(source: T): CommandContext<T> =
    (this as CommandContext<T>).copyFor(source)

private class StackSuggestions(val source: CommandSourceStack) : SuggestionContext {
    override fun permissions() = source.permissions()
    override fun enabledFeatures() = source.enabledFeatures()
    override fun onlinePlayerNames() = source.server.playerNames.toList()
    override fun allTeams() = source.server.scoreboard.teamNames
    override fun availableSounds(): Stream<Identifier> = BuiltInRegistries.SOUND_EVENT.keySet().stream()
    override fun availablePostEffects(): Stream<Identifier> = Stream.empty()
    override fun server() = source.server
    override fun level() = source.level
    override fun entity() = source.entity
    override fun position() = source.position
    override fun levels() = source.levels()
    override fun holderLookups() = source.holderLookups()
    override fun holderGetters() = source.holderGetters()
    override fun suggestObjectiveNames(context: CommandContext<*>, builder: SuggestionsBuilder) =
        SuggestionContext.suggest(source.server.scoreboard.objectiveNames, builder)
    override fun customSuggestion(context: CommandContext<*>): CompletableFuture<Suggestions> = Suggestions.empty()

    override fun <E : Any> suggestRegistryElements(
        context: CommandContext<*>, key: ResourceKey<out Registry<out E>>,
        elements: SuggestionContext.ElementSuggestionType, builder: SuggestionsBuilder, filter: Predicate<E>,
    ): CompletableFuture<Suggestions> {
        holderLookups().lookup(key).ifPresent { suggestRegistryElements(it, elements, builder, filter) }
        return builder.buildFuture()
    }
}
