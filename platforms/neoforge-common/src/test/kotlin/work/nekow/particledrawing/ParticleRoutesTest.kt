package work.nekow.particledrawing

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.tree.ArgumentCommandNode
import work.nekow.particledrawing.core.client.*
import work.nekow.particledrawing.i18n.translation
import java.util.Locale
import java.util.UUID
import kotlin.test.*

class ParticleRoutesTest {
    private val messages = mutableListOf<RouteEvent>()
    private val session = RouteSession { messages.add(it) }
    private val source = SourceRoute(UUID(0x12ab345612345678L, 1L), true, true)
    private val network = SourceRoute(UUID(0x34ab345612345678L, 1L), false, true)

    init {
        session.sources[source.id] = source
        session.sources[network.id] = network
    }

    private fun report(history: Boolean = false, prefix: String = "12AB", locale: Locale = Locale.ENGLISH) =
        ParticleRouteCommand.describe(session, history, prefix).joinToString("\n") { it.resolve(locale) }

    private fun sample(tick: Long, alpha: Int = 0, light: Int = 0) {
        repeat(alpha) { source.add(RouteCause.ALPHA) }
        repeat(light) { source.add(RouteCause.LIGHT) }
        val n = alpha + light
        session.observe(source, tick, if (tick == 0L) RouteAction.START else RouteAction.EDIT,
            RouteCause.DIRECT, 100_000 - n, n, 4, false)
    }

    @Test fun changesArePerCauseAndRecoveryClearsStaleAdvice() {
        sample(0)
        assertTrue(messages.single().initial)
        sample(1, 100)
        assertEquals(100, source.latest?.affected)
        sample(2, 100, 3)
        assertEquals(RouteCause.LIGHT, source.latest?.cause)
        assertEquals(3, source.latest?.affected)
        assertEquals(100, source.count(RouteCause.ALPHA))
        assertEquals(99_897, source.direct)
        sample(3, 100, 3)
        assertEquals(3, messages.size)
        assertContains(report(), "100 members · alpha")
        assertContains(report(), "3 members · light")
        assertContains(report(locale = Locale.SIMPLIFIED_CHINESE), "100 颗 · alpha")
        sample(4)
        assertEquals(RouteCause.REJOIN, source.latest?.cause)
        assertEquals(103, source.latest?.affected)
        assertFalse(report().contains("color.a"))
        assertContains(report(history = true), "color.a")
        sample(5, 7)
        assertEquals(7, source.latest?.affected)
        assertEquals(1, messages.count { it.cause == RouteCause.ALPHA })
        assertEquals(1, session.recent.count { it.cause == RouteCause.ALPHA })
        sample(25, 8)
        assertEquals(2, messages.count { it.cause == RouteCause.ALPHA })
        assertEquals(1, source.latest?.affected)
    }

    @Test fun submissionChangesDoNotChangeOwnershipAndAreOnlyKnownAfterADraw() {
        sample(0)
        session.observe(network, 0, RouteAction.OBSERVE, RouteCause.SMALL, 0, 10, 1, false)
        assertEquals(-1, source.submitted)
        assertContains(report(locale = Locale.SIMPLIFIED_CHINESE), "未采集")
        session.beginDraw(2)
        source.culled = 100_000
        network.submitted = 10
        session.finishDraw()
        assertEquals(RouteCause.CULLED, source.latest?.cause)
        assertEquals(RouteCause.DIRECT, source.cause)
        assertEquals(100_000, source.direct)
        assertEquals(0, source.submitted)
        assertEquals(10, network.submitted)
        session.beginDraw(3)
        source.lod = 300
        source.submitted = 99_700
        session.finishDraw()
        assertEquals(RouteCause.LOD, source.latest?.cause)
        assertEquals(300, source.latest?.affected)
        session.beginDraw(4)
        source.submitted = 100_000
        session.finishDraw()
        assertEquals(RouteCause.VISIBLE, source.latest?.cause)
        assertFalse(report().contains("culled"))
        session.refresh(true)
        assertEquals(-1, source.submitted)
        session.refresh(false)
        sample(5, 25)
        assertEquals(-1, source.submitted)
        assertEquals(0, source.culled)
        assertEquals(0, source.lod)
        assertFalse(report().contains("34ab3456"))
        assertTrue(report(prefix = "ff").isEmpty())
    }

    @Test fun noDrawForStandardAndNoSpuriousParallelismAfterReset() {
        val ordinary = SourceRoute(UUID.randomUUID(), true, false)
        session.sources[ordinary.id] = ordinary
        session.observe(ordinary, 0, RouteAction.START, RouteCause.STANDARD, 0, 50, 1, false)
        session.beginDraw(1)
        assertEquals(-1, ordinary.submitted)
        session.observe(ordinary, 1, RouteAction.MOTION, RouteCause.STANDARD, 0, 50, 1, true)
        assertEquals(RouteCause.SERIAL, ordinary.latest?.cause)
        session.observe(ordinary, 2, RouteAction.RESET, RouteCause.STANDARD, 0, 50, 1, false)
        assertEquals(RouteCause.RESET, ordinary.latest?.cause)
        sample(0)
        session.observe(source, 1, RouteAction.MOTION, RouteCause.DIRECT, 100_000, 0, 1, true)
        session.observe(source, 2, RouteAction.RESET, RouteCause.DIRECT, 100_000, 0, 4, false)
        assertEquals(RouteCause.PARALLEL, source.latest?.cause)
        session.observe(source, 3, RouteAction.REMOVE, RouteCause.DIRECT, 99_900, 0, 4, false)
        assertEquals(RouteCause.DELETED, source.latest?.cause)
        assertEquals(100, source.latest?.affected)
    }

    @Test fun localArgumentsKeepCompletionsWhenTheClientCommandTreeIsMerged() {
        val dispatcher = CommandDispatcher<Any>()
        ParticleRouteCommand.register(dispatcher)
        fun suggestions(input: String) = dispatcher.getCompletionSuggestions(dispatcher.parse(input, Any()))
            .join().list.map { it.text }
        for (name in listOf("show", "history")) {
            val node = dispatcher.root.getChild("pdperf").getChild(name).getChild("source")
            assertNull((node as ArgumentCommandNode<*, *>).customSuggestions)
        }
        assertTrue(suggestions("pdperf show ").isEmpty())
        ParticleRoutes.setEnabled(true)
        try {
            val active = checkNotNull(ParticleRoutes.session)
            active.sources.putAll(session.sources)
            assertEquals(listOf(source.id.toString()), suggestions("pdperf show 12AB"))
            assertTrue(suggestions("pdperf history 12").isEmpty())
            active.release(source.id, 1)
            assertTrue(suggestions("pdperf show 12").isEmpty())
            assertEquals(listOf(source.id.toString()), suggestions("pdperf history 12"))
        } finally {
            ParticleRoutes.setEnabled(false)
        }
    }

    @Test fun boundedHistoryAndQueriesBySourceAfterRemoval() {
        sample(0)
        for (i in 1L..100L) sample(20L * i, (i % 2L).toInt())
        session.release(source.id, 2010)
        assertEquals(64, session.recent.size)
        assertTrue(report().isEmpty())
        assertContains(report(true), "released")
        assertEquals(8, report(true).lines().size)
        val dispatcher = CommandDispatcher<Any>()
        ParticleRouteCommand.register(dispatcher)
        val input = dispatcher.parse("pdperf history 12", Any())
        assertFalse(input.reader.canRead())
        assertNotNull(input.context.command)
        assertTrue(input.exceptions.isEmpty())
        for (cause in RouteCause.entries) {
            val hint = translation("route.hint.${cause.key}")
            assertNotEquals(hint.key, hint.resolve(Locale.ENGLISH))
            assertNotEquals(hint.resolve(Locale.ENGLISH), hint.resolve(Locale.SIMPLIFIED_CHINESE))
        }
    }
}
