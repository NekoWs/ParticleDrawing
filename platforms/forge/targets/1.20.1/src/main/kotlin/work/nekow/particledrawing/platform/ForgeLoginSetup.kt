package work.nekow.particledrawing.platform

import net.minecraft.network.ConnectionProtocol
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent
import org.apache.logging.log4j.LogManager
import work.nekow.particledrawing.ParticleDrawing

/** 1.20.1 快速直连会跳过服务器列表。先在主线程初始化原版协议表，避免首次建连时才加载。 */
@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
internal object ForgeLoginSetup {
    @SubscribeEvent @JvmStatic
    fun setup(event: FMLClientSetupEvent) {
        event.enqueueWork {
            LogManager.getLogger("ParticleDrawing").debug("Client protocol ready: {}", ConnectionProtocol.LOGIN)
        }
    }
}
