package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.animation.ParticleAnimation
import work.nekow.particledrawing.animation.ServerAnimationManager
import work.nekow.particledrawing.animation.ServerEffectManager
import work.nekow.particledrawing.api.Anchor
import work.nekow.particledrawing.api.Authority
import work.nekow.particledrawing.api.EffectCallbacks
import work.nekow.particledrawing.api.EffectOptions
import work.nekow.particledrawing.api.EffectVarStore
import work.nekow.particledrawing.api.Effects
import work.nekow.particledrawing.api.playbackLevel
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.platform.toMinecraft
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 纯 JVM 契约测试：回调注册/触发/清理语义与变量覆盖记忆。
 */
class EffectApiContractTest {

    @Test
    fun recipientsMustShareTheExactPlaybackWorld() {
        data class World(val key: String)
        val world = World("overworld")
        val other = World("nether")
        assertSame(world, playbackLevel(listOf(world, world), null) { it })
        assertSame(world, playbackLevel(emptyList<World>(), world) { it })
        assertFailsWith<IllegalArgumentException> { playbackLevel(emptyList<World>(), null) { it } }
        assertFailsWith<IllegalArgumentException> { playbackLevel(listOf(world, other), null) { it } }
        assertFailsWith<IllegalArgumentException> { playbackLevel(listOf(world.copy()), world) { it } }
    }

    @Test
    fun failedListenersDoNotInterruptDeliveryOrCleanup() {
        val id = UUID.randomUUID()
        val events = mutableListOf<String>()
        EffectCallbacks.onParamChanged(id) { _, _, _ -> error("bad parameter listener") }
        EffectCallbacks.onParamChanged(id) { _, name, value -> events += "$name=$value" }
        EffectCallbacks.onFinished(id) { error("bad finish listener") }
        EffectCallbacks.onFinished(id) { events += "finished"; EffectCallbacks.fireFinished(it) }
        EffectCallbacks.fireParamChanged(id, "speed", "2")
        EffectCallbacks.fireFinished(id)
        EffectCallbacks.fireParamChanged(id, "speed", "3")
        EffectCallbacks.fireFinished(id)
        assertEquals(listOf("speed=2", "finished"), events)
    }

    @Test
    fun stopAllFinishesEveryPlaybackEvenWhenAListenerFails() {
        val key = ResourceId("test", "finish_many").toMinecraft()
        val bytes = checkNotNull(javaClass.getResourceAsStream("/editor-fixture/effect-additive.pdrawc")).use { it.readBytes() }
        assertTrue(Effects.register(key, bytes))
        val world = UUID.randomUUID()
        val finished = mutableListOf<UUID>()
        val ids = List(3) {
            val id = ServerEffectManager.play(world, emptyList(), key, Anchor.Fixed(Vec3.ZERO), EffectOptions().loop(true))
            EffectCallbacks.onFinished(id) { error("listener failed during world unload") }
            EffectCallbacks.onFinished(id) { finished += it }
            id
        }
        ServerEffectManager.stopAll(world, emptyList())
        ServerEffectManager.stopAll(world, emptyList())
        assertTrue(ids.none(ServerEffectManager::isActive))
        assertEquals(ids.sorted(), finished.sorted())
    }

    @Test
    fun unloadingRejectsPlaybackFromFinishCallbacksOnlyInTheClosingWorld() {
        val key = ResourceId("test", "unload").toMinecraft()
        val bytes = checkNotNull(javaClass.getResourceAsStream("/editor-fixture/effect-additive.pdrawc")).use { it.readBytes() }
        assertTrue(Effects.register(key, bytes))
        val world = UUID.randomUUID()
        val other = UUID.randomUUID()
        val model = ParticleAnimation(true, emptyList(), emptyList(), emptyMap())
        fun play(dim: UUID) = ServerEffectManager.play(dim, emptyList(), key, Anchor.Fixed(Vec3.ZERO), EffectOptions().loop(true))
        try {
            val first = play(world)
            var otherPlayback: UUID? = null
            EffectCallbacks.onFinished(first) {
                assertFailsWith<IllegalStateException> { play(world) }
                assertFailsWith<IllegalStateException> { ServerAnimationManager.play(world, emptyList(), bytes, Vec3.ZERO) }
                assertFailsWith<IllegalStateException> { ServerAnimationManager.play(model, world, emptyList(), Vec3.ZERO) }
                otherPlayback = play(other)
            }
            ServerAnimationManager.unload(world, emptyList())
            assertTrue(!ServerEffectManager.isActive(first))
            assertTrue(ServerEffectManager.isActive(checkNotNull(otherPlayback)))
            val next = play(world)
            var successor: UUID? = null
            EffectCallbacks.onFinished(next) { successor = play(world) }
            assertTrue(ServerEffectManager.stop(next, emptyList()))
            assertTrue(ServerEffectManager.isActive(checkNotNull(successor)))
        } finally {
            ServerAnimationManager.unload(world, emptyList())
            ServerAnimationManager.unload(other, emptyList())
        }
    }

    @Test
    fun listenerIsolationDoesNotSwallowErrors() {
        val id = UUID.randomUUID()
        EffectCallbacks.onFinished(id) { throw AssertionError("test failure") }
        assertFailsWith<AssertionError> { EffectCallbacks.fireFinished(id) }
    }

    @Test
    fun finishedReleasesParameterListenersEvenWithoutAFinishListener() {
        for (withFinishListener in listOf(false, true)) {
            val id = UUID.randomUUID()
            var calls = 0
            try {
                EffectCallbacks.onParamChanged(id) { _, _, _ -> calls++ }
                if (withFinishListener) EffectCallbacks.onFinished(id) {
                    EffectCallbacks.fireParamChanged(id, "speed", "1")
                }
                EffectCallbacks.fireFinished(id)
                EffectCallbacks.fireParamChanged(id, "speed", "2")
                assertEquals(0, calls)
            } finally {
                EffectCallbacks.clear(id)
            }
        }
    }

    @Test
    fun reusingOptionsDoesNotChangeTheAuthorityOfAnExistingPlayback() {
        val key = ResourceId("test", "playback").toMinecraft()
        val bytes = checkNotNull(javaClass.getResourceAsStream("/editor-fixture/effect-additive.pdrawc")).use { it.readBytes() }
        assertTrue(Effects.register(key, bytes))
        val options = EffectOptions().authority(Authority.SERVER)
        val id = ServerEffectManager.play(UUID.randomUUID(), emptyList(), key, Anchor.Fixed(Vec3.ZERO), options)
        try {
            options.authority(Authority.CLIENT_LOCAL)
            assertTrue(ServerEffectManager.pause(id, emptyList()))
        } finally {
            ServerEffectManager.stop(id, emptyList())
        }
    }

    @Test
    fun `finished 回调：fire 触发一次并清空该 ID；未注册的 ID 不炸`() {
        val id = UUID.randomUUID()
        var hits = 0
        EffectCallbacks.onFinished(id) { hits++ }
        EffectCallbacks.onFinished(id) { hits++ }
        EffectCallbacks.fireFinished(id)
        assertEquals(2, hits)
        EffectCallbacks.fireFinished(id)   // 第二次 fire 不再触发（回调已清空）
        assertEquals(2, hits)
        EffectCallbacks.fireFinished(UUID.randomUUID())   // 不抛
    }

    @Test
    fun `paramChanged 回调：多次覆盖都触发，携带名字与值；clear 后不再触发`() {
        val id = UUID.randomUUID()
        val events = mutableListOf<Pair<String, String>>()
        EffectCallbacks.onParamChanged(id) { _, name, value -> events.add(name to value) }
        EffectCallbacks.fireParamChanged(id, "speed", "2.0")
        EffectCallbacks.fireParamChanged(id, "speed", "3.5")
        assertEquals(listOf("speed" to "2.0", "speed" to "3.5"), events)
        EffectCallbacks.clear(id)
        EffectCallbacks.fireParamChanged(id, "speed", "4.0")
        assertEquals(2, events.size)
    }

    @Test
    fun `变量记忆：getParam 返回最近一次设置值；未设置或非数字返回 null`() {
        val store = EffectVarStore()
        assertNull(store.getDouble("speed"))
        store.set("speed", "2.5")
        assertEquals(2.5, store.getDouble("speed"))
        store.set("speed", "4.0")
        assertEquals(4.0, store.getDouble("speed"))
        store.set("speed", "不是数字")
        assertNull(store.getDouble("speed"))     // 不是数字就 null
        assertEquals(1, store.size())
        assertTrue(store.get("speed") == "不是数字")   // 字符串读回仍有
    }
}
