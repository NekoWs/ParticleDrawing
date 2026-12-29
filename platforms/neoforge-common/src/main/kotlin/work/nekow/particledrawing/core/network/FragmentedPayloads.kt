package work.nekow.particledrawing.core.network

import io.netty.buffer.Unpooled
import net.minecraft.network.Connection
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import work.nekow.particledrawing.platform.minecraftId
import work.nekow.particledrawing.ParticleDrawing
import java.io.ByteArrayOutputStream
import java.util.WeakHashMap

/**
 * 配置请求、动画和大型配方可能超过原版自定义包大小。旧版和 Fabric 共用一套分片，
 * 完整报文仍由各载荷原有的编解码器读写。
 */
internal object FragmentedPayloads {
    private const val CHUNK_SIZE = 24 * 1024
    private const val MAX_SIZE = 64 * 1024 * 1024 + 4096

    private val serverbound = setOf(AnimationSyncRequestPayload.TYPE.id())
    private val clientbound = setOf(
        EffectDataPayload.TYPE.id(), PlayAnimationPayload.TYPE.id(), PlayAnimationDataPayload.TYPE.id(),
        AnimationProgramPayload.TYPE.id(), AnimationProgramAppendPayload.TYPE.id(), ParticleRecipePayload.TYPE.id(),
        ParticleRecipeStatePayload.TYPE.id(),
    )
    private val encoders = HashMap<Identifier, (FriendlyByteBuf, CustomPacketPayload) -> Unit>()
    private val serverDecoders = HashMap<Identifier, (FriendlyByteBuf, PayloadContext) -> Unit>()
    private val clientDecoders = HashMap<Identifier, (FriendlyByteBuf, PayloadContext) -> Unit>()
    private val serverPending = WeakHashMap<Connection, Pending>()
    private val clientPending = WeakHashMap<Connection, Pending>()

    fun <T : CustomPacketPayload> register(
        type: PayloadType<T>,
        codec: StreamCodec<in FriendlyByteBuf, T>,
        toClient: Boolean,
        handler: (T, PayloadContext) -> Unit,
    ): Boolean {
        val id = type.id()
        if (id !in (if (toClient) clientbound else serverbound)) return false
        encoders[id] = { buffer, payload ->
            @Suppress("UNCHECKED_CAST")
            codec.encode(buffer, payload as T)
        }
        val decoders = if (toClient) clientDecoders else serverDecoders
        decoders[id] = { buffer, context ->
            val payload = codec.decode(buffer)
            require(!buffer.isReadable) { "Trailing data in $id" }
            handler(payload, context)
        }
        return true
    }

    fun channel(payload: CustomPacketPayload): PayloadType<*> =
        if (payload.type().id() in encoders) Fragment.TYPE else payload.type()

    fun send(payload: CustomPacketPayload, sendPacket: (CustomPacketPayload) -> Unit) {
        val id = payload.type().id()
        val encode = encoders[id]
        if (encode == null) {
            sendPacket(payload)
            return
        }
        // 小组、追加指令和逐 tick 的配方帧通常只需几百字节。大组按成员数预留，
        // 其他报文按需增长，最终分片尺寸和总量上限不变。
        val initial = when (payload) {
            is AnimationProgramPayload -> 512 + 16 * payload.particleIds.size.coerceAtMost(CHUNK_SIZE / 16)
            is ParticleRecipeStatePayload -> {
                val frame = payload.content as? ParticleRecipeStatePayload.Content.Frame
                512 + 80 * (frame?.rows?.size ?: 0).coerceAtMost(CHUNK_SIZE / 80)
            }
            is AnimationProgramAppendPayload, is AnimationSyncRequestPayload -> 512
            else -> CHUNK_SIZE
        }
        val buffer = FriendlyByteBuf(Unpooled.buffer(minOf(initial, CHUNK_SIZE), MAX_SIZE))
        try {
            encode(buffer, payload)
            val total = buffer.readableBytes()
            var offset = 0
            do {
                val data = ByteArray(minOf(CHUNK_SIZE, total - offset))
                buffer.readBytes(data)
                sendPacket(Fragment(id, offset, total, data))
                offset += data.size
            } while (offset < total)
        } finally {
            buffer.release()
        }
    }

    fun receive(fragment: Fragment, context: PayloadContext, toClient: Boolean) {
        context.enqueueWork {
            val pending = if (toClient) clientPending else serverPending
            val connection = context.connection
            val decoders = if (toClient) clientDecoders else serverDecoders
            try {
                val decode = requireNotNull(decoders[fragment.id]) { "Unexpected fragmented payload" }
                val partial = pending[connection]
                val buffer = if (fragment.offset == 0 && fragment.total == fragment.data.size) {
                    require(partial == null) { "Overlapping fragmented payload" }
                    FriendlyByteBuf(Unpooled.wrappedBuffer(fragment.data))
                } else {
                    val current = if (fragment.offset == 0) {
                        require(partial == null) { "Overlapping fragmented payload" }
                        Pending(fragment.id, fragment.total).also { pending[connection] = it }
                    } else {
                        requireNotNull(partial)
                    }
                    require(current.id == fragment.id && current.total == fragment.total && current.size() == fragment.offset)
                    current.write(fragment.data)
                    if (current.size() != current.total) return@enqueueWork
                    pending.remove(connection)
                    current.buffer()
                }
                try {
                    decode(buffer, context)
                } finally {
                    buffer.release()
                }
            } catch (error: Exception) {
                pending.remove(connection)
                connection.disconnect(Component.literal("Invalid ParticleDrawing animation data"))
            }
        }
    }

    // 只随实际收到的数据增长，最后一片到齐后直接读取有效区间。
    private class Pending(val id: Identifier, val total: Int) : ByteArrayOutputStream(minOf(CHUNK_SIZE, total)) {
        fun buffer() = FriendlyByteBuf(Unpooled.wrappedBuffer(buf, 0, count))
    }

    internal data class Fragment(val id: Identifier, val offset: Int, val total: Int, val data: ByteArray) : CustomPacketPayload {
        override fun type() = TYPE

        companion object {
            val TYPE = PayloadType<Fragment>(minecraftId(ParticleDrawing.MODID, "fragment"))
            val CODEC = object : StreamCodec<FriendlyByteBuf, Fragment> {
                override fun encode(buffer: FriendlyByteBuf, value: Fragment) {
                    StreamCodecs.writeIdentifier(buffer, value.id)
                    buffer.writeVarInt(value.offset)
                    buffer.writeVarInt(value.total)
                    buffer.writeByteArray(value.data)
                }

                override fun decode(buffer: FriendlyByteBuf): Fragment {
                    val id = StreamCodecs.readIdentifier(buffer)
                    val offset = buffer.readVarInt()
                    val total = buffer.readVarInt()
                    val data = StreamCodecs.readByteArray(buffer, CHUNK_SIZE)
                    require(total in 0..MAX_SIZE && offset in 0..total && data.size == minOf(CHUNK_SIZE, total - offset))
                    require(total == 0 || data.isNotEmpty())
                    return Fragment(id, offset, total, data)
                }
            }
        }
    }
}
