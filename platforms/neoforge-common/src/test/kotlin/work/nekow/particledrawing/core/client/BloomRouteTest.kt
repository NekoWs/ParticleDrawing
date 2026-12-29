package work.nekow.particledrawing.core.client

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import work.nekow.particledrawing.api.ParticleBloomMode
import work.nekow.particledrawing.api.ParticleBloomMode.AUTO
import work.nekow.particledrawing.api.ParticleBloomMode.CUSTOM
import work.nekow.particledrawing.api.ParticleBloomMode.NATIVE
import work.nekow.particledrawing.api.ParticleSceneMaterial

class BloomRouteTest {
    @Test
    fun explicitEffectsOverrideClientDefaultAndPackChanges() {
        for (effect in ParticleBloomMode.entries) for (client in ParticleBloomMode.entries) {
            val material = ParticleSceneMaterial(emission = 1.6f, bloom = effect)
            val route = BloomRoute.of(material, scene = false)
            for (pack in listOf(false, true, false)) {
                val choice = if (effect == AUTO) client else effect
                val native = choice == NATIVE || choice == AUTO && pack
                assertEquals(native && pack, route.nativePass(client, pack))
                assertSame(if (native) ParticleSceneMaterial.NONE else material, route.resolve(material, client, pack))
            }
        }
    }

    @Test
    fun autoKeepsSceneEffectsAndNativeOnlyRemovesRadiance() {
        for (material in listOf(ParticleSceneMaterial(depthFade = 1f, emission = 2f),
                ParticleSceneMaterial(distortion = 2f, dispersion = 1f, refractionTint = 0.4f, emission = 3f))) {
            val auto = BloomRoute.of(material, scene = false)
            assertSame(material, auto.resolve(material, AUTO, pack = true))
            val native = material.copy(bloom = NATIVE)
            val route = BloomRoute.of(native, scene = false)
            assertFalse(route.nativePass(CUSTOM, pack = true))
            assertEquals(material.copy(emission = 0f), route.resolve(native, CUSTOM, pack = true))
            assertSame(native.nonEmissive, route.resolve(native, AUTO, pack = false))
        }
        val post = ParticleSceneMaterial(emission = 2f)
        assertSame(post, BloomRoute.of(post, scene = true).resolve(post, AUTO, pack = true))
    }

    @Test
    fun zeroEmissionDoesNotAffectRenderOrder() {
        for (mode in ParticleBloomMode.entries) {
            val material = ParticleSceneMaterial(bloom = mode)
            val route = BloomRoute.of(material, scene = false)
            assertFalse(material.active)
            assertEquals(BloomRoute.OFF, route)
            assertFalse(route.nativePass(NATIVE, pack = true))
            assertSame(material, route.resolve(material, AUTO, pack = true))
        }
    }
}
