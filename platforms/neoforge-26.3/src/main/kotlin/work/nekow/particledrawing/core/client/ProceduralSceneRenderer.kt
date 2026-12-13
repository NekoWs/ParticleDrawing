package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import com.mojang.renderpearl.api.pipeline.BlendFunction
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.CompareOp
import com.mojang.renderpearl.api.pipeline.DepthStencilState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.client.renderer.StagedVertexBuffer
import net.minecraft.client.renderer.state.level.LevelRenderState
import net.minecraft.resources.Identifier
import net.minecraft.util.context.ContextKey
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.ExtractLevelRenderStateEvent
import net.neoforged.neoforge.client.event.PrepareRenderBuffersEvent
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent
import net.neoforged.neoforge.client.event.RenderFrameEvent
import net.neoforged.neoforge.client.event.RenderLevelStageEvent
import net.neoforged.neoforge.event.GameShuttingDownEvent
import org.joml.Vector3f
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.api.procedural.ClientProceduralScenes
import work.nekow.particledrawing.api.procedural.ProceduralCamera
import work.nekow.particledrawing.api.procedural.ProceduralLayer
import work.nekow.particledrawing.api.procedural.ProceduralPass
import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.perf.ParticlePerf
import java.util.Locale

@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT])
internal object ProceduralSceneRenderer {
    private val layersKey = ContextKey<List<ProceduralLayer>>(
        Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "procedural_layers"),
    )
    private val topology = PrimitiveTopology.TRIANGLES
    private val format = DefaultVertexFormat.POSITION_COLOR
    private val pipelines = buildMap {
        for (pass in ProceduralPass.entries) {
            for (depthWrite in listOf(false, true)) {
                if (depthWrite && pass == ProceduralPass.ADDITIVE) continue
                for (cull in listOf(false, true)) {
                    val key = PipelineKey(pass, depthWrite, cull)
                    put(key, makePipeline(key))
                }
            }
        }
    }

    private data class PipelineKey(val pass: ProceduralPass, val depthWrite: Boolean, val cull: Boolean)
    private data class Draw(val pipeline: SceneRenderPipeline, val data: StagedVertexBuffer.Draw)
    private data class Prepared(
        val state: LevelRenderState,
        val transforms: GpuBufferSlice,
        val draws: List<Draw>,
    )

    private var staged: StagedVertexBuffer? = null
    private var prepared: Prepared? = null

    @JvmStatic
    @SubscribeEvent
    fun register(event: RegisterRenderPipelinesEvent) {
        pipelines.values.forEach(event::registerProceduralPipeline)
        ClientProceduralScenes.enableBackend(orderedAlpha = true)
    }

    @JvmStatic
    @SubscribeEvent
    fun extract(event: ExtractLevelRenderStateEvent) {
        val state = event.renderState
        val camera = state.cameraRenderState
        if (!camera.initialized) {
            state.setRenderData(layersKey, null)
            return
        }
        val right = camera.orientation.transform(Vector3f(1f, 0f, 0f))
        val up = camera.orientation.transform(Vector3f(0f, 1f, 0f))
        val snapshot = ProceduralCamera(
            Vec3(camera.pos.x, camera.pos.y, camera.pos.z),
            Vec3(right.x.toDouble(), right.y.toDouble(), right.z.toDouble()),
            Vec3(up.x.toDouble(), up.y.toDouble(), up.z.toDouble()),
        )
        val layers = ClientProceduralScenes.extract(event.level, snapshot, state.worldPartialTicks)
        state.setRenderData(layersKey, layers.takeIf { it.isNotEmpty() })
    }

    @JvmStatic
    @SubscribeEvent
    fun prepare(event: PrepareRenderBuffersEvent) {
        prepared = null
        val state = event.levelRenderState
        val layers = state.getRenderData(layersKey) ?: return
        val buffer = staged ?: StagedVertexBuffer({ "Procedural scene vertices" }, 16384).also { staged = it }
        buffer.endDraw()
        val draws = ArrayList<Draw>()
        for (layer in layers) {
            if (layer.vertexCount == 0) continue
            val style = layer.style
            val pipeline = pipelines.getValue(PipelineKey(style.pass, style.depthWrite, !style.doubleSided))
            // Only merge adjacent layers so translucent layers keep their extracted order.
            val draw = draws.lastOrNull()?.takeIf { it.pipeline === pipeline }
                ?: Draw(pipeline, buffer.appendDraw(format, topology)).also { draws.add(it) }
            val writer = buffer.getVertexBuilder(draw.data)
            for (i in 0 until layer.vertexCount) writer.addVertex(layer.x(i), layer.y(i), layer.z(i)).setColor(layer.color(i))
        }
        if (draws.isEmpty()) return
        buffer.upload()
        val transforms = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy())
        prepared = Prepared(state, transforms, draws)
    }

    @JvmStatic
    @SubscribeEvent
    fun draw(event: RenderLevelStageEvent.AfterOpaqueFeatures) {
        // This stage has terrain and feature depth in both vanilla transparency modes.
        // Submit these ordered layers before vanilla starts its own translucent passes.
        val batch = prepared?.takeIf { it.state === event.levelRenderState } ?: return
        val buffer = checkNotNull(staged)
        val pass = event.renderPass
        pass.setUniform("DynamicTransforms", batch.transforms)
        for (draw in batch.draws) {
            val info = buffer.getExecuteInfo(draw.data) ?: continue
            pass.useScenePipeline(draw.pipeline)
            pass.setVertexBuffer(0, info.vertexBuffer().slice())
            pass.setIndexBuffer(info.indexBuffer(), info.indexType())
            ParticlePerf.draw()
            pass.drawIndexed(info.indexCount(), 1, info.firstIndex(), info.baseVertex(), 0)
        }
    }

    @JvmStatic
    @SubscribeEvent
    fun endFrame(event: RenderFrameEvent.Post) {
        prepared = null
        staged?.endFrame()
    }

    @JvmStatic
    @SubscribeEvent
    fun close(event: GameShuttingDownEvent) {
        prepared = null
        staged?.close()
        staged = null
    }

    private fun makePipeline(key: PipelineKey): SceneRenderPipeline {
        val color = when (key.pass) {
            ProceduralPass.OPAQUE -> ColorTargetState.DEFAULT
            ProceduralPass.ALPHA -> ColorTargetState(BlendFunction.TRANSLUCENT)
            ProceduralPass.ADDITIVE -> ColorTargetState(BlendFunction.LIGHTNING)
        }
        val name = key.pass.name.lowercase(Locale.ROOT) +
            (if (key.depthWrite) "_write_depth" else "") + (if (key.cull) "_cull" else "")
        return SceneRenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "pipeline/procedural_$name"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS)
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withVertexShader("core/position_color")
            .withFragmentShader("core/position_color")
            .withVertexBinding(0, format)
            .withPrimitiveTopology(topology)
            .withDepthStencilState(DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, key.depthWrite))
            .withColorTargetState(color)
            .withCull(key.cull)
            .build()
    }
}
