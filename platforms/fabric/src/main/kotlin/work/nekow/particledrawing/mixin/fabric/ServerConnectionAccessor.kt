package work.nekow.particledrawing.mixin.fabric

import net.minecraft.server.network.ServerCommonPacketListenerImpl
import net.minecraft.network.Connection
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor

@Mixin(ServerCommonPacketListenerImpl::class)
interface ServerConnectionAccessor {
    @Accessor("connection")
    fun pdrawGetConnection(): Connection
}
