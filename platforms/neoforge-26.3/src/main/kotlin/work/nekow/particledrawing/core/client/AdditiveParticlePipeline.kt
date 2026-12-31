package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.renderpearl.api.pipeline.BlendFunction
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.DepthStencilState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import com.mojang.renderpearl.api.pipeline.CompareOp
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.oit.OitPipelineSet
import net.minecraft.client.renderer.rendertype.RenderSetup
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.resources.Identifier

// 加法混合粒子管线：编辑器效果层 blend=additive（容器 flags bit7）走这条管线。
// 其余配方沿用原版粒子管线，只把 ColorTargetState 的混合函数换成加法。
//
// 混合函数必须是 BlendFunction.LIGHTNING = (SRC_ALPHA, ONE)：core/particle.fsh 输出直通 alpha
// （texture * vertexColor，无预乘），而 ADDITIVE = (ONE, ONE) 是预乘 alpha 的加法，会让 alpha=0.3
// 的粒子以满亮度相加。LIGHTNING 与编辑器预览的加法混合逐像素一致，不要改回 ADDITIVE。
val ADDITIVE_PARTICLE: RenderPipeline = RenderPipeline.builder()
    .withBindGroupLayout(BindGroupLayouts.GLOBALS)
    .withBindGroupLayout(BindGroupLayouts.PROJECTION)
    .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
    .withBindGroupLayout(BindGroupLayouts.FOG)
    .withVertexShader("core/particle")
    .withFragmentShader("core/particle")
    .withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER2)
    .withVertexBinding(0, DefaultVertexFormat.PARTICLE)
    .withPrimitiveTopology(PrimitiveTopology.QUADS)
    .withDepthStencilState(DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
    .withColorTargetState(ColorTargetState(BlendFunction.LIGHTNING))
    .withCull(false)
    .withLocation(Identifier.fromNamespaceAndPath("particledrawing", "additive_particle"))
    .build()

// OIT 的深度范围、透射率和颜色累积三阶段都需要管线；加色不遮挡后方，只贡献按 alpha 加权的颜色。
val ADDITIVE_OIT_PARTICLE: OitPipelineSet = createAdditiveOitPipeline(
    RenderPipeline.builder()
        .withVertexShader("core/particle")
        .withFragmentShader("core/particle")
        .withShaderDefine("OIT_ADDITIVE")
        .withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER2)
        .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
        .withBindGroupLayout(BindGroupLayouts.FOG)
        .withVertexBinding(0, DefaultVertexFormat.PARTICLE)
        .withPrimitiveTopology(PrimitiveTopology.QUADS)
        .withCull(false),
)

fun particleLayer(texture: Identifier, translucent: Boolean, additive: Boolean): net.minecraft.client.particle.SingleQuadParticle.Layer {
    val pipeline = if (additive) ADDITIVE_PARTICLE else if (translucent) net.minecraft.client.renderer.RenderPipelines.TRANSLUCENT_PARTICLE else net.minecraft.client.renderer.RenderPipelines.OPAQUE_PARTICLE
    val oit = if (additive) ADDITIVE_OIT_PARTICLE else if (translucent) net.minecraft.client.renderer.RenderPipelines.OIT_PARTICLE else null
    return net.minecraft.client.particle.SingleQuadParticle.Layer(translucent || additive, texture, pipeline, oit)
}

// 加色叠加仍测试地形深度。光束不写深度，避免透明切片遮住灯下的受光面。
private fun spotlightPipeline(name: String, slopeBias: Float) =
    RenderPipeline.builder(RenderPipelines.LIGHTNING_SNIPPET)
        .withLocation(Identifier.fromNamespaceAndPath("particledrawing", name))
        .withDepthStencilState(DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false, slopeBias, 0f))
        .withColorTargetState(ColorTargetState(BlendFunction.LIGHTNING))
        .build()

private val spotlightAir by lazy { spotlightPipeline("spotlight", 0f) }

internal val spotlightScenePipelines by lazy {
    // Iris 的地形深度带有 TAA 亚像素抖动。反向 Z 下只把贴面光斑拉近一个像素的深度斜率，
    // 覆盖两轴各半个像素的偏移。空气切片保留原始深度，避免穿过前景。
    SpotlightPipelines(spotlightAir, spotlightPipeline("spotlight_surface", 1f))
}

internal val spotlightRenderType by lazy {
    RenderType.create("particledrawing_spotlight", RenderSetup.builder(spotlightAir)
        .setOitPipelines(RenderPipelines.OIT_LIGHTNING).createRenderSetup())
}
