package work.nekow.particledrawing.core.client

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderDefines
import net.minecraft.client.renderer.ShaderProgram
import net.minecraft.resources.Identifier

internal fun registerParticleShaderPrograms(registerProgram: (ShaderProgram) -> Unit = {}) {
    val register = LegacyShaderRegistrar { id, format ->
        val location = Identifier.fromNamespaceAndPath(id.namespace, "core/${id.path}")
        val program = ShaderProgram(location, format, ShaderDefines.EMPTY)
        registerProgram(program)
        LegacyShaderProvider { Minecraft.getInstance().shaderManager.getProgram(program) }
    }
    ParticleInstancePass.registerShaders(register)
    ParticleOitPass.registerShaders(register)
    SceneParticlePass.registerShaders(register)
}
