package work.nekow.particledrawing.api

import net.minecraft.world.level.Level
import work.nekow.particledrawing.core.client.ClientParticleFields
import work.nekow.particledrawing.core.network.FieldPlacement
import work.nekow.particledrawing.i18n.requireLocalized
import work.nekow.particledrawing.i18n.requireNotNullLocalized
import work.nekow.particledrawing.i18n.translation
import work.nekow.particledrawing.math.ResourceId

/** 仅作用于本地配方的力场，独立于服务端下发的力场。 */
object ClientForceFields {
    private val fields = linkedMapOf<ResourceId, FieldPlacement>()

    @JvmStatic
    fun set(level: Level, id: ResourceId, spec: ParticleForceField, anchor: RecipeAnchor) {
        LocalParticleWorld.requireCurrent(level)
        requireLocalized(id in fields || fields.size < ParticleForceField.MAX_FIELDS) {
            translation("error.field.limit", ParticleForceField.MAX_FIELDS)
        }
        fields[id] = FieldPlacement(spec, anchor)
        ClientParticleFields.replaceLocal(fields.values)
    }

    @JvmStatic
    fun anchor(level: Level, id: ResourceId, anchor: RecipeAnchor) {
        val spec = requireNotNullLocalized(spec(level, id)) { translation("error.field.not_found", id) }
        set(level, id, spec, anchor)
    }

    @JvmStatic
    fun remove(level: Level, id: ResourceId): Boolean = removeAll(level, listOf(id)) != 0

    @JvmStatic
    fun removeAll(level: Level, ids: Collection<ResourceId>): Int {
        LocalParticleWorld.requireCurrent(level)
        val removed = ids.count { fields.remove(it) != null }
        if (removed != 0) ClientParticleFields.replaceLocal(fields.values)
        return removed
    }

    @JvmStatic
    fun ids(level: Level): List<ResourceId> {
        LocalParticleWorld.requireCurrent(level)
        return fields.keys.toList()
    }

    @JvmStatic
    fun spec(level: Level, id: ResourceId): ParticleForceField? {
        LocalParticleWorld.requireCurrent(level)
        return fields[id]?.spec
    }

    internal fun clear() = fields.clear()
}
