package work.nekow.particledrawing.core.network

import net.minecraft.network.FriendlyByteBuf
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3
import java.util.UUID

/** 仅服务端到客户端。来源 ID 限于收件人的已投递集合，控制包只引用首次绑定的 ID。 */
internal sealed class ParticleRegionPayload : CustomPacketPayload {
    class Once(val targets: List<UUID>, val space: RegionSpace, val predicate: String?, val kick: RegionKick) :
        ParticleRegionPayload()

    class Attach(
        val id: UUID, val targets: List<UUID>, val space: RegionSpace, val predicate: String?,
        val field: RegionField, val pose: RegionPose, val paused: Boolean, val age: Int = 0,
    ) : ParticleRegionPayload()

    class Move(val id: UUID, val pose: RegionPose, val paused: Boolean) : ParticleRegionPayload()
    class Update(val id: UUID, val field: RegionField) : ParticleRegionPayload()
    class Close(val id: UUID) : ParticleRegionPayload()
    class Detach(val source: UUID) : ParticleRegionPayload()

    override fun type() = TYPE

    companion object {
        const val MAX_TARGETS = 1024
        val TYPE = payloadType<ParticleRegionPayload>("recipe_region")
        val CODEC: StreamCodec<FriendlyByteBuf, ParticleRegionPayload> = RegionCodec
    }
}

private object RegionCodec : StreamCodec<FriendlyByteBuf, ParticleRegionPayload> {
    private fun valid(condition: Boolean) =
        requireLocalized(condition) { translation("error.region.packet") }

    private fun FriendlyByteBuf.tag(limit: Int) = readUnsignedByte().toInt().also { valid(it < limit) }
    private fun <T> FriendlyByteBuf.choice(entries: List<T>) = entries[tag(entries.size)]
    private fun FriendlyByteBuf.flag() = tag(2) != 0

    private fun FriendlyByteBuf.ids(list: List<UUID>) {
        valid(list.size in 1..ParticleRegionPayload.MAX_TARGETS)
        writeVarInt(list.size)
        for (id in list) writeUUID(id)
    }

    private fun FriendlyByteBuf.ids(): List<UUID> {
        val n = readVarInt()
        valid(n in 1..ParticleRegionPayload.MAX_TARGETS && readableBytes() >= n * 16)
        return List(n) { readUUID() }.distinct()
    }

    private fun FriendlyByteBuf.filter(text: String?) {
        writeBoolean(text != null)
        if (text != null) {
            valid(text.isNotBlank() && text.length <= ParticleRecipe.MAX_EXPRESSION)
            writeUtf(text, ParticleRecipe.MAX_EXPRESSION)
        }
    }

    private fun FriendlyByteBuf.filter() =
        if (flag()) readUtf(ParticleRecipe.MAX_EXPRESSION).also { valid(it.isNotBlank()) } else null

    private fun FriendlyByteBuf.vector(v: Vec3) {
        writeDouble(v.x); writeDouble(v.y); writeDouble(v.z)
    }
    private fun FriendlyByteBuf.vector() = Vec3(readDouble(), readDouble(), readDouble())

    private fun FriendlyByteBuf.pose(p: RegionPose) {
        vector(p.origin); vector(p.scale)
        writeDouble(p.yaw); writeDouble(p.pitch); writeDouble(p.roll)
    }
    private fun FriendlyByteBuf.pose() = RegionPose(vector(), vector(), readDouble(), readDouble(), readDouble())

    private fun FriendlyByteBuf.shape(region: ParticleRegion) {
        when (region) {
            is ParticleRegion.Sphere -> { writeByte(0); vector(region.center); writeDouble(region.radius) }
            is ParticleRegion.Ellipsoid -> { writeByte(1); vector(region.center); vector(region.radii) }
            is ParticleRegion.Cylinder -> { writeByte(2); vector(region.start); vector(region.end); writeDouble(region.radius) }
            is ParticleRegion.Capsule -> { writeByte(3); vector(region.start); vector(region.end); writeDouble(region.radius) }
            is ParticleRegion.Box -> { writeByte(4); vector(region.min); vector(region.max) }
        }
    }

    private fun FriendlyByteBuf.shape() = when (tag(5)) {
        0 -> ParticleRegion.Sphere(vector(), readDouble())
        1 -> ParticleRegion.Ellipsoid(vector(), vector())
        2 -> ParticleRegion.Cylinder(vector(), vector(), readDouble())
        3 -> ParticleRegion.Capsule(vector(), vector(), readDouble())
        else -> ParticleRegion.Box(vector(), vector())
    }

    private fun FriendlyByteBuf.weight(p: RegionWeight) {
        writeByte(p.kind.ordinal)
        if (p.kind != RegionWeight.Kind.FLAT) writeDouble(p.inner)
        writeDouble(p.jitter); writeInt(p.seed)
    }

    private fun FriendlyByteBuf.weight() = when (choice(RegionWeight.Kind.entries)) {
        RegionWeight.Kind.FLAT -> RegionWeight.FLAT
        RegionWeight.Kind.SMOOTH -> RegionWeight.smooth(readDouble())
        RegionWeight.Kind.QUADRATIC -> RegionWeight.quadratic(readDouble())
    }.randomize(readDouble(), readInt())

    private fun FriendlyByteBuf.motion(v: RegionVector) {
        writeByte(v.terms.size)
        for (term in v.terms) {
            writeByte(term.kind.ordinal)
            when (term.kind) {
                RegionVector.Kind.FIXED -> vector(term.vector)
                RegionVector.Kind.AXIS -> { writeDouble(term.amount); writeDouble(term.jitter); writeInt(term.seed) }
                RegionVector.Kind.OFFSET -> { writeDouble(term.amount); writeDouble(term.end) }
                else -> writeDouble(term.amount)
            }
        }
    }

    private fun FriendlyByteBuf.motion(): RegionVector {
        val n = tag(RegionVector.MAX_TERMS + 1)
        valid(n > 0)
        return RegionVector(List(n) {
            when (val kind = choice(RegionVector.Kind.entries)) {
                RegionVector.Kind.FIXED -> RegionVector.Term(kind, 1.0, vector = vector())
                RegionVector.Kind.AXIS -> RegionVector.Term(kind, readDouble(), jitter = readDouble(), seed = readInt())
                RegionVector.Kind.OFFSET -> RegionVector.Term(kind, readDouble(), readDouble())
                else -> RegionVector.Term(kind, readDouble())
            }
        })
    }

    private fun FriendlyByteBuf.field(p: RegionField) {
        shape(p.region)
        when (val a = p.action) {
            is RegionAction.Acceleration -> { writeByte(0); motion(a.vector); weight(a.weight) }
            is RegionAction.Advect -> { writeByte(1); motion(a.vector); writeDouble(a.transfer); weight(a.weight) }
            is RegionAction.KeepOutside -> { writeByte(2); writeDouble(a.gap); writeBoolean(a.includeVisualExtent) }
        }
        writeBoolean(p.history != null)
        p.history?.let { h ->
            writeByte(h.ticks); writeDouble(h.minSpeed); writeDouble(h.fullSpeed)
            writeByte(h.fade.ordinal); writeByte(h.combine.ordinal); writeDouble(h.limit); writeDouble(h.maxSpeed)
        }
        writeVarInt(p.durationTicks)
        writeDouble(p.breakDistance); writeByte(p.fade.ordinal)
    }

    private fun FriendlyByteBuf.field(): RegionField {
        val area = shape()
        val action = when (tag(3)) {
            0 -> RegionAction.Acceleration(motion(), weight())
            1 -> RegionAction.Advect(motion(), readDouble(), weight())
            else -> RegionAction.KeepOutside(readDouble(), flag())
        }
        val path = if (flag()) RegionHistory(tag(RegionHistory.MAX_TICKS + 1), readDouble(), readDouble(),
            choice(RegionFade.entries), choice(RegionCombine.entries), readDouble(), readDouble()) else null
        return RegionField(area, action, path, readVarInt(), readDouble(), choice(RegionFade.entries))
    }

    override fun encode(buf: FriendlyByteBuf, p: ParticleRegionPayload) {
        with(buf) {
            when (p) {
                is ParticleRegionPayload.Once -> {
                    writeByte(0); ids(p.targets); writeByte(p.space.ordinal); filter(p.predicate)
                    shape(p.kick.region); motion(p.kick.vector); weight(p.kick.weight); pose(p.kick.pose)
                }
                is ParticleRegionPayload.Attach -> {
                    writeByte(1); writeUUID(p.id); ids(p.targets); writeByte(p.space.ordinal); filter(p.predicate)
                    field(p.field); pose(p.pose); writeBoolean(p.paused); writeVarInt(p.age)
                }
                is ParticleRegionPayload.Move -> { writeByte(2); writeUUID(p.id); pose(p.pose); writeBoolean(p.paused) }
                is ParticleRegionPayload.Update -> { writeByte(3); writeUUID(p.id); field(p.field) }
                is ParticleRegionPayload.Close -> { writeByte(4); writeUUID(p.id) }
                is ParticleRegionPayload.Detach -> { writeByte(5); writeUUID(p.source) }
            }
        }
    }

    override fun decode(buf: FriendlyByteBuf): ParticleRegionPayload = with(buf) {
        when (tag(6)) {
            0 -> ParticleRegionPayload.Once(ids(), choice(RegionSpace.entries), filter(),
                RegionKick(shape(), motion(), weight(), pose()))
            1 -> ParticleRegionPayload.Attach(readUUID(), ids(), choice(RegionSpace.entries), filter(),
                field(), pose(), flag(), readVarInt()).also {
                valid(it.age in 0 until maxOf(1, it.field.durationTicks))
            }
            2 -> ParticleRegionPayload.Move(readUUID(), pose(), flag())
            3 -> ParticleRegionPayload.Update(readUUID(), field())
            4 -> ParticleRegionPayload.Close(readUUID())
            else -> ParticleRegionPayload.Detach(readUUID())
        }
    }
}
