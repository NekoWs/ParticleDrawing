package work.nekow.particledrawing.core

import work.nekow.particledrawing.animation.recipe.RecipeFrame
import work.nekow.particledrawing.api.ForceFieldKind
import work.nekow.particledrawing.api.ParticleForceField
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.core.network.FieldPlacement
import work.nekow.particledrawing.math.SphereIndex
import work.nekow.particledrawing.math.Vec3

internal class ParticleFieldSamples {
    private data class Field(val spec: ParticleForceField, val center: Vec3, val direction: Vec3)
    private val index = SphereIndex()
    private val active = arrayListOf<Field>()

    fun refresh(placements: Collection<FieldPlacement>, anchorFrame: (RecipeAnchor) -> RecipeFrame?) {
        active.clear()
        for ((spec, anchor) in placements) {
            val frame = anchorFrame(anchor) ?: continue
            val axis = frame.velocity(spec.direction)
            active += Field(spec, frame.origin, if (spec.kind == ForceFieldKind.WIND) axis.normalize() else axis)
        }
        index.reset(active.size)
        active.forEachIndexed { i, field ->
            val p = field.center
            index.add(i, p.x, p.y, p.z, field.spec.radius)
        }
    }

    fun accelerationAt(position: Vec3, tick: Long): Vec3 {
        var x = 0.0
        var y = 0.0
        var z = 0.0
        index.visit(active.size, position.x, position.y, position.z) { i ->
            val (spec, center, direction) = active[i]
            spec.sample(position.x - center.x, position.y - center.y, position.z - center.z, direction, tick) { ax, ay, az ->
                x += ax
                y += ay
                z += az
            }
        }
        return if (x == 0.0 && y == 0.0 && z == 0.0) Vec3.ZERO else Vec3(x, y, z)
    }
}
