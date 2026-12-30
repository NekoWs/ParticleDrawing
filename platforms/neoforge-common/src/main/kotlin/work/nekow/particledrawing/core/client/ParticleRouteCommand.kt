package work.nekow.particledrawing.core.client

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.ArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.builder.RequiredArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.suggestion.SuggestionsBuilder
import work.nekow.particledrawing.i18n.LocalizedText
import work.nekow.particledrawing.i18n.component
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.platform.PlatformCompat

/** 在本机读取最近提交的实例数，不需要服务端权限或额外载荷。 */
internal object ParticleRouteCommand {
    fun <S> register(dispatcher: CommandDispatcher<S>) {
        val root = LiteralArgumentBuilder.literal<S>("pdperf").executes { report(false, "") }
        for (enable in listOf(true, false)) {
            root.then(LiteralArgumentBuilder.literal<S>(if (enable) "on" else "off").executes {
                ParticleRoutes.setEnabled(enable)
                reply(translation(if (enable) "route.enabled" else "route.disabled"))
                1
            })
        }
        for (history in listOf(false, true)) {
            root.then(LiteralArgumentBuilder.literal<S>(if (history) "history" else "show")
                .executes { report(history, "") }
                .then(RequiredArgumentBuilder.argument<S, String>("source", SourceId(history))
                    .executes { report(history, StringArgumentType.getString(it, "source")) }))
        }
        dispatcher.register(root)
    }

    // 客户端参数自行补全。NeoForge 26.4 合并命令树时要求节点上的额外补全器可由原版解包。
    private class SourceId(private val history: Boolean) : ArgumentType<String> by StringArgumentType.word() {
        override fun <S> listSuggestions(context: CommandContext<S>, builder: SuggestionsBuilder) =
            builder.apply {
                val session = ParticleRoutes.session ?: return@apply
                val ids = if (history) session.recent.map { it.id }.distinct() else session.sources.keys
                ids.asSequence().map { it.toString() }.filter { it.startsWith(remaining, true) }
                    .take(20).forEach { suggest(it) }
            }.buildFuture()
    }

    private fun reply(text: LocalizedText) {
        PlatformCompat.clientMessage(text.component())
    }

    private fun report(history: Boolean, prefix: String): Int {
        val session = ParticleRoutes.session
        if (session == null) {
            reply(translation("route.disabled"))
            return 0
        }
        val lines = describe(session, history, prefix)
        if (lines.isEmpty()) reply(translation("route.empty")) else lines.forEach(::reply)
        return lines.size
    }

    internal fun describe(session: RouteSession, history: Boolean, prefix: String): List<LocalizedText> = buildList {
        if (history) {
            session.recent.asReversed().asSequence().filter { it.id.toString().startsWith(prefix, true) }
                .take(8).forEach { add(eventText(it)) }
        } else {
            val matching = session.sources.values.filter { it.id.toString().startsWith(prefix, true) }
            for (s in matching.take(5)) {
                val submitted = if (s.submitted < 0) translation("route.unknown")
                    else translation("route.measured", s.submitted, s.sampledAt)
                add(translation("route.status", s.id.toString().take(8),
                    translation(if (s.local) "route.local" else "route.network"),
                    translation("route.mode.${s.mode}"), s.active, s.direct, s.bridged, submitted, s.lanes))
                if (s.count(s.cause) == 0) add(translation("route.detail", s.cause.key, s.cause.field, hint(s.cause)))
                for (reason in RouteCause.entries) {
                    val n = s.count(reason)
                    if (n > 0) add(translation("route.members", n, reason.key, reason.field, hint(reason)))
                }
                if (session.legacy && s.instanced && s.cause != RouteCause.LEGACY) add(hint(RouteCause.LEGACY))
                if (s.override) add(hint(RouteCause.SERIAL))
                if (s.culled > 0) add(translation("route.skipped", s.culled, hint(RouteCause.CULLED)))
                if (s.lod > 0) add(translation("route.skipped", s.lod, hint(RouteCause.LOD)))
                s.latest?.let {
                    add(translation("route.latest", it.tick, it.action.name.lowercase(), it.cause.key, it.affected))
                }
            }
            if (matching.size > 5) add(translation("route.more", matching.size))
        }
    }

    private fun hint(reason: RouteCause) = translation("route.hint.${reason.key}")

    private fun eventText(event: RouteEvent) = translation("route.event", event.id.toString().take(8),
        event.tick, event.action.name.lowercase(), event.cause.key, event.affected, event.cause.field,
        event.direct, event.bridged, event.lanes, hint(event.cause))
}
