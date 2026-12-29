package work.nekow.particledrawing.core.network

import net.minecraft.network.FriendlyByteBuf
import net.minecraft.resources.Identifier

/** 1.20–1.20.4 的载荷只在平台内部使用，由加载器写入按通道传输的缓冲区。 */
interface CustomPacketPayload {
    fun type(): PayloadType<out CustomPacketPayload>
}

class PayloadType<T : CustomPacketPayload>(private val name: Identifier) {
    fun id(): Identifier = name
}

interface StreamCodec<B, T> {
    fun encode(buf: B, p: T)
    fun decode(buf: B): T

    companion object {
        fun <B, T> unit(singleton: T) = object : StreamCodec<B, T> {
            override fun encode(buf: B, p: T) { require(p === singleton) }
            override fun decode(buf: B) = singleton
        }
    }
}

internal object ByteBufCodecs {
    val VAR_INT = object : StreamCodec<FriendlyByteBuf, Int> {
        override fun encode(buf: FriendlyByteBuf, p: Int) { buf.writeVarInt(p) }
        override fun decode(buf: FriendlyByteBuf) = buf.readVarInt()
    }
}
