package work.nekow.particledrawing.clienttest

import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.Mod.EventBusSubscriber
import net.neoforged.neoforge.event.TickEvent
import work.nekow.particledrawing.ParticleDrawing

@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT])
internal object NeoForgeClientSmokeTestEvents {
    private val benchmark = System.getProperty("pd.clientSelfTest") == "benchmark"

    @JvmStatic
    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun onTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        if (benchmark) ClientSmokeTestRunner.tick(LocalDrawingBenchmark::tick)
        else ClientSmokeTestRunner.tick()
    }

    @JvmStatic
    @SubscribeEvent
    fun onFrame(event: TickEvent.RenderTickEvent) {
        if (benchmark && event.phase == TickEvent.Phase.END) LocalDrawingBenchmark.onFrame()
    }
}
