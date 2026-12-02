package work.nekow.particledrawing.core.runtime

import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.event.level.BlockEvent
import work.nekow.particledrawing.ParticleDrawing

@EventBusSubscriber(modid = ParticleDrawing.MODID)
internal object NeoForgeBlockBreakEvents {
    @SubscribeEvent
    @JvmStatic
    fun onBreak(event: BlockEvent.BreakEvent) {
        if (!event.isCanceled) RuntimeEventHooks.onBlockBreak(event.level, event.pos, event.state)
    }
}
