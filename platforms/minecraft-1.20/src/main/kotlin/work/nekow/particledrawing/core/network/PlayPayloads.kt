package work.nekow.particledrawing.core.network

import net.minecraft.network.Connection
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerPlayer

/**
 * 没有原版配置任务的连接在握手成功后走游戏通道。目录只做磁盘缓存，
 * 正在播放的动画仍由 PlayAnimationPayload 自带数据，不必等待目录同步。
 */
internal object PlayPayloads : PayloadRegistry {
    class Route<T : CustomPacketPayload>(
        val index: Int, val type: PayloadType<T>, val clientbound: Boolean, val configuration: Boolean,
        private val codec: StreamCodec<in FriendlyByteBuf, T>,
        private val handler: (T, PayloadContext) -> Unit,
    ) {
        val id get() = type.id()

        @Suppress("UNCHECKED_CAST")
        fun write(buffer: FriendlyByteBuf, value: CustomPacketPayload) {
            require(value.type() == type)
            codec.encode(buffer, value as T)
        }

        fun read(buffer: FriendlyByteBuf): T {
            val value = codec.decode(buffer)
            require(!buffer.isReadable) { "Trailing data in $id" }
            return value
        }

        @Suppress("UNCHECKED_CAST")
        fun receive(value: CustomPacketPayload, context: PayloadContext) = handler(value as T, context)
    }

    private val toClient = linkedMapOf<Identifier, Route<*>>()
    private val toServer = linkedMapOf<Identifier, Route<*>>()
    val clientRoutes get() = toClient.values
    val serverRoutes get() = toServer.values

    init {
        NetworkHandler.register(this)
        for (client in listOf(true, false)) {
            register(FragmentedPayloads.Fragment.TYPE, FragmentedPayloads.Fragment.CODEC, client, configuration = !client) { value, ctx ->
                FragmentedPayloads.receive(value, ctx, toClient = client)
            }
        }
    }

    fun route(id: Identifier, clientbound: Boolean): Route<*> =
        requireNotNull((if (clientbound) toClient else toServer)[id]) { "Unexpected PD channel $id" }

    private fun <T : CustomPacketPayload> register(
        type: PayloadType<T>, codec: StreamCodec<in FriendlyByteBuf, T>, clientbound: Boolean,
        configuration: Boolean, handler: (T, PayloadContext) -> Unit,
    ) {
        if (FragmentedPayloads.register(type, codec, clientbound, handler)) return
        val routes = if (clientbound) toClient else toServer
        check(routes.put(type.id(), Route(routes.size, type, clientbound, configuration, codec, handler)) == null)
    }

    override fun <T : CustomPacketPayload> playToClient(type: PayloadType<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) =
        register(type, codec, true, false, handler)
    override fun <T : CustomPacketPayload> playToServer(type: PayloadType<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) =
        register(type, codec, false, false, handler)
    override fun <T : CustomPacketPayload> configurationToClient(type: PayloadType<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) =
        register(type, codec, true, true, handler)
    override fun <T : CustomPacketPayload> configurationToServer(type: PayloadType<T>, codec: StreamCodec<in FriendlyByteBuf, T>, handler: (T, PayloadContext) -> Unit) =
        register(type, codec, false, true, handler)

    class Context(
        override val connection: Connection,
        override val player: ServerPlayer?,
        private val execute: (Runnable) -> Unit,
        private val send: (CustomPacketPayload) -> Unit,
    ) : PayloadContext {
        override fun enqueueWork(work: () -> Unit) = execute(Runnable { if (connection.isConnected) work() })
        override fun reply(payload: CustomPacketPayload) = send(payload)
        override fun finishConfiguration() = Unit
    }
}
