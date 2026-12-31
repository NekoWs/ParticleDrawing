package work.nekow.particledrawing.core.network

import net.minecraft.network.FriendlyByteBuf
import work.nekow.particledrawing.api.ExitChannels
import work.nekow.particledrawing.core.easing.EasingType
import java.util.UUID
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/**
 * 服务端 → 客户端：观察尺寸缓动，或以 [shrinkAndDim] 同时收束尺寸与对外光强。
 *
 * 大组按 [MAX_BATCH] 分段；同一 [exitId] + [version] 的段会合并，只有 [last] 到达后
 * 客户端才开始判定完成。[append] 为迟到成员续接原观察，其他新版观察替换旧观察。
 */
data class ParticleExitWatchPayload(
    val exitId: UUID,
    val version: Int,
    val durationTicks: Int,
    val particleIds: List<UUID>,
    val last: Boolean,
    val shrinkAndDim: EasingType? = null,
    val append: Boolean = false,
) : CustomPacketPayload {

    init {
        requireLocalized(particleIds.size <= MAX_BATCH) { translation("error.packet.exit_limit", particleIds.size, MAX_BATCH) }
        requireLocalized(durationTicks >= 0) { translation("error.packet.exit_duration") }
        requireLocalized(shrinkAndDim == null || durationTicks > 0) {
            translation("error.parameter.positive", translation("field.exit_time"))
        }
    }

    companion object {
        const val MAX_BATCH = 512

        @JvmField
        val TYPE = payloadType<ParticleExitWatchPayload>("particle_exit_watch")

        @JvmField
        val STREAM_CODEC: StreamCodec<FriendlyByteBuf, ParticleExitWatchPayload> =
            object : StreamCodec<FriendlyByteBuf, ParticleExitWatchPayload> {
                override fun decode(buf: FriendlyByteBuf): ParticleExitWatchPayload {
                    val exitId = StreamCodecs.UUID_CODEC.decode(buf)
                    val version = ByteBufCodecs.VAR_INT.decode(buf)
                    val duration = ByteBufCodecs.VAR_INT.decode(buf)
                    val count = ByteBufCodecs.VAR_INT.decode(buf)
                    requireLocalized(count in 0..MAX_BATCH) { translation("error.packet.exit_limit", count, MAX_BATCH) }
                    val ids = ArrayList<UUID>(count)
                    repeat(count) { ids.add(StreamCodecs.UUID_CODEC.decode(buf)) }
                    val last = buf.readBoolean()
                    val easing = if (buf.readBoolean()) readEasingCompact(buf) else null
                    return ParticleExitWatchPayload(exitId, version, duration, ids, last, easing, buf.readBoolean())
                }

                override fun encode(buf: FriendlyByteBuf, p: ParticleExitWatchPayload) {
                    requireLocalized(p.particleIds.size <= MAX_BATCH) {
                        translation("error.packet.exit_limit", p.particleIds.size, MAX_BATCH)
                    }
                    StreamCodecs.UUID_CODEC.encode(buf, p.exitId)
                    ByteBufCodecs.VAR_INT.encode(buf, p.version)
                    ByteBufCodecs.VAR_INT.encode(buf, p.durationTicks)
                    ByteBufCodecs.VAR_INT.encode(buf, p.particleIds.size)
                    for (id in p.particleIds) StreamCodecs.UUID_CODEC.encode(buf, id)
                    buf.writeBoolean(p.last)
                    buf.writeBoolean(p.shrinkAndDim != null)
                    p.shrinkAndDim?.let { writeEasingCompact(buf, it) }
                    buf.writeBoolean(p.append)
                }
            }
    }

    override fun type(): PayloadType<out CustomPacketPayload> = TYPE
}

/** 只收束尺寸或光强。双通道和普通 resize 沿用 particle_exit_watch 的编码。 */
internal data class ParticleExitChannelsPayload(
    val watch: ParticleExitWatchPayload,
    val channels: ExitChannels,
) : CustomPacketPayload {
    init {
        requireLocalized(watch.shrinkAndDim != null && channels != ExitChannels.SIZE_AND_LIGHT) {
            translation("error.exit.channel")
        }
    }

    override fun type(): PayloadType<out CustomPacketPayload> = TYPE

    companion object {
        val TYPE = payloadType<ParticleExitChannelsPayload>("particle_exit_channels")
        val CODEC = object : StreamCodec<FriendlyByteBuf, ParticleExitChannelsPayload> {
            override fun encode(buf: FriendlyByteBuf, p: ParticleExitChannelsPayload) {
                buf.writeByte(p.channels.ordinal)
                ParticleExitWatchPayload.STREAM_CODEC.encode(buf, p.watch)
            }

            override fun decode(buf: FriendlyByteBuf): ParticleExitChannelsPayload {
                val channel = buf.readUnsignedByte().toInt()
                requireLocalized(channel in 1..2) { translation("error.exit.channel") }
                return ParticleExitChannelsPayload(ParticleExitWatchPayload.STREAM_CODEC.decode(buf), ExitChannels.entries[channel])
            }
        }
    }
}
