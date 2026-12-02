package work.nekow.particledrawing.command.v2

import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.exceptions.CommandSyntaxException
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import work.nekow.particledrawing.command.CommandFailureReporter
import work.nekow.particledrawing.command.help.HelpBook
import work.nekow.particledrawing.platform.PlatformCompat

internal object ParticleCommandsV2 {
    private const val INPUT = "declaration"
    val usages = linkedMapOf(
        "draw" to "draw <shape> [as <group>] [group_pivot <pos>] <geometry/options> [look ...] [life <ticks>] [stagger <ticks>] [enter <style> <ticks>] [also <shape> ...] [then <action> ...] [dryrun]",
        "emitter" to "emitter <name> [declaration] [start|burst [mode]] [dryrun] | emitter list|inspect|edit|apply|remove_selected|motion ...",
        "group" to "group list|clear_all | group <name> status|create|reset|append|program|morph ...",
        "pointset" to "pointset define|copy|transform|combine|filter|sort|shuffle|list|inspect|delete ...",
        "program" to "program define <name> [with <param> <default> ...] [then <action> ...] | program list|inspect|delete ...",
        "template" to "template <name> [from emitter <source>|...] [dryrun]",
        "use" to "use <template> as <name> [without <path>] ... [start|burst [standard|instanced|gpu|synced]] [dryrun]",
        "start" to "start <emitter> [standard|instanced|synced] [dryrun]",
        "burst" to "burst <emitter> [standard|instanced|gpu|synced] [dryrun]",
        "bind" to "bind <name> [emit <template> [mode <mode>]] [on <event> burst <template> [mode <mode>] [each] [stop]] ...",
        "unbind" to "unbind <name|pattern>",
        "stop" to "stop <emitter|pattern>",
        "clear" to "clear emitter|group <name|pattern>",
        "delete" to "delete emitter|group|template <name|pattern>",
    )

    fun register(root: LiteralArgumentBuilder<CommandSourceStack>): LiteralArgumentBuilder<CommandSourceStack> {
        for (verb in usages.keys) {
            val path = "particle $verb"
            root.then(Commands.literal(verb)
                .executes { ctx ->
                    CommandFailureReporter.execute(ctx, path) {
                        parse(verb, CommandInput(""), ctx.source)()
                    }
                }
                .then(declaration(path) { input, source -> parse(verb, input, source) }))
        }
        return root
    }

    fun quickDraw(): LiteralArgumentBuilder<CommandSourceStack> = Commands.literal("draw")
        .requires(PlatformCompat.gamemastersOnly())
        .executes { HelpBook.quickstart(it.source) }
        .then(declaration("draw") { input, source -> DrawCommands.parse(input, source, quick = true) })

    private fun declaration(path: String, parse: (CommandInput, CommandSourceStack) -> () -> Int) =
        Commands.argument(INPUT, StringArgumentType.greedyString())
            .suggests { ctx, builder ->
                val input = CommandInput(builder.remaining, suggesting = true, suggestionSource = ctx.source)
                try {
                    parse(input, ctx.source)
                } catch (_: CommandSyntaxException) {
                    // 不完整的参数由同一解析器给出候选。
                } catch (_: RuntimeException) {
                    // 保留出错位置之前的候选。
                }
                input.buildSuggestions(builder, ctx)
            }
            .executes { ctx ->
                CommandFailureReporter.execute(ctx, path) {
                    parse(CommandInput(StringArgumentType.getString(ctx, INPUT)), ctx.source)()
                }
            }

    private fun parse(verb: String, input: CommandInput, source: CommandSourceStack): () -> Int =
        when (verb) {
            "draw" -> DrawCommands.parse(input, source)
            "group" -> DrawCommands.group(input, source)
            "pointset" -> PointSetCommands.parse(input, source)
            "program" -> ProgramTemplateCommands.parse(input, source)
            "bind", "unbind" -> EntityBindingCommands.parse(verb, input, source)
            "clear", "delete" -> {
                val kinds = if (verb == "delete") listOf("emitter", "group", "template") else listOf("emitter", "group")
                val kind = input.choice(kinds)
                if (kind == "group") DrawCommands.control(source, verb, input)
                else EmitterCommands.control(source, verb, kind, input)
            }
            else -> EmitterCommands.parse(verb, input, source)
        }
}
