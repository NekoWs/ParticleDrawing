package work.nekow.particledrawing

import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.core.network.ParticleRegionPayload
import work.nekow.particledrawing.core.network.ParticleRecipeImpulsePayload
import work.nekow.particledrawing.core.server.ServerParticleSources
import work.nekow.particledrawing.math.Vec3
import java.util.UUID
import kotlin.test.*

class RegionPacketTest {
    private val codec = ParticleRegionPayload.CODEC
    private val id = UUID(27, 6)
    private val ids = listOf(id, UUID(17, 44))
    private val pose = RegionPose(Vec3(3.0, -2.0, 10.0), Vec3(1.0,2.0,0.8), 12.5,-30.0,90.0)
    private val predicate = "age > 3 && i % 2 == 0"

    private fun encode(packet: ParticleRegionPayload): ByteArray {
        val b = FriendlyByteBuf(Unpooled.buffer())
        try {
            codec.encode(b, packet)
            return ByteArray(b.readableBytes()).also { b.readBytes(it) }
        } finally { b.release() }
    }

    private fun decode(bytes: ByteArray): ParticleRegionPayload {
        val b = FriendlyByteBuf(Unpooled.wrappedBuffer(bytes))
        try {
            return codec.decode(b).also { assertEquals(0, b.readableBytes()) }
        } finally { b.release() }
    }

    private fun check(packet: ParticleRegionPayload) {
        val bytes = encode(packet)
        val decoded = decode(bytes)
        assertEquals(packet::class, decoded::class)
        assertContentEquals(bytes, encode(decoded))
        assertFails { decode(bytes.copyOf(bytes.size - 1)) }
    }

    @Test fun roundTripGeometryWeightsTemporalOptionsAndControls() {
        val a = Vec3.ZERO
        val b = Vec3(1.0, 3.0, 2.0)
        val vector = RegionVector.outward(0.2) + RegionVector.fixed(b) + RegionVector.perpendicularOffset(0.17)
        val path = RegionHistory(64, 0.07, 1.3, RegionFade.LINEAR, RegionCombine.CAPPED, 0.85)
        for (shape in listOf(ParticleRegion.sphere(a, 9.0), ParticleRegion.ellipsoid(a,b),
            ParticleRegion.box(a,b), ParticleRegion.cylinder(a,b,1.0), ParticleRegion.capsule(a,b,4.5))) {
            val shot = if (shape is ParticleRegion.Cylinder || shape is ParticleRegion.Capsule)
                vector + RegionVector.axis(3.0,0.125,77) else vector
            check(ParticleRegionPayload.Once(ids, RegionSpace.WORLD, predicate,
                RegionKick(shape, shot, RegionWeight.smooth(0.15).randomize(0.35, 932), pose)))
            val travel = RegionVector.alongPath(0.4) + RegionVector.pathVelocity(1.7) +
                RegionVector.perpendicularOffset(0.12,-0.03)
            val field = RegionField(shape, RegionAction.Advect(travel, 0.4, RegionWeight.quadratic()), path, 21, 5.0, RegionFade.LINEAR)
            check(ParticleRegionPayload.Attach(id, ids, RegionSpace.LOCAL, null, field, pose, true, 12))
            check(ParticleRegionPayload.Update(id, RegionField(shape, RegionAction.Acceleration(shot))))
        }
        check(ParticleRegionPayload.Update(id, RegionField(ParticleRegion.box(a,b), RegionAction.KeepOutside(0.02, false))))
        check(ParticleRegionPayload.Move(id, pose, false))
        check(ParticleRegionPayload.Close(id))
        check(ParticleRegionPayload.Detach(id))
        assertNotEquals(ParticleRecipeImpulsePayload.TYPE, ParticleRegionPayload.TYPE as Any)
    }

    @Test fun rejectTagsCountsAndNonfinitePosesAndDeduplicateBeforeDelivery() {
        val kick = RegionKick(ParticleRegion.sphere(Vec3.ZERO,2.5),RegionVector.outward(1.0))
        fun once(targets: List<UUID>) = ParticleRegionPayload.Once(targets, RegionSpace.LOCAL, null, kick)
        assertEquals(ids, (decode(encode(once(ids + ids))) as ParticleRegionPayload.Once).targets)
        assertFailsWith<IllegalArgumentException> { encode(once(emptyList())) }
        assertFailsWith<IllegalArgumentException> { encode(once(List(1025) { id })) }
        val raw = encode(once(listOf(id)))
        // 操作、数量、坐标系、可选标记、几何、项数和向量枚举。
        for (offset in listOf(0,1,18,19,20,53,54)) {
            val invalid = raw.copyOf()
            invalid[offset] = 99
            assertFailsWith<IllegalArgumentException>("offset=$offset") { decode(invalid) }
        }
        val field = RegionField(kick.region, RegionAction.KeepOutside(), durationTicks = 4)
        assertFailsWith<IllegalArgumentException> {
            decode(encode(ParticleRegionPayload.Attach(id, ids, RegionSpace.WORLD, null, field, pose, false, 4)))
        }
        val move = encode(ParticleRegionPayload.Move(id, pose, false))
        java.nio.ByteBuffer.wrap(move).putDouble(17, Double.NaN)
        assertFailsWith<IllegalArgumentException> { decode(move) }
    }

    @Test fun filterBeforeChunkingPreservesOrderAndVisibilityForBothWireFormats() {
        val targets = List(4097) { UUID(77, it.toLong()) }
        val old = ParticleRecipeImpulsePayload.MAX_TARGETS
        fun chunks(limit: Int, visible: (UUID) -> Boolean): List<List<UUID>> {
            val packets = arrayListOf<List<UUID>>()
            ServerParticleSources.visibleChunks(targets, limit, visible) { packets.add(it) }
            return packets
        }
        assertEquals(listOf(4096,1), chunks(old) { true }.map { it.size })
        assertEquals(listOf(targets.dropLast(1)), chunks(old) { it != targets.last() })
        assertTrue(chunks(old) { false }.isEmpty())
        val new = chunks(ParticleRegionPayload.MAX_TARGETS) { it.leastSignificantBits % 2L == 0L }
        assertEquals(listOf(1024,1024,1), new.map { it.size })
        assertEquals(targets.filterIndexed { i, _ -> i % 2 == 0 }, new.flatten())
    }
}
