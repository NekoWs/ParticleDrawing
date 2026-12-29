package work.nekow.particledrawing.core.client

import net.minecraft.server.packs.resources.ResourceManagerReloadListener
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent
import work.nekow.particledrawing.ParticleDrawing

/**
 * F3+T 或切换资源包后，现存 PD 粒子重新读取所引用的粒子贴图。
 *
 * 1.20 的注册事件是 `RegisterClientReloadListenersEvent`，监听器不带名字参数。
 */
@Suppress("DEPRECATION", "unused")
@EventBusSubscriber(modid = ParticleDrawing.MODID, value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
object ParticleTextureReloadListener {
    @SubscribeEvent
    @JvmStatic
    fun register(event: RegisterClientReloadListenersEvent) {
        event.registerReloadListener(
            ResourceManagerReloadListener {
                TextureCache.clearParticleResources()
                ParticleModelRenderer.clear()
                ClientCommandSuggestions.invalidate()
            },
        )
    }
}
