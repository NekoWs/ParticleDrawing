package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.opengl.GlRenderPipeline
import com.mojang.blaze3d.shaders.ShaderType
import com.mojang.blaze3d.systems.GpuDevice
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vulkan.VulkanRenderPipeline
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import org.apache.logging.log4j.LogManager
import org.lwjgl.opengl.GL31C.*
import org.lwjgl.system.MemoryStack
import org.lwjgl.vulkan.VK10
import org.lwjgl.vulkan.VkPhysicalDeviceProperties
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.Blend
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.CAPACITY
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.Material
import work.nekow.particledrawing.core.client.SceneUniformBatches.Variant

internal fun createSceneUniformBatches(): SceneUniformBatches? = AdaptiveInstanceBatches()

/** 26.2 的 DeviceLimits 只提供偏移对齐，块上限从实际的 OpenGL 或 Vulkan 设备读取。 */
private class AdaptiveInstanceBatches : SceneUniformBatches {
    private val logger = LogManager.getLogger("ParticleDrawing")
    private val variants = arrayOfNulls<Variant>(SceneGpuFormat.entries.size * Blend.entries.size * 4)
    private var device: GpuDevice? = null
    private var vertex: String? = null
    private var fragment: String? = null
    private lateinit var format: SceneGpuFormat
    private var limit = 0L
    private var alignment = 0
    private var maximum = CAPACITY

    override fun prepare(shader: Identifier, format: SceneGpuFormat, alignment: Int): Int {
        this.format = format
        val current = RenderSystem.getDevice()
        val shaders = Minecraft.getInstance().shaderManager
        val vs = shaders.getShader(shader, ShaderType.VERTEX)
        val fs = shaders.getShader(shader, ShaderType.FRAGMENT)
        // 资源重载会替换展开后的源码，连同之前失败的选档一并失效。
        if (current === device && vs === vertex && fs === fragment) return maximum
        reset()
        device = current
        vertex = vs
        fragment = fs
        this.alignment = alignment
        limit = try {
            if (vs == null || fs == null || "#ifndef PD_INSTANCE_CAPACITY" !in vs ||
                "PDParticle pdParticles[PD_INSTANCE_CAPACITY]" !in vs
            ) 0 else blockLimit(current, shader)
        } catch (failure: RuntimeException) {
            logger.warn("[PD-UBO] Cannot read device limit: {}", failure.message)
            0
        }
        maximum = UniformInstanceRuns.select(limit, alignment) { true }
        if (maximum == CAPACITY) logCapacity(CAPACITY)
        return maximum
    }

    private fun blockLimit(device: GpuDevice, shader: Identifier): Long {
        if (device.deviceInfo.backendName() == "OpenGL") return glGetInteger(GL_MAX_UNIFORM_BLOCK_SIZE).toLong()
        // 从原管线取得游戏选中的 Vulkan 物理设备，避免双显卡机器读到另一块显卡。
        val base = ParticleInstancePass.pipeline(Material(shader, null, Blend.OPAQUE), format, false)
        val compiled = device.precompilePipeline(base)
        if (compiled !is VulkanRenderPipeline || !compiled.isValid) return 0
        return MemoryStack.stackPush().use { stack ->
            val properties = VkPhysicalDeviceProperties.malloc(stack)
            VK10.vkGetPhysicalDeviceProperties(compiled.device().vkDevice().physicalDevice, properties)
            // Vulkan 的 uint32_t 可能是 0xffffffff，不能把它当成负数或查询失败。
            Integer.toUnsignedLong(properties.limits().maxUniformBufferRange())
        }
    }

    override fun variant(material: Material): Variant {
        val flags = (if (material.model != null) 1 else 0) or (if (material.throughBlocks) 2 else 0)
        val index = (format.ordinal * Blend.entries.size + material.blend.ordinal) * 4 + flags
        return variants[index] ?: chooseVariant(material).also { variants[index] = it }
    }

    private fun chooseVariant(material: Material): Variant {
        val gpu = checkNotNull(device)
        var accepted: SceneRenderPipeline? = null
        val capacity = UniformInstanceRuns.select(limit, alignment) { count ->
            try {
                val pipeline = ParticleInstancePass.pipeline(material, format, false, count)
                val compiled = gpu.precompilePipeline(pipeline)
                if (!compiled.isValid) return@select false
                when (compiled) {
                    is GlRenderPipeline -> {
                        val id = compiled.program().programId
                        if (blockSize(id, "PDInstances") != count * UniformInstanceRuns.RECORD_BYTES ||
                            blockSize(id, "PDFrame") != ParticleInstanceDraws.FRAME_BYTES
                        ) return@select false
                    }
                    is VulkanRenderPipeline -> Unit
                    else -> return@select false
                }
                accepted = pipeline
                true
            } catch (failure: RuntimeException) {
                logger.warn("[PD-UBO] Rejected {} instances: {}", count, failure.message)
                false
            }
        }
        logCapacity(capacity)
        return Variant(capacity, accepted ?: ParticleInstancePass.pipeline(material, format, false))
    }

    private fun logCapacity(capacity: Int) {
        logger.info("[PD-UBO] backend={} limit={} alignment={} capacity={}",
            device?.deviceInfo?.backendName(), limit, alignment, capacity)
    }

    private fun blockSize(id: Int, name: String): Int {
        val index = glGetUniformBlockIndex(id, name)
        return if (index == GL_INVALID_INDEX) 0 else glGetActiveUniformBlocki(id, index, GL_UNIFORM_BLOCK_DATA_SIZE)
    }

    override fun reset() {
        variants.fill(null)
        device = null
        vertex = null
        fragment = null
    }
}
