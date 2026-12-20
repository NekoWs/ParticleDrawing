package work.nekow.particledrawing

import work.nekow.particledrawing.api.ParticleRecipe
import work.nekow.particledrawing.api.ParticleRecipeMode
import work.nekow.particledrawing.api.ParticleSeed
import work.nekow.particledrawing.api.RecipeAnchor
import work.nekow.particledrawing.core.client.ClientParticleSources
import work.nekow.particledrawing.core.network.ParticleRecipePayload
import work.nekow.particledrawing.core.network.RecipeOperation
import work.nekow.particledrawing.math.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ClientParticleSourcesTest {
    private val anchor = RecipeAnchor(Vec3.ZERO)
    private val recipe = ParticleRecipe(listOf(ParticleSeed(Vec3.ZERO)), variables = mapOf("speed" to 1.0))

    @Test
    fun localSourceRejectsRemoteOperationsAndClearEndsIt() {
        try {
            val id = ClientParticleSources.prepareLocal(recipe, anchor, false, ParticleRecipeMode.STANDARD)()
            assertEquals(8, id.version())
            assertTrue(ClientParticleSources.activeLocal(id))
            assertTrue(ClientParticleSources.emittingLocal(id))

            ClientParticleSources.handle(ParticleRecipePayload(id, RecipeOperation.STOP))
            ClientParticleSources.handle(ParticleRecipePayload(id, RecipeOperation.REMOVE))
            ClientParticleSources.handle(ParticleRecipePayload(id, RecipeOperation.START,
                recipe = recipe, anchor = anchor))
            assertTrue(ClientParticleSources.activeLocal(id))
            assertTrue(ClientParticleSources.emittingLocal(id))

            ClientParticleSources.stopLocal(id, false)
            assertFalse(ClientParticleSources.emittingLocal(id))
            assertTrue(ClientParticleSources.activeLocal(id))
        } finally {
            ClientParticleSources.clear()
        }
    }

    @Test
    fun prepareCopiesCallerCollectionsAndRejectsInvalidRecipes() {
        val variables = linkedMapOf("speed" to 1.0)
        val seeds = arrayListOf(ParticleSeed(Vec3.ZERO))
        val frozen = ClientParticleSources.freezeRecipe(recipe.copy(variables = variables, seeds = seeds))
        variables["speed"] = 9.0
        seeds.clear()
        assertEquals(1.0, frozen.variables["speed"])
        assertEquals(1, frozen.seeds.size)
        assertFailsWith<IllegalArgumentException> {
            ClientParticleSources.prepareLocal(recipe.copy(lifetime = 0), anchor, false, ParticleRecipeMode.STANDARD)
        }
    }
}
