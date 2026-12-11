package work.nekow.particledrawing

import work.nekow.particledrawing.math.Vec3
import work.nekow.particledrawing.animation.recipe.GroupExpressionOutputs
import work.nekow.particledrawing.animation.recipe.ParticleComposition
import work.nekow.particledrawing.animation.recipe.ParticleRecipeExecution
import work.nekow.particledrawing.api.ParticleRecipeMode
import work.nekow.particledrawing.api.ParticleSources
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.command.CommandParticleRecipes
import java.util.UUID
import kotlin.test.*

class ParticleRecipeCommandsTest {
    @Test fun `共享锚点能传递更新并拒绝循环和悬空删除`() {
        val dim = UUID.randomUUID()
        try {
            val origin = CommandParticleRecipes.Draft(RecipeAnchor(Vec3(1.0, 2.0, 3.0)))
            val layer = CommandParticleRecipes.Draft(RecipeAnchor(Vec3.ZERO), anchorLink = "origin")
            val tail = CommandParticleRecipes.Draft(RecipeAnchor(Vec3.ZERO), anchorLink = "layer")
            CommandParticleRecipes.install(dim, "origin", origin)
            CommandParticleRecipes.install(dim, "layer", layer)
            CommandParticleRecipes.install(dim, "tail", tail)
            val moved = origin.copy(anchor = RecipeAnchor(Vec3(4.0, 5.0, 6.0)))
            val saved = CommandParticleRecipes.snapshot(dim)
            val resolved = CommandParticleRecipes.resolveAnchors(saved + ("origin" to moved))
            assertEquals(moved.anchor, resolved["tail"])
            assertFailsWith<IllegalArgumentException> {
                CommandParticleRecipes.resolveAnchors(saved + ("origin" to moved.copy(anchorLink = "tail")))
            }
            assertFailsWith<IllegalArgumentException> { CommandParticleRecipes.remove(dim, "origin") }
            assertEquals(origin.anchor, CommandParticleRecipes.get(dim, "origin").anchor)
        } finally { CommandParticleRecipes.discard(dim) }
    }

    @Test fun `复制草稿不会共享可变外观和修改计划`() {
        val dim = UUID.randomUUID()
        try {
            val a = CommandParticleRecipes.Draft(RecipeAnchor(Vec3.ZERO))
            a.changes["vx"] = "1"; a.appearance["glow"] = "true"
            val b = a.copyDraft()
            b.changes["vx"] = "2"; b.appearance["glow"] = "false"; b.recipe.visual.glowing(true)
            assertEquals("1", a.changes["vx"]); assertEquals("true", a.appearance["glow"])
            assertFalse(a.recipe.visual.glowing)
        } finally { CommandParticleRecipes.discard(dim) }
    }

    @Test fun `组合像素回归场景按每条光带选择爆发模式`() {
        val standard = ParticleRecipeMode.STANDARD
        val instanced = ParticleRecipeMode.INSTANCED
        val expected = linkedMapOf(
            "ribbon_dark_99" to listOf(standard, standard),
            "ribbon_dark_half" to listOf(standard, standard),
            "ribbon_clear_reference" to listOf(standard),
            "ribbon_emission" to listOf(standard),
            "ribbon_emission_reference" to listOf(standard),
            "ribbon_mixed" to listOf(standard, instanced, standard),
            "ribbon_default" to listOf(instanced),
        )
        // Kept in sync with ParticleViewer test/fixtures/compose-ribbon-parity.mcfunction.
        val fixture = checkNotNull(javaClass.getResourceAsStream("/editor-fixture/compose-ribbon-parity.txt"))
        val prefix = "pdraw particle compose "
        val commands = fixture.bufferedReader().useLines { lines -> lines.filter { it.startsWith(prefix) }.toList() }
        assertEquals(expected.keys.toList(), commands.map { it.removePrefix(prefix).substringBefore(' ') })
        for (command in commands) {
            val name = command.removePrefix(prefix).substringBefore(' ')
            val plan = ParticleComposition.parse(command.substring(command.indexOf('{')))
            val anchor = RecipeAnchor(Vec3.ZERO)
            val recipes = plan.batches.map { batch ->
                checkNotNull(batch.toRecipe(plan.lifetime, batch.resolveSeeds { error(it) }))
            }
            assertEquals(expected.getValue(name), recipes.map(ParticleSources::automaticMode), name)
            for (recipe in recipes) {
                ParticleRecipeExecution.validate(recipe, anchor, burst = true, mode = ParticleSources.automaticMode(recipe))
            }
            if (name == "ribbon_mixed") {
                assertFailsWith<IllegalArgumentException> {
                    ParticleRecipeExecution.validate(recipes.first(), anchor, burst = true, mode = instanced)
                }
            }
        }
    }

    @Test fun `组公式不会默默接受未应用的输出`() {
        GroupExpressionOutputs.validate("pos.x=sin(t);pos.y=0;pos.z=0;")
        assertFailsWith<IllegalArgumentException> { GroupExpressionOutputs.validate("velocity.x=1;") }
        assertFailsWith<IllegalArgumentException> { GroupExpressionOutputs.validate("[x,light]=[1,15];") }
    }
}
