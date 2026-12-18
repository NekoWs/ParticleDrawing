package work.nekow.particledrawing

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import work.nekow.particledrawing.core.client.RecipeStrand

class RecipeStrandRoutingTest {
    @Test
    fun `edge pair sheets retain two sided rendering even at full opacity`() {
        val strand = RecipeStrand()
        strand.connect(emptyMap(), index = 0L, samples = 54, paired = true)
        assertFalse(strand.isCenterline)
        assertTrue(strand.requiresScenePass(additive = false))
        assertFalse(strand.requiresScenePass(additive = true))
    }

    @Test
    fun `centerline ribbons retain existing scene routing`() {
        val strand = RecipeStrand()
        strand.connectCenterline(null, null)
        assertTrue(strand.isCenterline)
        assertTrue(strand.requiresScenePass(additive = false))
        assertFalse(strand.requiresScenePass(additive = true))
    }
}
