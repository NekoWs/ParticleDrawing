package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.CurveKey
import work.nekow.particledrawing.api.ParticleCurve
import work.nekow.particledrawing.api.ParticleLifeCurve
import work.nekow.particledrawing.api.ParticleRenderOptions
import work.nekow.particledrawing.api.ParticleVisual
import work.nekow.particledrawing.api.VelocityStretch
import work.nekow.particledrawing.core.client.AppearanceBlend
import work.nekow.particledrawing.core.client.ClientExitWatches
import work.nekow.particledrawing.core.client.ParticleRenderEffects
import work.nekow.particledrawing.core.client.ParticleStepClock
import work.nekow.particledrawing.core.client.RenderParticle
import work.nekow.particledrawing.core.client.lightsUp
import work.nekow.particledrawing.api.ExitChannels
import work.nekow.particledrawing.core.easing.EasingType
import work.nekow.particledrawing.util.VisualMath
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ParticleStepExitTest {
    private val members = mutableMapOf<UUID, RenderParticle>()
    private val reports = mutableListOf<Pair<UUID, Int>>()
    private val clock = ParticleStepClock()
    private val exit = UUID.randomUUID()
    private val watches = ClientExitWatches(members::get, { rp, ticks, ease, channels ->
        rp.startExitFade(size(rp), 0f, 0f, 1f, ticks, ease, channels)
    }) { token, version -> reports.add(token to version) }

    @Test
    fun `Y stretch preserves captured width and height during exit`() {
        val rp = member()
        val blend = AppearanceBlend().apply { initialize(1f, 1f, 1f, 1f, 0.5f, 2f) }
        val effects = ParticleRenderEffects(ParticleRenderOptions(alignVelocity = true, stretch = 1.0,
            velocityAxis = VelocityStretch.Axis.Y), Vec3.ZERO)
        fun width(f: Float) = blend.widthAt(f, effects.widthStretchFactor, rp.exitFade)
        fun height(f: Float) = blend.heightAt(f, effects.widthStretchFactor, rp.exitFade)
        effects.syncPosition(0.0, 0.0, 0.0, 0.0, 2.0, 0.0, snap = false)
        val capturedW = width(1f)
        val capturedH = height(1f)
        assertEquals(0.5f / 3f, capturedW, 1e-6f)
        assertEquals(6f, capturedH, 1e-6f)
        rp.startExitFade(size(rp), capturedW, capturedH, 1f, 4, EasingType.LINEAR)
        effects.syncPosition(0.0, 2.0, 0.0, 9.0, 2.0, 0.0, snap = true)
        assertEquals(1f, effects.widthStretchFactor)
        assertEquals(capturedW, width(1f))
        assertEquals(capturedH, height(1f))
        rp.advanceEngine()
        assertEquals(capturedW * 0.875f, width(0.5f), 1e-6f)
        assertEquals(capturedH * 0.875f, height(0.5f), 1e-6f)
    }

    private fun member(onlyLight: Boolean = false): RenderParticle {
        val curve = ParticleLifeCurve.of(ParticleCurve.light(CurveKey.at(0f, 0.5f)))
        val rp = RenderParticle(UUID.randomUUID(), Vec3.ZERO, Color.WHITE.withAlpha(0.5f), 4f,
            false, 12, -1, lifeCurve = curve, emitsLight = true, lightOnly = onlyLight)
        rp.captureSpawnSize()
        rp.setScaleDirect(2f, 0.5f)
        members[rp.id()] = rp
        return rp
    }

    private fun size(rp: RenderParticle, fraction: Float = 1f): FloatArray =
        FloatArray(3).also { rp.visualScaleAt(fraction, it, applyCurve = false) }

    private fun update(worldTime: Long, paused: Boolean = false): Boolean {
        if (!paused) clock.advanceLevelTick()
        if (!clock.begin(paused)) return false
        for (rp in members.values) {
            // 组程序持续写位置、颜色与各向异性尺寸，包括没有 sc 输出的表达式。
            rp.setPositionDirect(Vec3(worldTime.toDouble(), 2.0, -1.0))
            rp.setScaleDirect(9f, 3f)
            rp.setColorDirect(Color.WHITE)
            rp.advanceEngine()
        }
        watches.tick()
        return true
    }

    @Test
    fun `world correction and pause preserve per particle width height and actual emitted light`() {
        clock.advanceLevelTick()
        assertTrue(clock.begin(false))
        val visible = member()
        val invisible = member(onlyLight = true)
        val startLight = members.mapValues { it.value.lightIntensity(1f) }
        assertEquals(1.5f, startLight[visible.id()])
        assertEquals(6f, startLight[invisible.id()])
        watches.receive(exit, 1, 8, members.keys, true, EasingType.EASE_IN_OUT, false)
        visible.setLightLevel(0)
        assertTrue(lightsUp(visible), "captured outgoing light stays in the dynamic light index")
        val fractions = mutableListOf(1f)
        for (step in 1..8) {
            val worldTime = 179L + step
            assertTrue(update(worldTime))
            val remaining = 1f - EasingType.EASE_IN_OUT.evaluate(step / 8f)
            for ((id, rp) in members) {
                assertEquals(worldTime.toDouble(), rp.x())
                val (width, height) = size(rp)
                assertEquals(remaining, width / 2f, 1e-5f)
                assertEquals(remaining, height / 0.5f, 1e-5f)
                assertEquals(remaining, rp.lightIntensity(1f) / startLight.getValue(id), 1e-5f)
            }
            fractions.add(size(visible)[0] / 2f)
            if (step == 1) {
                val held = size(visible, 0.6f)[0]
                val heldLight = visible.lightIntensity(0.6f)
                repeat(12) {
                    assertFalse(update(worldTime + 1, paused = true))
                    assertEquals(held, size(visible, 0.6f)[0])
                    assertEquals(heldLight, visible.lightIntensity(0.6f))
                }
            }
        }
        val crossing = fractions.indexOfFirst { it <= 0.05f } - fractions.indexOfLast { it >= 0.95f }
        assertTrue(crossing in 3..10)
        assertTrue(fractions.zipWithNext().all { (a, b) -> a - b in 0f..0.35f })
        assertTrue(fractions[fractions.lastIndex - 1] <= 0.10f)
        assertTrue(reports.isEmpty())
        assertTrue(update(188))
        assertEquals(0f, visible.lightIntensity(0f))
        assertEquals(0f, size(visible, 0f)[0])
        assertEquals(listOf(exit to 1), reports)
        update(189)
        assertEquals(1, reports.size)
    }

    @Test
    fun `rendered axes retain their captured texture scale and velocity stretch throughout exit`() {
        val rp = member()
        val blend = AppearanceBlend()
        val effects = ParticleRenderEffects(ParticleRenderOptions(alignVelocity = true, stretch = 1.0), Vec3.ZERO)
        fun receiveTexture(pixels: Int) {
            val units = VisualMath.EDITOR_TO_MC_SCALE * ParticleVisual.texScaleOf(null, pixels, pixels)
            blend.setScale(2f * units, 0.5f * units, snap = true)
        }
        fun width(f: Float) = blend.widthAt(f, effects.stretchFactor, rp.exitFade)
        fun height(f: Float) = blend.heightAt(f, effects.stretchFactor, rp.exitFade)
        fun start(f: Float) = rp.startExitFade(size(rp, f), width(f), height(f), f, 4, EasingType.LINEAR)

        receiveTexture(16)
        effects.syncPosition(0.0, 0.0, 0.0, 0.0, 2.0, 0.0, snap = false)
        val w = width(1f)
        val h = height(1f)
        assertEquals(0.6f, w, 1e-6f)
        assertEquals(0.05f / 3f, h, 1e-6f)
        start(1f)
        receiveTexture(64)
        effects.syncPosition(0.0, 2.0, 0.0, 9.0, 2.0, 0.0, snap = true)
        assertEquals(1f, effects.stretchFactor)
        assertEquals(w, width(1f))
        assertEquals(h, height(1f))
        assertEquals(2f, size(rp)[0])
        assertEquals(0.5f, size(rp)[1])

        rp.advanceEngine()
        assertEquals(w * 0.875f, width(0.5f), 1e-6f)
        assertEquals(h * 0.875f, height(0.5f), 1e-6f)
        assertEquals(2f * 0.875f, size(rp, 0.5f)[0])
        start(0.5f)
        assertEquals(w * 0.875f, width(0f), 1e-6f)
        assertEquals(h * 0.875f, height(0f), 1e-6f)
        repeat(4) { rp.advanceEngine() }
        assertEquals(0f, width(1f))
        assertEquals(0f, height(1f))
    }

    @Test
    fun `late members extend the watch and redirection restarts at current effective output`() {
        val first = member()
        watches.receive(exit, 1, 8, listOf(first.id()), true, EasingType.LINEAR, false)
        repeat(4) { update(it.toLong()) }
        val late = member()
        watches.receive(exit, 2, 8, listOf(late.id()), true, EasingType.LINEAR, true)
        update(4)
        assertEquals(0.75f, size(first)[0], 1e-5f)
        assertEquals(1.75f, size(late)[0], 1e-5f)

        val firstWidth = size(first)[0]
        val firstLight = first.lightIntensity(1f)
        val previousLateWidth = size(late)[0]
        watches.receive(exit, 3, 2, listOf(first.id()), false, EasingType.LINEAR, false)
        assertEquals(firstWidth, size(first)[0])
        assertEquals(firstLight, first.lightIntensity(1f))
        repeat(3) { update(5L + it) }
        assertTrue(reports.isEmpty(), "must await final chunk")
        watches.receive(exit, 3, 2, listOf(late.id()), true, EasingType.LINEAR, false)
        assertEquals(0f, size(first)[0])
        assertTrue(size(late)[0] < previousLateWidth)
        val lateLight = late.lightIntensity(1f)
        watches.receive(exit, 2, 1, listOf(late.id()), true, EasingType.LINEAR, true)
        update(8)
        assertEquals(lateLight * 0.5f, late.lightIntensity(1f), 1e-5f)
        assertTrue(reports.isEmpty())
        update(9)
        update(10)
        assertEquals(listOf(exit to 3), reports)
    }

    @Test
    fun `只退一个通道时另一个通道继续响应组动画，完成仍等待最后的插值区间`() {
        val control = member()
        val sizeOnly = member()
        val lightOnly = member()
        val dimId = UUID.randomUUID()
        val light = lightOnly.lightIntensity(1f)
        watches.receive(exit, 3, 4, listOf(sizeOnly.id()), true, EasingType.LINEAR, false, ExitChannels.SIZE)
        watches.receive(dimId, 4, 4, listOf(lightOnly.id()), true, EasingType.LINEAR, false, ExitChannels.LIGHT)
        for (i in 1..4) {
            update(i.toLong())
            for (fraction in listOf(0f, 0.5f, 1f)) {
                val remaining = 1f - (i - 1 + fraction) / 4f
                assertEquals(remaining * 2f, size(sizeOnly, fraction)[0])
                assertEquals(remaining * 0.5f, size(sizeOnly, fraction)[1])
                assertEquals(control.lightIntensity(fraction), sizeOnly.lightIntensity(fraction))
                assertEquals(light * remaining, lightOnly.lightIntensity(fraction))
                assertEquals(size(control, fraction).toList(), size(lightOnly, fraction).toList())
            }
            assertEquals(control.x(), sizeOnly.x())
            assertEquals(control.x(), lightOnly.x())
            assertTrue(reports.isEmpty())
        }
        update(5L)
        assertEquals(setOf(exit to 3, dimId to 4), reports.toSet())
        assertEquals(2, reports.size)
    }

    @Test
    fun `完成回调可重定向另一组而不触发已撤销回报`() {
        val first = member()
        val second = member()
        val other = UUID.randomUUID()
        lateinit var local: ClientExitWatches
        local = ClientExitWatches(members::get, { rp, ticks, easing, channels ->
            rp.startExitFade(size(rp), 1f, 1f, 1f, ticks, easing, channels)
        }) { token, version ->
            reports += token to version
            if (token == exit) local.receive(other, 3, 1, listOf(second.id()), true, EasingType.LINEAR, false)
        }
        local.receive(exit, 1, 1, listOf(first.id()), true, EasingType.LINEAR, false)
        local.receive(other, 2, 1, listOf(second.id()), true, EasingType.LINEAR, false)
        repeat(2) { update(it.toLong()); local.tick() }
        assertEquals(listOf(exit to 1), reports)
        repeat(2) { update(it + 2L); local.tick() }
        assertEquals(listOf(exit to 1, other to 3), reports)
    }

    @Test
    fun `legacy resize watches compare the endpoint against its own particles clock`() {
        val old = member()
        repeat(40) { old.advanceEngine() }
        val young = member()
        young.setTargetColorScale(null, 0f, EasingType.LINEAR, 400L)
        watches.receive(exit, 1, 8, listOf(young.id()), true, null, false)
        repeat(7) {
            young.advanceEngine()
            watches.tick()
            assertTrue(reports.isEmpty())
        }
        young.advanceEngine()
        watches.tick()
        assertEquals(listOf(exit to 1), reports)
    }
}
