package work.nekow.particledrawing.core.network

import net.minecraft.network.Connection
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.protocol.common.ClientCommonPacketListener
import net.minecraft.network.protocol.common.custom.CustomPacketPayload as NativePayload
import net.minecraft.server.level.ServerPlayer
import net.neoforged.neoforge.network.PacketDistributor
import net.neoforged.neoforge.network.connection.ConnectionPhase
import net.neoforged.neoforge.network.connection.ConnectionUtils
import net.neoforged.neoforge.network.event.RegisterPayloadHandlerEvent
import net.neoforged.neoforge.network.handling.ConfigurationPayloadContext
import net.neoforged.neoforge.network.handling.IPayloadContext
import net.neoforged.neoforge.network.handling.PlayPayloadContext
import net.neoforged.neoforge.network.registration.NetworkRegistry
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.core.server.AnimationSyncConfigTask

/** 20.4 has a configuration phase, but its native payloads still implement write/id. */
internal object NeoForgeNetwork {
    private val routes = PlayPayloads.clientRoutes + PlayPayloads.serverRoutes
    private val registry get() = NetworkRegistry.getInstance()

    fun register(event: RegisterPayloadHandlerEvent) {
        val registrar = event.registrar(ParticleDrawing.MODID).versioned(NetworkHandler.PROTOCOL).optional()
        for (route in routes) {
            val reader = FriendlyByteBuf.Reader { buffer -> Packet(route, route.read(buffer)) }
            if (route.configuration) {
                registrar.configuration(route.id, reader) { packet: Packet, context: ConfigurationPayloadContext ->
                    packet.receive(context)
                }
            } else {
                registrar.play(route.id, reader) { packet: Packet, context: PlayPayloadContext ->
                    packet.receive(context)
                }
            }
        }
    }

    fun hasRequiredChannels(connection: Connection) = routes.all { route ->
        val phase = if (route.configuration) ConnectionPhase.CONFIGURATION else ConnectionPhase.PLAY
        registry.isConnected(connection, phase, route.id)
    }

    fun present(listener: ClientCommonPacketListener, payload: CustomPacketPayload) =
        registry.isConnected(listener, FragmentedPayloads.channel(payload).id())

    fun wrap(value: CustomPacketPayload, clientbound: Boolean): NativePayload =
        Packet(PlayPayloads.route(value.type().id(), clientbound), value)

    fun sendToPlayer(player: ServerPlayer, payload: CustomPacketPayload) =
        FragmentedPayloads.send(payload) { PacketDistributor.PLAYER.with(player).send(wrap(it, true)) }

    fun sendToServer(payload: CustomPacketPayload) =
        FragmentedPayloads.send(payload) { PacketDistributor.SERVER.noArg().send(wrap(it, false)) }

    private class Packet(val route: PlayPayloads.Route<*>, val value: CustomPacketPayload) : NativePayload {
        override fun id() = route.id
        override fun write(buffer: FriendlyByteBuf) = route.write(buffer, value)

        fun receive(context: IPayloadContext) {
            require(route.clientbound == context.flow().isClientbound)
            route.receive(value, Context(context, route.clientbound))
        }
    }

    private class Context(val delegate: IPayloadContext, val clientbound: Boolean) : PayloadContext {
        override val connection = ConnectionUtils.getConnection(delegate.channelHandlerContext())
        override val player get() = delegate.player().orElse(null) as? ServerPlayer
        override fun enqueueWork(work: () -> Unit) = delegate.workHandler().execute { if (connection.isConnected) work() }
        override fun reply(payload: CustomPacketPayload) =
            FragmentedPayloads.send(payload) { delegate.replyHandler().send(wrap(it, !clientbound)) }

        override fun finishConfiguration() =
            (delegate as ConfigurationPayloadContext).taskCompletedHandler().onTaskCompleted(AnimationSyncConfigTask.TYPE)
    }
}
