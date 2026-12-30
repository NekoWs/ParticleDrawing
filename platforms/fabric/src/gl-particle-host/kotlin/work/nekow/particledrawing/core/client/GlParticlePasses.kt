package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.textures.GpuTexture
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.MeshData
import com.mojang.blaze3d.vertex.VertexFormat
import com.mojang.blaze3d.vertex.VertexFormatElement
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector4f
import org.lwjgl.opengl.GL33C.*
import org.lwjgl.system.MemoryStack

internal sealed interface GlParticleFog {
    data class Buffer(val id: Int, val offset: Long, val length: Long) : GlParticleFog
    data class Values(val start: Float, val end: Float, val color: Vector4f, val shape: Int) : GlParticleFog
    data object None : GlParticleFog
}

internal data class GlParticleFrame(
    val colorTexture: Int, val depthTexture: Int, val width: Int, val height: Int,
    val lightmap: Int, val view: Matrix4f, val projection: Matrix4f, val camera: Vec3,
    val fog: GlParticleFog, val reversedDepth: Boolean = false, val frustum: Frustum? = null,
)

internal data class GlParticleBatch(
    val texture: Int, val mesh: MeshData, val additive: Boolean = false, val throughBlocks: Boolean = false,
    val opaque: Boolean = false,
    val emissive: Boolean = false,
    val refractive: Boolean = false,
    val depthFade: Boolean = false,
)

/** OIT uses a float target on hosts whose vanilla TextureFormat only exposes RGBA8. */
internal object GlParticlePasses {
    val sceneVertexFormat: VertexFormat = VertexFormat.builder()
        .add("Position", VertexFormatElement.POSITION)
        .add("UV0", VertexFormatElement.UV0)
        .add("Color", VertexFormatElement.COLOR)
        .add("UV2", VertexFormatElement.UV2)
        .add("UV1", VertexFormatElement.UV1)
        .build()

    private val programs = hashMapOf<Pair<String, Boolean>, GlParticleProgram>()
    private var targets: Targets? = null
    private var mesh: GlParticleMesh? = null
    private var instances: GlParticleInstances? = null
    private val sceneDepth = GlSceneDepth()
    private val bloom = GlParticleBloom()
    @Volatile private var reload = false

    fun reloadShaders() { reload = true }

    fun render(world: GlParticleFrame, weighted: List<GlParticleBatch>, scene: List<GlParticleBatch>) {
        try {
            if (reload) {
                instances?.resetShader()
                programs.values.forEach(GlParticleProgram::close)
                programs.clear()
                bloom.reloadShader()
                reload = false
            }
            val drawInstances = ParticleInstanceDraws.hasDraws()
            if (!drawInstances && weighted.isEmpty() && scene.isEmpty()) return
            GlParticleState().use {
                val distant = DistantTerrainDepth.current()
                val distantTexture = distant?.let { frame ->
                    if (frame.textureId > 0) frame.textureId
                    else (frame.textureObject as? GpuTexture).glTextureIdOrNull() ?: 0
                } ?: 0
                val preparedDepth = sceneDepth.prepare(
                    world.colorTexture, world.depthTexture, world.width, world.height,
                    world.projection, world.reversedDepth, distant, distantTexture,
                )
                val frame = if (preparedDepth == null) world else world.copy(depthTexture = preparedDepth.textureId)
                val current = targets?.takeIf { it.width == frame.width && it.height == frame.height } ?: run {
                    targets?.close()
                    targets = null
                    Targets(frame.width, frame.height).also { targets = it }
                }
                glViewport(0, 0, frame.width, frame.height)
                glDisable(GL_CULL_FACE)
                glDisable(GL_SCISSOR_TEST)
                glEnable(GL_DEPTH_TEST)
                glDepthFunc(if (frame.reversedDepth) GL_GEQUAL else GL_LEQUAL)
                glEnable(GL_BLEND)
                glBlendEquation(GL_FUNC_ADD)
                glColorMask(true, true, true, true)
                bindGlParticleTexture(2, frame.lightmap)
                current.scene.bind(GL_DRAW_FRAMEBUFFER, frame.colorTexture, frame.depthTexture)
                val opaque = scene.filter { it.opaque }
                if (opaque.isNotEmpty()) {
                    glDisable(GL_BLEND)
                    glDepthMask(true)
                    sceneProgram(frame).also {
                        it.applyFrame(frame)
                        it.int("PD_EmissionPass", 0)
                    }
                    val renderer = mesh ?: GlParticleMesh().also { mesh = it }
                    renderer.draw(opaque, sceneVertexFormat)
                    glEnable(GL_BLEND)
                }
                if (drawInstances) {
                    val renderer = instances ?: GlParticleInstances().also { instances = it }
                    val program = program("particle_instances", frame, "particle_instances", "Corner", "FaceNormal", "ModelUV")
                    program.bindBlock("PDInstances", 0)
                    program.bindBlock("PDFrame", 1)
                    program.applyFrame(frame)
                    renderer.render(frame, program)
                }
                glDepthMask(false)
                if (weighted.isNotEmpty()) renderWeighted(frame, current, weighted)
                if (scene.any { !it.opaque || it.emissive }) renderMaterials(frame, current, scene)
            }
        } finally {
            weighted.forEach { it.mesh.close() }
            scene.forEach { it.mesh.close() }
            ParticleInstanceDraws.endFrame()
            instances?.endFrame()
        }
    }

    fun close() {
        programs.values.forEach(GlParticleProgram::close)
        programs.clear()
        targets?.close()
        targets = null
        mesh?.close()
        mesh = null
        instances?.close()
        instances = null
        sceneDepth.close()
        bloom.close()
        ParticleInstanceDraws.close()
    }

    private fun renderWeighted(frame: GlParticleFrame, targets: Targets, batches: List<GlParticleBatch>) {
        val accumulation = targets.accumulation()
        targets.accumulator.bind(GL_DRAW_FRAMEBUFFER, accumulation.id, frame.depthTexture)
        MemoryStack.stackPush().use { stack -> glClearBufferfv(GL_COLOR, 0, stack.callocFloat(4)) }
        glBlendFunc(GL_ONE, GL_ONE)
        program("bounds", frame, "oit_accumulate", "Position", "UV0", "Color", "UV2").applyFrame(frame)
        val renderer = mesh ?: GlParticleMesh().also { mesh = it }
        renderer.draw(batches, DefaultVertexFormat.PARTICLE)

        targets.scene.bind(GL_DRAW_FRAMEBUFFER, frame.colorTexture, frame.depthTexture)
        glDisable(GL_DEPTH_TEST)
        glColorMask(true, true, true, false)
        alphaBlend()
        program("oit_composite", frame, "oit_composite").also {
            it.use()
            it.int("Sampler0", 0)
        }
        bindGlParticleTexture(0, accumulation.id)
        renderer.fullscreen()
        glEnable(GL_DEPTH_TEST)
        glColorMask(true, true, true, true)
    }

    private fun renderMaterials(frame: GlParticleFrame, targets: Targets, batches: List<GlParticleBatch>) {
        val sampleDepth = batches.any { it.refractive || it.depthFade }
        val snapshot = if (sampleDepth) targets.snapshot(frame.depthTexture) else null
        sceneProgram(frame).also {
            it.applyFrame(frame)
            it.int("PD_EmissionPass", 0)
            it.int("SceneColor", 3)
            it.int("SceneDepth", 4)
        }
        bindGlParticleTexture(3, snapshot?.first?.id ?: frame.lightmap)
        bindGlParticleTexture(4, snapshot?.second?.id ?: frame.lightmap)
        val renderer = mesh ?: GlParticleMesh().also { mesh = it }
        val ordered = renderer.prepareOrdered(batches, sceneVertexFormat, frame.view)
        var depthCaptured = false
        var previousStage: Pair<Boolean, Boolean>? = null
        for (range in ordered.sortedWith(compareBy({ batches[it.draw].throughBlocks }, { batches[it.draw].refractive }))) {
            val batch = batches[range.draw]
            val stage = batch.throughBlocks to batch.refractive
            if (stage != previousStage) {
                val copyDepth = sampleDepth && !depthCaptured
                if (batch.refractive || copyDepth) {
                    val (sceneColor, sceneDepth) = requireNotNull(snapshot)
                    targets.scene.bind(GL_READ_FRAMEBUFFER, frame.colorTexture, frame.depthTexture)
                    targets.copy.bind(GL_DRAW_FRAMEBUFFER, sceneColor.id, sceneDepth.id)
                    val mask = (if (batch.refractive) GL_COLOR_BUFFER_BIT else 0) or (if (copyDepth) GL_DEPTH_BUFFER_BIT else 0)
                    glBlitFramebuffer(0, 0, frame.width, frame.height, 0, 0, frame.width, frame.height, mask, GL_NEAREST)
                    targets.scene.bind(GL_DRAW_FRAMEBUFFER, frame.colorTexture, frame.depthTexture)
                    depthCaptured = depthCaptured || copyDepth
                }
                previousStage = stage
            }
            if (batch.throughBlocks) glDisable(GL_DEPTH_TEST) else glEnable(GL_DEPTH_TEST)
            if (batch.additive) additiveBlend() else alphaBlend()
            renderer.drawRange(batch, range)
        }
        if (!work.nekow.particledrawing.config.ParticleDrawingConfig.CLIENT.particleBloom.get()) return
        if (batches.none { it.emissive }) return
        bloom.begin(frame.width, frame.height, frame.depthTexture)
        val solids = batches.indices.filter { batches[it].opaque }.map { SceneParticleOrder.Range(it) }
        for (range in solids + ordered.sortedBy { batches[it.draw].throughBlocks }) {
            val batch = batches[range.draw]
            if (batch.throughBlocks) glDisable(GL_DEPTH_TEST) else glEnable(GL_DEPTH_TEST)
            sceneProgram(frame).int("PD_EmissionPass", if (batch.additive) 2 else 1)
            if (batch.additive) glBlendFunc(GL_ONE, GL_ONE) else alphaBlend()
            renderer.drawRange(batch, range)
        }
        sceneProgram(frame).int("PD_EmissionPass", 0)
        bloom.composite(targets.scene.id)
    }

    private fun sceneProgram(frame: GlParticleFrame) = program("bounds", frame, "scene_particle", "Position", "UV0", "Color", "UV2", "UV1")

    private fun program(vertex: String, frame: GlParticleFrame, fragment: String, vararg attributes: String): GlParticleProgram {
        val buffered = frame.fog is GlParticleFog.Buffer
        return programs.getOrPut(fragment to buffered) {
            GlParticleProgram(fragment, shader(vertex, "vsh", buffered), shader(fragment, "fsh", buffered), attributes.toList())
        }
    }

    private fun shader(name: String, extension: String, buffered: Boolean): String {
        val resources = Minecraft.getInstance().resourceManager
        fun resource(path: String): String = resources.open(Identifier.fromNamespaceAndPath("particledrawing", "shaders/$path"))
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        return buildString {
            appendLine("#version 150")
            if (buffered) appendLine("#define PD_FOG_BUFFER")
            for (line in resource("gl/$name.$extension").lineSequence()) {
                if (line.startsWith("#moj_import <particledrawing:")) {
                    val include = line.substringAfter(':').substringBefore('>')
                    appendLine(resource("include/$include"))
                } else {
                    appendLine(line)
                }
            }
        }
    }

    private fun GlParticleProgram.applyFrame(frame: GlParticleFrame) {
        use()
        matrix("ModelViewMat", frame.view)
        matrix("ProjMat", frame.projection)
        int("Sampler0", 0)
        int("Sampler2", 2)
        when (val fog = frame.fog) {
            is GlParticleFog.Buffer -> {
                bindBlock("Fog", 2)
                glBindBufferRange(GL_UNIFORM_BUFFER, 2, fog.id, fog.offset, fog.length)
            }
            is GlParticleFog.Values -> {
                float("FogStart", fog.start)
                float("FogEnd", fog.end)
                vector("FogColor", fog.color)
                int("FogShape", fog.shape)
            }
            GlParticleFog.None -> vector("FogColor", Vector4f())
        }
    }

    private class Targets(val width: Int, val height: Int) : AutoCloseable {
        val scene = GlParticleFramebuffer()
        val accumulator = GlParticleFramebuffer()
        val copy = GlParticleFramebuffer()
        private var accumulation: GlParticleTexture? = null
        private var color: GlParticleTexture? = null
        private var depth: GlParticleTexture? = null
        private var copiedDepthSource = 0

        fun accumulation() = accumulation ?: GlParticleTexture(width, height, GL_RGBA16F, GL_RGBA, GL_FLOAT)
            .also { accumulation = it }

        fun snapshot(sourceDepth: Int): Pair<GlParticleTexture, GlParticleTexture> {
            val snapshotColor = color ?: GlParticleTexture(width, height, GL_RGBA8, GL_RGBA, GL_UNSIGNED_BYTE).also { color = it }
            if (copiedDepthSource != sourceDepth) {
                val replacement = allocateMatchingGlDepth(sourceDepth, width, height)
                depth?.close()
                depth = replacement
                copiedDepthSource = sourceDepth
            }
            return snapshotColor to checkNotNull(depth)
        }

        override fun close() {
            scene.close()
            accumulator.close()
            copy.close()
            accumulation?.close()
            color?.close()
            depth?.close()
        }
    }
}

internal fun alphaBlend() = glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
internal fun additiveBlend() = glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE, GL_ONE, GL_ONE)
