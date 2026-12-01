package work.nekow.particledrawing.core.client

import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.ShaderInstance

internal typealias LegacyShader = ShaderInstance

internal fun setLegacyShader(shader: LegacyShader?) = RenderSystem.setShader { shader }
internal fun setLegacyParticleShader() = RenderSystem.setShader(GameRenderer::getParticleShader)
internal fun legacyTextureTarget(width: Int, height: Int, depth: Boolean) = TextureTarget(width, height, depth, Minecraft.ON_OSX)
internal fun LegacyShader.bindLegacySampler(name: String, texture: Int) = setSampler(name, texture)
internal fun LegacyShader.legacyId(): Int = id
