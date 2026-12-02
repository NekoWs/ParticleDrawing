package work.nekow.particledrawing

import net.neoforged.bus.api.IEventBus
import net.neoforged.fml.ModContainer
import net.neoforged.fml.common.Mod
import net.neoforged.fml.config.ModConfig
import net.neoforged.neoforge.network.event.RegisterConfigurationTasksEvent
import work.nekow.particledrawing.config.ConfigPlatform
import work.nekow.particledrawing.core.network.NeoForgeNetwork
import work.nekow.particledrawing.core.server.AnimationSyncConfigTask

/**
 * ParticleDrawing 模组入口，在构造时注册服务端与客户端配置。
 */
@Mod(ParticleDrawing.MODID)
@Suppress("unused")
class ParticleDrawing(bus: IEventBus, container: ModContainer) {
    companion object {
        const val MODID = "particledrawing"
    }

    init {
        work.nekow.particledrawing.platform.VersionPlatform.registerServerConfig(container)
        container.registerConfig(ModConfig.Type.CLIENT, ConfigPlatform.clientSpec)

        bus.addListener(NeoForgeNetwork::register)
        // 动画文件同步任务，配置阶段由服务端向客户端下发动画与贴图
        bus.addListener(::onRegisterConfigurationTasks)
    }

    private fun onRegisterConfigurationTasks(event: RegisterConfigurationTasksEvent) {
        event.register(AnimationSyncConfigTask())
    }
}
