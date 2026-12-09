package work.nekow.particledrawing.fabric

import io.netty.buffer.Unpooled
import net.minecraft.network.Connection
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.core.network.AnimationProgramAppendPayload
import work.nekow.particledrawing.core.network.AnimationProgramPayload
import work.nekow.particledrawing.core.network.AnimationSyncRequestPayload
import work.nekow.particledrawing.core.network.EffectDataPayload
import work.nekow.particledrawing.core.network.PayloadContext
import work.nekow.particledrawing.core.network.ParticleRecipePayload
import work.nekow.particledrawing.core.network.ParticleRecipeStatePayload
import work.nekow.particledrawing.core.network.PlayAnimationDataPayload
import work.nekow.particledrawing.core.network.PlayAnimationPayload
import work.nekow.particledrawing.core.network.StreamCodecs
import java.io.ByteArrayOutputStream
import java.util.WeakHashMap

/**
 * 配置请求、动画和大型配方可能超过原版自定义包大小。Fabric 各版本共用一套分片，
 * 完整报文仍由各载荷原有的编解码器读写。
 */
internal object FabricLargePayloads {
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
        type: CustomPacketPayload.Type<T>,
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

    fun channel(payload: CustomPacketPayload): CustomPacketPayload.Type<*> =
        if (payload.type().id() in encoders) Fragment.TYPE else payload.type()

    fun send(payload: CustomPacketPayload, sendPacket: (CustomPacketPayload) -> Unit) {
        val id = payload.type().id()
        val encode = encoders[id]
        if (encode == null) {
            sendPacket(payload)
            return
        }
        val buffer = FriendlyByteBuf(Unpooled.buffer(CHUNK_SIZE, MAX_SIZE))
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
                val current = if (fragment.offset == 0) {
                    require(partial == null) { "Overlapping fragmented payload" }
                    Pending(fragment.id, fragment.total).also { pending[connection] = it }
                } else {
                    requireNotNull(partial)
                }
                require(current.id == fragment.id && current.total == fragment.total && current.bytes.size() == fragment.offset)
                current.bytes.write(fragment.data)
                if (current.bytes.size() == current.total) {
                    pending.remove(connection)
                    val buffer = FriendlyByteBuf(Unpooled.wrappedBuffer(current.bytes.toByteArray()))
                    try {
                        decode(buffer, context)
                    } finally {
                        buffer.release()
                    }
                }
            } catch (error: Exception) {
                pending.remove(connection)
                connection.disconnect(Component.literal("Invalid ParticleDrawing animation data"))
            }
        }
    }

    private class Pending(val id: Identifier, val total: Int) {
        val bytes = ByteArrayOutputStream(minOf(CHUNK_SIZE, total))
    }

    internal data class Fragment(val id: Identifier, val offset: Int, val total: Int, val data: ByteArray) : CustomPacketPayload {
        override fun type() = TYPE

        companion object {
            val TYPE = CustomPacketPayload.Type<Fragment>(Identifier.fromNamespaceAndPath(ParticleDrawing.MODID, "fragment"))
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
