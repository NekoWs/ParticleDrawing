package work.nekow.particledrawing

import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.animation.ClientAnimationPlayer
import work.nekow.particledrawing.animation.FunctionObject
import work.nekow.particledrawing.animation.FunctionVar
import work.nekow.particledrawing.animation.ParticleAnimation
import work.nekow.particledrawing.animation.script.Keyframe
import work.nekow.particledrawing.core.easing.EasingType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * 循环回卷：loop 动画回卷到开头时恢复循环起点快照，函数对象运行时的 rand/global 保持确定性。
 */
class LoopWrapRestoreTest {

    private fun animation(loop: Boolean = true): ParticleAnimation {
        val fx = FunctionObject(
            id = "fx0",
            name = "fx0",
            center = doubleArrayOf(0.0, 0.0, 0.0),
            source = "let r = 0\nfunc setup() { r = rand(); this.spawn({ light: 15, lightShape: [12, 45, 25, 1, 0, -90, \"smooth\"] }); }\n" +
                "func process() { for (const p of this.particles) { p.pos.x = r; p.lightIntensity = 0.5 + this.time / 1000; } }",
            seed = 7,
            vars = mapOf("k" to FunctionVar(0.0, listOf(Keyframe(1000.0, 0.0, EasingType.LINEAR)))),
            duration = 0,
        )
        return ParticleAnimation(
            loop = loop,
            particles = emptyList(),
            tracks = emptyList(),
            groups = emptyMap(),
            functions = listOf(fx),
        )
    }

    @Test
    fun loopWrapRestoresDeterministicRuntime() {
        val player = ClientAnimationPlayer(animation(loop = false), Vec3.ZERO, loop = true)
        val state = player.currentStates().first { it.id == "fx0:p0" }
        val first = state.pos.x
        val shape = state.lightShape
        assertEquals(45.0, shape?.outerDeg)
        assertEquals(0.5f, state.lightIntensity)

        // 推进到循环末尾前一 tick（maxMs=1000，即 950ms），随后回卷到 t=0。
        player.tick(19L)
        player.advanceFrame(950.0)
        assertEquals(1.45f, player.currentStates().single().lightIntensity)
        player.tick(20L)
        player.advanceFrame(0.0)

        assertEquals(0, player.currentMsValue)
        // r 来自 setup 的 rand()，回卷后必须与首圈一致。
        val restored = player.currentStates().single()
        assertEquals(first, restored.pos.x, 1e-12)
        assertEquals(shape, restored.lightShape)
        assertEquals(0.5f, restored.lightIntensity)
    }

    @Test
    fun loopRestoresExpiredParticleReferencedByScript() {
        val fx = FunctionObject(
            "fx", "fx", DoubleArray(3),
            "let p = 0\nfunc setup() { p = this.spawn({life: 100}); }\n" +
                "func process() { p.pos.x = this.time; }",
            0, emptyMap(), 1000,
        )
        val player = ClientAnimationPlayer(ParticleAnimation(true, emptyList(), emptyList(), emptyMap(), functions = listOf(fx)), Vec3.ZERO)
        player.tick(4L)
        player.advanceFrame(200.0)
        assertEquals(0, player.particleCount)
        player.tick(20L)
        player.advanceFrame(0.0)
        player.tick(21L)
        player.advanceFrame(50.0)
        assertEquals(1, player.particleCount)
        assertEquals(50.0, player.currentStates().single().pos.x)
    }

    @Test
    fun failedSetupReturnsParticleBudgetToOtherObjects() {
        val overflowing = FunctionObject(
            "failed", "failed", DoubleArray(3),
            "func setup() { for (let i = 0; i < 32769; i += 1) { this.spawn(); } }",
            0, emptyMap(), 1000,
        )
        val valid = FunctionObject(
            "valid", "valid", DoubleArray(3), "func setup() { this.spawn(); }",
            0, emptyMap(), 1000,
        )
        val player = ClientAnimationPlayer(
            ParticleAnimation(false, emptyList(), emptyList(), emptyMap(), functions = listOf(overflowing, valid)),
            Vec3.ZERO,
        )
        assertEquals("valid:p0", player.currentStates().single().id)
    }

    @Test
    fun staggeredTickBurstsKeepTheirFullBudgetAcrossLoops() {
        fun burst(id: String, start: Int, duration: Int) = FunctionObject(
            id, id, DoubleArray(3),
            """
            func setup() { this.spawn({pos: [42, 0, 0]}); }
            func tick() {
                if (this.time == 0) {
                    for (let i = 0; i < 20000; i += 1) { this.spawn({life: 50}); }
                }
            }
            """.trimIndent(),
            0, emptyMap(), duration, st = start,
        )
        val player = ClientAnimationPlayer(
            ParticleAnimation(true, emptyList(), emptyList(), emptyMap(), functions = listOf(
                burst("early", 0, 200), burst("late", 100, 100),
            )),
            Vec3.ZERO,
        )
        fun advance(rawMs: Int) {
            player.tickExternal(rawMs)
            player.advanceFrame(player.currentMsValue.toDouble())
        }
        fun count(id: String) = player.currentStates().count { it.id.startsWith("$id:p") }
        fun assertEarlyBurst() {
            assertEquals(20001, count("early"))
            assertEquals(1, count("late"))
            val waiting = player.currentStates().first { it.id == "late:p0" }
            assertFalse(waiting.visible)
            assertEquals(42.0, waiting.pos.x)
        }
        fun assertLateBurst() {
            assertEquals(1, count("early"))
            assertEquals(20001, count("late"))
        }
        repeat(3) { circle ->
            val start = circle * 200
            if (circle != 0) advance(start)
            assertEarlyBurst()
            advance(start + 50)
            assertEquals(1, count("early"))
            advance(start + 100)
            assertLateBurst()
            advance(start + 150)
            assertEquals(1, count("late"))
        }
        // 一次跨越边界且直接落在晚对象的首 tick，不能截断其快照并跳过该 tick。
        advance(700)
        assertLateBurst()
    }
}
