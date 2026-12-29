package work.nekow.particledrawing.core.network

import net.minecraft.network.Connection
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.server.level.ServerPlayer

/** SimpleChannel uses the registered class to select a direction. Keep the two tables disjoint. */
internal sealed class PlayMessage(private val payload: CustomPacketPayload, private val clientbound: Boolean) {
    class ToClient(value: CustomPacketPayload) : PlayMessage(value, true)
    class ToServer(value: CustomPacketPayload) : PlayMessage(value, false)

    fun write(buffer: FriendlyByteBuf) {
        val route = PlayPayloads.route(payload.type().id(), clientbound)
        buffer.writeVarInt(route.index)
        route.write(buffer, payload)
    }

    fun handle(connection: Connection, sender: ServerPlayer?, execute: (Runnable) -> Unit) {
        require(clientbound == (sender == null))
        PlayPayloads.route(payload.type().id(), clientbound).receive(payload,
            PlayPayloads.Context(connection, sender, execute) { reply ->
                if (sender == null) toServer(reply) else toPlayer(sender, reply)
            })
    }

    companion object {
        // The protocol fixes the order in NetworkHandler. Initialize the codecs before the first send.
        private val toClient = PlayPayloads.clientRoutes.toList()
        private val toServer = PlayPayloads.serverRoutes.toList()

        fun readClient(buffer: FriendlyByteBuf) = ToClient(toClient[buffer.readVarInt()].read(buffer))
        fun readServer(buffer: FriendlyByteBuf) = ToServer(toServer[buffer.readVarInt()].read(buffer))

        fun toPlayer(player: ServerPlayer, payload: CustomPacketPayload) =
            FragmentedPayloads.send(payload) { PlayChannel.send(player, ToClient(it)) }

        fun toServer(payload: CustomPacketPayload) =
            FragmentedPayloads.send(payload) { PlayChannel.send(ToServer(it)) }
    }
}
