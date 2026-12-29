package work.nekow.particledrawing.core.network

// 1.20.5 起原版提供这组类型，旧协议使用同一份载荷实现和 FriendlyByteBuf 字段布局。
typealias CustomPacketPayload = net.minecraft.network.protocol.common.custom.CustomPacketPayload
typealias PayloadType<T> = net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<T>
typealias StreamCodec<B, T> = net.minecraft.network.codec.StreamCodec<B, T>
internal typealias ByteBufCodecs = net.minecraft.network.codec.ByteBufCodecs
