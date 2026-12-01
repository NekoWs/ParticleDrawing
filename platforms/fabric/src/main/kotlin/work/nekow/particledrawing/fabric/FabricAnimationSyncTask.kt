package work.nekow.particledrawing.fabric

import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket
import net.minecraft.server.network.ConfigurationTask
import work.nekow.particledrawing.core.network.AnimationSyncBeginPayload
import java.util.function.Consumer

internal class FabricAnimationSyncTask(private val key: ConfigurationTask.Type) : ConfigurationTask {
    override fun type() = key
    override fun start(send: Consumer<Packet<*>>) = send.accept(ClientboundCustomPayloadPacket(AnimationSyncBeginPayload))
}
