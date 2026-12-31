package work.nekow.particledrawing

import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.ExitChannels
import work.nekow.particledrawing.core.network.ParticleExitChannelsPayload
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.core.network.ParticleExitWatchPayload
import work.nekow.particledrawing.core.server.AnimationScheduler
import work.nekow.particledrawing.core.server.ServerExitCompletion
import work.nekow.particledrawing.core.server.ServerParticleEngine
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GroupExitLifecycleTest {
    private val dimension = UUID.randomUUID()
    private val group = UUID.randomUUID()
    private val members = List(3) { UUID.randomUUID() }
    private val engine = ServerParticleEngine.getOrCreate(dimension)
    private var removals = 0

    @AfterTest
    fun clear() {
        ServerExitCompletion.clearDimension(dimension)
        ServerParticleEngine.clearDimension(dimension)
    }

    private fun start(ticks: Int = 8) {
        if (engine.getGroup(group) == null) engine.createGroup(group, Vec3.ZERO).addMembers(members)
        ServerExitCompletion.start(group, dimension, members, ticks, emptyList(), EasingType.LINEAR) {
            removals++
            engine.destroyGroup(group, emptyList())
        }
    }

    private fun track(player: UUID, vararg visible: UUID): ParticleExitWatchPayload {
        val packets = ArrayList<ParticleExitWatchPayload>()
        ServerExitCompletion.onTracked(group, player, visible.toList()) { packets.add(it as ParticleExitWatchPayload) }
        return packets.single()
    }

    @Test
    fun `单通道与双通道沿用相同的分包、版本和追加完成规则`() {
        val ids = List(ParticleExitWatchPayload.MAX_BATCH + 2) { UUID.randomUUID() }
        val player = UUID.randomUUID()
        for (channel in listOf(ExitChannels.LIGHT, ExitChannels.SIZE)) {
            ServerExitCompletion.start(group, dimension, ids, 6, emptyList(), EasingType.LINEAR, channel) { removals++ }
            val received = mutableListOf<ParticleExitWatchPayload>()
            fun send(targets: List<UUID>) {
                ServerExitCompletion.onTracked(group, player, targets) { raw ->
                    val payload = raw as ParticleExitChannelsPayload
                    val buf = FriendlyByteBuf(Unpooled.buffer())
                    try {
                        ParticleExitChannelsPayload.CODEC.encode(buf, payload)
                        val decoded = ParticleExitChannelsPayload.CODEC.decode(buf)
                        assertEquals(channel, decoded.channels)
                        assertEquals(payload.watch.particleIds, decoded.watch.particleIds)
                        assertEquals(6, decoded.watch.durationTicks)
                        assertEquals(0, buf.readableBytes())
                        received += decoded.watch
                    } finally {
                        buf.release()
                    }
                }
            }
            send(ids.dropLast(1))
            assertEquals(listOf(false, true), received.map { it.last })
            assertEquals(1, received.map { it.version }.distinct().size)
            send(listOf(ids.last()))
            assertEquals(ids, received.flatMap { it.particleIds })
            assertTrue(received.last().append)
            ServerExitCompletion.complete(group, received.first().version, player)
            assertTrue(ServerExitCompletion.isPending(group))
            ServerExitCompletion.complete(group, received.last().version, player)
            assertFalse(ServerExitCompletion.isPending(group))
        }
        assertEquals(2, removals)
        val watch = ParticleExitWatchPayload(group, 7, 1, ids.take(2), true)
        assertFailsWith<IllegalArgumentException> { ParticleExitChannelsPayload(watch, ExitChannels.LIGHT) }
        val buf = FriendlyByteBuf(Unpooled.buffer())
        try {
            for (invalid in listOf(0, 3, 255)) {
                buf.clear()
                buf.writeByte(invalid)
                assertFailsWith<IllegalArgumentException> { ParticleExitChannelsPayload.CODEC.decode(buf) }
            }
        } finally {
            buf.release()
        }
    }

    @Test
    fun `各玩家按可见成员回报，追加出生使在途旧回报失效`() {
        start()
        val player = UUID.randomUUID()
        val latePlayer = UUID.randomUUID()
        val head = track(player, members[0])
        val late = track(latePlayer, members[2])
        val tail = track(player, members[1])
        assertEquals(listOf(members[0]), head.particleIds)
        assertEquals(listOf(members[1]), tail.particleIds)
        assertFalse(head.append)
        assertFalse(late.append)
        assertTrue(tail.append)

        ServerExitCompletion.complete(group, tail.version, latePlayer)
        ServerExitCompletion.complete(group, head.version, player)
        ServerExitCompletion.complete(group, late.version, latePlayer)
        assertTrue(ServerExitCompletion.isPending(group))
        ServerExitCompletion.complete(group, tail.version, player)
        assertNull(engine.getGroup(group))
        assertFalse(ServerExitCompletion.isPending(group))
        assertEquals(1, removals)
    }

    @Test
    fun `重定向和显式中断撤销原来的完成回报与兜底`() {
        val player = UUID.randomUUID()
        start()
        val first = track(player, members[0])
        start(20)
        val next = track(player, members[0])
        assertFalse(next.append)
        assertEquals(20, next.durationTicks)
        ServerExitCompletion.complete(group, first.version, player)
        assertTrue(ServerExitCompletion.isShrinking(group))
        engine.destroyGroup(group, emptyList())
        ServerExitCompletion.complete(group, next.version, player)
        repeat(70) { AnimationScheduler.tick() }
        assertFalse(ServerExitCompletion.isPending(group))
        assertEquals(0, removals)
    }

    @Test
    fun `观察者换维度后旧回报失效且不拖住其他观察者`() {
        start()
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val old = track(a, members[0])
        val current = track(b, members[1])
        ServerExitCompletion.forgetPlayer(a, dimension)
        ServerExitCompletion.forgetPlayer(b, UUID.randomUUID())
        ServerExitCompletion.complete(group, old.version, a)
        assertTrue(ServerExitCompletion.isPending(group))
        ServerExitCompletion.complete(group, current.version, b)
        assertEquals(1, removals)
    }

    @Test
    fun `换维度后返回以新观察版本重新开始`() {
        start()
        val player = UUID.randomUUID()
        val old = track(player, members[0])
        ServerExitCompletion.forgetPlayer(player, dimension)
        val current = track(player, members[1])
        assertFalse(current.append)
        ServerExitCompletion.complete(group, old.version, player)
        assertTrue(ServerExitCompletion.isPending(group))
        ServerExitCompletion.complete(group, current.version, player)
        assertEquals(1, removals)
    }

    @Test
    fun `离线观察者通过服务端兜底回收`() {
        start()
        track(UUID.randomUUID(), members[0])
        repeat(47) { AnimationScheduler.tick() }
        assertTrue(ServerExitCompletion.isPending(group))
        AnimationScheduler.tick()
        assertEquals(1, removals)
        assertNull(engine.getGroup(group))
        assertFalse(ServerExitCompletion.isPending(group))
    }

    @Test
    fun `收束中的成员不能改挂其他组`() {
        val other = UUID.randomUUID()
        engine.createGroup(group, Vec3.ZERO).addMembers(members)
        engine.createGroup(other, Vec3.ZERO)
        engine.associatePending(members[0], group)
        start()
        assertFailsWith<IllegalStateException> { engine.associatePending(members[0], other) }
        assertFailsWith<IllegalStateException> { engine.associatePending(UUID.randomUUID(), group) }
        assertEquals(members, engine.getGroup(group)?.memberIds())
        assertTrue(engine.getGroup(other)!!.isEmpty())
    }
}
