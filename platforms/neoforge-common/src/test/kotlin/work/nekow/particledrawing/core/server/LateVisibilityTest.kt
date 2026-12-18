package work.nekow.particledrawing.core.server

import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.core.client.RenderParticle
import work.nekow.particledrawing.core.network.ParticleAttachPayload
import work.nekow.particledrawing.core.network.ParticleForceBatchPayload
import work.nekow.particledrawing.core.network.ParticleForcePayload
import work.nekow.particledrawing.core.network.ParticleVelocityBatchPayload
import work.nekow.particledrawing.core.network.ParticleVelocityPayload
import work.nekow.particledrawing.util.AttachMath
import work.nekow.particledrawing.math.ResourceId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LateVisibilityTest {
    @Test
    fun naturalExpiryReleasesDeliveryButPreservesDelayedMembers() {
        val group = UUID.randomUUID()
        val player = UUID.randomUUID()
        engine.createGroup(group, Vec3.ZERO)
        engine.reserveDraw(group, 1)
        ServerProgramDelivery.register(group, engine.dimensionId, emptyList()) {}
        try {
            ServerProgramDelivery.markSent(group, player)
            engine.pruneEmptyGroups()
            assertTrue(ServerProgramDelivery.isSent(group, player))
            assertTrue(engine.claimDraw(group))
            engine.pruneEmptyGroups()
            assertEquals(0, engine.groupCount())
            assertFalse(ServerProgramDelivery.isRegistered(group))
            assertFalse(ServerProgramDelivery.isSent(group, player))
        } finally {
            ServerProgramDelivery.clear(group)
        }
    }

    @Test
    fun duplicateRespawnAndWorldChangeAreOneMoveButImmediateReturnIsAnother() {
        val a = ResourceId("minecraft", "overworld")
        val b = ResourceId("minecraft", "the_nether")
        val player = UUID.randomUUID()
        val previous = mutableListOf<ResourceId?>()
        try {
            for (target in listOf(a, b, b, a, b)) {
                ServerParticleHandler.enterDimension(player, target) { previous += it }
            }
            ServerParticleHandler.forgetConnection(player)
            ServerParticleHandler.enterDimension(player, b) { previous += it }
            assertEquals(listOf(null, a, b, a, null), previous)
        } finally {
            ServerParticleHandler.forgetConnection(player)
        }
    }

    @Test
    fun sameTickRoundTripDropsOnlyTheDepartingPlayersOldWorld() {
        val previous = ServerParticleEngine.getOrCreate(UUID.randomUUID())
        val next = ServerParticleEngine.getOrCreate(UUID.randomUUID())
        val group = UUID.randomUUID()
        val particle = UUID.randomUUID()
        val other = UUID.randomUUID()
        val player = UUID.randomUUID()
        val ids = listOf(particle)
        try {
            ServerProgramDelivery.register(group, previous.dimensionId, ids) {}
            for (p in listOf(player, other)) {
                previous.track(p, particle, group)
                ServerProgramDelivery.markSent(group, p)
            }
            next.track(player, particle, group)
            ServerParticleHandler.forgetWorld(player, previous.dimensionId)
            assertEquals(setOf(other), previous.playersTrackingAll(ids))
            assertTrue(previous.trackedMembers(player, ids).isEmpty())
            assertFalse(previous.playerTracksGroup(player, group))
            assertFalse(ServerProgramDelivery.isSent(group, player))
            assertTrue(ServerProgramDelivery.isSent(group, other))
            assertTrue(next.playerTracksGroup(player, group))
            assertEquals(setOf(player), next.playersTrackingAll(ids))
            previous.track(player, particle, group)
            assertTrue(ServerProgramDelivery.markSent(group, player))
            assertEquals(setOf(other, player), previous.playersTrackingAll(ids))
        } finally {
            ServerProgramDelivery.clear(group)
            ServerParticleEngine.clearDimension(previous.dimensionId)
            ServerParticleEngine.clearDimension(next.dimensionId)
        }
    }

    @Test
    fun leavingOneDimensionPreservesDeliveryInAnother() {
        val previousDimension = UUID.randomUUID()
        val nextDimension = UUID.randomUUID()
        val previousGroup = UUID.randomUUID()
        val nextGroup = UUID.randomUUID()
        val player = UUID.randomUUID()
        val otherPlayer = UUID.randomUUID()
        try {
            ServerProgramDelivery.register(previousGroup, previousDimension, emptyList()) {}
            ServerProgramDelivery.register(nextGroup, nextDimension, emptyList()) {}
            assertTrue(ServerProgramDelivery.markSent(previousGroup, player))
            assertTrue(ServerProgramDelivery.markSent(previousGroup, otherPlayer))
            assertTrue(ServerProgramDelivery.markSent(nextGroup, player))

            ServerProgramDelivery.clearPlayer(player, previousDimension)

            assertFalse(ServerProgramDelivery.isSent(previousGroup, player))
            assertTrue(ServerProgramDelivery.isSent(previousGroup, otherPlayer))
            assertTrue(ServerProgramDelivery.isSent(nextGroup, player))
            assertTrue(ServerProgramDelivery.markSent(previousGroup, player))
            assertFalse(ServerProgramDelivery.markSent(nextGroup, player))
        } finally {
            ServerProgramDelivery.clear(previousGroup)
            ServerProgramDelivery.clear(nextGroup)
        }
    }

    private fun data(): ParticleData =
        ParticleData.create(UUID.randomUUID(), Vec3.ZERO, Color.WHITE, 1f, -1, null, false, 15, null)

    private val engine = ServerParticleEngine(UUID.randomUUID())

    private fun snapshot(data: ParticleData): List<CustomPacketPayload> {
        val packets = ArrayList<CustomPacketPayload>()
        engine.sendMotionSnapshot(listOf(data)) { packet ->
            when (packet) {
                is ParticleVelocityBatchPayload -> packet.updates.forEach {
                    packets.add(ParticleVelocityPayload(it.particleId, it.vx, it.vy, it.vz))
                }
                is ParticleForceBatchPayload -> packet.updates.forEach {
                    packets.add(ParticleForcePayload(it.particleId, it.ax, it.ay, it.az, packet.ticks))
                }
                else -> packets.add(packet)
            }
        }
        return packets
    }

    @Test
    fun bulkReentryChunksMotionAndSeparatesRemainingDurations() {
        val count = ParticleVelocityBatchPayload.MAX_BATCH + 2
        val moving = List(count) { i ->
            data().apply {
                setVelocity(Vec3(0.0, 0.5, 0.0))
                setAcceleration(Vec3(0.0, -0.125, 0.0), if (i == 0) 3 else -1)
            }
        }
        val packets = ArrayList<CustomPacketPayload>()
        engine.sendMotionSnapshot(moving, packets::add)
        val speeds = packets.filterIsInstance<ParticleVelocityBatchPayload>()
        val forces = packets.filterIsInstance<ParticleForceBatchPayload>()
        assertEquals(2, speeds.size)
        assertEquals(moving.map { it.id }, speeds.flatMap { it.updates }.map { it.particleId })
        assertEquals(listOf(3, -1, -1), forces.map { it.ticks })
        assertEquals(moving.map { it.id }, forces.flatMap { it.updates }.map { it.particleId })
    }

    @Test
    fun lateSpawnResumesVelocityAndRemainingForce() {
        val server = data()
        server.setVelocity(Vec3(0.125, 0.25, 0.0))
        server.setAcceleration(Vec3(0.25, -0.125, 0.5), 5)
        repeat(3) { server.stepMotion() }
        val packets = snapshot(server)
        val velocity = server.velocity()
        assertEquals(listOf(
            ParticleVelocityPayload(server.id, velocity.x, velocity.y, velocity.z),
            ParticleForcePayload(server.id, 0.25, -0.125, 0.5, 2),
        ), packets)

        val client = RenderParticle(server.id, server.position(), Color.WHITE, 1f, false, 15, 0)
        for (packet in packets) {
            when (packet) {
                is ParticleVelocityPayload -> client.setVelocity(Vec3(packet.vx, packet.vy, packet.vz))
                is ParticleForcePayload -> client.setAcceleration(Vec3(packet.ax, packet.ay, packet.az), packet.ticks)
            }
        }
        repeat(6) {
            server.stepMotion()
            client.tick()
            assertEquals(server.position(), client.currentPosition())
            assertEquals(server.velocity(), client.velocity())
        }
        assertEquals(listOf(ParticleVelocityPayload(
            server.id, server.velocity().x, server.velocity().y, server.velocity().z,
        )), snapshot(server))
    }

    @Test
    fun staticParticleSendsNothingAndInfiniteForceKeepsItsDuration() {
        val particle = data()
        assertEquals(emptyList(), snapshot(particle))
        particle.setAcceleration(Vec3(0.0, -0.5, 0.0), -1)
        assertEquals(listOf(ParticleForcePayload(particle.id, 0.0, -0.5, 0.0, -1)), snapshot(particle))
        particle.stepMotion()
        assertEquals(listOf(
            ParticleVelocityPayload(particle.id, 0.0, -0.5, 0.0),
            ParticleForcePayload(particle.id, 0.0, -0.5, 0.0, -1),
        ), snapshot(particle))
    }

    @Test
    fun attachedParticleResumesItsEntityIdentityAndLocalOffset() {
        val particle = data()
        val entity = UUID.randomUUID()
        val offset = Vec3(0.5, 1.0, -0.25)
        particle.setVelocity(Vec3(0.5, 0.0, 0.0))
        particle.setAcceleration(Vec3(0.0, 0.25, 0.0), -1)
        particle.attach(AttachMath.noEntity(), entity, offset, true)
        assertEquals(listOf(ParticleAttachPayload(
            particle.id, AttachMath.noEntity(), entity, offset.x, offset.y, offset.z, true,
        )), snapshot(particle))
        particle.refreshAttachedEntityId(42)
        assertEquals(listOf(ParticleAttachPayload(
            particle.id, 42, entity, offset.x, offset.y, offset.z, true,
        )), snapshot(particle))
    }
}
