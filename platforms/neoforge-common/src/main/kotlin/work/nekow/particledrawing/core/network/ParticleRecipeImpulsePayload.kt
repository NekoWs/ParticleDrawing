package work.nekow.particledrawing.core.network

import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier
import java.util.UUID
import work.nekow.particledrawing.animation.recipe.RecipeSegmentImpulse
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.Vec3

internal data class ParticleRecipeImpulsePayload(val targets: List<UUID>, val impulse: RecipeSegmentImpulse) : CustomPacketPayload {
    override fun type() = TYPE

    companion object {
        const val MAX_TARGETS = 4096
        val TYPE = CustomPacketPayload.Type<ParticleRecipeImpulsePayload>(
            Identifier.fromNamespaceAndPath("particledrawing", "recipe_impulse"),
        )
        val CODEC: StreamCodec<FriendlyByteBuf, ParticleRecipeImpulsePayload> =
            object : StreamCodec<FriendlyByteBuf, ParticleRecipeImpulsePayload> {
                override fun decode(buf: FriendlyByteBuf): ParticleRecipeImpulsePayload {
                    val count = buf.readVarInt()
                    requireLocalized(count in 1..MAX_TARGETS) { translation("error.recipe.impulse_targets") }
                    val targets = List(count) { buf.readUUID() }
                    fun point() = Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble())
                    val impulse = RecipeSegmentImpulse(point(), point(), buf.readDouble(), buf.readDouble(),
                        buf.readDouble(), buf.readDouble(), buf.readDouble())
                    return ParticleRecipeImpulsePayload(targets, impulse)
                }

                override fun encode(buf: FriendlyByteBuf, p: ParticleRecipeImpulsePayload) {
                    buf.writeVarInt(p.targets.size)
                    p.targets.forEach { buf.writeUUID(it) }
                    val force = p.impulse
                    fun point(v: Vec3) { buf.writeDouble(v.x); buf.writeDouble(v.y); buf.writeDouble(v.z) }
                    point(force.start)
                    point(force.end)
                    buf.writeDouble(force.outer)
                    buf.writeDouble(force.inner)
                    buf.writeDouble(force.speed)
                    buf.writeDouble(force.jitter)
                    buf.writeDouble(force.radial)
                }
            }
    }
}
