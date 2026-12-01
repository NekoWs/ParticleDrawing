package work.nekow.particledrawing.fabric

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderDefines
import net.minecraft.client.renderer.ShaderProgram
import net.minecraft.resources.Identifier
import work.nekow.particledrawing.core.client.LegacyShaderProvider
import work.nekow.particledrawing.core.client.LegacyShaderRegistrar
import work.nekow.particledrawing.core.client.ParticleInstancePass
import work.nekow.particledrawing.core.client.ParticleOitPass
import work.nekow.particledrawing.core.client.SceneParticlePass

internal fun registerLegacyShaderPrograms() {
    val register = LegacyShaderRegistrar { id, format ->
        val program = ShaderProgram(Identifier.fromNamespaceAndPath(id.namespace, "core/${id.path}"), format, ShaderDefines.EMPTY)
        LegacyShaderProvider { Minecraft.getInstance().shaderManager.getProgram(program) }
    }
    ParticleInstancePass.registerShaders(register)
    ParticleOitPass.registerShaders(register)
    SceneParticlePass.registerShaders(register)
}
