package work.nekow.particledrawing.fabric

import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback
import work.nekow.particledrawing.core.client.LegacyShader
import work.nekow.particledrawing.core.client.LegacyShaderProvider
import work.nekow.particledrawing.core.client.LegacyShaderRegistrar
import work.nekow.particledrawing.core.client.ParticleInstancePass
import work.nekow.particledrawing.core.client.ParticleOitPass
import work.nekow.particledrawing.core.client.SceneParticlePass
import work.nekow.particledrawing.core.client.useParticleBlend

internal fun registerLegacyShaderPrograms() {
    CoreShaderRegistrationCallback.EVENT.register { context ->
        val register = LegacyShaderRegistrar { id, format ->
            var active: LegacyShader? = null
            context.register(id, format) { active = it.useParticleBlend() }
            LegacyShaderProvider { active }
        }
        ParticleInstancePass.registerShaders(register)
        ParticleOitPass.registerShaders(register)
        SceneParticlePass.registerShaders(register)
    }
}
