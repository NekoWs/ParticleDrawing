package work.nekow.particledrawing

import work.nekow.particledrawing.core.client.particleLayer
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.platform.toMinecraft
import java.util.function.Function
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 加色 / 半透明 / 不透明三种粒子层的对外契约。
 *
 * 26.2 至 26.4 的渲染 API 各有不同，三个粒子层仍对引擎提供同一套行为。
 * 1.21.1 没有 `particleLayer`（走另一代渲染桥），所以那一端在 shared_exclusions 里排除本文件。
 */
class ParticleLayerContractTest {

    private val texture = ResourceId("particledrawing", "test_particle").toMinecraft()

    @Test
    fun `加色层按半透明粒子参与排序`() {
        assertTrue(particleLayer(texture, translucent = false, additive = true).translucent)
    }

    @Test
    fun `加色层只测试深度，不遮挡后方粒子`() {
        val additive = particleLayer(texture, translucent = true, additive = true)
        assertFalse(writesDepth(standardPipeline(additive)))
    }

    @Test
    fun `不透明层不加半透明标记`() {
        assertFalse(particleLayer(texture, translucent = false, additive = false).translucent)
    }

    @Test
    fun `半透明层保持标记`() {
        assertTrue(particleLayer(texture, translucent = true, additive = false).translucent)
    }

    @Test
    fun `三种层都使用传入的贴图`() {
        for (translucent in listOf(false, true)) {
            for (additive in listOf(false, true)) {
                assertEquals(texture, particleLayer(texture, translucent, additive).textureAtlasLocation)
            }
        }
    }

    private fun standardPipeline(layer: Any): Any {
        val direct = layer.javaClass.methods.firstOrNull { it.name == "pipeline" && it.parameterCount == 0 }
        if (direct != null) return direct.invoke(layer)
        val provider = layer.javaClass.getMethod("pipelineProvider").invoke(layer)
        // 26.4 的 null 阶段对应普通透明绘制。
        return assertNotNull(Function::class.java.getMethod("apply", Any::class.java).invoke(provider, null))
    }

    private fun writesDepth(pipeline: Any): Boolean {
        val type = pipeline.javaClass
        val legacy = type.methods.firstOrNull { it.name == "isWriteDepth" && it.parameterCount == 0 }
        if (legacy != null) return legacy.invoke(pipeline) as Boolean
        val depthState = assertNotNull(type.getMethod("getDepthStencilState").invoke(pipeline))
        return depthState.javaClass.getMethod("writeDepth").invoke(depthState) as Boolean
    }
}
