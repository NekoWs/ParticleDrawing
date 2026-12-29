package work.nekow.particledrawing.core.runtime

import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import net.minecraftforge.event.level.BlockEvent
import work.nekow.particledrawing.ParticleDrawing

@EventBusSubscriber(modid = ParticleDrawing.MODID)
internal object ForgeBlockBreakEvents {
    @SubscribeEvent
    @JvmStatic
    fun onBreak(event: BlockEvent.BreakEvent) {
        if (!event.isCanceled) RuntimeEventHooks.onBlockBreak(event.level, event.pos, event.state)
    }
}
