package work.nekow.particledrawing.core.client

import net.minecraft.client.renderer.ShaderInstance
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.RegisterShadersEvent
import work.nekow.particledrawing.ParticleDrawing

@Suppress("DEPRECATION")
@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT], bus = LegacyEventBus.MOD)
object NeoForgeLegacyShaders {
    @SubscribeEvent @JvmStatic
    fun register(event: RegisterShadersEvent) {
        val register = LegacyShaderRegistrar { id, format ->
            var active: LegacyShader? = null
            event.registerShader(ShaderInstance(event.resourceProvider, id, format)) { active = it.useParticleBlend() }
            LegacyShaderProvider { active }
        }
        ParticleInstancePass.registerShaders(register)
        ParticleOitPass.registerShaders(register)
        SceneParticlePass.registerShaders(register)
    }
}
