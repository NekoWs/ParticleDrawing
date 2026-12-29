package work.nekow.particledrawing.core.network

import net.minecraft.network.ConnectionProtocol
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.server.level.ServerPlayer
import net.minecraft.network.protocol.configuration.ServerConfigurationPacketListener
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent
import net.neoforged.neoforge.network.handling.IPayloadContext
import net.neoforged.neoforge.network.registration.NetworkRegistry
import net.neoforged.neoforge.network.registration.PayloadRegistrar
import work.nekow.particledrawing.core.server.AnimationSyncConfigTask

internal object NeoForgeNetwork {
    private val channels = mutableListOf<Pair<ConnectionProtocol, CustomPacketPayload.Type<*>>>()

    fun register(event: RegisterPayloadHandlersEvent) {
        // Allow the client to connect to servers that do not advertise ParticleDrawing.
        // The NeoForge negotiator still checks the version of every shared channel.
        NetworkHandler.register(Registry(event.registrar(NetworkHandler.PROTOCOL).optional()))
    }

    fun hasRequiredChannels(listener: ServerConfigurationPacketListener): Boolean =
        listener.connectionType.isNeoForge && channels.all { (protocol, type) ->
            NetworkRegistry.hasChannel(listener.connection, protocol, type.id())
        }

    private class Registry(val registrar: PayloadRegistrar) : PayloadRegistry {
        override fun <T : CustomPacketPayload> playToClient(type: CustomPacketPayload.Type<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) {
            channels += ConnectionProtocol.PLAY to type
            registrar.playToClient(type, codec) { payload, context -> handler(payload, Context(context)) }
        }

        override fun <T : CustomPacketPayload> playToServer(type: CustomPacketPayload.Type<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) {
            channels += ConnectionProtocol.PLAY to type
            registrar.playToServer(type, codec) { payload, context -> handler(payload, Context(context)) }
        }

        override fun <T : CustomPacketPayload> configurationToClient(type: CustomPacketPayload.Type<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) {
            channels += ConnectionProtocol.CONFIGURATION to type
            registrar.configurationToClient(type, codec) { payload, context -> handler(payload, Context(context)) }
        }

        override fun <T : CustomPacketPayload> configurationToServer(type: CustomPacketPayload.Type<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) {
            channels += ConnectionProtocol.CONFIGURATION to type
            registrar.configurationToServer(type, codec) { payload, context -> handler(payload, Context(context)) }
        }
    }

    private class Context(val delegate: IPayloadContext) : PayloadContext {
        override val connection get() = delegate.connection()
        override val player get() = delegate.player() as? ServerPlayer
        override fun enqueueWork(work: () -> Unit) { delegate.enqueueWork { work() } }
        override fun reply(payload: CustomPacketPayload) { delegate.reply(payload) }
        override fun finishConfiguration() { delegate.finishCurrentTask(AnimationSyncConfigTask.TYPE) }
    }
}
