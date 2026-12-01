package work.nekow.particledrawing.mixin.fabric

import net.minecraft.server.network.ConfigurationTask
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Invoker

@Mixin(ServerConfigurationPacketListenerImpl::class)
interface ConfigurationListenerAccessor {
    @Invoker("finishCurrentTask")
    fun pdrawFinishCurrentTask(type: ConfigurationTask.Type)
}
