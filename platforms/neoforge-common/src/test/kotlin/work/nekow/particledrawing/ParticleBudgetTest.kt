package work.nekow.particledrawing

import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import work.nekow.particledrawing.core.network.CustomPacketPayload
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.EmitMode
import work.nekow.particledrawing.api.ParticleBudget
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.core.client.EmitterPopulation
import work.nekow.particledrawing.core.client.EmitterTailPopulations
import work.nekow.particledrawing.core.client.RenderParticle
import work.nekow.particledrawing.core.client.ResolvedVisual
import work.nekow.particledrawing.core.network.EmitterLimit
import work.nekow.particledrawing.core.network.EmitterParams
import work.nekow.particledrawing.core.network.EmitterSpawnPayload
import work.nekow.particledrawing.core.network.EmitterStopPayload
import work.nekow.particledrawing.core.server.ServerEmitterManager
import work.nekow.particledrawing.core.server.ServerParticleEngine
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ParticleBudgetTest {
    private val engine = ServerParticleEngine(UUID.randomUUID())
    private val limits = ParticleBudget(3, 1, 2)
    private val anchor = Anchor.Fixed(Vec3.ZERO)
    private val params = EmitterParams(EmitMode.TIME, 0.5, 20, 5, 1f, 0f, 0f, 0.5f, 1f,
        ParticleVisual().orderedAlpha(true), null, Vec3.ZERO, true, 0, 10)

    @Test
    fun presetsAreOrdinaryBudgetsWithJavaStaticFactories() {
        fun checkPreset(name: String, actual: ParticleBudget, expected: ParticleBudget) {
            assertEquals(expected, actual)
            assertEquals(expected, ParticleBudget::class.java.getMethod(name).invoke(null))
            assertSame(engine.budget(name, actual), engine.budget(name, expected))
        }
        checkPreset("conservative", ParticleBudget.conservative(), ParticleBudget(1024, 4, 1024))
        checkPreset("balanced", ParticleBudget.balanced(), ParticleBudget(4096, 16, 4096))
        checkPreset("high", ParticleBudget.high(), ParticleBudget(8192, 32, 8192))
        checkPreset("unlimited", ParticleBudget.unlimited(), ParticleBudget(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test
    fun snapshotsUseOnlyTheRequestedNamespaceAndStayUnchangedAfterRelease() {
        val store = engine.store
        val budget = store.budget("fx", limits)
        val other = store.budget("other", limits)
        val plain = store.createGroup(UUID.randomUUID(), Vec3.ZERO)
        store.reserveDraw(plain.id, 2)
        budget.occupy(3)
        assertTrue(budget.startEmitter())
        assertFalse(budget.startEmitter())
        val full = store.budgetSnapshot(budget)
        assertEquals("fx", full.namespace)
        assertEquals(limits, full.limits)
        assertEquals(3, full.activeParticles)
        assertEquals(0, full.reservedParticles)
        assertEquals(0, store.budgetSnapshot(other).usedParticles)
        assertEquals(0, store.budgetSnapshot(other).activeEmitters)
        assertEquals(0, budget.available)
        budget.release(3)
        budget.stopEmitter()
        val empty = store.budgetSnapshot(budget)
        assertEquals(0, empty.usedParticles)
        assertEquals(0, empty.activeEmitters)
        assertEquals(3, full.usedParticles)
        assertEquals(1, full.activeEmitters)
    }

    @Test
    fun entityEmitterVisibilityUsesWorldPositionAndOffset() {
        val entityAnchor = Anchor.Entity(42, Vec3(1.0, 2.0, -3.0))
        val actual = ServerEmitterManager.anchorPos(entityAnchor) {
            assertEquals(42, it)
            Vec3(100.0, 64.0, -200.0)
        }
        assertEquals(Vec3(101.0, 66.0, -203.0), actual)
        assertNull(ServerEmitterManager.anchorPos(entityAnchor) { null })
        assertEquals(Vec3.ZERO, ServerEmitterManager.anchorPos(anchor) { error("fixed anchor requires no entity") })
    }

    @Test
    fun namespaceIsSharedOnlyWithinItsDimension() {
        val a = engine.budget("spell_fx", limits)
        a.occupy(3)
        assertSame(a, engine.budget("spell_fx", limits.copy()))
        assertEquals(0, a.available)
        assertEquals(3, engine.budget("other", limits).available)
        assertNotSame(a, ServerParticleEngine(UUID.randomUUID()).budget("spell_fx", limits))
        assertFailsWith<IllegalArgumentException> { engine.budget("spell_fx", limits.copy(maxParticles = 4)) }
        assertFailsWith<IllegalArgumentException> { limits.copy(maxEmitters = -1) }
        for (name in listOf("", "bad:name", "abc/def", "a".repeat(257))) {
            assertFailsWith<IllegalArgumentException> { engine.budget(name, limits) }
        }
        assertEquals(0, a.available)
        a.release(3)
        assertEquals(3, a.available)
    }

    @Test
    fun stopAndUnloadReleaseRegisteredEmittersOnlyOnce() {
        val dim = engine.dimensionId
        fun start(name: String) = ServerEmitterManager.start(dim, anchor, params, emptyList(), engine.budget(name, limits))
        try {
            val first = start("a")
            val other = start("b")
            assertTrue(ServerEmitterManager.isActive(first))
            assertTrue(ServerEmitterManager.isActive(other))
            assertFalse(ServerEmitterManager.isActive(start("a")))
            ServerEmitterManager.updateParams(first, params.copy(maxAlive = 3), emptyList())
            repeat(2) { ServerEmitterManager.stop(first, emptyList()) }
            assertTrue(ServerEmitterManager.isActive(start("a")))
            assertFalse(ServerEmitterManager.isActive(start("a")))
            assertFalse(ServerEmitterManager.isActive(start("b")))
            ServerEmitterManager.clearDimension(dim, emptyList())
            assertFalse(ServerEmitterManager.isActive(other))
            assertTrue(ServerEmitterManager.isActive(start("b")))
        } finally {
            ServerEmitterManager.clearDimension(dim, emptyList())
        }
    }

    @Test
    fun dimensionReturnResendsTheCurrentDeclarationIncludingItsLimit() {
        val dim = engine.dimensionId
        val player = UUID.randomUUID()
        val sent = ArrayList<CustomPacketPayload>()
        fun enter(id: UUID) = ServerEmitterManager.syncToPlayer(id, player, { true }, sent::add)
        val id = ServerEmitterManager.start(dim, anchor, params, emptyList(), engine.budget("fx", limits))
        try {
            enter(dim)
            enter(dim)
            assertEquals(1, sent.size)
            enter(UUID.randomUUID())
            ServerEmitterManager.updateParams(id, params.copy(maxAlive = 4), emptyList())
            enter(dim)
            assertEquals(2, sent.size)
            val declaration = sent.last() as EmitterSpawnPayload
            assertEquals(id, declaration.emitterId)
            assertEquals(4, declaration.params.maxAlive)
            assertEquals(EmitterLimit("fx", 2), declaration.limit)
        } finally {
            ServerEmitterManager.clearDimension(dim, emptyList())
        }
    }

    @Test
    fun visibilityExitStopsOnceAndReentrySendsCurrentDeclaration() {
        val dim = engine.dimensionId
        val player = UUID.randomUUID()
        val sent = ArrayList<CustomPacketPayload>()
        val id = ServerEmitterManager.start(dim, anchor, params, emptyList(), engine.budget("fx", limits))
        fun visible(value: Boolean) = ServerEmitterManager.syncToPlayer(dim, player, { value }, sent::add)
        try {
            visible(true)
            visible(false)
            visible(false)
            assertEquals(2, sent.size)
            assertEquals(EmitterStopPayload(id), sent.last())
            val moved = Anchor.Fixed(Vec3(500.0, 64.0, -500.0))
            ServerEmitterManager.updateAnchor(id, moved, emptyList())
            ServerEmitterManager.updateParams(id, params.copy(maxAlive = 3), emptyList())
            visible(true)
            visible(true)
            assertEquals(3, sent.size)
            val reentry = sent.last() as EmitterSpawnPayload
            assertEquals(id, reentry.emitterId)
            assertEquals(moved, reentry.anchor)
            assertEquals(3, reentry.params.maxAlive)
            assertEquals(EmitterLimit("fx", 2), reentry.limit)
        } finally {
            ServerEmitterManager.clearDimension(dim, emptyList())
        }
    }

    @Test
    fun visibilityExitRetainsPerEmitterBudgetWhileTailsLive() {
        val tails = EmitterTailPopulations()
        val shared = EmitterPopulation.Shared(EmitterLimit("fx", 2))
        val id = UUID.randomUUID()
        val particle = RenderParticle(UUID.randomUUID(), Vec3.ZERO, Color.WHITE, 1f, false, 0, 20)
        val initial = tails.resume(id, shared)
        initial.attach(particle)
        tails.stop(id, initial)
        val reentry = tails.resume(id, shared)
        assertSame(initial, reentry)
        assertEquals(0, reentry.available(1))
        assertEquals(1, reentry.available(2))
        tails.stop(id, reentry)
        reentry.detach(particle)
        val replacement = tails.resume(id, shared)
        assertNotSame(initial, replacement)
        assertEquals(1, replacement.available(1))
        assertEquals(2, replacement.available(2))
        tails.stop(id, replacement)
        assertNotSame(replacement, tails.resume(id, shared))
    }

    @Test
    fun stoppedEmitterTailsCountUntilActualRemovalEvenAfterLifetimeChanges() {
        val pool = EmitterPopulation.Shared(EmitterLimit("fx", 2))
        val first = EmitterPopulation(pool)
        val second = EmitterPopulation(pool)
        fun particle(life: Int) = RenderParticle(UUID.randomUUID(), Vec3.ZERO, Color.WHITE, 1f, false, 0, life)
        val long = particle(20)
        val short = particle(1)
        first.attach(long)
        assertEquals(0, first.available(1))
        assertEquals(1, second.available(10))
        first.attach(short)
        val replacement = EmitterPopulation(pool)
        assertEquals(0, replacement.available(10))
        assertEquals(3, EmitterPopulation(null).available(3))
        assertEquals(0, EmitterPopulation(EmitterPopulation.Shared(EmitterLimit("disabled", 0))).available(5))
        short.advanceEngine()
        assertTrue(short.isDead())
        assertEquals(0, replacement.available(10))
        short.emitterPopulation!!.detach(short)
        assertEquals(1, replacement.available(10))
        long.emitterPopulation!!.detach(long)
        assertEquals(2, replacement.available(10))
    }

    @Test
    fun emitterDeclarationCarriesOptionalLimitAndOrderedMaterial() {
        for (limit in listOf(null, EmitterLimit("mod.fx", 0), EmitterLimit("mod.fx", Int.MAX_VALUE))) {
            val packet = EmitterSpawnPayload(UUID.randomUUID(), anchor, params, limit)
            val buf = FriendlyByteBuf(Unpooled.buffer())
            try {
                EmitterSpawnPayload.STREAM_CODEC.encode(buf, packet)
                val decoded = EmitterSpawnPayload.STREAM_CODEC.decode(buf)
                assertEquals(packet.emitterId, decoded.emitterId)
                assertEquals(limit, decoded.limit)
                assertEquals(params.maxAlive, decoded.params.maxAlive)
                assertTrue(ResolvedVisual.of(decoded.params.visual, 1f).orderedAlpha)
                assertEquals(0, buf.readableBytes())
            } finally {
                buf.release()
            }
        }
        assertFailsWith<IllegalArgumentException> { EmitterLimit("bad", -1) }
    }
}
