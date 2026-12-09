package work.nekow.particledrawing.command

import com.mojang.brigadier.StringReader
import com.mojang.brigadier.arguments.ArgumentType
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.FloatArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.RequiredArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.suggestion.SuggestionProvider
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.SharedSuggestionProvider
import net.minecraft.commands.arguments.EntityArgument
import net.minecraft.commands.arguments.coordinates.LocalCoordinates
import net.minecraft.resources.Identifier
import net.minecraft.server.ServerFunctionManager
import work.nekow.particledrawing.platform.PlatformCompat

internal object CommandPlatform {
    fun gamemastersOnly() = PlatformCompat.gamemastersOnly()

    fun string(): ArgumentType<String> = StringArgumentType.string()
    fun greedyString(): ArgumentType<String> = StringArgumentType.greedyString()
    fun float(min: Float, max: Float): ArgumentType<Float> = FloatArgumentType.floatArg(min, max)
    fun double(min: Double, max: Double): ArgumentType<Double> = DoubleArgumentType.doubleArg(min, max)

    fun isGreedyString(type: ArgumentType<*>) =
        (type as? StringArgumentType)?.type == StringArgumentType.StringType.GREEDY_PHRASE

    fun suggest(values: Iterable<String>, builder: SuggestionsBuilder) = SharedSuggestionProvider.suggest(values, builder)

    fun execute(command: String, source: CommandSourceStack) = source.server.commands.dispatcher.execute(command, source)

    fun hasFunctionTag(functions: ServerFunctionManager, tag: Identifier) = functions.getTag(tag).isNotEmpty()

    fun runFunctionTag(functions: ServerFunctionManager, tag: Identifier, source: CommandSourceStack) {
        for (function in functions.getTag(tag)) functions.execute(function, source)
    }

    fun suggestions(command: String, source: CommandSourceStack) = source.server.commands.dispatcher.let {
        it.getCompletionSuggestions(it.parse(command, source))
    }

    fun localCoordinates(left: Double, up: Double, forwards: Double): LocalCoordinates =
        LocalCoordinates(left, up, forwards)

    fun parseEntity(reader: StringReader, single: Boolean = true) =
        (if (single) EntityArgument.entity() else EntityArgument.entities()).parse(reader)

    fun suggestEntity(context: CommandContext<CommandSourceStack>, builder: SuggestionsBuilder) =
        EntityArgument.entity().listSuggestions(context, builder)
}

internal fun <T> RequiredArgumentBuilder<CommandSourceStack, T>.suggestsOnServer(
    provider: SuggestionProvider<CommandSourceStack>,
): RequiredArgumentBuilder<CommandSourceStack, T> = suggests(provider)
