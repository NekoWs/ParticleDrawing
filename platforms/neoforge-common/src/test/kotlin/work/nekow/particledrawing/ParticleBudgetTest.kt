package work.nekow.particledrawing

import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.EmitMode
import work.nekow.particledrawing.api.ParticleBudget
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.core.client.EmitterPopulation
import work.nekow.particledrawing.core.client.RenderParticle
import work.nekow.particledrawing.core.client.ResolvedVisual
import work.nekow.particledrawing.core.network.EmitterLimit
import work.nekow.particledrawing.core.network.EmitterParams
import work.nekow.particledrawing.core.network.EmitterSpawnPayload
import work.nekow.particledrawing.core.server.ServerEmitterManager
import work.nekow.particledrawing.core.server.ServerParticleEngine
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ParticleBudgetTest {
    private val engine = ServerParticleEngine(UUID.randomUUID())
    private val limits = ParticleBudget(3, 1, 2)
    private val anchor = Anchor.Fixed(Vec3.ZERO)
    private val params = EmitterParams(EmitMode.TIME, 0.5, 20, 5, 1f, 0f, 0f, 0.5f, 1f,
        ParticleVisual().orderedAlpha(true), null, Vec3.ZERO, true, 0, 10)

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
        val sent = ArrayList<EmitterSpawnPayload>()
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
            assertEquals(id, sent.last().emitterId)
            assertEquals(4, sent.last().params.maxAlive)
            assertEquals(EmitterLimit("fx", 2), sent.last().limit)
        } finally {
            ServerEmitterManager.clearDimension(dim, emptyList())
        }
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
