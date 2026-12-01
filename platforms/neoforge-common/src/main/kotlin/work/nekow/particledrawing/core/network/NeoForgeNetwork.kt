package work.nekow.particledrawing.core.network

import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.server.level.ServerPlayer
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent
import net.neoforged.neoforge.network.handling.IPayloadContext
import net.neoforged.neoforge.network.registration.PayloadRegistrar
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.core.server.AnimationSyncConfigTask

@EventBusSubscriber(modid = ParticleDrawing.MODID)
@Suppress("unused")
internal object NeoForgeNetwork {
    @SubscribeEvent @JvmStatic
    fun register(event: RegisterPayloadHandlersEvent) {
        NetworkHandler.register(Registry(event.registrar(NetworkHandler.PROTOCOL)))
    }

    private class Registry(val registrar: PayloadRegistrar) : PayloadRegistry {
        override fun <T : CustomPacketPayload> playToClient(type: CustomPacketPayload.Type<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) {
            registrar.playToClient(type, codec) { payload, context -> handler(payload, Context(context)) }
        }

        override fun <T : CustomPacketPayload> playToServer(type: CustomPacketPayload.Type<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) {
            registrar.playToServer(type, codec) { payload, context -> handler(payload, Context(context)) }
        }

        override fun <T : CustomPacketPayload> configurationToClient(type: CustomPacketPayload.Type<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) {
            registrar.configurationToClient(type, codec) { payload, context -> handler(payload, Context(context)) }
        }

        override fun <T : CustomPacketPayload> configurationToServer(type: CustomPacketPayload.Type<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) {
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
