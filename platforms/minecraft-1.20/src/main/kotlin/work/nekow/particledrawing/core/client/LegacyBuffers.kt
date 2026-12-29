package work.nekow.particledrawing.core.client

import com.google.common.collect.ImmutableMap
import com.mojang.blaze3d.platform.Window
import com.mojang.blaze3d.shaders.BlendMode
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.Tesselator
import com.mojang.blaze3d.vertex.VertexFormat
import org.joml.Matrix4f
import work.nekow.particledrawing.platform.LoaderPlatform

// 第三方顶点实现沿用 VertexConsumer，避免跳过渲染模组添加的属性。
internal val packedParticleQuads by lazy {
    listOf("sodium", "embeddium", "rubidium", "iris", "oculus", "immediatelyfast", "vulkanmod", "canvas", "optifine")
        .none(LoaderPlatform::isModLoaded)
}

// 同一个 BufferBuilder 持有本帧所有批次的分段，上传后逐段释放。
internal typealias LegacyStorage = BufferBuilder
internal typealias LegacyMeshData = BufferBuilder.RenderedBuffer

internal fun LegacyStorage.beginBatch(mode: VertexFormat.Mode, format: VertexFormat) = apply { begin(mode, format) }
internal fun BufferBuilder.finishBatch() = endOrDiscardIfEmpty()
internal fun BufferBuilder.fullscreenVertex(x: Float, y: Float, z: Float) {
    vertex(x.toDouble(), y.toDouble(), z.toDouble()).endVertex()
}
internal fun LegacyMeshData.releaseBatch() = release()
internal fun LegacyStorage.releaseStorage() = clear()

internal fun sceneFormat() = VertexFormat(ImmutableMap.of(
    "Position", DefaultVertexFormat.ELEMENT_POSITION,
    "UV0", DefaultVertexFormat.ELEMENT_UV0,
    "Color", DefaultVertexFormat.ELEMENT_COLOR,
    "UV2", DefaultVertexFormat.ELEMENT_UV2,
    "UV1", DefaultVertexFormat.ELEMENT_UV1,
))

internal fun instanceFormat() = VertexFormat(ImmutableMap.of(
    "Corner", DefaultVertexFormat.ELEMENT_POSITION,
    "FaceNormal", DefaultVertexFormat.ELEMENT_NORMAL,
    "ModelUV", DefaultVertexFormat.ELEMENT_UV0,
))

// 旧版只在 VertexBuffer.drawWithShader 中设置原版统一变量。直接提交的实例和场景批次也要同步。
internal fun LegacyShader.setDefaultUniforms(mode: VertexFormat.Mode, view: Matrix4f, projection: Matrix4f, window: Window) {
    setSampler("Sampler0", RenderSystem.getShaderTexture(0))
    setSampler("Sampler2", RenderSystem.getShaderTexture(2))
    MODEL_VIEW_MATRIX?.set(view)
    PROJECTION_MATRIX?.set(projection)
    COLOR_MODULATOR?.set(RenderSystem.getShaderColor())
    FOG_START?.set(RenderSystem.getShaderFogStart())
    FOG_END?.set(RenderSystem.getShaderFogEnd())
    FOG_COLOR?.set(RenderSystem.getShaderFogColor())
    FOG_SHAPE?.set(RenderSystem.getShaderFogShape().index)
    SCREEN_SIZE?.set(window.width.toFloat(), window.height.toFloat())
}

internal interface ParticleShaderBlend {
    fun pdSwapBlend(next: BlendMode): BlendMode
}

// 1.20 在 ShaderInstance.apply() 内按 JSON 再次设置混合，缺省值甚至会禁用混合。
// PD 的累积、合成、场景和实例批次自行设置混合参数，资源重载时只处理 PD 注册的程序。
private object BatchBlend : BlendMode() {
    override fun apply() = Unit
}

internal fun LegacyShader.useParticleBlend(): LegacyShader = apply {
    (this as ParticleShaderBlend).pdSwapBlend(BatchBlend)
}

// 普通加色粒子借用原版着色器。仅在本次提交内保留 SRC_ALPHA / ONE。
internal fun endAdditiveBatch(tesselator: Tesselator) {
    val shader = RenderSystem.getShader() as? ParticleShaderBlend ?: return tesselator.end()
    val original = shader.pdSwapBlend(BatchBlend)
    try {
        tesselator.end()
    } finally {
        shader.pdSwapBlend(original)
    }
}
