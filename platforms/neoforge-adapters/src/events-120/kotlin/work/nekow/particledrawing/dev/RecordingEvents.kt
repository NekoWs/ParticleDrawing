package work.nekow.particledrawing.dev

import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.event.TickEvent

@EventBusSubscriber(modid = "particledrawing", value = [Dist.CLIENT])
internal object RecordingEvents {
    @SubscribeEvent @JvmStatic
    fun render(event: TickEvent.RenderTickEvent) {
        if (event.phase == TickEvent.Phase.START) RecordingCapture.beforeFrame() else RecordingCapture.onFrame()
    }
}
