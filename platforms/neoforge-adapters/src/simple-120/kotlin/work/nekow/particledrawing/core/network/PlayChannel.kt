package work.nekow.particledrawing.core.network

import net.minecraft.network.Connection
import net.minecraft.server.level.ServerPlayer
import net.neoforged.neoforge.network.PlayNetworkDirection
import net.neoforged.neoforge.network.NetworkRegistry
import net.neoforged.neoforge.network.PacketDistributor
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.platform.minecraftId
import java.util.Optional

internal object PlayChannel {
    private val channel = NetworkRegistry.newSimpleChannel(
        minecraftId(ParticleDrawing.MODID, "play"), { NetworkHandler.PROTOCOL },
        NetworkRegistry.acceptMissingOr(NetworkHandler.PROTOCOL), NetworkHandler.PROTOCOL::equals,
    )

    fun register() {
        channel.registerMessage(0, PlayMessage.ToClient::class.java, PlayMessage::write, PlayMessage::readClient,
            ::receive, Optional.of(PlayNetworkDirection.PLAY_TO_CLIENT))
        channel.registerMessage(1, PlayMessage.ToServer::class.java, PlayMessage::write, PlayMessage::readServer,
            ::receive, Optional.of(PlayNetworkDirection.PLAY_TO_SERVER))
    }

    private fun receive(packet: PlayMessage, context: net.neoforged.neoforge.network.NetworkEvent.Context) {
        packet.handle(context.networkManager, context.sender) { context.enqueueWork(it) }
        context.setPacketHandled(true)
    }

    fun present(connection: Connection) = channel.isRemotePresent(connection)
    fun send(player: ServerPlayer, message: PlayMessage.ToClient) = channel.send(PacketDistributor.PLAYER.with { player }, message)
    fun send(message: PlayMessage.ToServer) = channel.sendToServer(message)
}
