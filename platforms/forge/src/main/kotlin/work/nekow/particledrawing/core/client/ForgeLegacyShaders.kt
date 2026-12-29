package work.nekow.particledrawing.core.client

import net.minecraft.client.renderer.ShaderInstance
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import net.minecraftforge.client.event.RegisterShadersEvent
import work.nekow.particledrawing.ParticleDrawing

@Suppress("DEPRECATION")
@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
object ForgeLegacyShaders {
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
