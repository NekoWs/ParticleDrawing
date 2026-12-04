package work.nekow.particledrawing.core.network

import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation

/**
 * 批量粒子生成：一次包下发整批 [entries]。
 *
 * 每条记录与 [ParticleSpawnPayload] 布局一致，客户端与逐颗生成走同一条路径。
 *
 * @param entries 生成记录；服务端按可见性逐玩家裁剪，单包条数不超过 [MAX_BATCH]
 */
@Suppress("unused")
data class ParticleSpawnBatchPayload(
    val entries: List<ParticleSpawnPayload>,
) : CustomPacketPayload {

    init {
        requireLocalized(entries.size <= MAX_BATCH) { translation("error.packet.spawn_limit", entries.size, MAX_BATCH) }
    }

    /** 大曲线按字节预算提前分包，普通粒子仍用满 256 条。 */
    internal class Sender(private val send: (ParticleSpawnBatchPayload) -> Unit) {
        private var entries = ArrayList<ParticleSpawnPayload>()
        private var bytes = 0

        fun add(particle: ParticleSpawnPayload) {
            val size = estimatedBytes(particle)
            if (entries.size == MAX_BATCH || bytes + size > MAX_BATCH_BYTES) flush()
            entries.add(particle)
            bytes += size
        }

        fun flush() {
            if (entries.isEmpty()) return
            val payload = ParticleSpawnBatchPayload(entries)
            entries = ArrayList()
            bytes = 0
            send(payload)
        }

        private fun estimatedBytes(particle: ParticleSpawnPayload): Int {
            // 固定字段与长度前缀预留 384 字节。单个关键帧含两个 float 和最长 33 字节的自定义缓动。
            val visual = particle.visual
            val texture = visual?.texture?.length ?: 0
            val model = visual?.model?.let { it.namespace.length + it.path.length + 1 } ?: 0
            val curveBytes = particle.lifeCurve?.curves?.sumOf { 6 + it.keys.size * 41 } ?: 0
            return 384 + 3 * (texture + model) + curveBytes
        }
    }

    companion object {
        /** 单包条数上限，服务端超限时拆包发送。 */
        const val MAX_BATCH = 256
        internal const val MAX_BATCH_BYTES = 512 * 1024

        @JvmField
        val TYPE = CustomPacketPayload.Type<ParticleSpawnBatchPayload>(
            Identifier.fromNamespaceAndPath("particledrawing", "particle_spawn_batch")
        )

        @JvmField
        val STREAM_CODEC: StreamCodec<FriendlyByteBuf, ParticleSpawnBatchPayload> =
            object : StreamCodec<FriendlyByteBuf, ParticleSpawnBatchPayload> {
                override fun decode(buf: FriendlyByteBuf): ParticleSpawnBatchPayload {
                    val count = buf.readVarInt()
                    requireLocalized(count in 0..MAX_BATCH) { translation("error.packet.spawn_count", count) }
                    val entries = ArrayList<ParticleSpawnPayload>(count)
                    for (i in 0 until count) entries.add(ParticleSpawnPayload.readFrom(buf))
                    return ParticleSpawnBatchPayload(entries)
                }

                override fun encode(buf: FriendlyByteBuf, p: ParticleSpawnBatchPayload) {
                    buf.writeVarInt(p.entries.size)
                    for (entry in p.entries) entry.writeTo(buf)
                }
            }
    }

    override fun type(): CustomPacketPayload.Type<out CustomPacketPayload> = TYPE
}
