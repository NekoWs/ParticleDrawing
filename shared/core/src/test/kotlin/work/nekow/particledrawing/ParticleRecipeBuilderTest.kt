package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.ParticleEntityQuery
import work.nekow.particledrawing.animation.recipe.ParticleProbe
import work.nekow.particledrawing.animation.recipe.RecipeCollision
import work.nekow.particledrawing.api.*
import kotlin.test.*

class ParticleRecipeBuilderTest {
    @Test
    fun usesConstructorDefaultsAndDoesNotMaterializeProceduralSamples() {
        val samples = ParticleSampling.countSequence(100_000)
        val recipe = ParticleRecipe.builder().samples(samples).build()
        assertSame(samples, recipe.seeds)
        assertTrue(recipe.visual.isPristine())
        assertEquals(ParticleRecipe(samples, visual = recipe.visual), recipe)
    }

    @Test
    fun namedSettingsMatchConstructorAndKeepLetDependenciesInOrder() {
        val seeds = ParticleSampling.count(4)
        val curves = ParticleLifeCurve(listOf(ParticleCurve.scale(CurveKey.at(0, 1))))
        val query = ParticleEntityQuery(5.0)
        val probes = listOf(ParticleProbe(3.0))
        val recipe = ParticleRecipe.builder().samples(seeds)
            .rate(4).interval(3).lifetime(25).maxAlive(10).follow(true)
            .emitFromTick(3).emitUntilTick(12).spacing(0.5)
            .variables(mapOf("lift" to 0.25)).state("drift", 0.1)
            .let("speedA", "lift").let("speedB", "speedA * 2").let("speedA", "lift + 1")
            .birth("velocity.y", "speedB").motion("velocity.x", "drift").emitterUpdate("lift", "lift + 0.1")
            .where("i < 3").kill("age > 20").orbit("vec3(0,lift,0)").lifeCurve(curves)
            .collision(RecipeCollision.SOLID).bounce(0.7).friction(0.1).collisionHalfSize(0.1).collisionSteps(2)
            .entityQuery(query).probes(probes).neighborRadius(3.0).subEmit(SubEmit())
            .simulationRange(64.0).preserveSimulation(true).build()
        assertEquals(listOf("speedA", "speedB"), recipe.lets.keys.toList())
        assertEquals(ParticleRecipe(
            seeds, rate = 4, interval = 3, lifetime = 25, maxAlive = 10, follow = true,
            emitFromTick = 3, emitUntilTick = 12, spacing = 0.5,
            variables = mapOf("lift" to 0.25), state = mapOf("drift" to 0.1),
            lets = mapOf("speedA" to "lift + 1", "speedB" to "speedA * 2"),
            birth = mapOf("velocity.y" to "speedB"), motion = mapOf("velocity.x" to "drift"), emitterUpdate = mapOf("lift" to "lift + 0.1"),
            where = "i < 3", kill = "age > 20", orbit = "vec3(0,lift,0)", visual = recipe.visual, lifeCurve = curves,
            collision = RecipeCollision.SOLID, bounce = 0.7, friction = 0.1, collisionHalfSize = 0.1, collisionSteps = 2,
            entityQuery = query, probes = probes, neighborRadius = 3.0, subEmit = SubEmit(),
            simulationRange = 64.0, preserveSimulation = true,
        ), recipe)
    }

    @Test
    fun snapshotsMutableInputsIncludingChildAndPhaseTables() {
        val seeds = ParticleSampling.count(2).toMutableList()
        val visual = ParticleVisual().uv(0f, 0f, 1f, 1f)
        val frame = mutableMapOf("scale" to "1")
        val child = ParticleRecipe(seeds, visual = visual)
        val emissions = mutableListOf(RecipeEmission(ParticleEvent.DEATH, child))
        val recipe = ParticleRecipe.builder().samples(seeds).visual(visual)
            .phases(ParticleEmitterPhases(frame = frame)).emissions(emissions).build()
        seeds.clear()
        visual.uvRect!![0] = 0.5f
        frame.clear()
        emissions.clear()
        assertEquals(mapOf("scale" to "1"), recipe.phases!!.frame)
        for (result in listOf(recipe, recipe.emissions.single().child)) {
            assertEquals(2, result.seeds.size)
            assertEquals(0f, result.visual.uvRect!![0])
        }
    }

    @Test
    fun sharedLifeCurvesCannotBeChangedThroughJavaListFields() {
        val alpha = ParticleCurve.alpha(CurveKey.at(0, 1), CurveKey.at(10, 0))
        val curves = ParticleLifeCurve(listOf(alpha, ParticleCurve.scale(CurveKey.at(0, 2))))
        val recipe = ParticleRecipe.builder().samples(ParticleSampling.count(1)).lifeCurve(curves).build()
        assertFailsWith<UnsupportedOperationException> { (alpha.keys as MutableList)[0] = CurveKey.at(0, 0) }
        assertFailsWith<UnsupportedOperationException> { (curves.curves as MutableList).clear() }
        assertEquals(1f, recipe.lifeCurve!!.valueAt(CurveChannel.ALPHA, 0f))
        assertEquals(2f, recipe.lifeCurve.valueAt(CurveChannel.SCALE, 0f))
    }

    @Test
    fun validatesBeforeReturningAndCanRecoverFromInvalidSettings() {
        val builder = ParticleRecipe.builder()
        assertFailsWith<IllegalArgumentException> { builder.build() }
        builder.samples(ParticleSampling.count(4)).strandEdgePairs(true)
        assertFailsWith<IllegalArgumentException> { builder.build() }
        builder.strandSamples(4).motion("velocity.x", "unknownVariable")
        assertFailsWith<IllegalArgumentException> { builder.build() }
        assertTrue(builder.motion(mapOf("velocity.x" to "0.1")).build().strandEdgePairs)
    }
}
