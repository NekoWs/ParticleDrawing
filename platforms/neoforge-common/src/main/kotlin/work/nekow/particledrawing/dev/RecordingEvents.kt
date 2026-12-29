package work.nekow.particledrawing.dev

import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.RenderFrameEvent

@EventBusSubscriber(modid = "particledrawing", value = [Dist.CLIENT])
internal object RecordingEvents {
    @SubscribeEvent @JvmStatic
    fun beforeFrame(event: RenderFrameEvent.Pre) = RecordingCapture.beforeFrame()

    @SubscribeEvent @JvmStatic
    fun onFrame(event: RenderFrameEvent.Post) = RecordingCapture.onFrame()
}
