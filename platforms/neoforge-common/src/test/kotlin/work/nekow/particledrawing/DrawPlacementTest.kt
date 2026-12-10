package work.nekow.particledrawing

import net.minecraft.world.phys.Vec3
import work.nekow.particledrawing.api.Color
import work.nekow.particledrawing.api.Draw
import work.nekow.particledrawing.api.ParticleGroup
import work.nekow.particledrawing.i18n.LocalizedArgumentException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DrawPlacementTest {
    @Test
    fun `nonfinite motion is rejected before placement`() {
        val particle = Draw.Placement(position = Vec3.ZERO)
        val velocity = particle.copy(velocity = Vec3(Double.NaN, 0.0, 0.0))
        val force = particle.copy(force = Vec3(0.0, 0.0, Double.POSITIVE_INFINITY))

        assertFailsWith<LocalizedArgumentException> { Draw.validatePlacements(listOf(particle, velocity)) }
        assertFailsWith<LocalizedArgumentException> { Draw.validatePlacements(listOf(particle, force)) }
        Draw.validatePlacements(listOf(particle.copy(velocity = Vec3.ZERO, force = Vec3.ZERO)))
    }

    @Test
    fun `program placement includes existing group members in preflight`() {
        val placements = listOf(Draw.Placement(Vec3.ZERO))
        val limit = ParticleGroup.MAX_MEMBERS_PER_PROGRAM.toLong()
        Draw.validatePlacements(placements, withProgram = true, existingMembers = limit - 1)
        assertFailsWith<LocalizedArgumentException> {
            Draw.validatePlacements(placements, withProgram = true, existingMembers = limit)
        }
    }

    @Test
    fun `section gaps combine with stagger while color preserves alpha`() {
        val particle = Draw.Placement(position = Vec3.ZERO, color = Color.of(0f, 0f, 0f, 0.5f), delay = 1)
        val particles = List(3) { particle }
        val styled = Draw.stylePlacements(particles, 2, "vec3(u, 0, 1)", listOf(2, 1), 5)

        assertEquals(listOf(1, 3, 10), styled.map { it.delay })
        assertEquals(
            listOf(Color.of(0f, 0f, 1f, 0.5f), Color.of(0.5f, 0f, 1f, 0.5f), Color.of(1f, 0f, 1f, 0.5f)),
            styled.map { it.color },
        )
        assertFailsWith<LocalizedArgumentException> { Draw.stylePlacements(particles, colorFormula = "vec3(2, 0, 0)") }
    }
}
