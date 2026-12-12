package work.nekow.particledrawing

import work.nekow.particledrawing.animation.PdrawcReader
import work.nekow.particledrawing.animation.ClientAnimationPlayer
import work.nekow.particledrawing.animation.timelineLength
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.ParticleRenderOptions
import work.nekow.particledrawing.api.ParticleTrailGeometry
import work.nekow.particledrawing.api.ParticleTrailProfile
import work.nekow.particledrawing.api.ParticleTrailStyle
import work.nekow.particledrawing.api.ParticleSceneMaterial
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 加法混合效果在播放端的读回契约：函数对象 flags bit7 → additive=true，
 * 即 ADDITIVE_PARTICLE 管线读的那一位。
 *
 * 夹具是签名容器（验签由同类的另一个用例覆盖），里面恰好一个函数对象。
 */
class AdditiveFlagContractTest {

    @Test
    fun `editor-exported additive effect reads back additive flag`() {
        val bytes = javaClass.getResourceAsStream("/editor-fixture/effect-additive.pdrawc")
            ?.readBytes() ?: error("找不到夹具 editor-fixture/effect-additive.pdrawc")
        val anim = PdrawcReader.parse(bytes)
        assertEquals(1, anim.functions.size, "夹具应恰好一个函数对象，additive 挂在它的 flags 上")
        assertTrue(anim.functions[0].additive, "flags bit7 应映射为 additive=true")
        val profile = ParticleTrailProfile(listOf(
            ParticleTrailProfile.Point(-1f, 0f), ParticleTrailProfile.Point(0f, 0.5f), ParticleTrailProfile.Point(1f, 0f),
        ))
        val style = ParticleTrailStyle(140, 0.25f, 1.5f, Color.of(1f, 0.5f, 0f, 0f), Color.of(0f, 0.25f, 1f, 1f),
            ParticleTrailGeometry(profile, -270f, 6.5f, hideHead = true))
        val options = ParticleRenderOptions(true, 1.25, 0.5, 12, 6, style,
            ParticleSceneMaterial(0.25f, 12f, 0.5f, 0.25f, 2f), ResourceId.parse("particledrawing:builtin/cube"))
        assertEquals(options, anim.functions.single().renderOptions)
        assertEquals(options, anim.particles.single().renderOptions)
        val fx = anim.functions.single()
        assertEquals(fx.st + fx.duration + 7000, anim.timelineLength())
        val player = ClientAnimationPlayer(anim, Vec3.ZERO)
        player.tickExternal(fx.st)
        player.advanceFrame(fx.st.toDouble())
        val states = player.currentStates()
        assertTrue(states.any { !it.derived && it.renderOptions == options })
        assertTrue(states.any { it.derived && it.visible && it.renderOptions == options })
        assertTrue(player.isFrameSyncDerived(states.first { it.derived }.id))
        assertTrue(player.tickExternal(fx.st + fx.duration))
        player.advanceFrame((fx.st + fx.duration).toDouble())
        assertTrue(player.currentStates().none { it.derived && it.visible })
    }

    @Test
    fun `fixture is signed and passes verification`() {
        val bytes = javaClass.getResourceAsStream("/editor-fixture/effect-additive.pdrawc")
            ?.readBytes() ?: error("找不到夹具")
        assertTrue(PdrawcReader.verify(bytes), "夹具签名必须有效（编辑器导出即签名）")
    }
}
