package work.nekow.particledrawing.core.client

import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.RegisterParticleGroupsEvent
import work.nekow.particledrawing.ParticleDrawing

@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT])
object NeoForgeParticleGroups {
    @SubscribeEvent @JvmStatic
    fun register(event: RegisterParticleGroupsEvent) {
        event.register(BATCHED_QUADS) { engine -> BatchedQuadParticleGroup(engine, BATCHED_QUADS) }
    }
}
