package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.*
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.ResourceId
import work.nekow.particledrawing.math.Vec3
import kotlin.test.*

class RecipeContactTest {
    private val up = Vec3(0.0, 1.0, 0.0)
    private val child = ParticleRecipe(ParticleSampling.count(1), lifetime = 8)
    private val water = ResourceId.parse("minecraft:water")
    private val flowingWater = ResourceId.parse("minecraft:flowing_water")
    private val frame = RecipeFrame(up)

    private fun world(kind: RecipeCollision, material: ResourceId = water) =
        ParticleWorld { _, _, _ -> SurfaceHit(Vec3.ZERO, up, material = material, kind = kind) }

    private fun parent(events: List<RecipeEmission>) = ParticleRecipe(
        ParticleSampling.count(1), rate = 1, maxAlive = 8, collision = RecipeCollision.ALL,
        birth = mapOf("velocity.y" to "-2"), emissions = events,
    )

    private fun hit(events: List<RecipeEmission>, kind: RecipeCollision, fast: Boolean, material: ResourceId = water) =
        RecipeRuntime(parent(events), burst = true, preferFast = fast, world = world(kind, material)).apply {
            repeat(2) { tickInFrame(frame) }
        }

    @Test fun liquidDecalsUseTheHitSurfaceAndKeepMaterialFilters() {
        val decal = RecipeEmission(ParticleEvent.CONTACT, child, decalRadius = 0.6)
        val waterOnly = decal.copy(surface = RecipeCollision.LIQUID).forMaterials(water, flowingWater, water)
        assertEquals(2, waterOnly.size)
        for (fast in listOf(true, false)) {
            for (id in listOf(water, flowingWater)) {
                val input = hit(waterOnly, RecipeCollision.LIQUID, fast, id).events.single().input
                assertEquals(id, input.material)
                assertTrue(input.liquid)
                assertEquals(0.6, input.decalRadius)
                assertEquals(up, input.normal)
            }
            assertTrue(hit(waterOnly, RecipeCollision.SOLID, fast).events.isEmpty())
            assertTrue(hit(waterOnly, RecipeCollision.LIQUID, fast, ResourceId.parse("minecraft:lava")).events.isEmpty())
            assertTrue(hit(listOf(decal), RecipeCollision.ENTITY, fast).events.isEmpty())
            assertTrue(hit(listOf(decal), RecipeCollision.LIQUID, fast).events.single().input.liquid)
            assertFalse(hit(listOf(decal), RecipeCollision.SOLID, fast).events.single().input.liquid)
        }
    }

    @Test fun parentRemovalAndContactPropagationAreIndependent() {
        val splash = RecipeEmission(ParticleEvent.CONTACT, child)
        val ripple = splash.copy(removeParent = true, surface = RecipeCollision.LIQUID)
        val death = RecipeEmission(ParticleEvent.DEATH, child)
        for (fast in listOf(true, false)) {
            val all = hit(listOf(ripple, splash, death), RecipeCollision.LIQUID, fast)
            assertEquals(listOf(ripple, splash, death), all.events.map { it.rule })
            val exclusive = ripple.copy(stopPropagation = true)
            val only = hit(listOf(exclusive, splash, death), RecipeCollision.LIQUID, fast)
            assertTrue(only.particles.isEmpty())
            assertEquals(listOf(exclusive, death), only.events.map { it.rule })
            val solid = hit(listOf(exclusive, splash), RecipeCollision.SOLID, fast)
            assertEquals(splash, solid.events.single().rule)
            val keep = hit(listOf(exclusive.copy(removeParent = false), splash), RecipeCollision.LIQUID, fast)
            assertEquals(1, keep.particles.size)
            assertEquals(1, keep.events.size)
        }
    }

    @Test fun all64OnceSlotsAreIndependentEvenAcrossEventTypes() {
        val contact = RecipeEmission(ParticleEvent.CONTACT, child)
        val rules = List(64) { contact.copy(decalRadius = (it + 1) * 0.01) }
        for (fast in listOf(true, false)) {
            assertEquals(rules, hit(rules, RecipeCollision.SOLID, fast).events.map { it.rule })
            val mixed = List(32) { RecipeEmission(ParticleEvent.BIRTH, child) } + rules.drop(32)
            assertEquals(rules.drop(32), hit(mixed, RecipeCollision.SOLID, fast).events.map { it.rule })
        }
    }

    @Test fun syncedSnapshotsRememberLiquidProjection() {
        val rule = RecipeEmission(ParticleEvent.CONTACT, child, removeParent = true, decalRadius = 0.5)
        for (kind in listOf(RecipeCollision.LIQUID, RecipeCollision.SOLID)) {
            val source = SyncedRecipe(parent(listOf(rule)), burst = true, world = world(kind))
            repeat(3) { source.tick(frame) }
            val decal = assertNotNull(source.snapshot(includeHistory = true).particles.single().decal)
            assertEquals(kind == RecipeCollision.LIQUID, decal.liquid)
            assertEquals(Vec3.ZERO, decal.position)
        }
    }

    @Test fun invalidContactOptionsAreRejected() {
        val contact = RecipeEmission(ParticleEvent.CONTACT, child)
        for (rule in listOf(
            contact.copy(surface = RecipeCollision.ALL),
            contact.copy(surface = RecipeCollision.ENTITY, decalRadius = 1.0),
            contact.copy(event = ParticleEvent.DEATH, stopPropagation = true),
            contact.copy(event = ParticleEvent.BIRTH, surface = RecipeCollision.SOLID),
        )) assertFailsWith<IllegalArgumentException> { parent(listOf(rule)).validate() }
    }
}
