package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.renderer.CompiledShaderProgram

internal typealias LegacyShader = CompiledShaderProgram

internal fun setLegacyShader(shader: LegacyShader?) {
    if (shader == null) RenderSystem.clearShader() else RenderSystem.setShader(shader)
}
internal fun legacyTextureTarget(width: Int, height: Int, depth: Boolean) = TextureTarget(width, height, depth)
internal fun LegacyShader.bindLegacySampler(name: String, texture: Int) = bindSampler(name, texture)
internal fun LegacyShader.legacyId(): Int = programId
