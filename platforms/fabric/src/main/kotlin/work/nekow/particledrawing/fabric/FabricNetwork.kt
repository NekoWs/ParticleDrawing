package work.nekow.particledrawing.fabric

import work.nekow.particledrawing.core.network.FragmentedPayloads
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.minecraft.network.Connection
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import work.nekow.particledrawing.platform.minecraftId
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.network.ConfigurationTask
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.core.network.NetworkHandler
import work.nekow.particledrawing.core.network.PayloadContext
import work.nekow.particledrawing.core.network.PayloadRegistry
import work.nekow.particledrawing.mixin.fabric.ClientConnectionAccessor
import work.nekow.particledrawing.mixin.fabric.ConfigurationListenerAccessor
import work.nekow.particledrawing.mixin.fabric.ServerConnectionAccessor
import work.nekow.particledrawing.platform.InstallationMode

internal object FabricNetwork : PayloadRegistry {
    private val clientReceivers = mutableListOf<() -> Unit>()
    private val taskType = ConfigurationTask.Type("particledrawing:animation_sync")

    fun register() {
        NetworkHandler.register(this)
        FabricMinecraftHooks.clientboundPlay.register(FragmentedPayloads.Fragment.TYPE, FragmentedPayloads.Fragment.CODEC)
        FabricMinecraftHooks.serverboundConfiguration.register(FragmentedPayloads.Fragment.TYPE, FragmentedPayloads.Fragment.CODEC)
        ServerConfigurationNetworking.registerGlobalReceiver(FragmentedPayloads.Fragment.TYPE) { fragment, context ->
            FragmentedPayloads.receive(fragment, serverConfigurationContext(context), toClient = false)
        }
        FabricMinecraftHooks.clientboundConfiguration.register(ProtocolPayload.TYPE, StreamCodec.unit(ProtocolPayload))
        ServerConfigurationConnectionEvents.CONFIGURE.register { listener, _ ->
            if (ServerConfigurationNetworking.canSend(listener, ProtocolPayload.TYPE)) {
                if (InstallationMode.isStandalone()) FabricMinecraftHooks.addAnimationTask(listener, taskType)
            } else {
                listener.disconnect(Component.literal("ParticleDrawing requires a matching Fabric build (protocol ${NetworkHandler.PROTOCOL})."))
            }
        }
    }

    fun registerClient() {
        ClientConfigurationNetworking.registerGlobalReceiver(ProtocolPayload.TYPE) { _, _ -> }
        ClientPlayNetworking.registerGlobalReceiver(FragmentedPayloads.Fragment.TYPE) { fragment, context ->
            val connection = (context.player().connection as ClientConnectionAccessor).pdrawGetConnection()
            FragmentedPayloads.receive(fragment, Context({ context.client().execute(it) }, connection), toClient = true)
        }
        clientReceivers.forEach { it() }
        clientReceivers.clear()
    }

    override fun <T : CustomPacketPayload> playToClient(type: CustomPacketPayload.Type<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) {
        if (FragmentedPayloads.register(type, codec, toClient = true, handler)) return
        FabricMinecraftHooks.clientboundPlay.register(type, codec)
        clientReceivers += {
            ClientPlayNetworking.registerGlobalReceiver(type) { payload, context ->
                handler(payload, Context({ context.client().execute(it) }))
            }
        }
    }

    override fun <T : CustomPacketPayload> playToServer(type: CustomPacketPayload.Type<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) {
        FabricMinecraftHooks.serverboundPlay.register(type, codec)
        ServerPlayNetworking.registerGlobalReceiver(type) { payload, context ->
            handler(payload, Context({ context.server().execute(it) }, player = context.player()))
        }
    }

    override fun <T : CustomPacketPayload> configurationToClient(type: CustomPacketPayload.Type<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) {
        FabricMinecraftHooks.clientboundConfiguration.register(type, codec)
        clientReceivers += {
            ClientConfigurationNetworking.registerGlobalReceiver(type) { payload, context ->
                val connection = FabricMinecraftHooks.clientConnection(context)
                handler(payload, Context({ context.client().execute(it) }, connection, send = { FragmentedPayloads.send(it, context.responseSender()::sendPacket) }))
            }
        }
    }

    override fun <T : CustomPacketPayload> configurationToServer(type: CustomPacketPayload.Type<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) {
        if (FragmentedPayloads.register(type, codec, toClient = false, handler)) return
        FabricMinecraftHooks.serverboundConfiguration.register(type, codec)
        ServerConfigurationNetworking.registerGlobalReceiver(type) { payload, context ->
            handler(payload, serverConfigurationContext(context))
        }
    }

    private fun serverConfigurationContext(context: ServerConfigurationNetworking.Context): PayloadContext {
        val listener = FabricMinecraftHooks.serverListener(context)
        val connection = (listener as ServerConnectionAccessor).pdrawGetConnection()
        return Context(
            { context.server().execute(it) }, connection,
            send = context.responseSender()::sendPacket,
            finish = { (listener as ConfigurationListenerAccessor).pdrawFinishCurrentTask(taskType) },
        )
    }

    private class Context(
        private val execute: (Runnable) -> Unit,
        private val configConnection: Connection? = null,
        override val player: ServerPlayer? = null,
        private val send: ((CustomPacketPayload) -> Unit)? = null,
        private val finish: (() -> Unit)? = null,
    ) : PayloadContext {
        override val connection get() = checkNotNull(configConnection)
        override fun enqueueWork(work: () -> Unit) = execute(Runnable(work))
        override fun reply(payload: CustomPacketPayload) = checkNotNull(send)(payload)
        override fun finishConfiguration() = checkNotNull(finish)()
    }

    private object ProtocolPayload : CustomPacketPayload {
        val TYPE = CustomPacketPayload.Type<ProtocolPayload>(
            minecraftId(ParticleDrawing.MODID, "protocol_${NetworkHandler.PROTOCOL}"),
        )
        override fun type() = TYPE
    }
}
