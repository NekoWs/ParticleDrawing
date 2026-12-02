package work.nekow.particledrawing.core.client

import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.RegisterShadersEvent
import work.nekow.particledrawing.ParticleDrawing

@Suppress("DEPRECATION")
@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
object NeoForgeLegacyShaders {
    @SubscribeEvent @JvmStatic
    fun register(event: RegisterShadersEvent) {
        registerParticleShaderPrograms(event::registerShader)
    }
}
