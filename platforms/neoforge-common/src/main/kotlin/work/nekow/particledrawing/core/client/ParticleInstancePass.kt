package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.resources.Identifier
import org.lwjgl.system.MemoryStack
import work.nekow.particledrawing.platform.PlatformCompat
import work.nekow.particledrawing.perf.ParticlePerf
import java.util.Optional
import java.util.OptionalDouble

internal object ParticleInstancePass {
    private val shader = Identifier.fromNamespaceAndPath("particledrawing", "core/particle_instances")
    private fun pipeline(
        name: String, blend: SceneBlendFunction, topology: SceneTopology, depth: SceneDepthStencilState, colorFormat: SceneGpuFormat,
        texels: Boolean,
    ) =
        SceneRenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("particledrawing", name))
            .withVertexShader(shader)
            .withFragmentShader(shader)
            .withBindGroupLayout(BindGroupLayouts.GLOBALS)
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withBindGroupLayout(BindGroupLayouts.FOG)
            .withBindGroupLayout(particleInstanceLayout(texels))
            .apply { if (texels) withShaderDefine("PD_INSTANCE_TEXELS", 1) }
            .withVertexBinding(0, SceneVertexFormat.builder(0)
                .addAttribute("Corner", SceneGpuFormat.RGB32_FLOAT)
                .addAttribute("FaceNormal", SceneGpuFormat.RGB32_FLOAT)
                .addAttribute("ModelUV", SceneGpuFormat.RG32_FLOAT).build())
            .withPrimitiveTopology(topology)
            .withDepthStencilState(depth)
            .withColorTargetState(SceneColorTargetState(Optional.of(blend), colorFormat, SceneColorTargetState.WRITE_ALL))
            .withCull(false)
            .build()
    private val pipelines = Array(SceneGpuFormat.entries.size) {
        Array(ParticleInstanceDraws.Blend.entries.size) { arrayOfNulls<SceneRenderPipeline>(8) }
    }

    private fun pipeline(material: ParticleInstanceDraws.Material, colorFormat: SceneGpuFormat, texels: Boolean): SceneRenderPipeline {
        val mesh = material.model != null
        val flags = (if (mesh) 1 else 0) or (if (material.throughBlocks) 2 else 0) or (if (texels) 4 else 0)
        val variants = pipelines[colorFormat.ordinal][material.blend.ordinal]
        return variants[flags] ?: run {
            val additive = material.blend == ParticleInstanceDraws.Blend.ADDITIVE
            val topology = if (mesh) SceneTopology.TRIANGLES else SceneTopology.TRIANGLE_STRIP
            val shape = if (mesh) "mesh" else "quad"
            val suffix = (if (material.throughBlocks) "_through_blocks" else "") + (if (texels) "_texels" else "")
            val depth = SceneDepthStencilState(
                if (material.throughBlocks) SceneCompareOp.ALWAYS_PASS else SceneCompareOp.GREATER_THAN_OR_EQUAL,
                !material.throughBlocks && material.blend == ParticleInstanceDraws.Blend.OPAQUE,
            )
            pipeline("particle_instances_${material.blend.name.lowercase()}_$shape$suffix",
                if (additive) SceneBlendFunction.LIGHTNING else SceneBlendFunction.TRANSLUCENT,
                topology, depth, colorFormat, texels).also { variants[flags] = it }
        }
    }

    private class Arena {
        val buffers = arrayOfNulls<SceneGpuBuffer>(3)
        private val views = Array(buffers.size) { arrayListOf<SceneGpuBufferSlice>() }
        private val wholeViews = arrayOfNulls<SceneGpuBufferSlice>(buffers.size)
        var cursor = buffers.lastIndex
        var revision = Long.MIN_VALUE
        var used = false

        fun replace(buffer: SceneGpuBuffer) {
            buffers[cursor]?.close()
            buffers[cursor] = buffer
            views[cursor].clear()
            wholeViews[cursor] = buffer.slice()
        }

        fun view(): SceneGpuBufferSlice = checkNotNull(wholeViews[cursor])

        fun page(page: Int, stride: Long, size: Long): SceneGpuBufferSlice {
            val pages = views[cursor]
            val buffer = checkNotNull(buffers[cursor])
            while (pages.size <= page) {
                pages.add(buffer.slice(pages.size * stride, size))
            }
            return pages[page]
        }

        fun close() { for (buffer in buffers) buffer?.close() }
    }

    private class Resource(val buffer: SceneGpuBuffer) {
        val view = buffer.slice()
        var used = false
    }

    private val texelArenas = hashMapOf<ParticleInstanceDraws.Block, Arena>()
    private val resident = hashMapOf<ParticleInstanceDraws.Block, Resource>()
    private val arenas = hashMapOf<ParticleInstanceDraws.CpuPages, Arena>()
    private val geometry = hashMapOf<ParticleModelRenderer.Model?, Resource>()
    private class Draw {
        var material: ParticleInstanceDraws.Material? = null
        var texture: SceneTextureHandle? = null
        var vertices: SceneGpuBufferSlice? = null
        var frame: SceneGpuBufferSlice? = null
        var data: SceneGpuBufferSlice? = null
        var count = 0
        var texels = false

        fun clear() {
            material = null
            texture = null
            vertices = null
            frame = null
            data = null
        }
    }

    private val draws = arrayListOf<Draw>()
    private var drawCount = 0
    private val unorderedFrames = hashMapOf<ParticleInstanceDraws.Frame, SceneGpuBufferSlice>()

    private fun clearDraws() {
        for (index in 0 until drawCount) draws[index].clear()
        drawCount = 0
        unorderedFrames.clear()
    }

    fun render(color: SceneTextureView, depth: SceneTextureView) {
        // 调试旧管线时，桥接粒子由普通绘制提交。
        if (ShaderCompat.legacyPipelines()) return
        if (!ParticleInstanceDraws.hasDraws()) return
        val mc = Minecraft.getInstance()
        val device = RenderSystem.getDevice()
        val encoder = device.createCommandEncoder()
        val memory = encoder.transientMemory()
        val align = device.deviceInfo.limits().minUniformOffsetAlignment().toLong()
        val blockSize = ParticleInstanceDraws.BLOCK_BYTES.toLong()
        val stride = ((blockSize + align - 1) / align * align).toInt()
        clearDraws()
        val view = RenderSystem.getModelViewMatrixCopy()
        MemoryStack.stackPush().use { stack ->
            val frame = stack.calloc(ParticleInstanceDraws.FRAME_BYTES)
            val frustum = if (ClientParticleEngine.instance()?.recipeInstances == null) null else {
                val camera = mc.gameRenderer.mainCamera()
                camera.capturedFrustum ?: camera.cullFrustum
            }
            ParticleInstanceDraws.forEach(PlatformCompat.cameraPosition(mc), view, frustum) { material, block, uniforms, order, count ->
                fun uploadFrame(): SceneGpuBufferSlice {
                    frame.clear()
                    uniforms.write(frame, order, count)
                    return memory.uploadGpu(frame, align, SceneGpuBuffer.USAGE_UNIFORM)
                }
                val frameSlice = if (order == null) unorderedFrames.getOrPut(uniforms, ::uploadFrame) else uploadFrame()
                val pages = block.pageSet
                val data = if (block.texels) {
                    val arena = texelArenas.getOrPut(block, ::Arena)
                    arena.used = true
                    if (arena.revision != block.revision) {
                        arena.cursor = (arena.cursor + 1) % arena.buffers.size
                        val input = block.bytes()
                        val bytes = input.remaining().toLong()
                        val old = arena.buffers[arena.cursor]
                        ParticlePerf.measure(ParticlePerf.BUFFER_UPLOAD) {
                            if (old == null || old.size() < bytes) {
                                arena.replace(device.createBuffer({ "Particle instance texels" },
                                    sceneQuadBufferUsage(), input))
                            } else encoder.writeToBuffer(arena.view(), input)
                        }
                        arena.revision = block.revision
                    }
                    arena.view()
                } else if (pages == null) {
                    resident.getOrPut(block) {
                        Resource(device.createBuffer({ "GPU particle seeds" }, SceneGpuBuffer.USAGE_UNIFORM, block.bytes()))
                    }.also { it.used = true }.view
                } else {
                    val arena = arenas.getOrPut(pages, ::Arena)
                    arena.used = true
                    if (arena.revision != pages.revision) {
                        arena.cursor = (arena.cursor + 1) % arena.buffers.size
                        val input = ParticlePerf.measure(ParticlePerf.STAGING_COPY) { pages.bytes(stride) }
                        val bytes = input.remaining().toLong()
                        val buffer = arena.buffers[arena.cursor]
                        val uploadStart = ParticlePerf.start()
                        if (buffer == null || buffer.size() < bytes) {
                            arena.replace(device.createBuffer({ "CPU particle pages" },
                                SceneGpuBuffer.USAGE_UNIFORM or SceneGpuBuffer.USAGE_COPY_DST, input))
                        } else encoder.writeToBuffer(arena.view(), input)
                        ParticlePerf.end(ParticlePerf.BUFFER_UPLOAD, uploadStart)
                        arena.revision = pages.revision
                    }
                    arena.page(block.pageIndex, stride.toLong(), blockSize)
                }
                val model = material.model
                val mesh = geometry.getOrPut(model) {
                    MemoryStack.stackPush().use { meshStack ->
                        val data = meshStack.malloc(ParticleInstanceGeometry.count(model) * ParticleInstanceGeometry.STRIDE)
                        ParticleInstanceGeometry.write(model, data)
                        Resource(device.createBuffer({ "Particle instance geometry" }, SceneGpuBuffer.USAGE_VERTEX, data))
                    }
                }
                mesh.used = true
                val draw = if (drawCount < draws.size) draws[drawCount] else Draw().also { draws.add(it) }
                drawCount++
                draw.material = material
                draw.vertices = mesh.view
                draw.frame = frameSlice
                draw.data = data
                draw.count = count
                draw.texels = block.texels
            }
        }
        if (drawCount == 0) return
        // Resolve potentially lazy texture uploads outside the render pass.
        for (index in 0 until drawCount) {
            val draw = draws[index]
            draw.texture = mc.textureManager.getTexture(checkNotNull(draw.material).texture)
        }
        val submitStart = ParticlePerf.start()
        val transforms = RenderSystem.getDynamicUniforms().writeTransform(view)
        val sampler = RenderSystem.getSamplerCache().getClampToEdge(SceneFilterMode.LINEAR)
        encoder.createRenderPass({ "Particle instances" }, color, Optional.empty(),
            depth, OptionalDouble.empty()).use { pass ->
            var currentPipeline: SceneRenderPipeline? = null
            var textureId: Identifier? = null
            var vertices: SceneGpuBufferSlice? = null
            var uniforms: SceneGpuBufferSlice? = null
            for (index in 0 until drawCount) {
                val draw = draws[index]
                val material = checkNotNull(draw.material)
                val pipeline = pipeline(material, color.texture().format, draw.texels)
                if (currentPipeline !== pipeline) {
                    currentPipeline = pipeline
                    pass.useScenePipeline(pipeline)
                    RenderSystem.bindDefaultUniforms(pass)
                    pass.setUniform("DynamicTransforms", transforms)
                    pass.bindSceneTexture("Sampler2", mc.gameRenderer.lightmap(), sampler)
                    textureId = null
                    vertices = null
                    uniforms = null
                }
                if (textureId != material.texture) {
                    textureId = material.texture
                    val texture = checkNotNull(draw.texture)
                    pass.bindSceneTexture("Sampler0", texture.textureView, texture.sampler)
                }
                if (vertices != draw.vertices) {
                    vertices = draw.vertices
                    pass.setVertexBuffer(0, checkNotNull(draw.vertices))
                }
                if (uniforms != draw.frame) {
                    uniforms = draw.frame
                    pass.setUniform("PDFrame", checkNotNull(draw.frame))
                }
                pass.setUniform(if (draw.texels) "PDInstanceTexels" else "PDInstances", checkNotNull(draw.data))
                pass.draw(ParticleInstanceGeometry.count(material.model), draw.count, 0, 0)
                ParticlePerf.instanceDraw(draw.count, draw.texels)
            }
        }
        ParticlePerf.end(ParticlePerf.DRAW_SUBMIT, submitStart)
    }

    fun endFrame() {
        ParticleInstanceDraws.endFrame()
        clearDraws()
        resident.values.removeIf { resource ->
            val unused = !resource.used
            if (unused) resource.buffer.close()
            resource.used = false
            unused
        }
        arenas.values.removeIf { arena ->
            val unused = !arena.used
            if (unused) arena.close()
            arena.used = false
            unused
        }
        texelArenas.values.removeIf { arena ->
            val unused = !arena.used
            if (unused) arena.close()
            arena.used = false
            unused
        }
        geometry.values.removeIf { resource ->
            val unused = !resource.used
            if (unused) resource.buffer.close()
            resource.used = false
            unused
        }
    }

    fun close() {
        ParticleInstanceDraws.close()
        clearDraws()
        for (resource in resident.values) resource.buffer.close()
        resident.clear()
        for (arena in arenas.values) arena.close()
        arenas.clear()
        for (arena in texelArenas.values) arena.close()
        texelArenas.clear()
        for (resource in geometry.values) resource.buffer.close()
        geometry.clear()
    }
}

