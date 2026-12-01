package work.nekow.particledrawing.core.client

import net.minecraft.client.renderer.ShaderInstance
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.RegisterShadersEvent
import work.nekow.particledrawing.ParticleDrawing

@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT])
object NeoForgeLegacyShaders {
    @SubscribeEvent @JvmStatic
    fun register(event: RegisterShadersEvent) {
        val register = LegacyShaderRegistrar { id, format, callback ->
            event.registerShader(ShaderInstance(event.resourceProvider, id, format), callback)
        }
        ParticleInstancePass.registerShaders(register)
        ParticleOitPass.registerShaders(register)
        SceneParticlePass.registerShaders(register)
    }
}
