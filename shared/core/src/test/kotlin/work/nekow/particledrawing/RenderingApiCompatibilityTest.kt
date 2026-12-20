package work.nekow.particledrawing

import work.nekow.particledrawing.animation.recipe.RecipeCollision
import work.nekow.particledrawing.api.*
import work.nekow.particledrawing.math.ResourceId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Kotlin 调用方会链接带默认参数掩码的 JVM 方法，Java 源码还要求普通重载可见。 */
class RenderingApiCompatibilityTest {
    private val marker = Class.forName("kotlin.jvm.internal.DefaultConstructorMarker")

    @Test
    fun oldRenderOptionsSignaturesRetainTheSelectedAxis() {
        val type = ParticleRenderOptions::class.java
        val fields = arrayOf(Boolean::class.java, Double::class.java, Double::class.java, Int::class.java,
            Int::class.java, ParticleTrailStyle::class.java, ParticleSceneMaterial::class.java, ResourceId::class.java)
        for (count in 0..fields.size) assertFalse(type.getConstructor(*fields.take(count).toTypedArray()).isSynthetic)
        val options = type.getConstructor(*fields, Int::class.java, marker)
            .newInstance(false, 0.0, 0.0, 0, 0, null, null, null, 255, null)
        assertEquals(ParticleRenderOptions.DEFAULT, options)
        val vertical = options.copy(alignVelocity = true, velocityAxis = VelocityStretch.Axis.Y)
        assertFalse(type.getMethod("copy", *fields).isSynthetic)
        val copy = type.getMethod("copy\$default", type, *fields, Int::class.java, Any::class.java)
            .invoke(null, vertical, false, 2.0, 0.0, 0, 0, null, null, null, 253, null)
        assertEquals(vertical.copy(stretch = 2.0), copy)
    }

    @Test
    fun oldEmissionSignaturesRetainNewContactOptions() {
        val type = RecipeEmission::class.java
        val fields = arrayOf(ParticleEvent::class.java, ParticleRecipe::class.java, ResourceId::class.java,
            Boolean::class.java, Boolean::class.java, Double::class.java, Boolean::class.java)
        val child = ParticleRecipe(ParticleSampling.count(1))
        assertFalse(type.getConstructor(*fields).isSynthetic)
        val rule = type.getConstructor(*fields, Int::class.java, marker)
            .newInstance(ParticleEvent.CONTACT, child, null, false, false, 0.0, false, 124, null)
        assertEquals(RecipeEmission(ParticleEvent.CONTACT, child), rule)
        val ripple = rule.copy(stopPropagation = true, surface = RecipeCollision.LIQUID)
        assertFalse(type.getMethod("copy", *fields).isSynthetic)
        val copy = type.getMethod("copy\$default", type, *fields, Int::class.java, Any::class.java)
            .invoke(null, ripple, null, null, null, false, false, 0.75, false, 95, null)
        assertEquals(ripple.copy(decalRadius = 0.75), copy)
    }
}
