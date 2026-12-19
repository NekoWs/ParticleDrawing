package work.nekow.particledrawing

import work.nekow.particledrawing.animation.UvData
import work.nekow.particledrawing.core.client.ParticleSpriteAnimation
import work.nekow.particledrawing.core.client.ParticleTextureSample
import work.nekow.particledrawing.core.client.TextureCache
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.platform.toMinecraft
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ParticleTextureSampleTest {
    private val id = ResourceId("test", "shell").toMinecraft()
    private val crop = UvData("shell", UvData.Mode.STATIC, intArrayOf(16, 16), intArrayOf(4, 2),
        intArrayOf(8, 8), intArrayOf(0, 0), 0f, 1, false)

    @Test fun `静态裁剪在帧内共享变化标记并响应重载与换区`() {
        val sample = ParticleTextureSample()
        val entry = TextureCache.Entry(id, 16, 16)
        repeat(2) { assertTrue(sample.update(entry, crop, 0, null, 0, 0f)) }
        assertEquals(0.25f, sample.region.u0)
        assertEquals(0.75f, sample.region.u1)
        TextureCache.beginRenderFrame()
        repeat(2) { assertFalse(sample.update(entry, crop, 0, null, 1, 0f)) }
        val replacement = TextureCache.Entry(id, 32, 16, translucent = true)
        assertTrue(sample.update(replacement, crop, 0, null, 1, 0f))
        assertEquals(0.125f, sample.region.u0)
        assertTrue(sample.samplesAlpha(0))
        sample.invalidate()
        assertTrue(sample.update(replacement, null, 0, null, 1, 0f))
        assertEquals(0f, sample.region.u0)
        assertEquals(1f, sample.region.u1)
    }

    @Test fun `换成动画图集后仍然每帧选帧且同帧只选一次`() {
        val sample = ParticleTextureSample()
        val entry = TextureCache.Entry(id, 16, 16)
        sample.update(entry, crop, 0, null, 0, 0f)
        val animated = TextureCache.Entry(id, 16, 32, ParticleSpriteAnimation(16, 2, fps = 20.0))
        assertTrue(sample.update(animated, crop, 0, null, 0, 0f))
        assertEquals(2f / 32f, sample.region.v0)
        assertTrue(sample.update(animated, crop, 0, null, 1, 0f))
        assertEquals(2f / 32f, sample.region.v0)
        TextureCache.beginRenderFrame()
        assertTrue(sample.update(animated, crop, 0, null, 1, 0f))
        assertEquals(18f / 32f, sample.region.v0)
        TextureCache.beginRenderFrame()
        assertFalse(sample.update(animated, crop, 0, null, 1, 0.5f))
    }
}
