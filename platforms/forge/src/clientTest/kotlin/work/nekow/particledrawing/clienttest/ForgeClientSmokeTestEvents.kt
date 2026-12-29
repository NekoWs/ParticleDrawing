package work.nekow.particledrawing.clienttest

import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import net.minecraftforge.event.TickEvent
import work.nekow.particledrawing.ParticleDrawing

@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT])
internal object ForgeClientSmokeTestEvents {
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
