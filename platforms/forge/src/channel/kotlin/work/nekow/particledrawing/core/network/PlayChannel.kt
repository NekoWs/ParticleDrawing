package work.nekow.particledrawing.core.network

import net.minecraft.network.Connection
import net.minecraft.server.level.ServerPlayer
import net.minecraftforge.event.network.CustomPayloadEvent
import net.minecraftforge.network.Channel.VersionTest
import net.minecraftforge.network.ChannelBuilder
import net.minecraftforge.network.NetworkDirection
import net.minecraftforge.network.PacketDistributor
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.platform.minecraftId

internal fun playChannelBuilder(): ChannelBuilder {
    val protocol = NetworkHandler.PROTOCOL.toInt()
    // Forge 48–50 按发送方选择校验器。optionalServer() 实际放行的是缺少通道的客户端。
    // 只允许远端服务端缺少 PD。远端客户端仍须提供完全匹配的协议。
    return ChannelBuilder.named(minecraftId(ParticleDrawing.MODID, "play"))
        .networkProtocolVersion(protocol)
        .serverAcceptedVersions(VersionTest.ACCEPT_VANILLA.or(VersionTest.ACCEPT_MISSING).or(VersionTest.exact(protocol)))
}

internal object PlayChannel {
    private val channel = playChannelBuilder().simpleChannel()

    fun register() {
        channel.messageBuilder(PlayMessage.ToClient::class.java, 0, NetworkDirection.PLAY_TO_CLIENT)
            .encoder(PlayMessage::write).decoder(PlayMessage::readClient)
            .consumerNetworkThread(::receive).add()
        channel.messageBuilder(PlayMessage.ToServer::class.java, 1, NetworkDirection.PLAY_TO_SERVER)
            .encoder(PlayMessage::write).decoder(PlayMessage::readServer)
            .consumerNetworkThread(::receive).add()
    }

    private fun receive(packet: PlayMessage, context: CustomPayloadEvent.Context) {
        packet.handle(context.connection, context.sender) { context.enqueueWork(it) }
        context.setPacketHandled(true)
    }

    fun present(connection: Connection) = channel.isRemotePresent(connection)
    fun send(player: ServerPlayer, message: PlayMessage.ToClient) = channel.send(message, PacketDistributor.PLAYER.with(player))
    fun send(message: PlayMessage.ToServer) = channel.send(message, PacketDistributor.SERVER.noArg())
}
