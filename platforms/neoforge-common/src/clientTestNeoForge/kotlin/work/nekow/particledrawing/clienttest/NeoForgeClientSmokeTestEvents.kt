package work.nekow.particledrawing.clienttest

import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.neoforge.client.event.RenderFrameEvent
import work.nekow.particledrawing.ParticleDrawing

@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT])
internal object NeoForgeClientSmokeTestEvents {
    private val benchmark = System.getProperty("pd.clientSelfTest") == "benchmark"

    @JvmStatic
    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun onTick(event: ClientTickEvent.Post) {
        if (benchmark) ClientSmokeTestRunner.tick(LocalDrawingBenchmark::tick)
        else ClientSmokeTestRunner.tick()
    }

    @JvmStatic
    @SubscribeEvent
    fun onFrame(event: RenderFrameEvent.Post) {
        if (benchmark) LocalDrawingBenchmark.onFrame()
    }
}
